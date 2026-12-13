-- A02/A03: permanent private UUID reservations and soft-delete audit.
-- The staging fixture passed before promotion to the normal migration chain.
-- Legacy clients remain supported; no product keys or fiscal facts are rewritten.
BEGIN;
CREATE TABLE buylist_private.catalog_identity_map_v3 (
    legacy_key text PRIMARY KEY,
    product_uuid uuid NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE buylist_private.catalog_identity_issues_v3 (
    legacy_key text NOT NULL,
    reason text NOT NULL CHECK (reason IN ('invalid_key','uuid_collision')),
    candidate_uuid uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (legacy_key,reason)
);
CREATE TABLE buylist_private.catalog_membership_retirement_v3 (
    revision bigint NOT NULL,
    store_id uuid NOT NULL,
    product_key text NOT NULL,
    before_row jsonb NOT NULL,
    before_price jsonb,
    after_updated_at bigint NOT NULL,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(revision,store_id,product_key)
);
ALTER TABLE buylist_private.catalog_identity_map_v3 ENABLE ROW LEVEL SECURITY;
ALTER TABLE buylist_private.catalog_identity_issues_v3 ENABLE ROW LEVEL SECURITY;
ALTER TABLE buylist_private.catalog_membership_retirement_v3 ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON buylist_private.catalog_identity_map_v3,
    buylist_private.catalog_identity_issues_v3,
    buylist_private.catalog_membership_retirement_v3 FROM public,anon,authenticated,service_role;

-- Match the namespace and UUID version/variant used by the Android candidate.
CREATE FUNCTION buylist_private.catalog_uuid_candidate_v3(legacy_key text)
RETURNS uuid LANGUAGE plpgsql IMMUTABLE STRICT SET search_path = '' AS $$
DECLARE hash text;
BEGIN
    IF legacy_key ~* '^custom:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN
        RETURN substring(legacy_key FROM 8)::uuid;
    ELSIF legacy_key ~ '^lenta:[1-9][0-9]{0,18}$' THEN
        IF substring(legacy_key FROM 7)::numeric > 9223372036854775807 THEN RETURN NULL; END IF;
    ELSIF legacy_key !~ '^custom:[^[:space:][:cntrl:]]+$' THEN
        RETURN NULL;
    END IF;
    hash := md5('buylist:catalog-identity:v1:'||legacy_key);
    RETURN (substring(hash,1,12)||'3'||substring(hash,14,3)||
        substring('89ab',(get_byte(decode(hash,'hex'),8) >> 4 & 3)+1,1)||substring(hash,18))::uuid;
END;
$$;

CREATE FUNCTION buylist_private.register_catalog_uuid_v3(p_key text)
RETURNS void LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE candidate uuid; owner_key text;
BEGIN
    IF p_key IS NULL THEN RETURN; END IF;
    IF EXISTS (SELECT 1 FROM buylist_private.catalog_identity_map_v3 WHERE legacy_key=p_key) THEN RETURN; END IF;
    candidate := buylist_private.catalog_uuid_candidate_v3(p_key);
    IF candidate IS NULL THEN
        INSERT INTO buylist_private.catalog_identity_issues_v3(legacy_key,reason,candidate_uuid)
        VALUES(p_key,'invalid_key',NULL) ON CONFLICT DO NOTHING;
        RETURN;
    END IF;
    INSERT INTO buylist_private.catalog_identity_map_v3(legacy_key,product_uuid)
    VALUES(p_key,candidate) ON CONFLICT DO NOTHING;
    SELECT legacy_key INTO owner_key FROM buylist_private.catalog_identity_map_v3 WHERE product_uuid=candidate;
    IF owner_key IS DISTINCT FROM p_key THEN
        -- Keep the first reservation stable, but quarantine both keys.
        INSERT INTO buylist_private.catalog_identity_issues_v3(legacy_key,reason,candidate_uuid)
        SELECT key,'uuid_collision',candidate FROM unnest(ARRAY[p_key,owner_key]) key
        WHERE key IS NOT NULL ON CONFLICT DO NOTHING;
    END IF;
END;
$$;

CREATE FUNCTION buylist_private.refresh_catalog_uuid_v3()
RETURNS void LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE key_row record;
BEGIN
    FOR key_row IN
        WITH keys AS (
            SELECT product_key AS key FROM public.catalog_products
            UNION SELECT product_key FROM public.catalog_store_products
            UNION SELECT product_key FROM public.catalog_store_prices
            UNION SELECT product_key FROM public.catalog_price_history
            UNION SELECT product_key FROM public.catalog_barcode_claims
            UNION SELECT product_key FROM public.catalog_barcodes
            UNION SELECT source_key FROM public.catalog_redirects WHERE source_key NOT LIKE 'store:%'
            UNION SELECT target_key FROM public.catalog_redirects WHERE target_key NOT LIKE 'store:%'
            UNION SELECT 'lenta:'||entity_key FROM public.catalog_product_tombstones WHERE entity_key ~ '^[0-9]+
            UNION SELECT product_key FROM buylist_private.catalog_outlet_price_observations
            UNION SELECT product_key FROM buylist_private.catalog_family_members
            UNION SELECT product_key FROM buylist_private.catalog_family_covers
            UNION SELECT product_key FROM buylist_private.catalog_family_exclusions
            UNION SELECT product_key FROM buylist_private.catalog_family_variant_titles
            UNION SELECT unnest(members) FROM buylist_private.catalog_family_rejections
            UNION SELECT unnest(members) FROM buylist_private.catalog_family_personal_rejections
            UNION SELECT unnest(members) FROM buylist_private.catalog_family_last_confirmation
        )
        SELECT key FROM keys
        WHERE NOT EXISTS (SELECT 1 FROM buylist_private.catalog_identity_map_v3 m WHERE m.legacy_key=keys.key)
        ORDER BY key COLLATE "C"
    LOOP
        PERFORM buylist_private.register_catalog_uuid_v3(key_row.key);
    END LOOP;
END;
$$;

-- These are historical memberships, not deletions of purchase facts.
-- All callers must hold the shared_catalog revision lock.
CREATE FUNCTION buylist_private.retire_catalog_memberships_v3(p_revision bigint)
RETURNS integer LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE affected integer;
BEGIN
    WITH retired AS (
        SELECT l.store_id,l.product_key,to_jsonb(l) AS before_row,
            CASE WHEN pr.product_key IS NOT NULL THEN to_jsonb(pr) END AS before_price,
            least(greatest(l.updated_at_ms::numeric,p.updated_at_ms::numeric,s.updated_at_ms::numeric)+1,
                  9223372036854775807)::bigint AS stamp,
            CASE WHEN p.deleted AND s.deleted THEN 'deleted_product_and_store'
                 WHEN p.deleted THEN 'deleted_product' ELSE 'deleted_store' END AS reason
        FROM public.catalog_store_products l
        JOIN public.catalog_products p USING(product_key)
        JOIN public.catalog_stores s USING(store_id)
        LEFT JOIN public.catalog_store_prices pr USING(store_id,product_key)
        WHERE (NOT l.deleted OR (l.wire_present AND NOT coalesce(l.wire_deleted,l.deleted)))
          AND (p.deleted OR s.deleted)
    ), audit AS (
        INSERT INTO buylist_private.catalog_membership_retirement_v3(
            revision,store_id,product_key,before_row,before_price,after_updated_at,reason)
        SELECT p_revision,store_id,product_key,before_row,before_price,stamp,reason
        FROM retired
        ON CONFLICT DO NOTHING
        RETURNING store_id,product_key,after_updated_at
    )
    UPDATE public.catalog_store_products l
    SET deleted=true,wire_deleted=CASE WHEN l.wire_present THEN true ELSE l.wire_deleted END,
        updated_at_ms=a.after_updated_at
    FROM audit a WHERE l.store_id=a.store_id AND l.product_key=a.product_key;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected;
END;
$$;

-- No new public RPC or direct permissions. The existing V2 CAS transaction
-- owns this trigger, and clients still receive the same protocol.
CREATE FUNCTION buylist_private.catalog_v3_after_revision()
RETURNS trigger LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
    IF NEW.source_revision=NEW.wire_revision AND EXISTS (
        SELECT 1 FROM public.shared_catalog WHERE id=NEW.id AND revision=NEW.wire_revision AND payload='rows:v2'
    ) THEN
        PERFORM buylist_private.refresh_catalog_uuid_v3();
        PERFORM buylist_private.retire_catalog_memberships_v3(NEW.wire_revision);
    END IF;
    RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION buylist_private.catalog_uuid_candidate_v3(text),
    buylist_private.register_catalog_uuid_v3(text),
    buylist_private.refresh_catalog_uuid_v3(),
    buylist_private.retire_catalog_memberships_v3(bigint),
    buylist_private.catalog_v3_after_revision()
    FROM public,anon,authenticated,service_role;

-- Initial backfill under the same lock as V2 writers. If there are repaired
-- wire rows, advertise a new revision; existing prices/history are untouched.
DO $$
DECLARE rev bigint; marker text; repaired integer;
BEGIN
    SELECT revision,payload INTO rev,marker FROM public.shared_catalog WHERE id=1 FOR UPDATE;
    -- Fresh/legacy installations have not opted into the V2 wire protocol.
    -- The revision trigger performs the same backfill on their first cutover.
    IF rev IS NULL OR marker IS DISTINCT FROM 'rows:v2' THEN RETURN; END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.catalog_projection_state WHERE id=1 AND source_revision=rev
          AND wire_revision=rev AND source_digest=md5('rows:v2')
    ) THEN
        RAISE EXCEPTION 'Consistent V2 baseline required';
    END IF;
    PERFORM buylist_private.refresh_catalog_uuid_v3();
    repaired := buylist_private.retire_catalog_memberships_v3(rev+1);
    IF repaired>0 THEN
        UPDATE public.shared_catalog SET revision=rev+1 WHERE id=1;
        UPDATE public.catalog_projection_state SET source_revision=rev+1,wire_revision=rev+1,
            imported_at=clock_timestamp() WHERE id=1;
    END IF;
