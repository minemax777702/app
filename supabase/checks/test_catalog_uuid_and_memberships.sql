-- Disposable fixture test. All test rows and revision changes are rolled back.
BEGIN;
DO $$
DECLARE
    prod text := 'lenta:987654321';
    shop uuid := gen_random_uuid();
    custom_key text := 'custom:a22d1e8a-0acd-4bea-9e44-a30d27e7d0cd';
    collision_key text := 'custom:A22D1E8A-0ACD-4BEA-9E44-A30D27E7D0CD';
    deleted_custom text := 'custom:receipt-product:' || gen_random_uuid()::text;
    deleted_lenta text := 'lenta:987654322';
    invalid_key text := 'custom:invalid key ' || gen_random_uuid()::text;
    rev bigint;
    before_lists text;
    expected uuid;
BEGIN
    IF buylist_private.catalog_uuid_candidate_v3('lenta:123') <> '68722525-1885-3fb1-a66c-885e754eb23d'::uuid
        OR buylist_private.catalog_uuid_candidate_v3(custom_key) <> substring(custom_key FROM 8)::uuid
        OR buylist_private.catalog_uuid_candidate_v3('custom:receipt-product:123:0') IS NULL
        OR buylist_private.catalog_uuid_candidate_v3('custom:two words') IS NOT NULL
        OR buylist_private.catalog_uuid_candidate_v3('lenta:0123') IS NOT NULL
        OR buylist_private.catalog_uuid_candidate_v3('lenta:9223372036854775808') IS NOT NULL THEN
        RAISE EXCEPTION 'UUID parity or validation failed';
    END IF;
    IF has_table_privilege('authenticated','buylist_private.catalog_identity_map_v3','SELECT')
        OR has_table_privilege('anon','buylist_private.catalog_membership_retirement_v3','SELECT')
        OR has_function_privilege('authenticated','buylist_private.register_catalog_uuid_v3(text)','EXECUTE') THEN
        RAISE EXCEPTION 'Private ledger exposed';
    END IF;

    -- The catalog must not mutate private V3 lists or retired recovery data.
    IF EXISTS (
        SELECT 1 FROM public.shopping_lists l
        LEFT JOIN public.list_states s ON s.list_id=l.id
        LEFT JOIN buylist_private.list_rows_state_v3 v ON v.list_id=l.id
        WHERE s.list_id IS NULL OR NOT coalesce(v.active,false)
            OR v.revision<>s.revision OR l.revision<>s.revision
            OR v.digest<>buylist_private.list_rows_digest_v3(l.id)
    ) OR EXISTS (
        SELECT 1 FROM buylist_private.list_legacy_backups_v2 b
        WHERE b.digest<>buylist_private.list_rows_hash_v3(b.payload)
    ) THEN
        RAISE EXCEPTION 'Invalid V3 list state or recovery backup before catalog test';
    END IF;
    IF has_table_privilege('authenticated','public.list_states','SELECT')
        OR has_any_column_privilege('authenticated','public.list_states','UPDATE')
        OR has_table_privilege('authenticated','buylist_private.list_legacy_backups_v2','SELECT')
        OR to_regprocedure('public.read_list_snapshot_v2(uuid,bigint)') IS NOT NULL
        OR to_regprocedure('public.commit_list_snapshot_v2(uuid,bigint,text)') IS NOT NULL THEN
        RAISE EXCEPTION 'Retired list transport is exposed';
    END IF;

    PERFORM buylist_private.register_catalog_uuid_v3(custom_key);
    PERFORM buylist_private.register_catalog_uuid_v3(collision_key);
    IF (SELECT count(*) FROM buylist_private.catalog_identity_map_v3 WHERE legacy_key IN(custom_key,collision_key))<>1
        OR (SELECT count(*) FROM buylist_private.catalog_identity_issues_v3 WHERE legacy_key IN(custom_key,collision_key) AND reason='uuid_collision')<>2 THEN
        RAISE EXCEPTION 'Collision not quarantined';
    END IF;

    INSERT INTO public.catalog_product_tombstones(entity_key,at_ms)
    VALUES (deleted_custom,100), (deleted_lenta,100), (invalid_key,100)
    ON CONFLICT (entity_key) DO NOTHING;
    PERFORM buylist_private.refresh_catalog_uuid_v3();
    IF NOT EXISTS (
        SELECT 1 FROM buylist_private.catalog_identity_map_v3
        WHERE legacy_key=deleted_custom AND product_uuid=buylist_private.catalog_uuid_candidate_v3(deleted_custom)
    ) OR NOT EXISTS (
        SELECT 1 FROM buylist_private.catalog_identity_map_v3
        WHERE legacy_key=deleted_lenta AND product_uuid=buylist_private.catalog_uuid_candidate_v3(deleted_lenta)
    ) OR NOT EXISTS (
        SELECT 1 FROM buylist_private.catalog_identity_issues_v3
        WHERE legacy_key=invalid_key AND reason='invalid_key'
    ) THEN
        RAISE EXCEPTION 'Typed tombstone identity reservation or quarantine failed';
    END IF;

    SELECT revision INTO rev FROM public.shared_catalog WHERE id=1 AND payload='rows:v2' FOR UPDATE;
    SELECT md5(coalesce(string_agg(jsonb_build_array(
        s.list_id, s.revision, l.revision, v.active, v.revision, v.digest,
        buylist_private.list_rows_digest_v3(s.list_id), b.retired_at_revision, b.digest,
        CASE WHEN b.list_id IS NOT NULL THEN buylist_private.list_rows_hash_v3(b.payload) END
    )::text, ',' ORDER BY s.list_id),'')) INTO before_lists FROM public.list_states s
    LEFT JOIN public.shopping_lists l ON l.id=s.list_id
    LEFT JOIN buylist_private.list_rows_state_v3 v ON v.list_id=s.list_id
    LEFT JOIN buylist_private.list_legacy_backups_v2 b ON b.list_id=s.list_id;
    INSERT INTO public.catalog_products(product_key,name,weighted,updated_at_ms,deleted,wire_present)
        VALUES(prod,'CI UUID fixture',false,100,false,true);
    INSERT INTO public.catalog_stores(store_id,name,name_key,updated_at_ms,deleted,wire_present)
        VALUES(shop,'CI UUID shop','ci uuid shop',100,false,true);
    INSERT INTO public.catalog_store_products(store_id,product_key,updated_at_ms,deleted,wire_present,wire_deleted)
        VALUES(shop,prod,100,false,true,false);
    INSERT INTO public.catalog_store_prices(store_id,product_key,price_kopecks,updated_at_ms,source)
        VALUES(shop,prod,12345,100,'manual');
    INSERT INTO public.catalog_price_history(store_id,product_key,observed_at_ms,source,price_kopecks)
        VALUES(shop,prod,100,'manual',12345);
    UPDATE public.catalog_products SET deleted=true,updated_at_ms=200 WHERE product_key=prod;
    UPDATE public.shared_catalog SET revision=rev+1 WHERE id=1;
    UPDATE public.catalog_projection_state SET source_revision=rev+1,wire_revision=rev+1 WHERE id=1;

    expected := buylist_private.catalog_uuid_candidate_v3(prod);
    IF NOT EXISTS (SELECT 1 FROM buylist_private.catalog_identity_map_v3 WHERE legacy_key=prod AND product_uuid=expected)
        OR NOT EXISTS (SELECT 1 FROM public.catalog_store_products WHERE store_id=shop AND product_key=prod AND deleted AND wire_deleted AND updated_at_ms=201)
        OR NOT EXISTS (SELECT 1 FROM buylist_private.catalog_membership_retirement_v3 WHERE revision=rev+1 AND store_id=shop AND product_key=prod AND before_row->>'deleted'='false' AND before_price->>'price_kopecks'='12345')
        OR NOT EXISTS (SELECT 1 FROM public.catalog_store_prices WHERE store_id=shop AND product_key=prod AND price_kopecks=12345)
        OR NOT EXISTS (SELECT 1 FROM public.catalog_price_history WHERE store_id=shop AND product_key=prod AND price_kopecks=12345) THEN
        RAISE EXCEPTION 'Revision guard or price preservation failed';
    END IF;
    PERFORM buylist_private.refresh_catalog_uuid_v3();
    IF buylist_private.retire_catalog_memberships_v3(rev+1)<>0 THEN
        RAISE EXCEPTION 'Retirement not idempotent';
    END IF;
    IF before_lists IS DISTINCT FROM (SELECT md5(coalesce(string_agg(jsonb_build_array(
        s.list_id, s.revision, l.revision, v.active, v.revision, v.digest,
        buylist_private.list_rows_digest_v3(s.list_id), b.retired_at_revision, b.digest,
        CASE WHEN b.list_id IS NOT NULL THEN buylist_private.list_rows_hash_v3(b.payload) END
    )::text, ',' ORDER BY s.list_id),'')) FROM public.list_states s
    LEFT JOIN public.shopping_lists l ON l.id=s.list_id
    LEFT JOIN buylist_private.list_rows_state_v3 v ON v.list_id=s.list_id
    LEFT JOIN buylist_private.list_legacy_backups_v2 b ON b.list_id=s.list_id) THEN
        RAISE EXCEPTION 'Private list state changed during catalog maintenance';
    END IF;
