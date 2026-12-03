-- One configurable ledger. Preserve existing UUIDs, revisions, owners and
-- deletion markers, and keep the old smoking RPC contract for older APKs.
create table buylist_private.expense_categories (
    id text primary key check (id ~ '^[a-z0-9_-]{1,80}$'),
    name text not null check (char_length(btrim(name)) between 1 and 60),
    fields jsonb not null default '[]'::jsonb,
    quantity_field text,
    active boolean not null default true
);
insert into buylist_private.expense_categories(id,name,fields,quantity_field) values
('smoking','Курение','[]',null),
('fuel','Заправки авто','[
  {"key":"fuel","label":"Вид топлива","kind":"choice","required":true,"options":["АИ-92","АИ-95","АИ-100"],"default":"АИ-95"},
  {"key":"station","label":"Заправка","kind":"directory","required":true},
  {"key":"litres","label":"Литры","kind":"decimal","required":true,"unit":"л"}
]'::jsonb,'litres');

alter table buylist_private.smoking_expenses rename to expense_entries;
alter table buylist_private.expense_entries
    add column category_id text not null default 'smoking' references buylist_private.expense_categories(id),
    add column attributes jsonb not null default '{}'::jsonb check (jsonb_typeof(attributes)='object');
create index expense_entries_category_date_idx on buylist_private.expense_entries(category_id,expense_date desc,id desc) where not deleted;
create index expense_entries_category_user_idx on buylist_private.expense_entries(category_id,user_id,expense_date desc,id desc) where not deleted;
alter table buylist_private.smoking_tracking rename to expense_category_access;
alter table buylist_private.expense_category_access
    add column category_id text not null default 'smoking' references buylist_private.expense_categories(id);
alter table buylist_private.expense_category_access drop constraint smoking_tracking_pkey;
alter table buylist_private.expense_category_access add primary key(category_id,user_id);

create table buylist_private.expense_directory (
    id uuid primary key default gen_random_uuid(),
    category_id text not null references buylist_private.expense_categories(id),
    field_key text not null,
    name text not null check (char_length(btrim(name)) between 1 and 120),
    detail text not null default '' check (char_length(detail)<=200),
    name_key text generated always as (lower(btrim(name))) stored,
    detail_key text generated always as (lower(btrim(detail))) stored,
    constraint expense_directory_identity_unique unique(category_id,field_key,name_key,detail_key)
);
alter table buylist_private.expense_categories enable row level security;
alter table buylist_private.expense_directory enable row level security;
revoke all on buylist_private.expense_categories,buylist_private.expense_directory,
    buylist_private.expense_entries,buylist_private.expense_category_access from public,anon,authenticated,service_role;

create function buylist_private.expense_can_write(category text, person uuid)
returns boolean language sql stable set search_path='' as $$
    select exists(select 1 from buylist_private.expense_category_access a
        join buylist_private.expense_categories c on c.id=a.category_id
        join public.profiles p on p.id=a.user_id
        where a.category_id=category and a.user_id=person and a.enabled and c.active and p.active);
$$;

create function buylist_private.expense_can_read(category text, person uuid)
returns boolean language sql stable set search_path='' as $$
    select buylist_private.expense_can_write(category,person) or exists(
        select 1 from buylist_private.expense_entries e where e.category_id=category and e.user_id=person and not e.deleted);
$$;

