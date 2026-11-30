-- Global seller-name mappings are separate from receipts and the legacy catalog snapshot.
-- Only active authenticated users can read or propose mappings. Existing mappings can
-- be corrected or disabled only by an administrator. No receipt content is stored.
create table public.store_aliases (
    alias_key text primary key check (char_length(alias_key) between 1 and 200 and alias_key = btrim(alias_key)),
    store_id uuid not null,
    deleted boolean not null default false,
    updated_at timestamptz not null default now()
);
alter table public.store_aliases enable row level security;
revoke all on table public.store_aliases from public, anon, authenticated;
grant select on table public.store_aliases to authenticated;
grant insert (alias_key, store_id) on table public.store_aliases to authenticated;
grant update (store_id, deleted) on table public.store_aliases to authenticated;
create policy store_aliases_read on public.store_aliases
    for select to authenticated using ((select buylist_private.enabled()));
create policy store_aliases_add on public.store_aliases
    for insert to authenticated with check ((select buylist_private.enabled()) and not deleted);
create policy store_aliases_admin_edit on public.store_aliases
    for update to authenticated using ((select buylist_private.is_admin()))
    with check ((select buylist_private.is_admin()));
create function buylist_private.touch_store_alias()
returns trigger language plpgsql set search_path = '' as $$
begin
    new.updated_at = now();
    return new;
end;
$$;
revoke all on function buylist_private.touch_store_alias() from public, anon, authenticated;
create trigger touch_store_alias before update on public.store_aliases
    for each row execute function buylist_private.touch_store_alias();
