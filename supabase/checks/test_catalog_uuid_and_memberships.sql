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
    SELECT md5(coalesce(string_agg(list_id::text||':'||revision::text||':'||md5(payload),',' ORDER BY list_id),'')) INTO before_lists FROM public.list_states;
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
    IF before_lists IS DISTINCT FROM (SELECT md5(coalesce(string_agg(list_id::text||':'||revision::text||':'||md5(payload),',' ORDER BY list_id),'')) FROM public.list_states) THEN
        RAISE EXCEPTION 'Private list state changed during catalog maintenance';
    END IF;
END;
$$;
ROLLBACK;
