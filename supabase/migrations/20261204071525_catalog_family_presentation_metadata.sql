-- Family presentation metadata never changes the original product card.
create table buylist_private.catalog_family_covers (
    family_id uuid primary key,
    product_key text not null
);
create table buylist_private.catalog_family_variant_titles (
    product_key text primary key,
    title text not null check (char_length(title) between 1 and 120)
);
alter table buylist_private.catalog_family_covers enable row level security;
alter table buylist_private.catalog_family_variant_titles enable row level security;
revoke all on buylist_private.catalog_family_covers,buylist_private.catalog_family_variant_titles from public,anon,authenticated,service_role;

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
            from buylist_private.catalog_family_rejections r),'[]'::jsonb),
        'personal_rejected',coalesce((select jsonb_agg(to_jsonb(r.members) order by r.fingerprint)
            from buylist_private.catalog_family_personal_rejections r where r.user_id=auth.uid()),'[]'::jsonb),
        'can_undo',exists(select 1 from buylist_private.catalog_family_last_confirmation u
            where u.singleton and u.actor=auth.uid() and u.expected_revision=rev),
        'covers',coalesce((select jsonb_object_agg('family:'||c.family_id::text,c.product_key)
            from buylist_private.catalog_family_covers c join buylist_private.catalog_family_members m
                on m.family_id=c.family_id and m.product_key=c.product_key
            join public.catalog_products p on p.product_key=c.product_key
            where p.wire_present and not p.deleted),'{}'::jsonb),
        'variant_titles',coalesce((select jsonb_object_agg(t.product_key,t.title)
            from buylist_private.catalog_family_variant_titles t
            join buylist_private.catalog_family_members m using(product_key)
            join public.catalog_products p using(product_key)
            where p.wire_present and not p.deleted),'{}'::jsonb));
end;
$$;

