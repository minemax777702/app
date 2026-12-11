-- A02: read-only catalog integrity baseline; no customer lists or receipts are exported.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;

SELECT current_setting('server_version') AS server_version,
       sc.revision, ps.source_revision, ps.wire_revision,
       sc.payload = 'rows:v2' AS uses_v2
FROM public.shared_catalog sc
JOIN public.catalog_projection_state ps ON ps.id = sc.id;

SELECT count(*) FILTER (WHERE NOT deleted) AS active_products,
       count(*) FILTER (WHERE deleted) AS deleted_products
FROM public.catalog_products;

SELECT sp.store_id, sp.product_key, sp.updated_at_ms, sp.wire_deleted,
       p.deleted AS product_deleted, s.deleted AS store_deleted,
       r.target_key,
       CASE
         WHEN p.product_key IS NULL THEN 'missing_product'
         WHEN s.store_id IS NULL THEN 'missing_store'
         WHEN p.deleted AND s.deleted THEN 'deleted_product_and_store'
         WHEN p.deleted THEN 'deleted_product'
         WHEN s.deleted THEN 'deleted_store'
       END AS issue
FROM public.catalog_store_products sp
LEFT JOIN public.catalog_products p USING (product_key)
LEFT JOIN public.catalog_stores s USING (store_id)
LEFT JOIN public.catalog_redirects r ON r.source_key = sp.product_key
WHERE NOT sp.deleted
  AND (p.product_key IS NULL OR p.deleted OR s.store_id IS NULL OR s.deleted)
ORDER BY sp.store_id, sp.product_key;

-- Distinguish retained historical claims from effective, live ownership.
SELECT c.gtin14, count(DISTINCT c.product_key) AS retained_claims,
       count(DISTINCT c.product_key) FILTER (WHERE NOT p.deleted AND p.wire_present AND c.wire_present) AS effective_claims,
       b.product_key AS verified_owner
FROM public.catalog_barcode_claims c
JOIN public.catalog_products p USING (product_key)
LEFT JOIN public.catalog_barcodes b USING (gtin14)
WHERE NOT c.deleted AND c.gtin14 IS NOT NULL
GROUP BY c.gtin14, b.product_key
HAVING count(DISTINCT c.product_key) > 1
ORDER BY c.gtin14;

SELECT count(*) AS effective_gtin_conflicts
FROM (
    SELECT c.gtin14
    FROM public.catalog_barcode_claims c
    JOIN public.catalog_products p USING (product_key)
    WHERE NOT c.deleted AND NOT p.deleted AND c.wire_present AND p.wire_present AND c.gtin14 IS NOT NULL
    GROUP BY c.gtin14
    HAVING count(DISTINCT c.product_key) > 1
) conflicts;

SELECT issue_type, count(*) AS issues
FROM public.catalog_migration_issues
GROUP BY issue_type ORDER BY issue_type;

SELECT nspname, nspowner::regrole AS owner
FROM pg_namespace WHERE nspname IN ('catalog', 'buylist_private');

SELECT version() AS database_build;
ROLLBACK;
