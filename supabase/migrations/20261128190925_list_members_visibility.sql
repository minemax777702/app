alter table public.shopping_lists add column if not exists members_visibility text not null default 'all_members' check (members_visibility in ('all_members','admin_only'));
grant insert(members_visibility), update(members_visibility) on public.shopping_lists to authenticated;
create or replace function buylist_private.guard_members_visibility() returns trigger language plpgsql set search_path = '' as $$
begin
  if (select auth.uid()) is not null then
    if tg_op = 'INSERT' then
      if new.members_visibility = 'admin_only' and not (coalesce(buylist_private.group_owner(new.group_id),false) or buylist_private.is_admin()) then raise exception 'Not allowed to change participant visibility'; end if;
    elsif new.members_visibility is distinct from old.members_visibility then
      if not (coalesce(buylist_private.group_owner(old.group_id),false) or buylist_private.is_admin()) then raise exception 'Not allowed to change participant visibility'; end if;
    end if;
  end if;
  return new;
end;
$$;
revoke all on function buylist_private.guard_members_visibility() from public, anon, authenticated;
drop trigger if exists guard_members_visibility on public.shopping_lists;
create trigger guard_members_visibility before insert or update of members_visibility on public.shopping_lists for each row execute function buylist_private.guard_members_visibility();
create or replace function buylist_private.group_roster_visible(g uuid) returns boolean language sql stable security definer set search_path = '' as $$
 select buylist_private.group_access(g) and exists (select 1 from public.shopping_lists l where l.group_id=g and not l.archived and l.members_visibility='all_members');
$$;
revoke all on function buylist_private.group_roster_visible(uuid) from public, anon, authenticated;
grant execute on function buylist_private.group_roster_visible(uuid) to authenticated;
alter policy members_read on public.group_members using (buylist_private.enabled() and (user_id=(select auth.uid()) or buylist_private.group_owner(group_id) or buylist_private.is_admin() or buylist_private.group_roster_visible(group_id)));