create or replace function buylist_private.mutate_catalog_family(action text,product_keys jsonb,family_key text default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare keys text[]; selected_family uuid; affected uuid[]; rev bigint; combined text[]; source_family uuid; saved_state jsonb; undo_row buylist_private.catalog_family_last_confirmation%rowtype;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    if action not in ('confirm','exclude','ungroup','restore','reject','detach','rename','move','confirm_override','reject_personal','restore_personal','undo_confirm','set_cover','clear_cover','set_variant_title','clear_variant_title') or action is null then
        raise exception 'Invalid family action' using errcode='22023';
    end if;
    if action not in ('confirm','reject_personal','restore_personal','undo_confirm') and not (select buylist_private.is_admin()) then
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
    if action in ('reject_personal','restore_personal') then
        if family_key is not null or (action='restore_personal' and cardinality(keys)<>0) or
            (action='reject_personal' and (cardinality(keys)<2 or exists(
                select 1 from unnest(keys) k where not exists(
                    select 1 from public.catalog_products p where p.product_key=k and p.wire_present and not p.deleted
                )
            ))) then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','missing');
        end if;
        if action='reject_personal' then
            insert into buylist_private.catalog_family_personal_rejections(user_id,fingerprint,members)
                values(auth.uid(),encode(sha256(convert_to(keys::text,'UTF8')),'hex'),keys)
                on conflict do nothing;
        else
            delete from buylist_private.catalog_family_personal_rejections where user_id=auth.uid();
        end if;
        return buylist_private.read_catalog_families() || jsonb_build_object('accepted',true);
    elsif action='undo_confirm' then
        if cardinality(keys)<>0 or family_key is not null then
            raise exception 'Invalid undo request' using errcode='22023';
        end if;
        select * into undo_row from buylist_private.catalog_family_last_confirmation where singleton for update;
        if not found or undo_row.actor<>auth.uid() or undo_row.expected_revision<>rev then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','changed');
        end if;
        delete from buylist_private.catalog_family_titles where family_id=undo_row.result_family;
        delete from buylist_private.catalog_family_members where product_key=any(undo_row.members);
        insert into buylist_private.catalog_family_members(product_key,family_id)
            select x.product_key,x.family_id from jsonb_to_recordset(undo_row.previous_state->'members') as x(product_key text,family_id uuid);
        insert into buylist_private.catalog_family_titles(family_id,title)
            select x.family_id,x.title from jsonb_to_recordset(undo_row.previous_state->'titles') as x(family_id uuid,title text)
            on conflict(family_id) do update set title=excluded.title;
        insert into buylist_private.catalog_family_rejections(members)
            select x.members from jsonb_to_recordset(undo_row.previous_state->'rejections') as x(members text[])
            on conflict do nothing;
        delete from buylist_private.catalog_family_last_confirmation where singleton;
    elsif action in ('confirm','confirm_override') then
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
        saved_state:=jsonb_build_object(
            'members',coalesce((select jsonb_agg(to_jsonb(m)) from buylist_private.catalog_family_members m where m.family_id=any(affected)),'[]'::jsonb),
            'titles',coalesce((select jsonb_agg(to_jsonb(t)) from buylist_private.catalog_family_titles t where t.family_id=any(affected)),'[]'::jsonb),
            'rejections',case when action='confirm_override' then coalesce((
                select jsonb_agg(jsonb_build_object('members',r.members)) from buylist_private.catalog_family_rejections r where r.members <@ combined
            ),'[]'::jsonb) else '[]'::jsonb end);
        if action='confirm_override' then
            delete from buylist_private.catalog_family_rejections r where r.members <@ combined;
        elsif exists(select 1 from buylist_private.catalog_family_rejections r where r.members <@ combined) then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','rejected');
        end if;
        select x into selected_family from unnest(affected) x order by x limit 1;
        selected_family:=coalesce(selected_family,gen_random_uuid());
        if cardinality(affected)=1 and not exists(
            select 1 from unnest(combined) k where not exists(select 1 from buylist_private.catalog_family_members m
                where m.product_key=k and m.family_id=selected_family)
        ) and jsonb_array_length(saved_state->'rejections')=0 then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',true);
        end if;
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
    elsif action in ('set_cover','clear_cover') then
        if family_key is null or family_key not like 'family:%' or
            (action='set_cover' and cardinality(keys)<>1) or
            (action='clear_cover' and cardinality(keys)<>0) then
            raise exception 'Invalid family cover' using errcode='22023';
        end if;
        selected_family:=substring(family_key from 8)::uuid;
        if not exists(select 1 from buylist_private.catalog_family_members where family_id=selected_family) then
            raise exception 'Unknown family' using errcode='22023';
        end if;
        if action='clear_cover' then
            delete from buylist_private.catalog_family_covers where family_id=selected_family;
        elsif exists(select 1 from buylist_private.catalog_family_members m join public.catalog_products p using(product_key)
            where m.family_id=selected_family and m.product_key=keys[1] and p.wire_present and not p.deleted) then
            insert into buylist_private.catalog_family_covers(family_id,product_key) values(selected_family,keys[1])
                on conflict(family_id) do update set product_key=excluded.product_key;
        else
            raise exception 'Cover must be a member of the family' using errcode='22023';
        end if;
    elsif action in ('set_variant_title','clear_variant_title') then
        if family_key is null or (action='set_variant_title' and (cardinality(keys)<>1 or
            char_length(btrim(keys[1])) not between 1 and 120)) or
            (action='clear_variant_title' and cardinality(keys)<>0) or not exists(
                select 1 from buylist_private.catalog_family_members m join public.catalog_products p using(product_key)
                where m.product_key=family_key and p.wire_present and not p.deleted
            ) then raise exception 'Invalid family variant title' using errcode='22023'; end if;
        if action='clear_variant_title' then
            delete from buylist_private.catalog_family_variant_titles where product_key=family_key;
        else
            insert into buylist_private.catalog_family_variant_titles(product_key,title) values(family_key,btrim(keys[1]))
                on conflict(product_key) do update set title=excluded.title;
        end if;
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
        select family_id into source_family from buylist_private.catalog_family_members where product_key=keys[1];
        if source_family is null then
            return buylist_private.read_catalog_families() || jsonb_build_object('accepted',false,'reason','missing_context');
        end if;
        insert into buylist_private.catalog_family_rejections(members)
            select array[least(keys[1],product_key),greatest(keys[1],product_key)]
            from buylist_private.catalog_family_members where family_id=source_family and product_key<>keys[1]
            on conflict do nothing;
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
    if action in ('confirm','confirm_override') then
        insert into buylist_private.catalog_family_last_confirmation(singleton,actor,expected_revision,result_family,members,previous_state)
            select true,auth.uid(),revision,selected_family,combined,saved_state from public.shared_catalog where id=1
            on conflict(singleton) do update set actor=excluded.actor,expected_revision=excluded.expected_revision,
                result_family=excluded.result_family,members=excluded.members,previous_state=excluded.previous_state;
    end if;
    return buylist_private.read_catalog_families() || jsonb_build_object('accepted',true);
end;
$$;