END;
$$;

-- A02: prove rejected inconsistent projections, quarantine, and safe replay.
DO $$
DECLARE
    first_key text := 'custom:'||gen_random_uuid()::text;
    second_key text := 'custom:'||gen_random_uuid()::text;
    code_value text;
    normalized text;
    rev bigint;
BEGIN
    SELECT candidates.code INTO STRICT code_value FROM (
        SELECT '290000000'||lpad(n::text,4,'0') AS code FROM generate_series(0,9999) n
    ) candidates
    WHERE buylist_private.valid_catalog_gtin(candidates.code)
      AND NOT EXISTS(SELECT 1 FROM public.catalog_barcode_claims c WHERE c.gtin14=lpad(candidates.code,14,'0'))
    ORDER BY candidates.code LIMIT 1;
    normalized:=lpad(code_value,14,'0');
    SELECT revision INTO STRICT rev FROM public.shared_catalog WHERE id=1 AND payload='rows:v2' FOR UPDATE;

    INSERT INTO public.catalog_products(product_key,name,weighted,updated_at_ms,deleted,wire_present)
    VALUES(first_key,'A02 test A',false,100,false,true),(second_key,'A02 test B',false,100,false,true);
    INSERT INTO public.catalog_barcode_claims(product_key,code,updated_at_ms,deleted,wire_present)
    VALUES(first_key,code_value,100,false,true);
    -- A unique claim must be indexed, and a bad revision must be rolled back.
    BEGIN
        UPDATE public.shared_catalog SET revision=rev+1 WHERE id=1;
        UPDATE public.catalog_projection_state SET source_revision=rev+1,wire_revision=rev+1 WHERE id=1;
        RAISE EXCEPTION 'Missing verified owner accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    IF (SELECT revision FROM public.shared_catalog WHERE id=1)<>rev THEN
        RAISE EXCEPTION 'Failed revision not rolled back';
    END IF;
    INSERT INTO public.catalog_barcodes(gtin14,product_key) VALUES(normalized,first_key);
    PERFORM buylist_private.assert_catalog_integrity_v3();
    INSERT INTO public.catalog_barcode_claims(product_key,code,updated_at_ms,deleted,wire_present)
    VALUES(second_key,code_value,100,false,true);
    BEGIN
        PERFORM buylist_private.assert_catalog_integrity_v3();
        RAISE EXCEPTION 'Ambiguous GTIN accepted as verified';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    DELETE FROM public.catalog_barcodes WHERE gtin14=normalized;
    INSERT INTO public.catalog_migration_issues(source_revision,issue_type,entity_key,detail)
    VALUES(rev,'ambiguous_gtin',normalized,jsonb_build_object('owners',jsonb_build_array(first_key,second_key)));
    PERFORM buylist_private.assert_catalog_integrity_v3();
    IF NOT EXISTS(SELECT 1 FROM buylist_private.catalog_issue_disposition_v3
        WHERE source_revision=rev AND issue_type='ambiguous_gtin' AND entity_key=normalized
        AND disposition='quarantined_ambiguous_gtin') THEN
        RAISE EXCEPTION 'Ambiguous claim not classified';
    END IF;
    UPDATE public.catalog_barcode_claims SET deleted=true,updated_at_ms=101
        WHERE product_key=second_key AND code=code_value;
    INSERT INTO public.catalog_barcodes(gtin14,product_key) VALUES(normalized,first_key);
    PERFORM buylist_private.assert_catalog_integrity_v3();
    PERFORM buylist_private.assert_catalog_integrity_v3();
    IF NOT EXISTS(SELECT 1 FROM buylist_private.catalog_issue_disposition_v3
        WHERE source_revision=rev AND issue_type='ambiguous_gtin' AND entity_key=normalized
        AND disposition='resolved_ambiguity') THEN
        RAISE EXCEPTION 'Resolved claim not classified';
    END IF;
    IF has_table_privilege('authenticated','buylist_private.catalog_issue_disposition_v3','SELECT')
        OR has_function_privilege('authenticated','buylist_private.assert_catalog_integrity_v3()','EXECUTE')
        OR has_function_privilege('anon','buylist_private.guard_catalog_integrity_v3()','EXECUTE') THEN
        RAISE EXCEPTION 'Private integrity checks exposed';
    END IF;
