-- Edit history with optimistic revisions. A deletion keeps the operation UUID,
-- preventing retries from older clients from resurrecting an expense.
alter table buylist_private.smoking_expenses
    add column revision bigint not null default 0 check (revision>=0),
    add column deleted boolean not null default false;

create or replace function buylist_private.read_smoking_access()
returns jsonb language plpgsql stable security definer set search_path='' as $$
declare caller uuid := auth.uid(); administrator boolean;
begin
    if caller is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    administrator := (select buylist_private.is_admin());
    return coalesce((
        select jsonb_agg(jsonb_build_object('user_id',p.id,'enabled',coalesce(t.enabled,false),
            'active',p.active,'has_history',exists(select 1 from buylist_private.smoking_expenses e where e.user_id=p.id and not e.deleted))
            order by p.id)
        from public.profiles p left join buylist_private.smoking_tracking t on t.user_id=p.id
        where administrator or p.id=caller
    ),'[]'::jsonb);
end;
$$;

create or replace function buylist_private.read_smoking_expenses(from_date date, through_date date,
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
        select e.id,e.user_id,e.expense_date,e.amount_kopecks,e.revision
        from buylist_private.smoking_expenses e
        where not e.deleted and (administrator or e.user_id=caller) and (target is null or e.user_id=target)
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


create function buylist_private.update_smoking_expense(entry_id uuid,expected_revision bigint,
    target uuid,spent_on date,amount bigint)
returns boolean language plpgsql security definer set search_path='' as $$
declare caller uuid:=auth.uid(); administrator boolean; previous buylist_private.smoking_expenses%rowtype;
begin
    if caller is null or not (select buylist_private.enabled()) then raise exception 'Active session required' using errcode='42501'; end if;
    administrator:=(select buylist_private.is_admin());
    if entry_id is null or expected_revision is null or expected_revision<0 or target is null or spent_on is null
        or spent_on<date '1900-01-01' or spent_on>current_date+1 or amount is null or amount not between 1 and 100000000
        then raise exception 'Invalid expense' using errcode='22023'; end if;
    select * into previous from buylist_private.smoking_expenses where id=entry_id for update;
    if not found or (not administrator and (previous.user_id<>caller or target<>caller))
        then raise exception 'Forbidden' using errcode='42501'; end if;
    if previous.deleted then return false; end if;
    if previous.revision<>expected_revision then
        return previous.revision-1=expected_revision and previous.user_id=target
            and previous.expense_date=spent_on and previous.amount_kopecks=amount;
    end if;
    if previous.user_id<>target then
        perform id from public.profiles where id=target and active for share;
        if not found then raise exception 'Target not active' using errcode='42501'; end if;
        perform user_id from buylist_private.smoking_tracking where user_id=target and enabled for share;
        if not found then raise exception 'Tracking disabled' using errcode='42501'; end if;
    end if;
    update buylist_private.smoking_expenses set user_id=target,expense_date=spent_on,amount_kopecks=amount,
        revision=revision+1 where id=entry_id;
    return true;
end;
$$;
create function buylist_private.delete_smoking_expense(entry_id uuid,expected_revision bigint)
returns boolean language plpgsql security definer set search_path='' as $$
declare caller uuid:=auth.uid(); previous buylist_private.smoking_expenses%rowtype;
begin
    if caller is null or not (select buylist_private.enabled()) then raise exception 'Active session required' using errcode='42501'; end if;
    if entry_id is null or expected_revision is null or expected_revision<0 then raise exception 'Invalid expense' using errcode='22023'; end if;
    select * into previous from buylist_private.smoking_expenses where id=entry_id for update;
    if not found or (previous.user_id<>caller and not (select buylist_private.is_admin()))
        then raise exception 'Forbidden' using errcode='42501'; end if;
    if previous.deleted then return previous.revision-1=expected_revision; end if;
    if previous.revision<>expected_revision then return false; end if;
    update buylist_private.smoking_expenses set deleted=true,revision=revision+1 where id=entry_id;
    return true;
end;
$$;
revoke all on function buylist_private.update_smoking_expense(uuid,bigint,uuid,date,bigint),
    buylist_private.delete_smoking_expense(uuid,bigint) from public,anon,authenticated,service_role;
grant execute on function buylist_private.update_smoking_expense(uuid,bigint,uuid,date,bigint),
    buylist_private.delete_smoking_expense(uuid,bigint) to authenticated;
create function public.update_smoking_expense(entry_id uuid,expected_revision bigint,target uuid,spent_on date,amount bigint)
returns boolean language sql security invoker set search_path='' as $$
    select buylist_private.update_smoking_expense(entry_id,expected_revision,target,spent_on,amount);
$$;
create function public.delete_smoking_expense(entry_id uuid,expected_revision bigint)
returns boolean language sql security invoker set search_path='' as $$
    select buylist_private.delete_smoking_expense(entry_id,expected_revision);
$$;
revoke all on function public.update_smoking_expense(uuid,bigint,uuid,date,bigint),
    public.delete_smoking_expense(uuid,bigint) from public,anon,authenticated,service_role;
grant execute on function public.update_smoking_expense(uuid,bigint,uuid,date,bigint),
    public.delete_smoking_expense(uuid,bigint) to authenticated;
