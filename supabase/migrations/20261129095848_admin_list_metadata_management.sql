-- Admin manages list metadata, not private purchase contents.
alter policy lists_read on public.shopping_lists using (
  buylist_private.enabled() and (owner_id=(select auth.uid()) or buylist_private.group_access(group_id) or buylist_private.is_admin()));
alter policy lists_add on public.shopping_lists with check (
  buylist_private.enabled() and (owner_id=(select auth.uid()) or buylist_private.group_access(group_id) or (group_id is not null and buylist_private.is_admin())));
alter policy lists_edit on public.shopping_lists
  using (buylist_private.enabled() and (owner_id=(select auth.uid()) or buylist_private.group_access(group_id) or buylist_private.is_admin()))
  with check (buylist_private.enabled() and (owner_id=(select auth.uid()) or buylist_private.group_access(group_id) or buylist_private.is_admin()));
