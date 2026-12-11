-- Compatible replay-safe compare-and-swap. The existing RLS is authoritative.
-- No SECURITY DEFINER, no bypass of list_access, no new exposed table.
-- Replay succeeds only while the identical committed payload is still current.
-- If another writer has advanced the list, the client must read and merge again.
CREATE FUNCTION public.commit_list_snapshot_v2(
    p_list_id uuid,p_expected_revision bigint,p_payload text
) RETURNS jsonb LANGUAGE plpgsql SECURITY INVOKER SET search_path = '' AS $$
DECLARE current_revision bigint; current_payload text; written_revision bigint;
BEGIN
    IF p_expected_revision IS NULL OR p_expected_revision < 0
       OR p_expected_revision >= 9223372036854775807 OR p_payload IS NULL
       OR octet_length(p_payload)>8388608 THEN
        RAISE EXCEPTION 'Invalid list commit' USING errcode='22023';
    END IF;
    SELECT revision,payload INTO current_revision,current_payload
    FROM public.list_states WHERE list_id=p_list_id FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'List unavailable' USING errcode='42501';
    END IF;
    IF current_revision=p_expected_revision+1 AND current_payload=p_payload THEN
        RETURN jsonb_build_object('status','replayed','revision',current_revision);
    END IF;
    IF current_revision<>p_expected_revision THEN
        RETURN jsonb_build_object('status','conflict','revision',current_revision);
    END IF;
    UPDATE public.list_states SET revision=current_revision+1,payload=p_payload
    WHERE list_id=p_list_id AND revision=current_revision
    RETURNING revision INTO written_revision;
    IF written_revision IS NULL THEN
        RAISE EXCEPTION 'List unavailable' USING errcode='42501';
    END IF;
    RETURN jsonb_build_object('status','committed','revision',written_revision);
END;
$$;
REVOKE ALL ON FUNCTION public.commit_list_snapshot_v2(uuid,bigint,text)
FROM public,anon,authenticated,service_role;
GRANT EXECUTE ON FUNCTION public.commit_list_snapshot_v2(uuid,bigint,text) TO authenticated;
