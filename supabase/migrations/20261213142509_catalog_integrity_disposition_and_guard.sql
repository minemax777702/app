-- A02: preserve historical quarantine and check each completed catalog revision.
BEGIN;
CREATE VIEW buylist_private.catalog_issue_disposition_v3
WITH (security_invoker=true) AS
SELECT i.source_revision,i.issue_type,i.entity_key,
    CASE
      WHEN i.issue_type='invalid_barcode_claim'
        AND i.detail ? 'code'
        AND NOT coalesce(buylist_private.valid_catalog_gtin(i.detail->>'code'),false)
        AND NOT EXISTS (SELECT 1 FROM public.catalog_barcode_claims c
            WHERE c.product_key=coalesce(i.detail->>'product_key',i.detail->>'key') AND c.code=i.detail->>'code')
        THEN 'quarantined_invalid_gtin'
      WHEN i.issue_type='orphan_store_product'
        AND i.detail ? 'store_id' AND coalesce(i.detail->>'product_key',i.detail->>'key') IS NOT NULL
        THEN CASE
          WHEN EXISTS (SELECT 1 FROM public.catalog_store_products l JOIN public.catalog_products p USING(product_key)
              JOIN public.catalog_stores s USING(store_id)
              WHERE l.store_id::text=i.detail->>'store_id' AND l.product_key=coalesce(i.detail->>'product_key',i.detail->>'key')
              AND NOT l.deleted AND NOT p.deleted AND NOT s.deleted) THEN 'resolved_membership'
          WHEN NOT EXISTS (SELECT 1 FROM public.catalog_products p WHERE p.product_key=coalesce(i.detail->>'product_key',i.detail->>'key'))
            OR NOT EXISTS (SELECT 1 FROM public.catalog_stores s WHERE s.store_id::text=i.detail->>'store_id')
            THEN 'quarantined_missing_parent'
          WHEN EXISTS (SELECT 1 FROM public.catalog_store_products l WHERE l.store_id::text=i.detail->>'store_id'
              AND l.product_key=coalesce(i.detail->>'product_key',i.detail->>'key') AND l.deleted)
            THEN 'retired_membership'
          ELSE 'historical_link_absent'
        END
      WHEN i.issue_type='ambiguous_gtin' THEN CASE
          WHEN (SELECT count(DISTINCT c.product_key) FROM public.catalog_barcode_claims c
              JOIN public.catalog_products p USING(product_key)
              WHERE c.gtin14=i.entity_key AND NOT c.deleted AND NOT p.deleted)>1
            THEN CASE WHEN EXISTS (SELECT 1 FROM public.catalog_barcodes b WHERE b.gtin14=i.entity_key)
                THEN 'needs_review' ELSE 'quarantined_ambiguous_gtin' END
          ELSE 'resolved_ambiguity'
        END
      ELSE 'needs_review'
    END AS disposition
FROM public.catalog_migration_issues i;
REVOKE ALL ON buylist_private.catalog_issue_disposition_v3 FROM public,anon,authenticated,service_role;

-- The verified barcode index is a projection of unambiguous active claims.
-- Multiple claims may be retained, but none may be presented as a verified owner.
CREATE FUNCTION buylist_private.assert_catalog_integrity_v3()
RETURNS void LANGUAGE plpgsql SET search_path='' AS $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM public.catalog_store_products l
        JOIN public.catalog_products p USING(product_key)
        JOIN public.catalog_stores s USING(store_id)
        WHERE (NOT l.deleted OR (l.wire_present AND NOT coalesce(l.wire_deleted,l.deleted)))
          AND (p.deleted OR s.deleted)
    ) THEN RAISE EXCEPTION 'Active catalog membership has a deleted parent' USING errcode='23514'; END IF;

    IF EXISTS (
        WITH ownership AS (
            SELECT c.gtin14,count(DISTINCT c.product_key) AS owners,min(c.product_key) AS owner
            FROM public.catalog_barcode_claims c JOIN public.catalog_products p USING(product_key)
            WHERE NOT c.deleted AND NOT p.deleted
            GROUP BY c.gtin14
        )
        SELECT 1 FROM ownership o FULL JOIN public.catalog_barcodes b USING(gtin14)
        WHERE (o.owners=1 AND b.product_key IS DISTINCT FROM o.owner)
           OR (o.owners IS DISTINCT FROM 1::bigint AND b.product_key IS NOT NULL)
    ) THEN RAISE EXCEPTION 'Verified barcode index disagrees with active claims' USING errcode='23514'; END IF;
END;
$$;
REVOKE ALL ON FUNCTION buylist_private.assert_catalog_integrity_v3() FROM public,anon,authenticated,service_role;

CREATE FUNCTION buylist_private.guard_catalog_integrity_v3()
RETURNS trigger LANGUAGE plpgsql SET search_path='' AS $$
BEGIN
    IF NEW.source_revision=NEW.wire_revision AND EXISTS (
        SELECT 1 FROM public.shared_catalog s WHERE s.id=NEW.id AND s.revision=NEW.wire_revision AND s.payload='rows:v2'
    ) THEN
        PERFORM buylist_private.assert_catalog_integrity_v3();
    END IF;
    RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION buylist_private.guard_catalog_integrity_v3() FROM public,anon,authenticated,service_role;
-- Alphabetical order: run after catalog_v3_after_revision has retired memberships.
CREATE TRIGGER zz_catalog_integrity_v3 AFTER UPDATE OF wire_revision ON public.catalog_projection_state
FOR EACH ROW WHEN (OLD.wire_revision IS DISTINCT FROM NEW.wire_revision)
EXECUTE FUNCTION buylist_private.guard_catalog_integrity_v3();

SELECT buylist_private.assert_catalog_integrity_v3();
COMMIT;