END;
$$;

-- A03: out-of-band provider observations reserve identity immediately,
-- without advancing the shared catalog or creating an invented product card.
DO $$
DECLARE
    source_key text;
    first_uuid uuid;
    rev bigint;
    family_key text := 'custom:'||gen_random_uuid()::text;
    family_uuid uuid;
BEGIN
    SELECT 'lenta:'||n::text INTO STRICT source_key
    FROM generate_series(9223372036854775700::bigint,9223372036854775806::bigint) n
    WHERE NOT EXISTS(SELECT 1 FROM buylist_private.catalog_identity_map_v3 m WHERE m.legacy_key='lenta:'||n::text)
    ORDER BY n LIMIT 1;
    SELECT revision INTO STRICT rev FROM public.shared_catalog WHERE id=1;
    INSERT INTO buylist_private.catalog_outlet_price_observations
        (provider,outlet_id,product_key,observed_at_ms,price_kopecks,weighted,price_type)
    VALUES('lenta','1',source_key,1,12345,false,'card');
    SELECT product_uuid INTO STRICT first_uuid FROM buylist_private.catalog_identity_map_v3 WHERE legacy_key=source_key;
    IF first_uuid IS DISTINCT FROM buylist_private.catalog_uuid_candidate_v3(source_key)
       OR NOT EXISTS(SELECT 1 FROM buylist_private.catalog_uuid_reference_status_v3 r
           WHERE r.origin='outlet_price' AND r.legacy_key=source_key AND r.status='missing_card'
              AND r.product_uuid=first_uuid AND r.resolved_uuid IS NULL)
       OR (SELECT revision FROM public.shared_catalog WHERE id=1)<>rev THEN
        RAISE EXCEPTION 'Out-of-band reference reservation failed';
    END IF;
    INSERT INTO public.catalog_products(product_key,name,weighted,updated_at_ms,deleted,wire_present)
    VALUES(source_key,'A03 provider fixture',false,100,false,true),
          (family_key,'A03 family fixture',false,100,false,true);
    INSERT INTO buylist_private.catalog_family_exclusions(product_key) VALUES(family_key);
    SELECT product_uuid INTO STRICT family_uuid FROM buylist_private.catalog_identity_map_v3 WHERE legacy_key=family_key;
    IF family_uuid IS DISTINCT FROM buylist_private.catalog_uuid_candidate_v3(family_key) THEN
        RAISE EXCEPTION 'Family reference reservation failed';
    END IF;
    PERFORM buylist_private.refresh_catalog_uuid_v3();
    PERFORM buylist_private.refresh_catalog_uuid_v3();
    IF NOT EXISTS(SELECT 1 FROM buylist_private.catalog_uuid_reference_status_v3 r
        WHERE r.origin='outlet_price' AND r.legacy_key=source_key AND r.status='mapped'
          AND r.product_uuid=first_uuid AND r.resolved_uuid=first_uuid)
       OR NOT EXISTS(SELECT 1 FROM buylist_private.catalog_uuid_reference_status_v3 r
        WHERE r.origin='family_exclusion' AND r.legacy_key=family_key AND r.status='mapped'
          AND r.product_uuid=family_uuid AND r.resolved_uuid=family_uuid)
       OR NOT EXISTS(SELECT 1 FROM buylist_private.catalog_outlet_price_observations
        WHERE product_key=source_key AND price_kopecks=12345) THEN
        RAISE EXCEPTION 'Repeated reference projection changed identity or price';
    END IF;
    IF has_table_privilege('authenticated','buylist_private.catalog_uuid_reference_keys_v3','SELECT')
       OR has_table_privilege('authenticated','buylist_private.catalog_uuid_reference_status_v3','SELECT')
       OR has_function_privilege('authenticated','buylist_private.reserve_catalog_reference_uuid_v3()','EXECUTE') THEN
        RAISE EXCEPTION 'Private UUID references exposed';
    END IF;
END;
$$;
ROLLBACK;
