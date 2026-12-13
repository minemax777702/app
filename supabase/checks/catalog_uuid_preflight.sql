-- A03 server-side UUID inventory. No DDL, no data mutations, no identity rewrites.
-- The MD5 version/variant bits match Java UUID.nameUUIDFromBytes.
-- Match the server reservation and Android legacy UUID candidate rules.
BEGIN TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY;

WITH refs AS (
 SELECT 'card' AS origin, product_key AS key FROM public.catalog_products
 UNION ALL SELECT 'membership',product_key FROM public.catalog_store_products
 UNION ALL SELECT 'price',product_key FROM public.catalog_store_prices
 UNION ALL SELECT 'history',product_key FROM public.catalog_price_history
 UNION ALL SELECT 'claim',product_key FROM public.catalog_barcode_claims
 UNION ALL SELECT 'owner',product_key FROM public.catalog_barcodes
 UNION ALL SELECT 'redirect_source',source_key FROM public.catalog_redirects WHERE source_key NOT LIKE 'store:%'
 UNION ALL SELECT 'redirect_target',target_key FROM public.catalog_redirects WHERE target_key NOT LIKE 'store:%'
 UNION ALL SELECT 'tombstone','lenta:'||entity_key FROM public.catalog_product_tombstones WHERE entity_key ~ '^[0-9]+
 UNION ALL SELECT 'outlet',product_key FROM buylist_private.catalog_outlet_price_observations
 UNION ALL SELECT 'family_member',product_key FROM buylist_private.catalog_family_members
 UNION ALL SELECT 'family_cover',product_key FROM buylist_private.catalog_family_covers
 UNION ALL SELECT 'family_exclusion',product_key FROM buylist_private.catalog_family_exclusions
 UNION ALL SELECT 'family_variant_title',product_key FROM buylist_private.catalog_family_variant_titles
 UNION ALL SELECT 'family_rejection',unnest(members) FROM buylist_private.catalog_family_rejections
 UNION ALL SELECT 'personal_rejection',unnest(members) FROM buylist_private.catalog_family_personal_rejections
 UNION ALL SELECT 'family_confirmation',unnest(members) FROM buylist_private.catalog_family_last_confirmation
), keys AS (
 SELECT key,array_agg(DISTINCT origin ORDER BY origin) AS origins
 FROM refs GROUP BY key
), hashed AS (
 SELECT *,md5('buylist:catalog-identity:v1:'||key) AS hash FROM keys
), mapped AS (
 SELECT key,origins,CASE
 WHEN key ~* '^custom:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN substring(key FROM 8)::uuid
 WHEN key ~ '^lenta:[1-9][0-9]{0,18}$' THEN
   CASE WHEN substring(key FROM 7)::numeric <= 9223372036854775807
   THEN (substring(hash,1,12)||'3'||substring(hash,14,3)||substring('89ab', (get_byte(decode(hash,'hex'),8) >> 4 & 3)+1,1)||substring(hash,18))::uuid END
 WHEN key ~ '^custom:[^[:space:][:cntrl:]]+
), collisions AS (
 SELECT candidate_uuid FROM mapped WHERE candidate_uuid IS NOT NULL GROUP BY candidate_uuid HAVING count(*)>1
)
SELECT count(*) AS legacy_keys,
 count(*) FILTER (WHERE candidate_uuid IS NOT NULL) AS mapped_keys,
 count(*) FILTER (WHERE candidate_uuid IS NULL) AS invalid_keys,
 count(*) FILTER (WHERE candidate_uuid IS NOT NULL AND key LIKE 'custom:%' AND key !~* '^custom:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}
 count(*) FILTER (WHERE candidate_uuid IN (SELECT candidate_uuid FROM collisions)) AS collision_keys,
 count(*) FILTER (WHERE NOT ('card'=ANY(origins)) AND NOT ('tombstone'=ANY(origins)) AND NOT ('redirect_source'=ANY(origins))) AS unexplained_missing_cards,
 count(*) FILTER (WHERE 'card'=ANY(origins)) AS card_keys,
 md5(string_agg(key||'='||coalesce(candidate_uuid::text,'INVALID'), E'\n' ORDER BY key COLLATE "C")) AS mapping_digest
FROM mapped;

-- Unknown tombstone forms are an independent blocker.
SELECT count(*) AS unknown_tombstones
FROM public.catalog_product_tombstones
WHERE entity_key !~ '^[0-9]+$' AND entity_key NOT LIKE 'catalog-redirect:%'
  AND entity_key NOT LIKE 'custom:%' AND entity_key NOT LIKE 'lenta:%';

SELECT revision FROM public.shared_catalog;
ROLLBACK;

 UNION ALL SELECT 'tombstone',entity_key FROM public.catalog_product_tombstones WHERE entity_key LIKE 'custom:%' OR entity_key LIKE 'lenta:%'
 UNION ALL SELECT 'outlet',product_key FROM buylist_private.catalog_outlet_price_observations
 UNION ALL SELECT 'family_member',product_key FROM buylist_private.catalog_family_members
 UNION ALL SELECT 'family_cover',product_key FROM buylist_private.catalog_family_covers
 UNION ALL SELECT 'family_exclusion',product_key FROM buylist_private.catalog_family_exclusions
 UNION ALL SELECT 'family_variant_title',product_key FROM buylist_private.catalog_family_variant_titles
 UNION ALL SELECT 'family_rejection',unnest(members) FROM buylist_private.catalog_family_rejections
 UNION ALL SELECT 'personal_rejection',unnest(members) FROM buylist_private.catalog_family_personal_rejections
 UNION ALL SELECT 'family_confirmation',unnest(members) FROM buylist_private.catalog_family_last_confirmation
), keys AS (
 SELECT key,array_agg(DISTINCT origin ORDER BY origin) AS origins
 FROM refs GROUP BY key
), hashed AS (
 SELECT *,md5('buylist:catalog-identity:v1:'||key) AS hash FROM keys
), mapped AS (
 SELECT key,origins,CASE
 WHEN key ~* '^custom:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN substring(key FROM 8)::uuid
 WHEN key ~ '^lenta:[1-9][0-9]{0,18}$' THEN
   CASE WHEN substring(key FROM 7)::numeric <= 9223372036854775807
   THEN (substring(hash,1,12)||'3'||substring(hash,14,3)||substring('89ab', (get_byte(decode(hash,'hex'),8) >> 4 & 3)+1,1)||substring(hash,18))::uuid END
 ELSE NULL END AS candidate_uuid FROM hashed
), collisions AS (
 SELECT candidate_uuid FROM mapped WHERE candidate_uuid IS NOT NULL GROUP BY candidate_uuid HAVING count(*)>1
)
SELECT count(*) AS legacy_keys,
 count(*) FILTER (WHERE candidate_uuid IS NOT NULL) AS mapped_keys,
 count(*) FILTER (WHERE candidate_uuid IS NULL) AS invalid_keys,
 count(*) FILTER (WHERE candidate_uuid IN (SELECT candidate_uuid FROM collisions)) AS collision_keys,
 count(*) FILTER (WHERE NOT ('card'=ANY(origins)) AND NOT ('tombstone'=ANY(origins)) AND NOT ('redirect_source'=ANY(origins))) AS unexplained_missing_cards,
 count(*) FILTER (WHERE 'card'=ANY(origins)) AS card_keys,
 md5(string_agg(key||'='||coalesce(candidate_uuid::text,'INVALID'), E'\n' ORDER BY key COLLATE "C")) AS mapping_digest
