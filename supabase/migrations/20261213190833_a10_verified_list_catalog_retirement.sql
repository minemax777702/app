-- A10: archive only independently verified catalog copies in V3 lists.
-- The operator supplies exact row hashes, copy counts and the digest of the
-- relational catalog against which the original wire records were compared.
-- No data is retired by installation of this migration.
BEGIN;
CREATE TABLE buylist_private.retired_list_catalog_rows_v3 (
    list_id uuid NOT NULL REFERENCES public.shopping_lists(id) ON DELETE CASCADE,
    section text NOT NULL CHECK (section IN ('products','product_barcodes','custom_products','stores','custom_barcodes','store_products','tombs')),
    row_key text NOT NULL,
    payload text NOT NULL,
    payload_hash text NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    retired_from_revision bigint NOT NULL CHECK (retired_from_revision>=0),
    catalog_digest text NOT NULL CHECK (catalog_digest ~ '^[0-9a-f]{64}$'),
    disposition text NOT NULL CHECK (disposition IN ('exact','newer','deleted')),
    retired_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (list_id,section,row_key,payload_hash),
    CHECK (section<>'tombs' OR row_key LIKE '1:5%')
);
ALTER TABLE buylist_private.retired_list_catalog_rows_v3 ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON buylist_private.retired_list_catalog_rows_v3 FROM public,anon,authenticated,service_role;

CREATE FUNCTION buylist_private.retire_verified_list_catalog_rows_v3(
    p_catalog_digest text,p_proofs jsonb
) RETURNS jsonb
LANGUAGE plpgsql SECURITY INVOKER SET search_path=''
AS $$
DECLARE
    expected_count bigint; matched_count bigint; affected_count bigint;
    scope record; actual_digest text; expected_digest text;
    delta jsonb;
