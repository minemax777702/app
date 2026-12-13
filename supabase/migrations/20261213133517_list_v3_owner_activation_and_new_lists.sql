-- V3 activation for the owner of a legacy list and automatic V3 for newly created lists.
-- The client must use ListWireManifest.verifiedForCutover for nonempty snapshots.
-- Preserve old snapshots and the rollback RPC until all legacy data is reconciled.
BEGIN;
CREATE FUNCTION buylist_private.list_cutover_allowed_v3(p_list_id uuid)
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path='' AS $$
    SELECT buylist_private.list_access(p_list_id) AND (
        buylist_private.is_admin() OR EXISTS (
            SELECT 1 FROM public.shopping_lists l
            LEFT JOIN public.groups g ON g.id=l.group_id
            WHERE l.id=p_list_id AND NOT l.archived
                AND (l.owner_id=(SELECT auth.uid()) OR g.owner_id=(SELECT auth.uid()))
        )
    );
$$;
REVOKE ALL ON FUNCTION buylist_private.list_cutover_allowed_v3(uuid) FROM public,anon,authenticated,service_role;

CREATE OR REPLACE FUNCTION buylist_private.activate_list_rows_v3(p_list_id uuid,p_expected_revision bigint,
    p_legacy_digest text,p_rows jsonb,p_digest text)
RETURNS bigint LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
DECLARE legacy public.list_states%ROWTYPE; actual text;
BEGIN
    IF NOT buylist_private.list_cutover_allowed_v3(p_list_id)
        THEN RAISE EXCEPTION 'List owner or authorized administrator required' USING errcode='42501'; END IF;
    SELECT * INTO STRICT legacy FROM public.list_states WHERE list_id=p_list_id FOR UPDATE;
    IF NOT buylist_private.list_cutover_allowed_v3(p_list_id)
        THEN RAISE EXCEPTION 'List owner or authorized administrator required' USING errcode='42501'; END IF;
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

CREATE OR REPLACE FUNCTION buylist_private.create_state()
RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path='' AS $$
BEGIN
    INSERT INTO public.list_states(list_id) VALUES(new.id);
    INSERT INTO buylist_private.list_rows_state_v3(list_id,active,revision,digest)
    VALUES(new.id,true,0,buylist_private.list_rows_hash_v3(''));
    RETURN new;
END;
$$;

-- An empty legacy payload is exactly Snapshot(); no binary conversion is required.
-- Lock each original state and advance the same revision marker used by V3 commits.
DO $$
DECLARE legacy public.list_states%ROWTYPE;
BEGIN
    FOR legacy IN
        SELECT s.* FROM public.list_states s
        WHERE s.payload='' AND NOT EXISTS (
            SELECT 1 FROM buylist_private.list_rows_state_v3 v WHERE v.list_id=s.list_id AND v.active
        )
        ORDER BY s.list_id FOR UPDATE OF s
    LOOP
        IF legacy.revision>=9223372036854775807 THEN RAISE EXCEPTION 'Revision overflow'; END IF;
        IF EXISTS(SELECT 1 FROM buylist_private.list_rows_v3 r WHERE r.list_id=legacy.list_id)
           OR EXISTS(SELECT 1 FROM buylist_private.list_rows_feed_v3 f WHERE f.list_id=legacy.list_id) THEN
            RAISE EXCEPTION 'Empty snapshot has retained row history; reconcile manually';
        END IF;
        INSERT INTO buylist_private.list_rows_state_v3(list_id,active,revision,digest)
        VALUES(legacy.list_id,true,legacy.revision+1,buylist_private.list_rows_hash_v3(''))
        ON CONFLICT(list_id) DO UPDATE SET active=true,revision=excluded.revision,digest=excluded.digest;
        UPDATE public.list_states SET revision=legacy.revision+1 WHERE list_id=legacy.list_id;
    END LOOP;
    IF EXISTS(
        SELECT 1 FROM buylist_private.list_rows_state_v3 v
        JOIN public.list_states s ON s.list_id=v.list_id
        JOIN public.shopping_lists l ON l.id=v.list_id
        WHERE v.active AND (v.revision<>s.revision OR v.revision<>l.revision
            OR v.digest<>buylist_private.list_rows_digest_v3(v.list_id))
    ) THEN RAISE EXCEPTION 'V3 state parity check failed'; END IF;
END;
$$;
COMMIT;
