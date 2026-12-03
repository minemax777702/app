-- Variants are groups of independent product identities, never product merges.
create table buylist_private.catalog_family_members (
    product_key text primary key references public.catalog_products(product_key),
    family_id uuid not null
);
create index catalog_family_members_family_idx on buylist_private.catalog_family_members(family_id);
create table buylist_private.catalog_family_exclusions (
    product_key text primary key references public.catalog_products(product_key)
);
alter table buylist_private.catalog_family_members enable row level security;
alter table buylist_private.catalog_family_exclusions enable row level security;
revoke all on buylist_private.catalog_family_members,buylist_private.catalog_family_exclusions
    from public,anon,authenticated,service_role;

create function buylist_private.read_catalog_families()
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare rev bigint;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    select revision into rev from public.shared_catalog where id=1 and payload='rows:v2';
    if not found then raise exception 'Row catalog V2 required' using errcode='55000'; end if;
    return jsonb_build_object(
        'revision',rev,
        'groups',coalesce((
            select jsonb_object_agg('family:'||family_id::text,members)
            from (
                select m.family_id,jsonb_agg(m.product_key order by m.product_key) as members
                from buylist_private.catalog_family_members m join public.catalog_products p using(product_key)
                where not p.deleted and p.wire_present and not exists(
                    select 1 from buylist_private.catalog_family_exclusions e where e.product_key=m.product_key
                ) group by m.family_id having count(*)>=2
            ) g
        ),'{}'::jsonb),
        'excluded',coalesce((select jsonb_agg(product_key order by product_key)
            from buylist_private.catalog_family_exclusions),'[]'::jsonb));
end;
$$;
revoke all on function buylist_private.read_catalog_families() from public,anon,authenticated,service_role;
grant execute on function buylist_private.read_catalog_families() to authenticated;
create function public.read_catalog_families()
returns jsonb language sql stable security invoker set search_path = '' as $$
    select buylist_private.read_catalog_families();
$$;
revoke all on function public.read_catalog_families() from public,anon,authenticated,service_role;
grant execute on function public.read_catalog_families() to authenticated;

