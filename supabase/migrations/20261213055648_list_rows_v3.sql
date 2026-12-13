-- A07 row protocol. Installed in production on 13 December 2026; activation remains per list.
-- Activation is explicit and requires an administrator who can access the list.
-- Existing V2 lists continue to work without changing a single row.
BEGIN;
CREATE TABLE buylist_private.list_rows_state_v3 (
    list_id uuid PRIMARY KEY REFERENCES public.list_states(list_id) ON DELETE CASCADE,
    active boolean NOT NULL,
    revision bigint NOT NULL CHECK(revision>=0),
    digest text NOT NULL CHECK(digest ~ '^[0-9a-f]{64}$')
);
CREATE TABLE buylist_private.list_rows_v3 (
    list_id uuid NOT NULL REFERENCES buylist_private.list_rows_state_v3(list_id) ON DELETE CASCADE,
    section text NOT NULL CHECK(section IN ('users','items','history','hidden','archives','tombs',
        'products','product_barcodes','custom_products','stores','custom_barcodes','store_products','receipts','receipt_links')),
    row_key text NOT NULL CHECK(octet_length(row_key) BETWEEN 1 AND 2048),
    payload text NOT NULL CHECK(octet_length(payload) BETWEEN 4 AND 8388608),
    PRIMARY KEY(list_id,section,row_key)
);
CREATE TABLE buylist_private.list_rows_feed_v3 (
    list_id uuid NOT NULL REFERENCES buylist_private.list_rows_state_v3(list_id) ON DELETE CASCADE,
    revision bigint NOT NULL,
    base_digest text NOT NULL,
    digest text NOT NULL,
    changes jsonb NOT NULL,
    PRIMARY KEY(list_id,revision)
);
ALTER TABLE buylist_private.list_rows_state_v3 ENABLE ROW LEVEL SECURITY;
ALTER TABLE buylist_private.list_rows_v3 ENABLE ROW LEVEL SECURITY;
ALTER TABLE buylist_private.list_rows_feed_v3 ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON buylist_private.list_rows_state_v3,buylist_private.list_rows_v3,buylist_private.list_rows_feed_v3
FROM public,anon,authenticated,service_role;

CREATE FUNCTION buylist_private.list_rows_active_v3(p_list_id uuid)
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path='' AS $$
    SELECT buylist_private.list_access(p_list_id) AND EXISTS (
        SELECT 1 FROM buylist_private.list_rows_state_v3 WHERE list_id=p_list_id AND active
    );
$$;
REVOKE ALL ON FUNCTION buylist_private.list_rows_active_v3(uuid) FROM public,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION buylist_private.list_rows_active_v3(uuid) TO authenticated;
-- Restrictive policy composes with existing list RLS. It never grants access.
CREATE POLICY list_rows_legacy_guard_v3 ON public.list_states AS RESTRICTIVE
FOR ALL TO authenticated USING (NOT buylist_private.list_rows_active_v3(list_id))
WITH CHECK (NOT buylist_private.list_rows_active_v3(list_id));

CREATE FUNCTION buylist_private.list_rows_hash_v3(value text)
RETURNS text LANGUAGE sql IMMUTABLE STRICT SET search_path='' AS $$
    SELECT encode(sha256(convert_to(value,'UTF8')),'hex');
$$;
CREATE FUNCTION buylist_private.list_rows_digest_v3(p_list_id uuid)
RETURNS text LANGUAGE sql STABLE SET search_path='' AS $$
    SELECT buylist_private.list_rows_hash_v3(coalesce(string_agg(token,'' ORDER BY token COLLATE "C"),''))
    FROM (
        SELECT buylist_private.list_rows_hash_v3(section)||
            buylist_private.list_rows_hash_v3(row_key)||
            buylist_private.list_rows_hash_v3(payload) AS token
        FROM buylist_private.list_rows_v3 WHERE list_id=p_list_id
    ) tokens;
$$;

