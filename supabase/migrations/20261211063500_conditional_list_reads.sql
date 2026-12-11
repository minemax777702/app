-- Compatible conditional reads. No mutation, new table or privileged access.
-- list_states has RLS and a revision-advance trigger. A valid cached revision
-- avoids retransmitting the opaque snapshot. Old clients retain direct reads.
CREATE FUNCTION public.read_list_snapshot_v2(p_list_id uuid,p_known_revision bigint DEFAULT -1)
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY INVOKER SET search_path = '' AS $$
DECLARE result jsonb;
BEGIN
    SELECT CASE WHEN revision=p_known_revision
        THEN jsonb_build_object('mode','unchanged','revision',revision)
        ELSE jsonb_build_object('mode','full','revision',revision,'payload',payload)
    END INTO result
    FROM public.list_states WHERE list_id=p_list_id;
    IF result IS NULL THEN
        RAISE EXCEPTION 'List unavailable' USING errcode='42501';
    END IF;
    RETURN result;
END;
$$;
REVOKE ALL ON FUNCTION public.read_list_snapshot_v2(uuid,bigint)
FROM public,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION public.read_list_snapshot_v2(uuid,bigint) TO authenticated;