create function buylist_private.mutate_catalog_family(action text,product_keys jsonb,family_key text default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare keys text[]; selected_family uuid; affected uuid[]; rev bigint;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    if action not in ('confirm','exclude','ungroup','restore') or action is null then
        raise exception 'Invalid family action' using errcode='22023';
    end if;
    if action<>'confirm' and not (select buylist_private.is_admin()) then
        raise exception 'Administrator required' using errcode='42501';
    end if;
    if jsonb_typeof(product_keys) is distinct from 'array' or jsonb_array_length(product_keys)>100
        or exists(select 1 from jsonb_array_elements(product_keys) v where jsonb_typeof(v)<>'string')
        or octet_length(product_keys::text)>32768 then
        raise exception 'Invalid family members' using errcode='22023';
    end if;
    select coalesce(array_agg(distinct k order by k),'{}'::text[]) into keys
        from jsonb_array_elements_text(product_keys) k;
    select revision into rev from public.shared_catalog where id=1 and payload='rows:v2' for update;
    if not found then raise exception 'Row catalog V2 required' using errcode='55000'; end if;
    if action='confirm' then
        if cardinality(keys)<2 or family_key is not null then
            raise exception 'Choose at least two variants' using errcode='22023';
        end if;
        if exists(select 1 from unnest(keys) k where not exists(
            select 1 from public.catalog_products p where p.product_key=k and p.wire_present and not p.deleted and p.weighted is not true
        )) then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','missing');
        end if;
        if exists(select 1 from buylist_private.catalog_family_exclusions e where e.product_key=any(keys)) then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','excluded');
        end if;
        select coalesce(array_agg(distinct family_id),'{}'::uuid[]) into affected
            from buylist_private.catalog_family_members where product_key=any(keys);
        select x into selected_family from unnest(affected) x order by x limit 1;
        selected_family:=coalesce(selected_family,gen_random_uuid());
        -- Union overlapping confirmed groups; an ordinary user cannot remove a member.
        update buylist_private.catalog_family_members set family_id=selected_family where family_id=any(affected);
        insert into buylist_private.catalog_family_members(product_key,family_id)
            select k,selected_family from unnest(keys) k
            on conflict(product_key) do update set family_id=excluded.family_id;
    elsif action='exclude' then
        if cardinality(keys)<>1 or family_key is not null or not exists(
            select 1 from public.catalog_products p where p.product_key=keys[1] and p.wire_present and not p.deleted
        ) then raise exception 'Invalid variant' using errcode='22023'; end if;
        insert into buylist_private.catalog_family_exclusions(product_key) values(keys[1]) on conflict do nothing;
        delete from buylist_private.catalog_family_members where product_key=keys[1];
    elsif action='ungroup' then
        if cardinality(keys)<>0 or family_key is null or family_key not like 'family:%' then
            raise exception 'Invalid family' using errcode='22023';
        end if;
        selected_family:=substring(family_key from 8)::uuid;
        -- An old pending confirmation cannot resurrect an administrator-dissolved family.
        insert into buylist_private.catalog_family_exclusions(product_key)
            select product_key from buylist_private.catalog_family_members where family_id=selected_family on conflict do nothing;
        delete from buylist_private.catalog_family_members where family_id=selected_family;
    else
        if cardinality(keys)<>0 or family_key is not null then raise exception 'Invalid restore' using errcode='22023'; end if;
        delete from buylist_private.catalog_family_exclusions;
    end if;
    delete from buylist_private.catalog_family_members m where
        (select count(*) from buylist_private.catalog_family_members x where x.family_id=m.family_id)<2;
    -- The ordinary revision feed and Realtime notice all family mutations.
    -- There are no card, price, link, claim or purchase changes in this commit.
    if buylist_private.commit_catalog_rows_v2(rev,
        '{"products":[],"stores":[],"claims":[],"links":[]}'::jsonb,
        '{"products":[],"stores":[],"claims":[],"links":[],"tombs":[]}'::jsonb) <> 'projected'
    then raise exception 'Family commit failed' using errcode='40001'; end if;
    return buylist_private.read_catalog_families() || jsonb_build_object('accepted',true);
end;
$$;
revoke all on function buylist_private.mutate_catalog_family(text,jsonb,text) from public,anon,authenticated,service_role;
grant execute on function buylist_private.mutate_catalog_family(text,jsonb,text) to authenticated;
create function public.mutate_catalog_family(action text,product_keys jsonb,family_key text default null)
returns jsonb language sql security invoker set search_path = '' as $$
    select buylist_private.mutate_catalog_family(action,product_keys,family_key);
$$;
revoke all on function public.mutate_catalog_family(text,jsonb,text) from public,anon,authenticated,service_role;
grant execute on function public.mutate_catalog_family(text,jsonb,text) to authenticated;

-- Duplicate merges are independent from families. Move the source membership
-- to the surviving identity only when it has no existing family; preserve an
-- explicit exclusion on either identity.
create function buylist_private.redirect_catalog_family_member()
returns trigger language plpgsql set search_path = '' as $$
declare old_family uuid;
begin
    if new.source_key not like 'custom:%' then return new; end if;
    select family_id into old_family from buylist_private.catalog_family_members where product_key=new.source_key;
    if exists(select 1 from buylist_private.catalog_family_exclusions where product_key=new.source_key) then
        insert into buylist_private.catalog_family_exclusions(product_key) values(new.target_key) on conflict do nothing;
    end if;
    delete from buylist_private.catalog_family_members where product_key=new.source_key;
    if exists(select 1 from buylist_private.catalog_family_exclusions where product_key=new.target_key) then
        delete from buylist_private.catalog_family_members where product_key=new.target_key;
    elsif old_family is not null then
        insert into buylist_private.catalog_family_members(product_key,family_id)
            values(new.target_key,old_family) on conflict(product_key) do nothing;
    end if;
    delete from buylist_private.catalog_family_members m where
        (select count(*) from buylist_private.catalog_family_members x where x.family_id=m.family_id)<2;
    return new;
end;
$$;
revoke all on function buylist_private.redirect_catalog_family_member() from public,anon,authenticated,service_role;
create trigger redirect_catalog_family_member after insert on public.catalog_redirects
    for each row execute function buylist_private.redirect_catalog_family_member();
