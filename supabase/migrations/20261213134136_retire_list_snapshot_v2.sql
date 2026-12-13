-- Final retirement of the list snapshot transport only. Catalog rows V2 is a separate protocol.
-- Existing nonempty list snapshots must be converted and verified before applying this migration.
BEGIN;
LOCK TABLE public.shopping_lists,public.list_states,buylist_private.list_rows_state_v3,buylist_private.list_rows_v3 IN SHARE ROW EXCLUSIVE MODE;
DO $$
BEGIN
    IF EXISTS(
        SELECT 1 FROM public.shopping_lists l
        LEFT JOIN public.list_states s ON s.list_id=l.id
        LEFT JOIN buylist_private.list_rows_state_v3 v ON v.list_id=l.id
        WHERE s.list_id IS NULL OR NOT coalesce(v.active,false)
            OR v.revision<>s.revision OR s.revision<>l.revision
            OR v.digest<>buylist_private.list_rows_digest_v3(v.list_id)
    ) THEN RAISE EXCEPTION 'Retirement blocked: unconverted list or invalid digest'; END IF;
END;
$$;

-- The original snapshot is retained in a closed recovery archive; this marker
-- records the revision when the backup was retired, not the age of its payload.
CREATE TABLE buylist_private.list_legacy_backups_v2 (
    list_id uuid PRIMARY KEY REFERENCES public.shopping_lists(id) ON DELETE CASCADE,
    retired_at_revision bigint NOT NULL CHECK(retired_at_revision>=0),
    payload text NOT NULL,
    digest text NOT NULL CHECK(digest ~ '^[0-9a-f]{64}$'),
    retired_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE buylist_private.list_legacy_backups_v2 ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON buylist_private.list_legacy_backups_v2 FROM public,anon,authenticated,service_role;
INSERT INTO buylist_private.list_legacy_backups_v2(list_id,retired_at_revision,payload,digest)
SELECT list_id,revision,payload,buylist_private.list_rows_hash_v3(payload) FROM public.list_states;
DO $$
BEGIN
    IF (SELECT count(*) FROM buylist_private.list_legacy_backups_v2)<>(SELECT count(*) FROM public.list_states)
       OR EXISTS(
           SELECT 1 FROM public.list_states s JOIN buylist_private.list_legacy_backups_v2 b ON b.list_id=s.list_id
           WHERE s.payload IS DISTINCT FROM b.payload OR s.revision<>b.retired_at_revision
               OR b.digest<>buylist_private.list_rows_hash_v3(b.payload)
       ) THEN RAISE EXCEPTION 'Legacy recovery archive verification failed'; END IF;
END;
$$;

CREATE OR REPLACE FUNCTION buylist_private.read_list_rows_v3(p_list_id uuid,p_known_revision bigint,p_known_digest text)
RETURNS jsonb LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path='' AS $$
DECLARE rev bigint; state buylist_private.list_rows_state_v3%ROWTYPE; delta jsonb;
BEGIN
    IF NOT buylist_private.list_access(p_list_id) THEN RAISE EXCEPTION 'List unavailable' USING errcode='42501'; END IF;
    SELECT revision INTO STRICT rev FROM public.list_states WHERE list_id=p_list_id;
    SELECT * INTO state FROM buylist_private.list_rows_state_v3 WHERE list_id=p_list_id AND active;
    IF NOT FOUND OR state.revision<>rev THEN
        RAISE EXCEPTION 'V3 list unavailable or revision mismatch' USING errcode='55000';
    END IF;
    IF p_known_revision=state.revision AND p_known_digest=state.digest THEN
        RETURN jsonb_build_object('mode','rows_unchanged','revision',state.revision,'digest',state.digest);
    END IF;
    IF p_known_revision>=0 AND p_known_revision<state.revision AND state.revision-p_known_revision<=32
       AND EXISTS (SELECT 1 FROM buylist_private.list_rows_feed_v3 WHERE list_id=p_list_id
           AND revision=p_known_revision+1 AND base_digest=p_known_digest)
       AND (SELECT count(*) FROM buylist_private.list_rows_feed_v3 WHERE list_id=p_list_id
           AND revision>p_known_revision AND revision<=state.revision)=state.revision-p_known_revision THEN
        SELECT coalesce(jsonb_agg(jsonb_build_object('section',x.section,'row_key',x.row_key,'payload',x.payload)
            ORDER BY x.section,x.row_key),'[]'::jsonb) INTO delta
        FROM (
            SELECT DISTINCT ON (r.section,r.row_key) r.section,r.row_key,r.payload
            FROM buylist_private.list_rows_feed_v3 f
            CROSS JOIN LATERAL jsonb_to_recordset(f.changes) r(section text,row_key text,payload text)
            WHERE f.list_id=p_list_id AND f.revision>p_known_revision AND f.revision<=state.revision
            ORDER BY r.section,r.row_key,f.revision DESC
        ) x;
        RETURN jsonb_build_object('mode','rows_delta','base_revision',p_known_revision,
            'revision',state.revision,'digest',state.digest,'changes',delta);
    END IF;
    RETURN jsonb_build_object('mode','rows_full','revision',state.revision,'digest',state.digest,
        'rows',coalesce((SELECT jsonb_agg(jsonb_build_object('section',section,'row_key',row_key,'payload',payload)
            ORDER BY section,row_key) FROM buylist_private.list_rows_v3 WHERE list_id=p_list_id),'[]'::jsonb));
END;
$$;

DROP FUNCTION public.read_list_snapshot_v2(uuid,bigint);
DROP FUNCTION public.commit_list_snapshot_v2(uuid,bigint,text);
DROP FUNCTION public.activate_list_rows_v3(uuid,bigint,text,jsonb,text);
DROP FUNCTION public.rollback_list_rows_v3(uuid,bigint,text,text);
DROP FUNCTION buylist_private.activate_list_rows_v3(uuid,bigint,text,jsonb,text);
DROP FUNCTION buylist_private.rollback_list_rows_v3(uuid,bigint,text,text);
DROP FUNCTION buylist_private.list_cutover_allowed_v3(uuid);
REVOKE SELECT(list_id,revision,payload), UPDATE(revision,payload) ON public.list_states FROM public,anon,authenticated;
REVOKE ALL ON public.list_states FROM public,anon,authenticated;
ALTER TABLE public.list_states DROP COLUMN payload;
-- list_states is now only the internal revision anchor used by V3 transactions.
COMMIT;