CREATE FUNCTION buylist_private.apply_list_row_changes_v3(p_list_id uuid,p_changes jsonb,p_activation boolean)
RETURNS void LANGUAGE plpgsql SET search_path='' AS $$
BEGIN
    IF jsonb_typeof(p_changes) IS DISTINCT FROM 'array'
        OR jsonb_array_length(p_changes)>20000 OR octet_length(p_changes::text)>16777216 THEN
        RAISE EXCEPTION 'Invalid row batch' USING errcode='22023';
    END IF;
    IF EXISTS (
        SELECT 1 FROM jsonb_to_recordset(p_changes) r(section text,row_key text,payload text)
        WHERE section IS NULL OR section NOT IN ('users','items','history','hidden','archives','tombs',
            'products','product_barcodes','custom_products','stores','custom_barcodes','store_products','receipts','receipt_links')
            OR row_key IS NULL OR octet_length(row_key) NOT BETWEEN 1 AND 2048
            OR (p_activation AND payload IS NULL)
            OR (payload IS NOT NULL AND (octet_length(payload) NOT BETWEEN 4 AND 8388608
                OR length(payload)%4<>0 OR payload !~ '^[A-Za-z0-9+/]+={0,2}$'))
    ) OR EXISTS (
        SELECT 1 FROM jsonb_to_recordset(p_changes) r(section text,row_key text)
        GROUP BY section,row_key HAVING count(*)>1
    ) THEN RAISE EXCEPTION 'Invalid or duplicate list row' USING errcode='22023'; END IF;
    DELETE FROM buylist_private.list_rows_v3 old
    USING jsonb_to_recordset(p_changes) r(section text,row_key text,payload text)
    WHERE old.list_id=p_list_id AND old.section=r.section AND old.row_key=r.row_key AND r.payload IS NULL;
    INSERT INTO buylist_private.list_rows_v3(list_id,section,row_key,payload)
    SELECT p_list_id,r.section,r.row_key,r.payload
    FROM jsonb_to_recordset(p_changes) r(section text,row_key text,payload text)
    WHERE r.payload IS NOT NULL
    ON CONFLICT(list_id,section,row_key) DO UPDATE SET payload=excluded.payload;
    IF EXISTS (
        SELECT 1 FROM buylist_private.list_rows_v3 WHERE list_id=p_list_id
        HAVING count(*)>20000 OR coalesce(sum(octet_length(section)+octet_length(row_key)+octet_length(payload)+64),0)>16777216
    ) THEN RAISE EXCEPTION 'List row storage limit exceeded' USING errcode='22023'; END IF;
END;
$$;

CREATE FUNCTION buylist_private.read_list_rows_v3(p_list_id uuid,p_known_revision bigint,p_known_digest text)
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path='' AS $$
DECLARE legacy public.list_states%ROWTYPE; state buylist_private.list_rows_state_v3%ROWTYPE; delta jsonb;
BEGIN
    IF NOT buylist_private.list_access(p_list_id) THEN RAISE EXCEPTION 'List unavailable' USING errcode='42501'; END IF;
    SELECT * INTO STRICT legacy FROM public.list_states WHERE list_id=p_list_id;
    SELECT * INTO state FROM buylist_private.list_rows_state_v3 WHERE list_id=p_list_id AND active;
    IF NOT FOUND THEN
        IF p_known_revision=legacy.revision AND coalesce(p_known_digest,'')='' THEN
            RETURN jsonb_build_object('mode','legacy_unchanged','revision',legacy.revision);
        END IF;
        RETURN jsonb_build_object('mode','legacy_full','revision',legacy.revision,'payload',legacy.payload);
    END IF;
    IF state.revision<>legacy.revision THEN RAISE EXCEPTION 'V3 revision mismatch' USING errcode='55000'; END IF;
    IF p_known_revision=state.revision AND p_known_digest=state.digest THEN
        RETURN jsonb_build_object('mode','rows_unchanged','revision',state.revision,'digest',state.digest);
    END IF;
    IF p_known_revision>=0 AND p_known_revision<state.revision AND state.revision-p_known_revision<=32
       AND EXISTS (SELECT 1 FROM buylist_private.list_rows_feed_v3 WHERE list_id=p_list_id
           AND revision=p_known_revision+1 AND base_digest=p_known_digest)
       AND (SELECT count(*) FROM buylist_private.list_rows_feed_v3 WHERE list_id=p_list_id
           AND revision>p_known_revision AND revision<=state.revision)=state.revision-p_known_revision THEN
        SELECT coalesce(jsonb_agg(jsonb_build_object('section',x.section,'row_key',x.row_key,'payload',x.payload)
            ORDER BY x.section,x.row_key),'[]'::jsonb) INTO delta
        FROM (
            SELECT DISTINCT ON (r.section,r.row_key) r.section,r.row_key,r.payload
            FROM buylist_private.list_rows_feed_v3 f
            CROSS JOIN LATERAL jsonb_to_recordset(f.changes) r(section text,row_key text,payload text)
            WHERE f.list_id=p_list_id AND f.revision>p_known_revision AND f.revision<=state.revision
            ORDER BY r.section,r.row_key,f.revision DESC
        ) x;
        RETURN jsonb_build_object('mode','rows_delta','base_revision',p_known_revision,
            'revision',state.revision,'digest',state.digest,'changes',delta);
    END IF;
    RETURN jsonb_build_object('mode','rows_full','revision',state.revision,'digest',state.digest,
        'rows',coalesce((SELECT jsonb_agg(jsonb_build_object('section',section,'row_key',row_key,'payload',payload)
            ORDER BY section,row_key) FROM buylist_private.list_rows_v3 WHERE list_id=p_list_id),'[]'::jsonb));