BEGIN
    IF p_catalog_digest IS NULL OR p_catalog_digest !~ '^[0-9a-f]{64}$'
        OR jsonb_typeof(p_proofs) IS DISTINCT FROM 'array'
        OR jsonb_array_length(p_proofs) NOT BETWEEN 1 AND 20000
    THEN RAISE EXCEPTION 'Invalid A10 verification manifest' USING errcode='22023'; END IF;
    IF EXISTS (
        SELECT 1 FROM jsonb_to_recordset(p_proofs) p(section text,row_key text,payload_hash text,copies bigint,disposition text)
        WHERE p.section IS NULL OR p.section NOT IN ('products','product_barcodes','custom_products','stores','custom_barcodes','store_products','tombs')
            OR p.row_key IS NULL OR octet_length(p.row_key) NOT BETWEEN 1 AND 2048
            OR (p.section='tombs' AND p.row_key NOT LIKE '1:5%')
            OR p.payload_hash IS NULL OR p.payload_hash !~ '^[0-9a-f]{64}$'
            OR p.copies IS NULL OR p.copies<=0
            OR p.disposition IS NULL OR p.disposition NOT IN ('exact','newer','deleted')
    ) OR EXISTS (
        SELECT 1 FROM jsonb_to_recordset(p_proofs) p(section text,row_key text,payload_hash text)
        GROUP BY p.section,p.row_key,p.payload_hash HAVING count(*)>1
    ) THEN RAISE EXCEPTION 'Invalid or duplicate A10 proof' USING errcode='22023'; END IF;

    LOCK TABLE public.shopping_lists,public.list_states,buylist_private.list_rows_state_v3,
        buylist_private.list_rows_v3,buylist_private.list_rows_feed_v3,
        buylist_private.retired_list_catalog_rows_v3 IN SHARE ROW EXCLUSIVE MODE NOWAIT;
    LOCK TABLE public.catalog_products,public.catalog_stores,public.catalog_barcode_claims,
        public.catalog_store_products,public.catalog_store_prices,public.catalog_product_tombstones
        IN SHARE MODE NOWAIT;
    IF buylist_private.list_rows_hash_v3(buylist_private.read_catalog_relational_rows()::text)
        IS DISTINCT FROM p_catalog_digest
    THEN RAISE EXCEPTION 'Catalog changed after verification' USING errcode='40001'; END IF;

    SELECT sum(p.copies) INTO expected_count
    FROM jsonb_to_recordset(p_proofs) p(copies bigint);
    CREATE TEMP TABLE a10_verified_rows ON COMMIT DROP AS
    SELECT r.list_id,r.section,r.row_key,r.payload,p.payload_hash,p.disposition
    FROM buylist_private.list_rows_v3 r
    JOIN jsonb_to_recordset(p_proofs) p(section text,row_key text,payload_hash text,copies bigint,disposition text)
      ON p.section=r.section AND p.row_key=r.row_key
        AND p.payload_hash=buylist_private.list_rows_hash_v3(r.payload);
    SELECT count(*) INTO matched_count FROM pg_temp.a10_verified_rows;
    IF matched_count<>expected_count OR EXISTS (
        SELECT 1 FROM jsonb_to_recordset(p_proofs) p(section text,row_key text,payload_hash text,copies bigint)
        WHERE p.copies<>(SELECT count(*) FROM pg_temp.a10_verified_rows r
            WHERE r.section=p.section AND r.row_key=p.row_key AND r.payload_hash=p.payload_hash)
    ) THEN RAISE EXCEPTION 'List catalog rows changed after verification' USING errcode='40001'; END IF;

    SELECT count(DISTINCT list_id) INTO affected_count FROM pg_temp.a10_verified_rows;
    IF EXISTS (
        SELECT 1 FROM (SELECT DISTINCT list_id FROM pg_temp.a10_verified_rows) a
        LEFT JOIN buylist_private.list_rows_state_v3 v ON v.list_id=a.list_id
        LEFT JOIN public.list_states s ON s.list_id=a.list_id
        LEFT JOIN public.shopping_lists l ON l.id=a.list_id
        WHERE v.list_id IS NULL OR s.list_id IS NULL OR l.id IS NULL
            OR NOT v.active OR v.revision<>s.revision OR s.revision<>l.revision
            OR v.revision>=9223372036854775807
            OR v.digest<>buylist_private.list_rows_digest_v3(a.list_id)
    ) THEN RAISE EXCEPTION 'A10 list state validation failed' USING errcode='55000'; END IF;

    INSERT INTO buylist_private.retired_list_catalog_rows_v3
        (list_id,section,row_key,payload,payload_hash,retired_from_revision,catalog_digest,disposition)
    SELECT r.list_id,r.section,r.row_key,r.payload,r.payload_hash,v.revision,p_catalog_digest,r.disposition
    FROM pg_temp.a10_verified_rows r
    JOIN buylist_private.list_rows_state_v3 v USING(list_id)
    ON CONFLICT (list_id,section,row_key,payload_hash) DO NOTHING;
    IF EXISTS (
        SELECT 1 FROM pg_temp.a10_verified_rows r
        LEFT JOIN buylist_private.retired_list_catalog_rows_v3 a
          ON (a.list_id,a.section,a.row_key,a.payload_hash)=(r.list_id,r.section,r.row_key,r.payload_hash)
        WHERE a.list_id IS NULL OR a.payload IS DISTINCT FROM r.payload
            OR a.payload_hash<>buylist_private.list_rows_hash_v3(a.payload)
    ) THEN RAISE EXCEPTION 'A10 recovery archive validation failed'; END IF;

    FOR scope IN
        SELECT v.list_id,v.revision,v.digest FROM buylist_private.list_rows_state_v3 v
        WHERE EXISTS(SELECT 1 FROM pg_temp.a10_verified_rows r WHERE r.list_id=v.list_id)
        ORDER BY v.list_id
    LOOP
        SELECT buylist_private.list_rows_hash_v3(coalesce(string_agg(token,'' ORDER BY token COLLATE "C"),''))
        INTO expected_digest
        FROM (
            SELECT buylist_private.list_rows_hash_v3(r.section)||
                buylist_private.list_rows_hash_v3(r.row_key)||
                buylist_private.list_rows_hash_v3(r.payload) AS token
            FROM buylist_private.list_rows_v3 r
            WHERE r.list_id=scope.list_id AND NOT EXISTS (
                SELECT 1 FROM pg_temp.a10_verified_rows a
                WHERE (a.list_id,a.section,a.row_key)=(r.list_id,r.section,r.row_key)
            )
        ) tokens;
        SELECT jsonb_agg(jsonb_build_object('section',r.section,'row_key',r.row_key,'payload',NULL)
            ORDER BY r.section,r.row_key)
        INTO delta FROM pg_temp.a10_verified_rows r WHERE r.list_id=scope.list_id;
        DELETE FROM buylist_private.list_rows_v3 r USING pg_temp.a10_verified_rows a
        WHERE r.list_id=scope.list_id AND (r.list_id,r.section,r.row_key,r.payload)=(a.list_id,a.section,a.row_key,a.payload);
        actual_digest:=buylist_private.list_rows_digest_v3(scope.list_id);
        IF actual_digest IS DISTINCT FROM expected_digest
        THEN RAISE EXCEPTION 'Unselected list data changed'; END IF;
        UPDATE buylist_private.list_rows_state_v3 SET revision=scope.revision+1,digest=actual_digest
            WHERE list_id=scope.list_id;
        INSERT INTO buylist_private.list_rows_feed_v3(list_id,revision,base_digest,digest,changes)
            VALUES(scope.list_id,scope.revision+1,scope.digest,actual_digest,delta);
        DELETE FROM buylist_private.list_rows_feed_v3 WHERE list_id=scope.list_id AND revision<=scope.revision+1-32;
        UPDATE public.list_states SET revision=scope.revision+1 WHERE list_id=scope.list_id;
    END LOOP;

    IF EXISTS (
        SELECT 1 FROM pg_temp.a10_verified_rows a JOIN buylist_private.list_rows_v3 r
          ON (a.list_id,a.section,a.row_key)=(r.list_id,r.section,r.row_key)
    ) OR EXISTS (
        SELECT 1 FROM buylist_private.list_rows_state_v3 v
        JOIN public.list_states s USING(list_id)
        JOIN public.shopping_lists l ON l.id=v.list_id
        WHERE v.revision<>s.revision OR s.revision<>l.revision
            OR v.digest<>buylist_private.list_rows_digest_v3(v.list_id)
    ) THEN RAISE EXCEPTION 'A10 final list verification failed'; END IF;
    RETURN jsonb_build_object('archived_and_retired',matched_count,'affected_lists',affected_count,'catalog_digest',p_catalog_digest);
END;
$$;
REVOKE ALL ON FUNCTION buylist_private.retire_verified_list_catalog_rows_v3(text,jsonb)
    FROM public,anon,authenticated,service_role;
COMMIT;

