-- Additive V2 acknowledgement RPC. Keep V1 for existing APKs.
-- Reuse the existing authorization, input validation and first-writer rule.
CREATE FUNCTION buylist_private.sync_catalog_outlet_prices_v2(p_observations jsonb,p_scopes jsonb)
RETURNS jsonb LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE latest jsonb; accepted jsonb;
BEGIN
    latest := buylist_private.sync_catalog_outlet_prices(p_observations,p_scopes);
    SELECT coalesce(jsonb_agg(to_jsonb(o) ORDER BY o.provider,o.outlet_id,o.product_key,o.observed_at_ms),'[]'::jsonb)
    INTO accepted
    FROM buylist_private.catalog_outlet_price_observations o
    JOIN (
        SELECT DISTINCT provider,outlet_id,product_key,observed_at_ms
        FROM jsonb_to_recordset(p_observations) AS input(provider text,outlet_id text,
            product_key text,observed_at_ms bigint)
    ) submitted USING(provider,outlet_id,product_key,observed_at_ms)
    LEFT JOIN public.catalog_redirects d ON d.source_key=o.product_key
    JOIN public.catalog_products p ON p.product_key=coalesce(d.target_key,o.product_key)
    WHERE p.wire_present AND NOT p.deleted AND p.weighted=o.weighted;
    RETURN jsonb_build_object('accepted',accepted,'latest',latest);
END;
$$;
REVOKE ALL ON FUNCTION buylist_private.sync_catalog_outlet_prices_v2(jsonb,jsonb)
FROM public,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION buylist_private.sync_catalog_outlet_prices_v2(jsonb,jsonb) TO authenticated;

CREATE FUNCTION public.sync_catalog_outlet_prices_v2(p_observations jsonb,p_scopes jsonb)
RETURNS jsonb LANGUAGE sql SECURITY INVOKER SET search_path = '' AS $$
    SELECT buylist_private.sync_catalog_outlet_prices_v2(p_observations,p_scopes);
$$;
REVOKE ALL ON FUNCTION public.sync_catalog_outlet_prices_v2(jsonb,jsonb)
FROM public,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION public.sync_catalog_outlet_prices_v2(jsonb,jsonb) TO authenticated;