END;
$$;

CREATE FUNCTION buylist_private.commit_list_rows_v3(p_list_id uuid,p_expected_revision bigint,
    p_base_digest text,p_next_digest text,p_changes jsonb)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
DECLARE rev bigint; state buylist_private.list_rows_state_v3%ROWTYPE; actual text;
BEGIN
    IF NOT buylist_private.list_access(p_list_id) THEN RAISE EXCEPTION 'List unavailable' USING errcode='42501'; END IF;
    SELECT revision INTO STRICT rev FROM public.list_states WHERE list_id=p_list_id FOR UPDATE;
    IF NOT buylist_private.list_access(p_list_id) THEN RAISE EXCEPTION 'List unavailable' USING errcode='42501'; END IF;
    SELECT * INTO state FROM buylist_private.list_rows_state_v3 WHERE list_id=p_list_id AND active;
    IF NOT FOUND OR rev<>state.revision THEN
        RETURN jsonb_build_object('status','conflict','revision',rev);
    END IF;
    IF p_expected_revision IS NULL OR p_expected_revision<0 OR p_expected_revision>=9223372036854775807
       OR p_base_digest IS NULL OR p_next_digest IS NULL OR p_base_digest !~ '^[0-9a-f]{64}$'
       OR p_next_digest !~ '^[0-9a-f]{64}$' THEN RAISE EXCEPTION 'Invalid row revision' USING errcode='22023'; END IF;
    IF rev=p_expected_revision+1 AND state.digest=p_next_digest AND EXISTS (
        SELECT 1 FROM buylist_private.list_rows_feed_v3 WHERE list_id=p_list_id AND revision=rev AND base_digest=p_base_digest
    ) THEN RETURN jsonb_build_object('status','replayed','revision',rev,'digest',state.digest); END IF;
    IF rev<>p_expected_revision OR state.digest<>p_base_digest THEN
        RETURN jsonb_build_object('status','conflict','revision',rev,'digest',state.digest);
    END IF;
    IF p_next_digest=p_base_digest OR jsonb_typeof(p_changes) IS DISTINCT FROM 'array'
        OR jsonb_array_length(p_changes)=0 THEN RAISE EXCEPTION 'Empty row commit' USING errcode='22023'; END IF;
    PERFORM buylist_private.apply_list_row_changes_v3(p_list_id,p_changes,false);
    actual:=buylist_private.list_rows_digest_v3(p_list_id);
    IF actual<>p_next_digest THEN RAISE EXCEPTION 'List row digest mismatch' USING errcode='22023'; END IF;
    UPDATE buylist_private.list_rows_state_v3 SET revision=rev+1,digest=actual WHERE list_id=p_list_id;
    INSERT INTO buylist_private.list_rows_feed_v3 VALUES(p_list_id,rev+1,p_base_digest,actual,p_changes);
    DELETE FROM buylist_private.list_rows_feed_v3 WHERE list_id=p_list_id AND revision<=rev+1-32;
    UPDATE public.list_states SET revision=rev+1 WHERE list_id=p_list_id;
    RETURN jsonb_build_object('status','committed','revision',rev+1,'digest',actual);
