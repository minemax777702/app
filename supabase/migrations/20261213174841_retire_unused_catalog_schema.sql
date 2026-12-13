DO $retire$
DECLARE
    expected text[] := ARRAY['price_observations','product_barcodes','products','source_items','sources','stores','sync_runs'];
    actual text[];
    source_digest text;
    namespace_oid oid;
BEGIN
    SELECT oid INTO namespace_oid FROM pg_namespace WHERE nspname='catalog';
    IF namespace_oid IS NULL THEN RETURN; END IF;
    IF to_regnamespace('catalog_retired_20261213') IS NOT NULL THEN
        RAISE EXCEPTION 'Retirement archive already exists';
    END IF;
    LOCK TABLE catalog.price_observations, catalog.product_barcodes, catalog.products,
        catalog.source_items, catalog.sources, catalog.stores, catalog.sync_runs IN ACCESS EXCLUSIVE MODE;
    SELECT array_agg(relname::text ORDER BY relname) INTO actual
        FROM pg_class WHERE relnamespace=namespace_oid AND relkind IN ('r','p','v','m','f');
    IF actual IS DISTINCT FROM expected THEN RAISE EXCEPTION 'Unexpected legacy relations'; END IF;
    IF EXISTS (SELECT 1 FROM catalog.products) OR EXISTS (SELECT 1 FROM catalog.product_barcodes)
        OR EXISTS (SELECT 1 FROM catalog.price_observations) OR EXISTS (SELECT 1 FROM catalog.source_items)
        OR EXISTS (SELECT 1 FROM catalog.stores) OR EXISTS (SELECT 1 FROM catalog.sync_runs)
        OR (SELECT count(*) FROM catalog.sources) <> 3 THEN
        RAISE EXCEPTION 'Legacy catalog contains unexpected data';
    END IF;
    IF EXISTS (SELECT 1 FROM pg_publication_tables WHERE schemaname='catalog')
        OR EXISTS (SELECT 1 FROM pg_views WHERE schemaname<>'catalog' AND definition ~ '\mcatalog\.')
        OR EXISTS (SELECT 1 FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
            WHERE n.nspname NOT IN ('catalog','pg_catalog','information_schema') AND p.prokind='f' AND p.prosrc ~ '\mcatalog\.')
        OR EXISTS (SELECT 1 FROM pg_constraint k JOIN pg_class a ON a.oid=k.conrelid
            JOIN pg_class b ON b.oid=k.confrelid WHERE k.contype='f'
            AND ((a.relnamespace=namespace_oid) <> (b.relnamespace=namespace_oid))) THEN
        RAISE EXCEPTION 'Legacy catalog has active dependencies';
    END IF;
    SELECT md5(coalesce(jsonb_agg(to_jsonb(s) ORDER BY to_jsonb(s)::text)::text,'[]')) INTO source_digest FROM catalog.sources s;
    ALTER SCHEMA catalog RENAME TO catalog_retired_20261213;
    -- Preserve the original table ACLs and DDL for a reversible retirement.
    -- The only non-owner schema privilege in production was service_role USAGE.
    REVOKE ALL ON SCHEMA catalog_retired_20261213 FROM PUBLIC, anon, authenticated, service_role;
    IF source_digest IS DISTINCT FROM (SELECT md5(coalesce(jsonb_agg(to_jsonb(s) ORDER BY to_jsonb(s)::text)::text,'[]'))
        FROM catalog_retired_20261213.sources s) THEN RAISE EXCEPTION 'Legacy source checksum changed'; END IF;
    IF has_schema_privilege('authenticated','catalog_retired_20261213','USAGE')
        OR has_schema_privilege('anon','catalog_retired_20261213','USAGE')
        OR has_schema_privilege('service_role','catalog_retired_20261213','USAGE') THEN
        RAISE EXCEPTION 'Archive access was not closed';
    END IF;
END
$retire$;

