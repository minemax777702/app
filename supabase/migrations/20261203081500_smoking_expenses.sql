-- Separate account-scoped expense ledger. No changes to shopping lists, receipts,
-- catalogue prices, profile visibility, or the Room database.
create table buylist_private.smoking_tracking (
    user_id uuid primary key references public.profiles(id) on delete cascade,
    enabled boolean not null default false
);
create table buylist_private.smoking_expenses (
    id uuid primary key,
    user_id uuid not null references public.profiles(id) on delete cascade,
    expense_date date not null check (expense_date >= date '1900-01-01'),
    amount_kopecks bigint not null check (amount_kopecks between 1 and 100000000),
    created_by uuid references public.profiles(id) on delete set null,
    created_at timestamptz not null default now()
);
create index smoking_expenses_user_date_idx on buylist_private.smoking_expenses(user_id,expense_date desc,id desc);
create index smoking_expenses_date_idx on buylist_private.smoking_expenses(expense_date desc,id desc);
alter table buylist_private.smoking_tracking enable row level security;
alter table buylist_private.smoking_expenses enable row level security;
revoke all on buylist_private.smoking_tracking,buylist_private.smoking_expenses from public,anon,authenticated,service_role;

create function buylist_private.read_smoking_access()
returns jsonb language plpgsql stable security definer set search_path='' as $$
declare caller uuid := auth.uid(); administrator boolean;
begin
    if caller is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    administrator := (select buylist_private.is_admin());
    return coalesce((
        select jsonb_agg(jsonb_build_object('user_id',p.id,'enabled',coalesce(t.enabled,false),
            'active',p.active,'has_history',exists(select 1 from buylist_private.smoking_expenses e where e.user_id=p.id))
            order by p.id)
        from public.profiles p left join buylist_private.smoking_tracking t on t.user_id=p.id
        where administrator or p.id=caller
    ),'[]'::jsonb);
end;
$$;

create function buylist_private.set_smoking_tracking(target uuid, tracking_enabled boolean)
returns boolean language plpgsql security definer set search_path='' as $$
begin
    if auth.uid() is null or not (select buylist_private.is_admin()) then
        raise exception 'Administrator required' using errcode='42501';
    end if;
    if target is null or tracking_enabled is null or not exists(select 1 from public.profiles where id=target) then
        raise exception 'Invalid profile or setting' using errcode='22023';
    end if;
    insert into buylist_private.smoking_tracking(user_id,enabled) values(target,tracking_enabled)
    on conflict(user_id) do update set enabled=excluded.enabled;
    return true;
end;
$$;

create function buylist_private.add_smoking_expense(entry_id uuid,target uuid,spent_on date,amount bigint)
returns boolean language plpgsql security definer set search_path='' as $$
declare caller uuid := auth.uid(); previous buylist_private.smoking_expenses%rowtype;
begin
    if caller is null or not (select buylist_private.enabled()) or
       (target is distinct from caller and not (select buylist_private.is_admin())) then
        raise exception 'Forbidden' using errcode='42501';
    end if;
    if entry_id is null or target is null or spent_on is null or
        spent_on < date '1900-01-01' or spent_on > current_date+1 or
        amount is null or amount not between 1 and 100000000 then
        raise exception 'Invalid expense' using errcode='22023';
    end if;
    -- The profile and setting locks serialize adding with blocking/disable.
    perform id from public.profiles where id=target and active for share;
    if not found then raise exception 'Target not active' using errcode='42501'; end if;
    select * into previous from buylist_private.smoking_expenses where id=entry_id;
    if found then
        if previous.user_id=target and previous.expense_date=spent_on and previous.amount_kopecks=amount and previous.created_by=caller
            then return true; end if;
        raise exception 'Expense identifier conflict' using errcode='23505';
    end if;
    perform user_id from buylist_private.smoking_tracking where user_id=target and enabled for share;
    if not found then raise exception 'Tracking disabled' using errcode='42501'; end if;
    insert into buylist_private.smoking_expenses(id,user_id,expense_date,amount_kopecks,created_by)
        values(entry_id,target,spent_on,amount,caller) on conflict(id) do nothing;
    if not exists(select 1 from buylist_private.smoking_expenses e where e.id=entry_id and e.user_id=target
        and e.expense_date=spent_on and e.amount_kopecks=amount and e.created_by=caller) then
        raise exception 'Expense identifier conflict' using errcode='23505';
    end if;
    return true;