END;
$$;

-- Administrative cutover and rollback require a reviewed client conversion.
-- The old opaque payload cannot be decoded by PostgreSQL; parity is checked
-- client-side before activation/rollback. Do not activate production from CI.
CREATE FUNCTION buylist_private.activate_list_rows_v3(p_list_id uuid,p_expected_revision bigint,
    p_legacy_digest text,p_rows jsonb,p_digest text)
RETURNS bigint LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
DECLARE legacy public.list_states%ROWTYPE; actual text;
BEGIN
    IF NOT buylist_private.is_admin() OR NOT buylist_private.list_access(p_list_id)
        THEN RAISE EXCEPTION 'Administrator and list access required' USING errcode='42501'; END IF;
    SELECT * INTO STRICT legacy FROM public.list_states WHERE list_id=p_list_id FOR UPDATE;
    IF NOT buylist_private.is_admin() OR NOT buylist_private.list_access(p_list_id)
        THEN RAISE EXCEPTION 'Administrator and list access required' USING errcode='42501'; END IF;
    IF legacy.revision>=9223372036854775807 OR legacy.revision IS DISTINCT FROM p_expected_revision
        OR md5(legacy.payload) IS DISTINCT FROM p_legacy_digest
        OR EXISTS(SELECT 1 FROM buylist_private.list_rows_state_v3 WHERE list_id=p_list_id AND active)
        THEN RAISE EXCEPTION 'Cutover base changed' USING errcode='40001'; END IF;
    INSERT INTO buylist_private.list_rows_state_v3(list_id,active,revision,digest)
    VALUES(p_list_id,false,legacy.revision,buylist_private.list_rows_hash_v3(''))
    ON CONFLICT(list_id) DO NOTHING;
    DELETE FROM buylist_private.list_rows_feed_v3 WHERE list_id=p_list_id;
    DELETE FROM buylist_private.list_rows_v3 WHERE list_id=p_list_id;
    PERFORM buylist_private.apply_list_row_changes_v3(p_list_id,p_rows,true);
    actual:=buylist_private.list_rows_digest_v3(p_list_id);
    IF actual IS DISTINCT FROM p_digest THEN RAISE EXCEPTION 'Cutover digest mismatch' USING errcode='22023'; END IF;
    UPDATE buylist_private.list_rows_state_v3 SET active=true,revision=legacy.revision+1,digest=actual WHERE list_id=p_list_id;
    UPDATE public.list_states SET revision=legacy.revision+1 WHERE list_id=p_list_id;
    RETURN legacy.revision+1;
END;
$$;

CREATE FUNCTION buylist_private.rollback_list_rows_v3(p_list_id uuid,p_expected_revision bigint,
    p_digest text,p_payload text)