create function buylist_private.validate_expense_fields(definitions jsonb, quantity_key text)
returns void language plpgsql set search_path='' as $$
declare field jsonb; option jsonb; keys text[]:='{}'; field_key text; field_kind text;
begin
    if jsonb_typeof(definitions) is distinct from 'array' or jsonb_array_length(definitions)>12 or octet_length(definitions::text)>16384
        then raise exception 'Invalid field schema' using errcode='22023'; end if;
    for field in select value from jsonb_array_elements(definitions) loop
        field_key:=field->>'key'; field_kind:=field->>'kind';
        if jsonb_typeof(field) is distinct from 'object' or field_key is null or field_key !~ '^[a-z][a-z0-9_]{0,39}$'
            or field_key=any(keys) or field_kind is null or field_kind not in ('text','choice','directory','decimal')
            or jsonb_typeof(field->'label') is distinct from 'string' or char_length(btrim(field->>'label')) not between 1 and 60
            or jsonb_typeof(field->'required') is distinct from 'boolean'
            or exists(select 1 from jsonb_object_keys(field) k where k not in ('key','kind','label','required','unit','options','default'))
            then raise exception 'Invalid field' using errcode='22023'; end if;
        keys:=array_append(keys,field_key);
        if field ? 'unit' and (field_kind<>'decimal' or jsonb_typeof(field->'unit')<>'string' or char_length(field->>'unit')>20)
            then raise exception 'Invalid unit' using errcode='22023'; end if;
        if field_kind='choice' then
            if jsonb_typeof(field->'options') is distinct from 'array' or jsonb_array_length(field->'options') not between 1 and 50
                then raise exception 'Invalid choices' using errcode='22023'; end if;
            for option in select value from jsonb_array_elements(field->'options') loop
                if jsonb_typeof(option)<>'string' or char_length(btrim(option#>>'{}')) not between 1 and 80
                    then raise exception 'Invalid choice' using errcode='22023'; end if;
            end loop;
            if field ? 'default' and (jsonb_typeof(field->'default')<>'string' or not (field->'options' ? (field->>'default')))
                then raise exception 'Invalid default' using errcode='22023'; end if;
        elsif field ? 'options' or field ? 'default' then
            raise exception 'Choices require choice field' using errcode='22023';
        end if;
    end loop;
    if quantity_key is not null and not exists(select 1 from jsonb_array_elements(definitions) f
        where f->>'key'=quantity_key and f->>'kind'='decimal' and (f->>'required')::boolean)
        then raise exception 'Unit price requires a required decimal field' using errcode='22023'; end if;
end;
$$;

create function buylist_private.validate_expense_attributes(category text, values_json jsonb)
returns void language plpgsql set search_path='' as $$
declare definitions jsonb; field jsonb; field_key text; val text; field_kind text;
begin
    select fields into definitions from buylist_private.expense_categories where id=category;
    if not found or jsonb_typeof(values_json) is distinct from 'object' or octet_length(values_json::text)>16384
        then raise exception 'Invalid expense fields' using errcode='22023'; end if;
    if exists(select 1 from jsonb_object_keys(values_json) k where not exists(
        select 1 from jsonb_array_elements(definitions) f where f->>'key'=k))
        then raise exception 'Unknown expense field' using errcode='22023'; end if;
    for field in select value from jsonb_array_elements(definitions) loop
        field_key:=field->>'key'; field_kind:=field->>'kind'; val:=values_json->>field_key;
        if val is null then
            if (field->>'required')::boolean then raise exception 'Missing field: %',field_key using errcode='22023'; end if;
            continue;
        end if;
        if jsonb_typeof(values_json->field_key)<>'string' or char_length(btrim(val)) not between 1 and 200
            then raise exception 'Invalid field value' using errcode='22023'; end if;
        if field_kind='choice' and not (field->'options' ? val) then
            raise exception 'Invalid choice' using errcode='22023';
        elsif field_kind='decimal' then
            if val !~ '^[0-9]{1,7}(\.[0-9]{1,3})?$' or val::numeric<=0 or val::numeric>1000000
                then raise exception 'Invalid quantity' using errcode='22023'; end if;
        elsif field_kind='directory' and not exists(select 1 from buylist_private.expense_directory d
            where d.id::text=val and d.category_id=category and d.field_key=field->>'key') then
            raise exception 'Invalid directory entry' using errcode='22023';
        end if;
    end loop;
end;
$$;

create function buylist_private.read_expense_config()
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
        'directory',coalesce((select jsonb_agg(jsonb_build_object('id',d.id,'key',d.field_key,'name',d.name,'detail',d.detail)
            order by d.name_key,d.detail_key,d.id) from buylist_private.expense_directory d where d.category_id=c.id),'[]'::jsonb)
        ) order by case c.id when 'smoking' then 0 when 'fuel' then 1 else 2 end,c.name,c.id)
        from buylist_private.expense_categories c where administrator or buylist_private.expense_can_read(c.id,caller)), '[]'::jsonb);
end;
$$;

create function buylist_private.set_expense_access(category text,target uuid,tracking_enabled boolean)
returns boolean language plpgsql security definer set search_path='' as $$
begin
    if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin())
        then raise exception 'Administrator required' using errcode='42501'; end if;
    if target is null or tracking_enabled is null or not exists(select 1 from public.profiles where id=target)
        or not exists(select 1 from buylist_private.expense_categories where id=category)
        then raise exception 'Invalid category or profile' using errcode='22023'; end if;
    insert into buylist_private.expense_category_access(category_id,user_id,enabled) values(category,target,tracking_enabled)
        on conflict(category_id,user_id) do update set enabled=excluded.enabled;
    return true;
end;
$$;