FROM mapped;

-- Unknown tombstone forms are an independent blocker.
SELECT count(*) AS unknown_tombstones
FROM public.catalog_product_tombstones
WHERE entity_key !~ '^[0-9]+$' AND entity_key NOT LIKE 'catalog-redirect:%';

SELECT revision FROM public.shared_catalog;
ROLLBACK;
 THEN (substring(hash,1,12)||'3'||substring(hash,14,3)||substring('89ab', (get_byte(decode(hash,'hex'),8) >> 4 & 3)+1,1)||substring(hash,18))::uuid
 ELSE NULL END AS candidate_uuid FROM hashed
), collisions AS (
 SELECT candidate_uuid FROM mapped WHERE candidate_uuid IS NOT NULL GROUP BY candidate_uuid HAVING count(*)>1
)
SELECT count(*) AS legacy_keys,
 count(*) FILTER (WHERE candidate_uuid IS NOT NULL) AS mapped_keys,
 count(*) FILTER (WHERE candidate_uuid IS NULL) AS invalid_keys,
 count(*) FILTER (WHERE candidate_uuid IN (SELECT candidate_uuid FROM collisions)) AS collision_keys,
 count(*) FILTER (WHERE NOT ('card'=ANY(origins)) AND NOT ('tombstone'=ANY(origins)) AND NOT ('redirect_source'=ANY(origins))) AS unexplained_missing_cards,
 count(*) FILTER (WHERE 'card'=ANY(origins)) AS card_keys,
 md5(string_agg(key||'='||coalesce(candidate_uuid::text,'INVALID'), E'\n' ORDER BY key COLLATE "C")) AS mapping_digest