RETURNS bigint LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
DECLARE rev bigint; state buylist_private.list_rows_state_v3%ROWTYPE;
BEGIN
    IF NOT buylist_private.is_admin() OR NOT buylist_private.list_access(p_list_id)
        THEN RAISE EXCEPTION 'Administrator and list access required' USING errcode='42501'; END IF;
    SELECT revision INTO STRICT rev FROM public.list_states WHERE list_id=p_list_id FOR UPDATE;
    IF NOT buylist_private.is_admin() OR NOT buylist_private.list_access(p_list_id)
        THEN RAISE EXCEPTION 'Administrator and list access required' USING errcode='42501'; END IF;
    SELECT * INTO state FROM buylist_private.list_rows_state_v3 WHERE list_id=p_list_id AND active;
    IF NOT FOUND OR rev>=9223372036854775807 OR rev<>state.revision
        OR rev IS DISTINCT FROM p_expected_revision OR state.digest IS DISTINCT FROM p_digest
        THEN RAISE EXCEPTION 'Rollback base changed' USING errcode='40001'; END IF;
    IF p_payload IS NULL OR octet_length(p_payload)>8388608
        THEN RAISE EXCEPTION 'Invalid rollback payload' USING errcode='22023'; END IF;
    -- Keep row state and feed for reconciliation; the verified legacy payload
    -- becomes authoritative again at a new revision.
    UPDATE buylist_private.list_rows_state_v3 SET active=false WHERE list_id=p_list_id;
    UPDATE public.list_states SET revision=rev+1,payload=p_payload WHERE list_id=p_list_id;
    RETURN rev+1;
END;
$$;

REVOKE ALL ON FUNCTION buylist_private.list_rows_hash_v3(text),buylist_private.list_rows_digest_v3(uuid),
    buylist_private.apply_list_row_changes_v3(uuid,jsonb,boolean),
    buylist_private.read_list_rows_v3(uuid,bigint,text),buylist_private.commit_list_rows_v3(uuid,bigint,text,text,jsonb),
    buylist_private.activate_list_rows_v3(uuid,bigint,text,jsonb,text),
    buylist_private.rollback_list_rows_v3(uuid,bigint,text,text) FROM public,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION buylist_private.read_list_rows_v3(uuid,bigint,text),
    buylist_private.commit_list_rows_v3(uuid,bigint,text,text,jsonb),
    buylist_private.activate_list_rows_v3(uuid,bigint,text,jsonb,text),
    buylist_private.rollback_list_rows_v3(uuid,bigint,text,text) TO authenticated;

CREATE FUNCTION public.read_list_rows_v3(p_list_id uuid,p_known_revision bigint,p_known_digest text)
RETURNS jsonb LANGUAGE sql STABLE SECURITY INVOKER SET search_path='' AS $$
    SELECT buylist_private.read_list_rows_v3(p_list_id,p_known_revision,p_known_digest);
$$;
CREATE FUNCTION public.commit_list_rows_v3(p_list_id uuid,p_expected_revision bigint,p_base_digest text,p_next_digest text,p_changes jsonb)
RETURNS jsonb LANGUAGE sql SECURITY INVOKER SET search_path='' AS $$
    SELECT buylist_private.commit_list_rows_v3(p_list_id,p_expected_revision,p_base_digest,p_next_digest,p_changes);
$$;
CREATE FUNCTION public.activate_list_rows_v3(p_list_id uuid,p_expected_revision bigint,p_legacy_digest text,p_rows jsonb,p_digest text)
RETURNS bigint LANGUAGE sql SECURITY INVOKER SET search_path='' AS $$
    SELECT buylist_private.activate_list_rows_v3(p_list_id,p_expected_revision,p_legacy_digest,p_rows,p_digest);
$$;
CREATE FUNCTION public.rollback_list_rows_v3(p_list_id uuid,p_expected_revision bigint,p_digest text,p_payload text)
RETURNS bigint LANGUAGE sql SECURITY INVOKER SET search_path='' AS $$
    SELECT buylist_private.rollback_list_rows_v3(p_list_id,p_expected_revision,p_digest,p_payload);
$$;
REVOKE ALL ON FUNCTION public.read_list_rows_v3(uuid,bigint,text),
    public.commit_list_rows_v3(uuid,bigint,text,text,jsonb),public.activate_list_rows_v3(uuid,bigint,text,jsonb,text),
    public.rollback_list_rows_v3(uuid,bigint,text,text) FROM public,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION public.read_list_rows_v3(uuid,bigint,text),
    public.commit_list_rows_v3(uuid,bigint,text,text,jsonb),public.activate_list_rows_v3(uuid,bigint,text,jsonb,text),
    public.rollback_list_rows_v3(uuid,bigint,text,text) TO authenticated;
COMMIT;
