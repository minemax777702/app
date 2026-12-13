-- A03: typed reference coverage and UUID reservation for writes outside catalog CAS.
-- Keep original product IDs and fiscal data; the reference projection is read-only.
BEGIN;
CREATE VIEW buylist_private.catalog_uuid_reference_keys_v3
WITH (security_invoker=true) AS
SELECT 'card'::text AS origin,product_key AS legacy_key FROM public.catalog_products
UNION SELECT 'membership',product_key FROM public.catalog_store_products
UNION SELECT 'price',product_key FROM public.catalog_store_prices
UNION SELECT 'price_history',product_key FROM public.catalog_price_history
UNION SELECT 'barcode_claim',product_key FROM public.catalog_barcode_claims
UNION SELECT 'barcode_owner',product_key FROM public.catalog_barcodes
UNION SELECT 'redirect_source',source_key FROM public.catalog_redirects WHERE source_key NOT LIKE 'store:%'
UNION SELECT 'redirect_target',target_key FROM public.catalog_redirects WHERE target_key NOT LIKE 'store:%'
UNION SELECT 'tombstone','lenta:'||entity_key FROM public.catalog_product_tombstones WHERE entity_key ~ '^[0-9]+$'
UNION SELECT 'tombstone',entity_key FROM public.catalog_product_tombstones WHERE entity_key LIKE 'custom:%' OR entity_key LIKE 'lenta:%'
UNION SELECT 'outlet_price',product_key FROM buylist_private.catalog_outlet_price_observations
UNION SELECT 'family_member',product_key FROM buylist_private.catalog_family_members
UNION SELECT 'family_cover',product_key FROM buylist_private.catalog_family_covers
UNION SELECT 'family_exclusion',product_key FROM buylist_private.catalog_family_exclusions
UNION SELECT 'family_variant_title',product_key FROM buylist_private.catalog_family_variant_titles
UNION SELECT 'family_rejection',unnest(members) FROM buylist_private.catalog_family_rejections
UNION SELECT 'personal_rejection',unnest(members) FROM buylist_private.catalog_family_personal_rejections
UNION SELECT 'family_confirmation',unnest(members) FROM buylist_private.catalog_family_last_confirmation;

CREATE VIEW buylist_private.catalog_uuid_reference_status_v3
WITH (security_invoker=true) AS
WITH RECURSIVE paths(legacy_key,target_key,visited,cycle) AS (
    SELECT DISTINCT r.legacy_key,r.legacy_key,ARRAY[r.legacy_key],false
    FROM buylist_private.catalog_uuid_reference_keys_v3 r
    UNION ALL
    SELECT p.legacy_key,d.target_key,p.visited||d.target_key,d.target_key=ANY(p.visited)
    FROM paths p JOIN public.catalog_redirects d ON d.source_key=p.target_key
    WHERE NOT p.cycle AND d.source_key NOT LIKE 'store:%'
), terminal AS (
    SELECT p.* FROM paths p
    WHERE p.cycle OR NOT EXISTS(SELECT 1 FROM public.catalog_redirects d
        WHERE d.source_key=p.target_key AND d.source_key NOT LIKE 'store:%')
), classified AS (
    SELECT t.legacy_key,t.target_key,m.product_uuid,
           resolved.product_uuid AS target_uuid,
           CASE
             WHEN t.cycle THEN 'redirect_cycle'
             WHEN EXISTS(SELECT 1 FROM buylist_private.catalog_identity_issues_v3 i
                 WHERE i.legacy_key IN(t.legacy_key,t.target_key) AND i.reason='uuid_collision') THEN 'uuid_collision'
             WHEN buylist_private.catalog_uuid_candidate_v3(t.legacy_key) IS NULL
               OR buylist_private.catalog_uuid_candidate_v3(t.target_key) IS NULL THEN 'invalid_key'
             WHEN m.product_uuid IS DISTINCT FROM buylist_private.catalog_uuid_candidate_v3(t.legacy_key)
               OR resolved.product_uuid IS DISTINCT FROM buylist_private.catalog_uuid_candidate_v3(t.target_key)
                 THEN 'unmapped'
             WHEN card.product_key IS NULL AND NOT EXISTS (
                 SELECT 1 FROM buylist_private.catalog_uuid_reference_keys_v3 r
                 WHERE r.origin='tombstone' AND r.legacy_key=t.target_key)
                 THEN 'missing_card'
             WHEN card.product_key IS NULL OR card.deleted THEN 'historical'
             WHEN t.legacy_key<>t.target_key THEN 'redirected'
             ELSE 'mapped'
           END AS status
    FROM terminal t
    LEFT JOIN buylist_private.catalog_identity_map_v3 m ON m.legacy_key=t.legacy_key
    LEFT JOIN buylist_private.catalog_identity_map_v3 resolved ON resolved.legacy_key=t.target_key
    LEFT JOIN public.catalog_products card ON card.product_key=t.target_key
)
SELECT r.origin,c.legacy_key,c.target_key,c.product_uuid,
       CASE WHEN c.status IN ('mapped','redirected','historical') THEN c.target_uuid END AS resolved_uuid,
       c.status
FROM buylist_private.catalog_uuid_reference_keys_v3 r JOIN classified c USING(legacy_key);
REVOKE ALL ON buylist_private.catalog_uuid_reference_keys_v3,
    buylist_private.catalog_uuid_reference_status_v3 FROM public,anon,authenticated,service_role;

-- New outlet observations and family actions do not necessarily advance the
-- catalog revision. Reserve their source keys in the transaction that creates them.
CREATE FUNCTION buylist_private.reserve_catalog_reference_uuid_v3()
RETURNS trigger LANGUAGE plpgsql SET search_path='' AS $$
DECLARE key_value text; value_json jsonb;
BEGIN
    value_json:=to_jsonb(NEW)->TG_ARGV[0];
    IF jsonb_typeof(value_json)='array' THEN
        FOR key_value IN SELECT DISTINCT value FROM jsonb_array_elements_text(value_json) AS e(value) ORDER BY value
        LOOP
            PERFORM buylist_private.register_catalog_uuid_v3(key_value);
        END LOOP;
    ELSIF jsonb_typeof(value_json)='string' THEN
        PERFORM buylist_private.register_catalog_uuid_v3(value_json#>>'{}');
    END IF;
    RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION buylist_private.reserve_catalog_reference_uuid_v3() FROM public,anon,authenticated,service_role;

DO $$
DECLARE table_name text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['catalog_outlet_price_observations','catalog_family_members',
        'catalog_family_covers','catalog_family_exclusions','catalog_family_variant_titles']
    LOOP
        EXECUTE format('CREATE TRIGGER reserve_reference_uuid_v3 AFTER INSERT OR UPDATE OF product_key ON buylist_private.%I FOR EACH ROW EXECUTE FUNCTION buylist_private.reserve_catalog_reference_uuid_v3(%L)',table_name,'product_key');
    END LOOP;
    FOREACH table_name IN ARRAY ARRAY['catalog_family_rejections','catalog_family_personal_rejections','catalog_family_last_confirmation']
    LOOP
        EXECUTE format('CREATE TRIGGER reserve_reference_uuid_v3 AFTER INSERT OR UPDATE OF members ON buylist_private.%I FOR EACH ROW EXECUTE FUNCTION buylist_private.reserve_catalog_reference_uuid_v3(%L)',table_name,'members');
    END LOOP;
END;
$$;
SELECT id FROM public.shared_catalog WHERE id=1 FOR UPDATE;
SELECT buylist_private.refresh_catalog_uuid_v3();
COMMIT;
