-- Read-only verification of the guarded retirement. Fresh CI databases may
-- never have contained the old schema; the production archive remains intact.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT to_regnamespace('catalog') IS NULL AS retired,
       to_regnamespace('catalog_retired_20261213') IS NOT NULL AS archive_exists;
DO $$
BEGIN
    IF to_regnamespace('catalog') IS NOT NULL THEN
        RAISE EXCEPTION 'Legacy catalog is still active';
    END IF;
    IF to_regnamespace('catalog_retired_20261213') IS NULL THEN RETURN; END IF;
    IF has_schema_privilege('authenticated','catalog_retired_20261213','USAGE')
        OR has_schema_privilege('anon','catalog_retired_20261213','USAGE')
        OR has_schema_privilege('service_role','catalog_retired_20261213','USAGE') THEN
        RAISE EXCEPTION 'Legacy archive is accessible to API roles';
    END IF;
    IF EXISTS (SELECT 1 FROM catalog_retired_20261213.products)
        OR EXISTS (SELECT 1 FROM catalog_retired_20261213.product_barcodes)
        OR EXISTS (SELECT 1 FROM catalog_retired_20261213.price_observations)
        OR EXISTS (SELECT 1 FROM catalog_retired_20261213.source_items)
        OR EXISTS (SELECT 1 FROM catalog_retired_20261213.stores)
        OR EXISTS (SELECT 1 FROM catalog_retired_20261213.sync_runs)
        OR (SELECT count(*) FROM catalog_retired_20261213.sources) <> 3 THEN
        RAISE EXCEPTION 'Unexpected legacy archive data';
    END IF;
END $$;
ROLLBACK;