END;
$$;

CREATE TRIGGER catalog_v3_after_revision
AFTER UPDATE OF wire_revision ON public.catalog_projection_state
FOR EACH ROW WHEN (OLD.wire_revision IS DISTINCT FROM NEW.wire_revision)
EXECUTE FUNCTION buylist_private.catalog_v3_after_revision();

COMMIT;

            UNION SELECT entity_key FROM public.catalog_product_tombstones WHERE entity_key LIKE 'custom:%' OR entity_key LIKE 'lenta:%'
            UNION SELECT product_key FROM buylist_private.catalog_outlet_price_observations
            UNION SELECT product_key FROM buylist_private.catalog_family_members
            UNION SELECT product_key FROM buylist_private.catalog_family_covers
            UNION SELECT product_key FROM buylist_private.catalog_family_exclusions
            UNION SELECT product_key FROM buylist_private.catalog_family_variant_titles
            UNION SELECT unnest(members) FROM buylist_private.catalog_family_rejections
            UNION SELECT unnest(members) FROM buylist_private.catalog_family_personal_rejections
            UNION SELECT unnest(members) FROM buylist_private.catalog_family_last_confirmation
        )
        SELECT key FROM keys
        WHERE NOT EXISTS (SELECT 1 FROM buylist_private.catalog_identity_map_v3 m WHERE m.legacy_key=keys.key)
        ORDER BY key COLLATE "C"
    LOOP
        PERFORM buylist_private.register_catalog_uuid_v3(key_row.key);
    END LOOP;
