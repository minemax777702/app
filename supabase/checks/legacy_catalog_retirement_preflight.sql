-- A10: inventory before retiring the unused catalog schema. Read only.
-- Counts and grants are evidence, not proof of no external consumer.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT c.relname,c.relkind,c.relowner::regrole AS owner,c.relrowsecurity AS rls,
       coalesce(s.n_live_tup,0) AS estimated_live_rows,
       has_table_privilege('authenticated',c.oid,'SELECT') AS authenticated_select,
       has_table_privilege('anon',c.oid,'SELECT') AS anon_select
FROM pg_class c JOIN pg_namespace n ON c.relnamespace=n.oid
LEFT JOIN pg_stat_user_tables s ON s.relid=c.oid
WHERE n.nspname='catalog' AND c.relkind IN ('r','p','v','m')
ORDER BY c.relname;

SELECT 'price_observations' AS relation,count(*) FROM catalog.price_observations
UNION ALL SELECT 'product_barcodes',count(*) FROM catalog.product_barcodes
UNION ALL SELECT 'products',count(*) FROM catalog.products
UNION ALL SELECT 'source_items',count(*) FROM catalog.source_items
UNION ALL SELECT 'sources',count(*) FROM catalog.sources
UNION ALL SELECT 'stores',count(*) FROM catalog.stores
UNION ALL SELECT 'sync_runs',count(*) FROM catalog.sync_runs;

-- PostgreSQL dependency catalog does not record every dynamic SQL reference.
SELECT DISTINCT pg_describe_object(d.classid,d.objid,d.objsubid) AS dependent,
       pg_describe_object(d.refclassid,d.refobjid,d.refobjsubid) AS referenced
FROM pg_depend d
JOIN pg_class c ON d.refclassid='pg_class'::regclass AND d.refobjid=c.oid
JOIN pg_namespace n ON n.oid=c.relnamespace
WHERE n.nspname='catalog'
ORDER BY 1,2;

SELECT schemaname,relname,seq_scan,idx_scan,n_tup_ins,n_tup_upd,n_tup_del
FROM pg_stat_user_tables WHERE schemaname='catalog' ORDER BY relname;
SELECT stats_reset FROM pg_stat_database WHERE datname=current_database();
ROLLBACK;
