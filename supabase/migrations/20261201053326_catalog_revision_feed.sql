-- Bounded revision feed for exact catalog row patches. The old snapshot remains
-- the compatibility source of truth; old writes create a gap, never a false delta.
create table buylist_private.catalog_revision_feed (
    revision bigint primary key check(revision>0),
    base_digest text not null check(base_digest ~ '^[0-9a-f]{32}$'),
    target_digest text not null check(target_digest ~ '^[0-9a-f]{32}$'),
    patch jsonb not null check(jsonb_typeof(patch)='object' and octet_length(patch::text)<=262144)
);
alter table buylist_private.catalog_revision_feed enable row level security;
revoke all on table buylist_private.catalog_revision_feed from public, anon, authenticated;

create function buylist_private.commit_catalog_feed(expected_revision bigint,next_payload text,changes jsonb,row_patch jsonb)
returns text language plpgsql security definer set search_path = '' as $$
declare previous_digest text; result text;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    select md5(payload) into previous_digest from public.shared_catalog where id=1 and revision=expected_revision for update;
    if not found then return 'conflict'; end if;
    result := buylist_private.commit_catalog_delta(expected_revision,next_payload,changes);
    if result in ('projected','legacy_only') then
        -- A large patch is optional. Its absence deliberately forces a full read.
        if jsonb_typeof(row_patch)='object'
           and octet_length(row_patch::text)<=262144
           and octet_length(row_patch::text)<octet_length(next_payload)
           and jsonb_typeof(row_patch->'upsert')='string'
           and jsonb_typeof(row_patch->'remove')='object' then
            insert into buylist_private.catalog_revision_feed(revision,base_digest,target_digest,patch)
            values(expected_revision+1,previous_digest,md5(next_payload),row_patch);
        end if;
        delete from buylist_private.catalog_revision_feed where revision<=expected_revision+1-64;
    end if;
    return result;
end;
$$;
revoke all on function buylist_private.commit_catalog_feed(bigint,text,jsonb,jsonb) from public, anon, authenticated;
grant execute on function buylist_private.commit_catalog_feed(bigint,text,jsonb,jsonb) to authenticated;
create function public.commit_catalog_feed(expected_revision bigint,next_payload text,changes jsonb,row_patch jsonb)
returns text language sql security invoker set search_path = '' as $$
    select buylist_private.commit_catalog_feed(expected_revision,next_payload,changes,row_patch);
$$;
revoke all on function public.commit_catalog_feed(bigint,text,jsonb,jsonb) from public, anon, authenticated;
grant execute on function public.commit_catalog_feed(bigint,text,jsonb,jsonb) to authenticated;

create function buylist_private.read_catalog_feed(since_revision bigint,since_digest text)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare current_revision bigint; current_payload text; current_digest text; patches jsonb; n bigint;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    select revision,payload,md5(payload) into strict current_revision,current_payload,current_digest from public.shared_catalog where id=1;
    if since_revision=current_revision and since_digest=current_digest then
        return jsonb_build_object('mode','unchanged','revision',current_revision,'digest',current_digest);
    end if;
    if since_revision>=0 and since_revision<current_revision and current_revision-since_revision<=64 and since_digest ~ '^[0-9a-f]{32}$' then
        select count(*),jsonb_agg(jsonb_build_object('revision',revision,'base_digest',base_digest,'digest',target_digest,'patch',patch) order by revision)
        into n,patches from buylist_private.catalog_revision_feed where revision>since_revision and revision<=current_revision;
        if n=current_revision-since_revision
            and patches->0->>'base_digest'=since_digest
            and patches->(-1)->>'digest'=current_digest
            and octet_length(patches::text)<least(octet_length(current_payload),1048576)
            and not exists(
                select 1 from (
                    select base_digest,lag(target_digest) over(order by revision) as previous
                    from buylist_private.catalog_revision_feed where revision>since_revision and revision<=current_revision
                ) f where f.previous is not null and f.base_digest<>f.previous
            ) then
            return jsonb_build_object('mode','delta','revision',current_revision,'digest',current_digest,'patches',patches);
        end if;
    end if;
    return jsonb_build_object('mode','full','revision',current_revision,'digest',current_digest,'payload',current_payload);
end;
$$;
revoke all on function buylist_private.read_catalog_feed(bigint,text) from public, anon, authenticated;
grant execute on function buylist_private.read_catalog_feed(bigint,text) to authenticated;
create function public.read_catalog_feed(since_revision bigint,since_digest text)
returns jsonb language sql stable security invoker set search_path = '' as $$
    select buylist_private.read_catalog_feed(since_revision,since_digest);
$$;
revoke all on function public.read_catalog_feed(bigint,text) from public, anon, authenticated;
grant execute on function public.read_catalog_feed(bigint,text) to authenticated;