END;
$$;

-- These are historical memberships, not deletions of purchase facts.
-- All callers must hold the shared_catalog revision lock.
CREATE FUNCTION buylist_private.retire_catalog_memberships_v3(p_revision bigint)
RETURNS integer LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE affected integer;
BEGIN
    WITH retired AS (
        SELECT l.store_id,l.product_key,to_jsonb(l) AS before_row,
            CASE WHEN pr.product_key IS NOT NULL THEN to_jsonb(pr) END AS before_price,
            least(greatest(l.updated_at_ms::numeric,p.updated_at_ms::numeric,s.updated_at_ms::numeric)+1,
                  9223372036854775807)::bigint AS stamp,
            CASE WHEN p.deleted AND s.deleted THEN 'deleted_product_and_store'
                 WHEN p.deleted THEN 'deleted_product' ELSE 'deleted_store' END AS reason
        FROM public.catalog_store_products l
        JOIN public.catalog_products p USING(product_key)
        JOIN public.catalog_stores s USING(store_id)
        LEFT JOIN public.catalog_store_prices pr USING(store_id,product_key)
        WHERE (NOT l.deleted OR (l.wire_present AND NOT coalesce(l.wire_deleted,l.deleted)))
          AND (p.deleted OR s.deleted)
    ), audit AS (
        INSERT INTO buylist_private.catalog_membership_retirement_v3(
            revision,store_id,product_key,before_row,before_price,after_updated_at,reason)
        SELECT p_revision,store_id,product_key,before_row,before_price,stamp,reason
        FROM retired
        ON CONFLICT DO NOTHING
        RETURNING store_id,product_key,after_updated_at
    )
    UPDATE public.catalog_store_products l
    SET deleted=true,wire_deleted=CASE WHEN l.wire_present THEN true ELSE l.wire_deleted END,
        updated_at_ms=a.after_updated_at
    FROM audit a WHERE l.store_id=a.store_id AND l.product_key=a.product_key;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected;
