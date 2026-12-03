alter table buylist_private.expense_directory add column active boolean not null default true;

create or replace function buylist_private.read_expense_config()
returns jsonb language plpgsql stable security definer set search_path='' as $$
declare caller uuid:=auth.uid(); administrator boolean;
begin
    if caller is null or not (select buylist_private.enabled()) then raise exception 'Active session required' using errcode='42501'; end if;
    administrator:=(select buylist_private.is_admin());
    return coalesce((select jsonb_agg(jsonb_build_object(
        'id',c.id,'name',c.name,'fields',c.fields,'quantity_field',c.quantity_field,'active',c.active,
        'users',coalesce((select jsonb_agg(jsonb_build_object('user_id',p.id,'enabled',coalesce(a.enabled,false),
            'active',p.active,'has_history',exists(select 1 from buylist_private.expense_entries e
                where e.category_id=c.id and e.user_id=p.id and not e.deleted)) order by p.id)
            from public.profiles p left join buylist_private.expense_category_access a on a.user_id=p.id and a.category_id=c.id
            where administrator or p.id=caller),'[]'::jsonb),
        'directory',coalesce((select jsonb_agg(jsonb_build_object('id',d.id,'key',d.field_key,'name',d.name,'detail',d.detail,'active',d.active)
            order by d.name_key,d.detail_key,d.id) from buylist_private.expense_directory d where d.category_id=c.id),'[]'::jsonb)
        ) order by case c.id when 'smoking' then 0 when 'fuel' then 1 else 2 end,c.name,c.id)
        from buylist_private.expense_categories c where administrator or buylist_private.expense_can_read(c.id,caller)), '[]'::jsonb);
end;
$$;

create function buylist_private.manage_expense_directory(category text, entry_id uuid, title text, description text, available boolean)
returns boolean language plpgsql security definer set search_path='' as $$
begin
    if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin())
        then raise exception 'Administrator required' using errcode='42501'; end if;
    if title is null or char_length(btrim(title)) not between 1 and 120 or description is null or char_length(description)>200 or available is null
        then raise exception 'Invalid directory value' using errcode='22023'; end if;
    update buylist_private.expense_directory d set name=btrim(title), detail=btrim(description), active=available
        where d.id=entry_id and d.category_id=category
        and exists(select 1 from buylist_private.expense_categories c where c.id=d.category_id and c.active);
    return found;
end;
$$;
revoke all on function buylist_private.manage_expense_directory(text,uuid,text,text,boolean) from public,anon,authenticated,service_role;
grant execute on function buylist_private.manage_expense_directory(text,uuid,text,text,boolean) to authenticated;
create function public.manage_expense_directory(category text, entry_id uuid, title text, description text, available boolean)
returns boolean language sql set search_path='' as $$
    select buylist_private.manage_expense_directory(category,entry_id,title,description,available);
$$;
revoke all on function public.manage_expense_directory(text,uuid,text,text,boolean) from public,anon,authenticated,service_role;
grant execute on function public.manage_expense_directory(text,uuid,text,text,boolean) to authenticated;

create or replace function buylist_private.add_expense_directory(category text,field_key text,title text,description text default '')
returns text language plpgsql security definer set search_path='' as $$
declare caller uuid:=auth.uid(); new_id uuid;
begin
    if caller is null or not (select buylist_private.enabled()) or
        (not (select buylist_private.is_admin()) and not buylist_private.expense_can_write(category,caller))
        then raise exception 'Forbidden' using errcode='42501'; end if;
    if title is null or char_length(btrim(title)) not between 1 and 120 or description is null or char_length(description)>200
        or not exists(select 1 from buylist_private.expense_categories c,
            lateral jsonb_array_elements(c.fields) f where c.id=category and c.active and f->>'key'=field_key and f->>'kind'='directory')
        then raise exception 'Invalid directory value' using errcode='22023'; end if;
    insert into buylist_private.expense_directory(category_id,field_key,name,detail)
        values(category,field_key,btrim(title),btrim(description))
        on conflict on constraint expense_directory_identity_unique do update set name=expense_directory.name
        where expense_directory.active
        returning id into new_id;
    if new_id is null then raise exception 'Directory entry archived' using errcode='22023'; end if;
    return new_id::text;
end;
$$;

create function buylist_private.check_active_expense_directory()
returns trigger language plpgsql set search_path='' as $$
declare item record; previous_value text;
begin
    if new.deleted then return new; end if;
    for item in select f->>'key' as field_key from buylist_private.expense_categories c
        cross join lateral jsonb_array_elements(c.fields) f where c.id=new.category_id and f->>'kind'='directory'
    loop
        previous_value:=null;
        if tg_op='UPDATE' then
            if old.category_id=new.category_id then previous_value:=old.attributes->>item.field_key; end if;
        end if;
        if new.attributes->>item.field_key is not null and (new.attributes->>item.field_key) is distinct from previous_value then
            perform 1 from buylist_private.expense_directory d where d.category_id=new.category_id
                and d.field_key=item.field_key and d.id::text=new.attributes->>item.field_key and d.active for share;
            if not found then raise exception 'Directory entry unavailable' using errcode='22023'; end if;
        end if;
    end loop;
    return new;
end;
$$;
revoke all on function buylist_private.check_active_expense_directory() from public,anon,authenticated,service_role;
create trigger check_active_expense_directory before insert or update of category_id,attributes on buylist_private.expense_entries
    for each row execute function buylist_private.check_active_expense_directory();