create function buylist_private.create_expense_category(title text,definitions jsonb,quantity_key text default null)
returns text language plpgsql security definer set search_path='' as $$
declare new_id text:=gen_random_uuid()::text;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin())
        then raise exception 'Administrator required' using errcode='42501'; end if;
    if title is null or char_length(btrim(title)) not between 1 and 60 then raise exception 'Invalid category name' using errcode='22023'; end if;
    perform buylist_private.validate_expense_fields(definitions,quantity_key);
    insert into buylist_private.expense_categories(id,name,fields,quantity_field) values(new_id,btrim(title),definitions,quantity_key);
    return new_id;
end;
$$;

create function buylist_private.add_expense_directory(category text,field_key text,title text,description text default '')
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
        returning id into new_id;
    return new_id::text;
end;
$$;

create function buylist_private.save_expense(category text,entry_id uuid,target uuid,spent_on date,amount bigint,
    values_json jsonb,expected_revision bigint default null)
returns boolean language plpgsql security definer set search_path='' as $$
declare caller uuid:=auth.uid(); administrator boolean; previous buylist_private.expense_entries%rowtype;
begin
    if caller is null or not (select buylist_private.enabled()) then raise exception 'Active session required' using errcode='42501'; end if;
    administrator:=(select buylist_private.is_admin());
    if entry_id is null or target is null or spent_on is null or spent_on<date '1900-01-01' or spent_on>current_date+1
        or amount is null or amount not between 1 and 100000000 or (expected_revision is not null and expected_revision<0)
        then raise exception 'Invalid expense' using errcode='22023'; end if;
    if not administrator and target<>caller then raise exception 'Forbidden' using errcode='42501'; end if;
    perform buylist_private.validate_expense_attributes(category,values_json);
    -- Serialize duplicate UUIDs even if the entry has not been inserted yet.
    perform pg_advisory_xact_lock(hashtextextended(entry_id::text,0));
    select * into previous from buylist_private.expense_entries where id=entry_id for update;
    if found then
        if previous.category_id<>category or (not administrator and previous.user_id<>caller)
            then raise exception 'Forbidden' using errcode='42501'; end if;
        if expected_revision is null then
            if previous.user_id=target and previous.expense_date=spent_on and previous.amount_kopecks=amount
                and previous.attributes=values_json and previous.created_by=caller then return true; end if;
            raise exception 'Expense identifier conflict' using errcode='23505';
        end if;
        if previous.deleted then return false; end if;
        if previous.revision<>expected_revision then
            return previous.revision-1=expected_revision and previous.user_id=target and previous.expense_date=spent_on
                and previous.amount_kopecks=amount and previous.attributes=values_json;
        end if;
        if previous.user_id<>target and not buylist_private.expense_can_write(category,target)
            then raise exception 'Tracking disabled' using errcode='42501'; end if;
        update buylist_private.expense_entries set user_id=target,expense_date=spent_on,amount_kopecks=amount,
            attributes=values_json,revision=revision+1 where id=entry_id;
        return true;
    end if;
    if expected_revision is not null then return false; end if;
    perform id from public.profiles where id=target and active for share;
    if not found then raise exception 'Target not active' using errcode='42501'; end if;
    perform user_id from buylist_private.expense_category_access where category_id=category and user_id=target and enabled for share;
    if not found or not buylist_private.expense_can_write(category,target)
        then raise exception 'Tracking disabled' using errcode='42501'; end if;
    insert into buylist_private.expense_entries(id,category_id,user_id,expense_date,amount_kopecks,attributes,created_by)
        values(entry_id,category,target,spent_on,amount,values_json,caller);
    return true;
end;
$$;

create function buylist_private.delete_expense(category text,entry_id uuid,expected_revision bigint)
returns boolean language plpgsql security definer set search_path='' as $$
declare caller uuid:=auth.uid(); previous buylist_private.expense_entries%rowtype;
begin
    if caller is null or not (select buylist_private.enabled()) then raise exception 'Active session required' using errcode='42501'; end if;
    if entry_id is null or expected_revision is null or expected_revision<0 then raise exception 'Invalid expense' using errcode='22023'; end if;
    select * into previous from buylist_private.expense_entries where id=entry_id for update;
    if not found or previous.category_id<>category or (previous.user_id<>caller and not (select buylist_private.is_admin()))
        then raise exception 'Forbidden' using errcode='42501'; end if;
    if previous.deleted then return previous.revision-1=expected_revision; end if;
    if previous.revision<>expected_revision then return false; end if;
    update buylist_private.expense_entries set deleted=true,revision=revision+1 where id=entry_id;
    return true;
end;
$$;

create function buylist_private.read_expenses(category text,from_date date,through_date date,target uuid default null,
    filters jsonb default '{}'::jsonb,before_day date default null,before_id uuid default null)
