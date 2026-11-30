-- Global catalog only. Shopping lists, receipt data and account settings remain private.
create table public.shared_catalog (
    id integer primary key check (id = 1),
    revision bigint not null default 0 check (revision >= 0),
    payload text not null default '' check (octet_length(payload) <= 8388608)
);
insert into public.shared_catalog (id) values (1);
alter table public.shared_catalog enable row level security;
revoke all on table public.shared_catalog from public, anon, authenticated;
grant select on table public.shared_catalog to authenticated;
grant update (revision, payload) on table public.shared_catalog to authenticated;
create policy shared_catalog_read on public.shared_catalog
    for select to authenticated using ((select buylist_private.enabled()));
create policy shared_catalog_write on public.shared_catalog
    for update to authenticated using ((select buylist_private.enabled()))
    with check ((select buylist_private.enabled()));
create function buylist_private.guard_shared_catalog_revision()
returns trigger language plpgsql set search_path = '' as $$
begin
    if new.revision <> old.revision + 1 then
        raise exception 'Shared catalog revision must advance by one' using errcode = '23514';
    end if;
    return new;
end;
$$;
revoke all on function buylist_private.guard_shared_catalog_revision() from public, anon, authenticated;
create trigger guard_shared_catalog_revision before update on public.shared_catalog
    for each row execute function buylist_private.guard_shared_catalog_revision();
alter publication supabase_realtime add table public.shared_catalog;
