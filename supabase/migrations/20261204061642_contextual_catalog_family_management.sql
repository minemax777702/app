-- Family labels and rejected combinations are separate from product identities.
create table buylist_private.catalog_family_titles (
    family_id uuid primary key,
    title text not null check (char_length(title) between 1 and 120)
);
create table buylist_private.catalog_family_rejections (
    members text[] primary key check (cardinality(members) between 2 and 100)
);
alter table buylist_private.catalog_family_titles enable row level security;
alter table buylist_private.catalog_family_rejections enable row level security;
revoke all on buylist_private.catalog_family_titles,buylist_private.catalog_family_rejections from public,anon,authenticated,service_role;

create or replace function buylist_private.read_catalog_families()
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
            from buylist_private.catalog_family_exclusions),'[]'::jsonb),
        'titles',coalesce((select jsonb_object_agg('family:'||n.family_id::text,n.title)
            from buylist_private.catalog_family_titles n where exists(
                select 1 from buylist_private.catalog_family_members m where m.family_id=n.family_id)),'{}'::jsonb),
        'rejected',coalesce((select jsonb_agg(to_jsonb(r.members) order by r.members)
            from buylist_private.catalog_family_rejections r),'[]'::jsonb));
end;
$$;

-- Weighted and packaged products may belong to the same manually confirmed family.
create or replace function buylist_private.mutate_catalog_family(action text,product_keys jsonb,family_key text default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare keys text[]; selected_family uuid; affected uuid[]; rev bigint; combined text[]; source_family uuid;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    if action not in ('confirm','exclude','ungroup','restore','reject','detach','rename','move') or action is null then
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
            select 1 from public.catalog_products p where p.product_key=k and p.wire_present and not p.deleted
        )) then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','missing');
        end if;
        if exists(select 1 from buylist_private.catalog_family_exclusions e where e.product_key=any(keys)) then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','excluded');
        end if;
        select coalesce(array_agg(distinct family_id),'{}'::uuid[]) into affected
            from buylist_private.catalog_family_members where product_key=any(keys);
        select array_agg(distinct k order by k) into combined
            from (select unnest(keys) k union select product_key from buylist_private.catalog_family_members where family_id=any(affected)) all_keys;
        if cardinality(combined)>100 then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','limit');
        end if;
        if exists(select 1 from buylist_private.catalog_family_rejections r where r.members <@ combined) then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','rejected');
        end if;
        select x into selected_family from unnest(affected) x order by x limit 1;
        selected_family:=coalesce(selected_family,gen_random_uuid());
        -- Union overlapping confirmed groups; an ordinary user cannot remove a member.
        update buylist_private.catalog_family_members set family_id=selected_family where family_id=any(affected);
        insert into buylist_private.catalog_family_members(product_key,family_id)
            select k,selected_family from unnest(keys) k
            on conflict(product_key) do update set family_id=excluded.family_id;
    elsif action='reject' then
        if cardinality(keys)<2 or family_key is not null or exists(select 1 from unnest(keys) k where not exists(
            select 1 from public.catalog_products p where p.product_key=k and p.wire_present and not p.deleted
        )) then raise exception 'Invalid rejection' using errcode='22023'; end if;
        if exists(select 1 from buylist_private.catalog_family_members where product_key=any(keys)
            group by family_id having count(*)=cardinality(keys)) then
            raise exception 'Cannot reject an existing confirmed family' using errcode='22023';
        end if;
        insert into buylist_private.catalog_family_rejections(members) values(keys) on conflict do nothing;
    elsif action='rename' then
        if cardinality(keys)<>1 or family_key is null or family_key not like 'family:%' or
            char_length(btrim(keys[1])) not between 1 and 120 then
            raise exception 'Invalid family title' using errcode='22023';
        end if;
        selected_family:=substring(family_key from 8)::uuid;
        if not exists(select 1 from buylist_private.catalog_family_members where family_id=selected_family) then
            raise exception 'Unknown family' using errcode='22023';
        end if;
        insert into buylist_private.catalog_family_titles(family_id,title) values(selected_family,btrim(keys[1]))
            on conflict(family_id) do update set title=excluded.title;
    elsif action in ('detach','move') then
        if cardinality(keys)<>1 or family_key is null or family_key not like 'family:%' then
            raise exception 'Invalid family member operation' using errcode='22023';
        end if;
        selected_family:=substring(family_key from 8)::uuid;
        select family_id into source_family from buylist_private.catalog_family_members where product_key=keys[1];
        if source_family is null or (action='detach' and source_family<>selected_family) or
            (action='move' and (source_family=selected_family or not exists(
                select 1 from buylist_private.catalog_family_members where family_id=selected_family
            ))) then raise exception 'Family changed' using errcode='22023'; end if;
        if action='move' and (select count(*) from buylist_private.catalog_family_members where family_id=selected_family)>=100 then
            raise exception 'Family member limit' using errcode='22023';
        end if;
        insert into buylist_private.catalog_family_rejections(members)
            select array[least(keys[1],product_key),greatest(keys[1],product_key)]
            from buylist_private.catalog_family_members where family_id=source_family and product_key<>keys[1]
            on conflict do nothing;
        if action='move' then
            select array_agg(product_key order by product_key) into combined
                from buylist_private.catalog_family_members where family_id=selected_family;
            delete from buylist_private.catalog_family_rejections where members <@ (combined || keys) and keys[1]=any(members);
            update buylist_private.catalog_family_members set family_id=selected_family where product_key=keys[1];
        else
            delete from buylist_private.catalog_family_members where product_key=keys[1];
        end if;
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
        insert into buylist_private.catalog_family_rejections(members)
            select array[a.product_key,b.product_key] from buylist_private.catalog_family_members a
                join buylist_private.catalog_family_members b on b.family_id=a.family_id and a.product_key<b.product_key
            where a.family_id=selected_family on conflict do nothing;
        delete from buylist_private.catalog_family_members where family_id=selected_family;
    else
        if cardinality(keys)<>0 or family_key is not null then raise exception 'Invalid restore' using errcode='22023'; end if;
        delete from buylist_private.catalog_family_exclusions;
        delete from buylist_private.catalog_family_rejections;
    end if;
    delete from buylist_private.catalog_family_members m where
        (select count(*) from buylist_private.catalog_family_members x where x.family_id=m.family_id)<2;
    delete from buylist_private.catalog_family_titles n where not exists(
        select 1 from buylist_private.catalog_family_members m where m.family_id=n.family_id
    );
    -- The ordinary revision feed and Realtime notice all family mutations.
    -- There are no card, price, link, claim or purchase changes in this commit.
    if buylist_private.commit_catalog_rows_v2(rev,
        '{"products":[],"stores":[],"claims":[],"links":[]}'::jsonb,
        '{"products":[],"stores":[],"claims":[],"links":[],"tombs":[]}'::jsonb) <> 'projected'
    then raise exception 'Family commit failed' using errcode='40001'; end if;
    return buylist_private.read_catalog_families() || jsonb_build_object('accepted',true);
end;
$$;