returns jsonb language plpgsql stable security definer set search_path='' as $$
declare caller uuid:=auth.uid(); administrator boolean; quantity_key text; result jsonb;
begin
    if caller is null or not (select buylist_private.enabled()) then raise exception 'Active session required' using errcode='42501'; end if;
    administrator:=(select buylist_private.is_admin());
    if not administrator and target is not null and target<>caller then raise exception 'Forbidden' using errcode='42501'; end if;
    if through_date is null or through_date>current_date+1 or through_date<date '1900-01-01'
        or (from_date is not null and (from_date<date '1900-01-01' or from_date>through_date))
        or ((before_day is null)<>(before_id is null)) or jsonb_typeof(filters) is distinct from 'object'
        or octet_length(filters::text)>4096 then raise exception 'Invalid expense filter' using errcode='22023'; end if;
    select quantity_field into quantity_key from buylist_private.expense_categories where id=category;
    if not found then raise exception 'Unknown category' using errcode='22023'; end if;
    with filtered as materialized (
        select e.id,e.user_id,e.expense_date,e.amount_kopecks,e.revision,e.attributes,
            case when quantity_key is not null then (e.attributes->>quantity_key)::numeric else null end as quantity
        from buylist_private.expense_entries e
        where e.category_id=category and not e.deleted and (administrator or e.user_id=caller)
            and (target is null or e.user_id=target) and (from_date is null or e.expense_date>=from_date)
            and e.expense_date<=through_date and e.attributes @> filters
    ), page as (
        select * from filtered where before_day is null or (expense_date,id)<(before_day,before_id)
        order by expense_date desc,id desc limit 101
    ), daily as (
        select expense_date,round(sum(amount_kopecks)/nullif(sum(quantity),0))::bigint as price
        from filtered where quantity>0 group by expense_date order by expense_date desc limit 90
    )
    select jsonb_build_object(
        'total_kopecks',coalesce((select sum(amount_kopecks) from filtered),0),
        'count',(select count(*) from filtered),'has_more',(select count(*)>100 from page),
        'quantity',(select sum(quantity) from filtered),
        'average_price',(select round(sum(amount_kopecks)/nullif(sum(quantity),0))::bigint from filtered where quantity>0),
        'series',coalesce((select jsonb_agg(to_jsonb(d) order by d.expense_date) from daily d),'[]'::jsonb),
        'entries',coalesce((select jsonb_agg(to_jsonb(p) order by p.expense_date desc,p.id desc)
            from (select * from page order by expense_date desc,id desc limit 100) p),'[]'::jsonb))
        into result;
    return result;
end;
$$;

-- Legacy RPCs operate only on smoking. They cannot see or change fuel entries.
create or replace function buylist_private.read_smoking_access()
returns jsonb language sql stable security definer set search_path='' as $$
    select coalesce((select c->'users' from jsonb_array_elements(buylist_private.read_expense_config()) c
        where c->>'id'='smoking'),jsonb_build_array(jsonb_build_object('user_id',auth.uid(),'enabled',false,'active',true,'has_history',false)));
$$;
create or replace function buylist_private.set_smoking_tracking(target uuid,tracking_enabled boolean)
returns boolean language sql security definer set search_path='' as $$
    select buylist_private.set_expense_access('smoking',target,tracking_enabled);
$$;
create or replace function buylist_private.add_smoking_expense(entry_id uuid,target uuid,spent_on date,amount bigint)
returns boolean language sql security definer set search_path='' as $$
    select buylist_private.save_expense('smoking',entry_id,target,spent_on,amount,'{}',null);
$$;
create or replace function buylist_private.update_smoking_expense(entry_id uuid,expected_revision bigint,target uuid,spent_on date,amount bigint)
returns boolean language sql security definer set search_path='' as $$
    select buylist_private.save_expense('smoking',entry_id,target,spent_on,amount,'{}',expected_revision);
$$;
create or replace function buylist_private.delete_smoking_expense(entry_id uuid,expected_revision bigint)
returns boolean language sql security definer set search_path='' as $$
    select buylist_private.delete_expense('smoking',entry_id,expected_revision);
$$;
create or replace function buylist_private.read_smoking_expenses(from_date date,through_date date,target uuid default null,
    before_day date default null,before_id uuid default null)
returns jsonb language sql stable security definer set search_path='' as $$
    select buylist_private.read_expenses('smoking',from_date,through_date,target,'{}',before_day,before_id);
$$;