FROM mapped;

-- Unknown tombstone forms are an independent blocker.
SELECT count(*) AS unknown_tombstones
FROM public.catalog_product_tombstones
WHERE entity_key !~ '^[0-9]+$' AND entity_key NOT LIKE 'catalog-redirect:%';

SELECT revision FROM public.shared_catalog;
ROLLBACK;

 UNION ALL SELECT 'tombstone',entity_key FROM public.catalog_product_tombstones WHERE entity_key LIKE 'custom:%' OR entity_key LIKE 'lenta:%'
 UNION ALL SELECT 'outlet',product_key FROM buylist_private.catalog_outlet_price_observations
 UNION ALL SELECT 'family_member',product_key FROM buylist_private.catalog_family_members
 UNION ALL SELECT 'family_cover',product_key FROM buylist_private.catalog_family_covers
 UNION ALL SELECT 'family_exclusion',product_key FROM buylist_private.catalog_family_exclusions
 UNION ALL SELECT 'family_variant_title',product_key FROM buylist_private.catalog_family_variant_titles
 UNION ALL SELECT 'family_rejection',unnest(members) FROM buylist_private.catalog_family_rejections
 UNION ALL SELECT 'personal_rejection',unnest(members) FROM buylist_private.catalog_family_personal_rejections
 UNION ALL SELECT 'family_confirmation',unnest(members) FROM buylist_private.catalog_family_last_confirmation
), keys AS (
 SELECT key,array_agg(DISTINCT origin ORDER BY origin) AS origins
 FROM refs GROUP BY key
), hashed AS (
 SELECT *,md5('buylist:catalog-identity:v1:'||key) AS hash FROM keys
), mapped AS (
 SELECT key,origins,CASE
 WHEN key ~* '^custom:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN substring(key FROM 8)::uuid
 WHEN key ~ '^lenta:[1-9][0-9]{0,18}$' THEN
   CASE WHEN substring(key FROM 7)::numeric <= 9223372036854775807
   THEN (substring(hash,1,12)||'3'||substring(hash,14,3)||substring('89ab', (get_byte(decode(hash,'hex'),8) >> 4 & 3)+1,1)||substring(hash,18))::uuid END
 ELSE NULL END AS candidate_uuid FROM hashed
), collisions AS (
 SELECT candidate_uuid FROM mapped WHERE candidate_uuid IS NOT NULL GROUP BY candidate_uuid HAVING count(*)>1
)
SELECT count(*) AS legacy_keys,
 count(*) FILTER (WHERE candidate_uuid IS NOT NULL) AS mapped_keys,
 count(*) FILTER (WHERE candidate_uuid IS NULL) AS invalid_keys,
 count(*) FILTER (WHERE candidate_uuid IN (SELECT candidate_uuid FROM collisions)) AS collision_keys,
 count(*) FILTER (WHERE NOT ('card'=ANY(origins)) AND NOT ('tombstone'=ANY(origins)) AND NOT ('redirect_source'=ANY(origins))) AS unexplained_missing_cards,
 count(*) FILTER (WHERE 'card'=ANY(origins)) AS card_keys,
 md5(string_agg(key||'='||coalesce(candidate_uuid::text,'INVALID'), E'\n' ORDER BY key COLLATE "C")) AS mapping_digest
FROM mapped;

-- Unknown tombstone forms are an independent blocker.
SELECT count(*) AS unknown_tombstones
FROM public.catalog_product_tombstones
WHERE entity_key !~ '^[0-9]+$' AND entity_key NOT LIKE 'catalog-redirect:%';

SELECT revision FROM public.shared_catalog;
ROLLBACK;
) AS legacy_custom_keys,
 count(*) FILTER (WHERE candidate_uuid IN (SELECT candidate_uuid FROM collisions)) AS collision_keys,
 count(*) FILTER (WHERE NOT ('card'=ANY(origins)) AND NOT ('tombstone'=ANY(origins)) AND NOT ('redirect_source'=ANY(origins))) AS unexplained_missing_cards,
 count(*) FILTER (WHERE 'card'=ANY(origins)) AS card_keys,
 md5(string_agg(key||'='||coalesce(candidate_uuid::text,'INVALID'), E'\n' ORDER BY key COLLATE "C")) AS mapping_digest