END;
$$;

-- No new public RPC or direct permissions. The existing V2 CAS transaction
-- owns this trigger, and clients still receive the same protocol.
CREATE FUNCTION buylist_private.catalog_v3_after_revision()
RETURNS trigger LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
    IF NEW.source_revision=NEW.wire_revision AND EXISTS (
        SELECT 1 FROM public.shared_catalog WHERE id=NEW.id AND revision=NEW.wire_revision AND payload='rows:v2'
    ) THEN
        PERFORM buylist_private.refresh_catalog_uuid_v3();
        PERFORM buylist_private.retire_catalog_memberships_v3(NEW.wire_revision);
    END IF;
    RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION buylist_private.catalog_uuid_candidate_v3(text),
    buylist_private.register_catalog_uuid_v3(text),
    buylist_private.refresh_catalog_uuid_v3(),
    buylist_private.retire_catalog_memberships_v3(bigint),
    buylist_private.catalog_v3_after_revision()
    FROM public,anon,authenticated,service_role;

-- Initial backfill under the same lock as V2 writers. If there are repaired
-- wire rows, advertise a new revision; existing prices/history are untouched.
DO $$
DECLARE rev bigint; marker text; repaired integer;
BEGIN
    SELECT revision,payload INTO rev,marker FROM public.shared_catalog WHERE id=1 FOR UPDATE;
    -- Fresh/legacy installations have not opted into the V2 wire protocol.
    -- The revision trigger performs the same backfill on their first cutover.
    IF rev IS NULL OR marker IS DISTINCT FROM 'rows:v2' THEN RETURN; END IF;
    IF NOT EXISTS (
        SELECT 1 FROM public.catalog_projection_state WHERE id=1 AND source_revision=rev
          AND wire_revision=rev AND source_digest=md5('rows:v2')
    ) THEN
        RAISE EXCEPTION 'Consistent V2 baseline required';
    END IF;
    PERFORM buylist_private.refresh_catalog_uuid_v3();
    repaired := buylist_private.retire_catalog_memberships_v3(rev+1);
    IF repaired>0 THEN
        UPDATE public.shared_catalog SET revision=rev+1 WHERE id=1;
        UPDATE public.catalog_projection_state SET source_revision=rev+1,wire_revision=rev+1,
            imported_at=clock_timestamp() WHERE id=1;
    END IF;
END;
$$;

CREATE TRIGGER catalog_v3_after_revision
AFTER UPDATE OF wire_revision ON public.catalog_projection_state
FOR EACH ROW WHEN (OLD.wire_revision IS DISTINCT FROM NEW.wire_revision)
EXECUTE FUNCTION buylist_private.catalog_v3_after_revision();

COMMIT;