-- No direct table or helper access; checked RPCs are the only interface.
revoke all on function buylist_private.read_expense_config() from public,anon,authenticated,service_role;
grant execute on function buylist_private.read_expense_config() to authenticated;
create function public.read_expense_config()
returns jsonb language sql stable security invoker set search_path='' as $$
    select buylist_private.read_expense_config();
$$;
revoke all on function public.read_expense_config() from public,anon,authenticated,service_role;
grant execute on function public.read_expense_config() to authenticated;
revoke all on function buylist_private.set_expense_access(text,uuid,boolean) from public,anon,authenticated,service_role;
grant execute on function buylist_private.set_expense_access(text,uuid,boolean) to authenticated;
create function public.set_expense_access(category text,target uuid,tracking_enabled boolean)
returns boolean language sql  security invoker set search_path='' as $$
    select buylist_private.set_expense_access(category,target,tracking_enabled);
$$;
revoke all on function public.set_expense_access(text,uuid,boolean) from public,anon,authenticated,service_role;
grant execute on function public.set_expense_access(text,uuid,boolean) to authenticated;
revoke all on function buylist_private.create_expense_category(text,jsonb,text) from public,anon,authenticated,service_role;
grant execute on function buylist_private.create_expense_category(text,jsonb,text) to authenticated;
create function public.create_expense_category(title text,definitions jsonb,quantity_key text default null)
returns text language sql  security invoker set search_path='' as $$
    select buylist_private.create_expense_category(title,definitions,quantity_key);
$$;
revoke all on function public.create_expense_category(text,jsonb,text) from public,anon,authenticated,service_role;
grant execute on function public.create_expense_category(text,jsonb,text) to authenticated;
revoke all on function buylist_private.add_expense_directory(text,text,text,text) from public,anon,authenticated,service_role;
grant execute on function buylist_private.add_expense_directory(text,text,text,text) to authenticated;
create function public.add_expense_directory(category text,field_key text,title text,description text default '')
returns text language sql  security invoker set search_path='' as $$
    select buylist_private.add_expense_directory(category,field_key,title,description);
$$;
revoke all on function public.add_expense_directory(text,text,text,text) from public,anon,authenticated,service_role;
grant execute on function public.add_expense_directory(text,text,text,text) to authenticated;
revoke all on function buylist_private.save_expense(text,uuid,uuid,date,bigint,jsonb,bigint) from public,anon,authenticated,service_role;
grant execute on function buylist_private.save_expense(text,uuid,uuid,date,bigint,jsonb,bigint) to authenticated;
create function public.save_expense(category text,entry_id uuid,target uuid,spent_on date,amount bigint,values_json jsonb,expected_revision bigint default null)
returns boolean language sql  security invoker set search_path='' as $$
    select buylist_private.save_expense(category,entry_id,target,spent_on,amount,values_json,expected_revision);
$$;
revoke all on function public.save_expense(text,uuid,uuid,date,bigint,jsonb,bigint) from public,anon,authenticated,service_role;
grant execute on function public.save_expense(text,uuid,uuid,date,bigint,jsonb,bigint) to authenticated;
revoke all on function buylist_private.delete_expense(text,uuid,bigint) from public,anon,authenticated,service_role;
grant execute on function buylist_private.delete_expense(text,uuid,bigint) to authenticated;
create function public.delete_expense(category text,entry_id uuid,expected_revision bigint)
returns boolean language sql  security invoker set search_path='' as $$
    select buylist_private.delete_expense(category,entry_id,expected_revision);
$$;
revoke all on function public.delete_expense(text,uuid,bigint) from public,anon,authenticated,service_role;
grant execute on function public.delete_expense(text,uuid,bigint) to authenticated;
revoke all on function buylist_private.read_expenses(text,date,date,uuid,jsonb,date,uuid) from public,anon,authenticated,service_role;
grant execute on function buylist_private.read_expenses(text,date,date,uuid,jsonb,date,uuid) to authenticated;
create function public.read_expenses(category text,from_date date,through_date date,target uuid default null,filters jsonb default '{}'::jsonb,before_day date default null,before_id uuid default null)
returns jsonb language sql stable security invoker set search_path='' as $$
    select buylist_private.read_expenses(category,from_date,through_date,target,filters,before_day,before_id);
$$;
revoke all on function public.read_expenses(text,date,date,uuid,jsonb,date,uuid) from public,anon,authenticated,service_role;
grant execute on function public.read_expenses(text,date,date,uuid,jsonb,date,uuid) to authenticated;
revoke all on function buylist_private.expense_can_write(text,uuid),buylist_private.expense_can_read(text,uuid),
    buylist_private.validate_expense_fields(jsonb,text),buylist_private.validate_expense_attributes(text,jsonb)
    from public,anon,authenticated,service_role;