FROM mapped;

-- Unknown tombstone forms are an independent blocker.
SELECT count(*) AS unknown_tombstones
FROM public.catalog_product_tombstones
WHERE entity_key !~ '^[0-9]+$' AND entity_key NOT LIKE 'catalog-redirect:%';

SELECT revision FROM public.shared_catalog;
ROLLBACK;

 UNION ALL SELECT 'tombstone',entity_key FROM public.catalog_product_tombstones WHERE entity_key LIKE 'custom:%' OR entity_key LIKE 'lenta:%'
 UNION ALL SELECT 'outlet',product_key FROM buylist_private.catalog_outlet_price_observations
 UNION ALL SELECT 'family_member',product_key FROM buylist_private.catalog_family_members
 UNION ALL SELECT 'family_cover',product_key FROM buylist_private.catalog_family_covers
 UNION ALL SELECT 'family_exclusion',product_key FROM buylist_private.catalog_family_exclusions
 UNION ALL SELECT 'family_variant_title',product_key FROM buylist_private.catalog_family_variant_titles
 UNION ALL SELECT 'family_rejection',unnest(members) FROM buylist_private.catalog_family_rejections
 UNION ALL SELECT 'personal_rejection',unnest(members) FROM buylist_private.catalog_family_personal_rejections
 UNION ALL SELECT 'family_confirmation',unnest(members) FROM buylist_private.catalog_family_last_confirmation
), keys AS (
 SELECT key,array_agg(DISTINCT origin ORDER BY origin) AS origins
 FROM refs GROUP BY key
), hashed AS (
 SELECT *,md5('buylist:catalog-identity:v1:'||key) AS hash FROM keys
), mapped AS (
 SELECT key,origins,CASE
 WHEN key ~* '^custom:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN substring(key FROM 8)::uuid
 WHEN key ~ '^lenta:[1-9][0-9]{0,18}$' THEN
   CASE WHEN substring(key FROM 7)::numeric <= 9223372036854775807
   THEN (substring(hash,1,12)||'3'||substring(hash,14,3)||substring('89ab', (get_byte(decode(hash,'hex'),8) >> 4 & 3)+1,1)||substring(hash,18))::uuid END
 ELSE NULL END AS candidate_uuid FROM hashed
), collisions AS (
 SELECT candidate_uuid FROM mapped WHERE candidate_uuid IS NOT NULL GROUP BY candidate_uuid HAVING count(*)>1
)
SELECT count(*) AS legacy_keys,
 count(*) FILTER (WHERE candidate_uuid IS NOT NULL) AS mapped_keys,
 count(*) FILTER (WHERE candidate_uuid IS NULL) AS invalid_keys,
 count(*) FILTER (WHERE candidate_uuid IN (SELECT candidate_uuid FROM collisions)) AS collision_keys,
 count(*) FILTER (WHERE NOT ('card'=ANY(origins)) AND NOT ('tombstone'=ANY(origins)) AND NOT ('redirect_source'=ANY(origins))) AS unexplained_missing_cards,
 count(*) FILTER (WHERE 'card'=ANY(origins)) AS card_keys,
 md5(string_agg(key||'='||coalesce(candidate_uuid::text,'INVALID'), E'\n' ORDER BY key COLLATE "C")) AS mapping_digest
FROM mapped;

-- Unknown tombstone forms are an independent blocker.
SELECT count(*) AS unknown_tombstones
FROM public.catalog_product_tombstones
WHERE entity_key !~ '^[0-9]+$' AND entity_key NOT LIKE 'catalog-redirect:%';

