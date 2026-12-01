-- Durable, append-only ledger of administrator-approved catalog merges.
create table public.catalog_redirects (
    source_key text primary key check (source_key ~ '^(custom|store):[^>[:space:]]{1,160}$'),
    target_key text not null check (target_key ~ '^(custom|store):[^>[:space:]]{1,160}$'),
    at_ms bigint not null default (floor(extract(epoch from clock_timestamp()) * 1000)::bigint),
    check (source_key <> target_key and split_part(source_key, ':', 1) = split_part(target_key, ':', 1))
);
alter table public.catalog_redirects enable row level security;
revoke all on table public.catalog_redirects from public, anon, authenticated;
grant select on table public.catalog_redirects to authenticated;
grant insert (source_key, target_key) on table public.catalog_redirects to authenticated;
create policy catalog_redirects_read on public.catalog_redirects for select to authenticated
    using ((select buylist_private.enabled()));
create policy catalog_redirects_admin_add on public.catalog_redirects for insert to authenticated
    with check ((select buylist_private.enabled()) and (select buylist_private.is_admin()));

-- All inserts serialize with the same catalog row. A target must be an unmerged
-- identity; existing chains are valid but contradictory edges and cycles are not.
create function buylist_private.guard_catalog_redirect()
returns trigger language plpgsql set search_path = '' as $$
begin
    perform id from public.shared_catalog where id = 1 for update;
    if exists (select 1 from public.catalog_redirects where source_key = new.target_key) then
        raise exception 'Choose the surviving catalog identity' using errcode = '23514';
    end if;
    return new;
end;
$$;
revoke all on function buylist_private.guard_catalog_redirect() from public, anon, authenticated;
create trigger guard_catalog_redirect before insert on public.catalog_redirects
    for each row execute function buylist_private.guard_catalog_redirect();

-- Return one JSON value rather than a paginated REST table.
create function public.read_catalog_redirects()
returns jsonb language sql stable security invoker set search_path = '' as $$
    select coalesce(jsonb_agg(jsonb_build_object('source_key',source_key,'target_key',target_key,'at_ms',at_ms)
                              order by source_key), '[]'::jsonb)
    from public.catalog_redirects;
$$;
revoke all on function public.read_catalog_redirects() from public, anon, authenticated;
grant execute on function public.read_catalog_redirects() to authenticated;

-- CAS snapshot update + immutable redirect + seller aliases commit together.
create function public.merge_catalog_identity(
    expected_revision bigint, merged_payload text, source_key text, target_key text,
    source_alias text default null
) returns boolean language plpgsql security invoker set search_path = '' as $$
declare source_store uuid; target_store uuid;
begin
    if not (select buylist_private.enabled()) or not (select buylist_private.is_admin()) then
        raise exception 'Administrator required' using errcode = '42501';
    end if;
    if source_key is null or target_key is null or source_key = target_key
        or source_key !~ '^(custom|store):[^>[:space:]]{1,160}$'
        or target_key !~ '^(custom|store):[^>[:space:]]{1,160}$'
        or split_part(source_key, ':', 1) <> split_part(target_key, ':', 1) then
        raise exception 'Invalid catalog identity' using errcode = '22023';
    end if;
    if merged_payload is null or char_length(merged_payload) = 0 then
        raise exception 'Invalid catalog payload' using errcode = '22023';
    end if;
    if source_key like 'store:%' then
        source_store := substring(source_key from 7)::uuid;
        target_store := substring(target_key from 7)::uuid;
        if source_alias is null or char_length(source_alias) not between 1 and 200 then
            raise exception 'Invalid seller alias' using errcode = '22023';
        end if;
    elsif source_alias is not null then
        raise exception 'Seller alias is only applicable to stores' using errcode = '22023';
    end if;
    update public.shared_catalog set revision = expected_revision + 1, payload = merged_payload
      where id = 1 and revision = expected_revision;
    if not found then return false; end if;
    insert into public.catalog_redirects(source_key,target_key) values (source_key,target_key);
    if source_store is not null then
        update public.store_aliases set store_id = target_store where store_id = source_store and not deleted;
        insert into public.store_aliases(alias_key,store_id) values (source_alias,target_store)
            on conflict (alias_key) do nothing;
    end if;
    return true;
end;
$$;
revoke all on function public.merge_catalog_identity(bigint,text,text,text,text) from public, anon, authenticated;
grant execute on function public.merge_catalog_identity(bigint,text,text,text,text) to authenticated;

-- Preserve the legacy admin store RPC, but record its merges too.
create or replace function public.merge_catalog_stores(
    expected_revision bigint, merged_payload text, source_store uuid,
    target_store uuid, source_alias text
) returns boolean language sql security invoker set search_path = '' as $$
    select public.merge_catalog_identity(expected_revision, merged_payload,
        'store:' || source_store::text, 'store:' || target_store::text, source_alias);
$$;