end;
$$;

create function buylist_private.read_smoking_expenses(from_date date, through_date date,
    target uuid default null, before_day date default null, before_id uuid default null)
returns jsonb language plpgsql stable security definer set search_path='' as $$
declare caller uuid := auth.uid(); administrator boolean; result jsonb;
begin
    if caller is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    administrator := (select buylist_private.is_admin());
    if not administrator and target is distinct from caller and target is not null then
        raise exception 'Forbidden' using errcode='42501';
    end if;
    if through_date is null or through_date > current_date+1 or through_date < date '1900-01-01'
        or (from_date is not null and (from_date < date '1900-01-01' or from_date > through_date))
        or ((before_day is null) <> (before_id is null)) then
        raise exception 'Invalid expense period or cursor' using errcode='22023';
    end if;
    with filtered as materialized (
        select e.id,e.user_id,e.expense_date,e.amount_kopecks
        from buylist_private.smoking_expenses e
        where (administrator or e.user_id=caller) and (target is null or e.user_id=target)
          and (from_date is null or e.expense_date>=from_date) and e.expense_date<=through_date
    ), page as (
        select * from filtered
        where before_day is null or (expense_date,id)<(before_day,before_id)
        order by expense_date desc,id desc limit 101
    )
    select jsonb_build_object('total_kopecks',coalesce((select sum(amount_kopecks) from filtered),0),
        'count',(select count(*) from filtered),'has_more',(select count(*)>100 from page),
        'entries',coalesce((select jsonb_agg(to_jsonb(p) order by p.expense_date desc,p.id desc)
            from (select * from page order by expense_date desc,id desc limit 100) p),'[]'::jsonb))
        into result;
    return result;
end;
$$;

-- Public invoker wrappers follow the existing project's checked private RPC convention.
revoke all on function buylist_private.read_smoking_access(),
    buylist_private.set_smoking_tracking(uuid,boolean),
    buylist_private.add_smoking_expense(uuid,uuid,date,bigint),
    buylist_private.read_smoking_expenses(date,date,uuid,date,uuid)
    from public,anon,authenticated,service_role;
grant execute on function buylist_private.read_smoking_access(),
    buylist_private.set_smoking_tracking(uuid,boolean),
    buylist_private.add_smoking_expense(uuid,uuid,date,bigint),
    buylist_private.read_smoking_expenses(date,date,uuid,date,uuid) to authenticated;

create function public.read_smoking_access() returns jsonb language sql stable security invoker set search_path='' as $$
    select buylist_private.read_smoking_access();
$$;
create function public.set_smoking_tracking(target uuid,tracking_enabled boolean)
returns boolean language sql security invoker set search_path='' as $$
    select buylist_private.set_smoking_tracking(target,tracking_enabled);
$$;
create function public.add_smoking_expense(entry_id uuid,target uuid,spent_on date,amount bigint)
returns boolean language sql security invoker set search_path='' as $$
    select buylist_private.add_smoking_expense(entry_id,target,spent_on,amount);
$$;
create function public.read_smoking_expenses(from_date date,through_date date,target uuid default null,
    before_day date default null,before_id uuid default null)
returns jsonb language sql stable security invoker set search_path='' as $$
    select buylist_private.read_smoking_expenses(from_date,through_date,target,before_day,before_id);
$$;
revoke all on function public.read_smoking_access(),
    public.set_smoking_tracking(uuid,boolean),
    public.add_smoking_expense(uuid,uuid,date,bigint),
    public.read_smoking_expenses(date,date,uuid,date,uuid)
    from public,anon,authenticated,service_role;
grant execute on function public.read_smoking_access(),
    public.set_smoking_tracking(uuid,boolean),
    public.add_smoking_expense(uuid,uuid,date,bigint),
    public.read_smoking_expenses(date,date,uuid,date,uuid) to authenticated;