SELECT revision FROM public.shared_catalog;
ROLLBACK;
 THEN (substring(hash,1,12)||'3'||substring(hash,14,3)||substring('89ab', (get_byte(decode(hash,'hex'),8) >> 4 & 3)+1,1)||substring(hash,18))::uuid
 ELSE NULL END AS candidate_uuid FROM hashed
), collisions AS (
 SELECT candidate_uuid FROM mapped WHERE candidate_uuid IS NOT NULL GROUP BY candidate_uuid HAVING count(*)>1
)
SELECT count(*) AS legacy_keys,
 count(*) FILTER (WHERE candidate_uuid IS NOT NULL) AS mapped_keys,
 count(*) FILTER (WHERE candidate_uuid IS NULL) AS invalid_keys,
 count(*) FILTER (WHERE candidate_uuid IN (SELECT candidate_uuid FROM collisions)) AS collision_keys,
 count(*) FILTER (WHERE NOT ('card'=ANY(origins)) AND NOT ('tombstone'=ANY(origins)) AND NOT ('redirect_source'=ANY(origins))) AS unexplained_missing_cards,
 count(*) FILTER (WHERE 'card'=ANY(origins)) AS card_keys,
 md5(string_agg(key||'='||coalesce(candidate_uuid::text,'INVALID'), E'\n' ORDER BY key COLLATE "C")) AS mapping_digest
FROM mapped;

-- Unknown tombstone forms are an independent blocker.
SELECT count(*) AS unknown_tombstones
FROM public.catalog_product_tombstones
WHERE entity_key !~ '^[0-9]+$' AND entity_key NOT LIKE 'catalog-redirect:%';

SELECT revision FROM public.shared_catalog;
ROLLBACK;

 UNION ALL SELECT 'tombstone',entity_key FROM public.catalog_product_tombstones WHERE entity_key LIKE 'custom:%' OR entity_key LIKE 'lenta:%'
 UNION ALL SELECT 'outlet',product_key FROM buylist_private.catalog_outlet_price_observations
 UNION ALL SELECT 'family_member',product_key FROM buylist_private.catalog_family_members
 UNION ALL SELECT 'family_cover',product_key FROM buylist_private.catalog_family_covers
 UNION ALL SELECT 'family_exclusion',product_key FROM buylist_private.catalog_family_exclusions
 UNION ALL SELECT 'family_variant_title',product_key FROM buylist_private.catalog_family_variant_titles
 UNION ALL SELECT 'family_rejection',unnest(members) FROM buylist_private.catalog_family_rejections
 UNION ALL SELECT 'personal_rejection',unnest(members) FROM buylist_private.catalog_family_personal_rejections
 UNION ALL SELECT 'family_confirmation',unnest(members) FROM buylist_private.catalog_family_last_confirmation
), keys AS (
 SELECT key,array_agg(DISTINCT origin ORDER BY origin) AS origins
 FROM refs GROUP BY key
), hashed AS (
 SELECT *,md5('buylist:catalog-identity:v1:'||key) AS hash FROM keys
), mapped AS (
 SELECT key,origins,CASE
 WHEN key ~* '^custom:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN substring(key FROM 8)::uuid
 WHEN key ~ '^lenta:[1-9][0-9]{0,18}$' THEN
   CASE WHEN substring(key FROM 7)::numeric <= 9223372036854775807
   THEN (substring(hash,1,12)||'3'||substring(hash,14,3)||substring('89ab', (get_byte(decode(hash,'hex'),8) >> 4 & 3)+1,1)||substring(hash,18))::uuid END
 ELSE NULL END AS candidate_uuid FROM hashed
), collisions AS (
 SELECT candidate_uuid FROM mapped WHERE candidate_uuid IS NOT NULL GROUP BY candidate_uuid HAVING count(*)>1
)
SELECT count(*) AS legacy_keys,
 count(*) FILTER (WHERE candidate_uuid IS NOT NULL) AS mapped_keys,
 count(*) FILTER (WHERE candidate_uuid IS NULL) AS invalid_keys,
 count(*) FILTER (WHERE candidate_uuid IN (SELECT candidate_uuid FROM collisions)) AS collision_keys,
 count(*) FILTER (WHERE NOT ('card'=ANY(origins)) AND NOT ('tombstone'=ANY(origins)) AND NOT ('redirect_source'=ANY(origins))) AS unexplained_missing_cards,
 count(*) FILTER (WHERE 'card'=ANY(origins)) AS card_keys,
 md5(string_agg(key||'='||coalesce(candidate_uuid::text,'INVALID'), E'\n' ORDER BY key COLLATE "C")) AS mapping_digest
FROM mapped;

-- Unknown tombstone forms are an independent blocker.
SELECT count(*) AS unknown_tombstones
FROM public.catalog_product_tombstones
WHERE entity_key !~ '^[0-9]+$' AND entity_key NOT LIKE 'catalog-redirect:%';

SELECT revision FROM public.shared_catalog;
ROLLBACK;
