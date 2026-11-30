create table public.receipt_api_config (
    id boolean primary key default true check (id),
    token text not null check (length(token) between 1 and 1024),
    updated_at timestamptz not null default now(),
    updated_by uuid references auth.users(id) on delete set null
);
alter table public.receipt_api_config enable row level security;
revoke all on table public.receipt_api_config from public, anon, authenticated;
grant select, insert, update, delete on table public.receipt_api_config to service_role;
create table public.receipt_api_usage (
    user_id uuid primary key references auth.users(id) on delete cascade,
    window_start timestamptz not null,
    requests integer not null check (requests > 0)
);
alter table public.receipt_api_usage enable row level security;
revoke all on table public.receipt_api_usage from public, anon, authenticated;
grant select, insert, update, delete on table public.receipt_api_usage to service_role;
create function public.receipt_api_take_request(p_user uuid) returns boolean
language sql security invoker set search_path = '' as $$
  with consumed as (
    insert into public.receipt_api_usage(user_id, window_start, requests)
    values (p_user, now(), 1)
    on conflict (user_id) do update
      set window_start = case when public.receipt_api_usage.window_start <= now() - interval '1 minute' then now() else public.receipt_api_usage.window_start end,
          requests = case when public.receipt_api_usage.window_start <= now() - interval '1 minute' then 1 else public.receipt_api_usage.requests + 1 end
      where public.receipt_api_usage.window_start <= now() - interval '1 minute' or public.receipt_api_usage.requests < 10
    returning requests
  ) select exists (select 1 from consumed);
$$;
revoke all on function public.receipt_api_take_request(uuid) from public, anon, authenticated;
grant execute on function public.receipt_api_take_request(uuid) to service_role;
