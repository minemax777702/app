create or replace function buylist_private.session_valid() returns boolean language sql stable security definer set search_path='' as $$
 select exists(select 1 from auth.sessions s where s.user_id=(select auth.uid()) and s.id::text=(select auth.jwt()->>'session_id'));
$$;
revoke all on function buylist_private.session_valid() from public,anon,authenticated;
grant execute on function buylist_private.session_valid() to authenticated;
create or replace function buylist_private.enabled() returns boolean language sql stable security definer set search_path='' as $$
 select buylist_private.session_valid() and exists(select 1 from public.profiles p where p.id=(select auth.uid()) and p.active);
$$;
create or replace function buylist_private.is_admin() returns boolean language sql stable security definer set search_path='' as $$
 select buylist_private.enabled() and exists(select 1 from public.profiles p where p.id=(select auth.uid()) and p.role='admin');
$$;
create or replace function buylist_private.revoke_sessions(target uuid, keep_current boolean) returns integer language plpgsql security definer set search_path='' as $$
declare affected integer;
begin
 if not buylist_private.enabled() or target is null or
 not ((target=(select auth.uid()) and keep_current is true) or (target<>(select auth.uid()) and keep_current is false and buylist_private.is_admin())) then
 raise exception 'Forbidden' using errcode='42501';
 end if;
 delete from auth.sessions s where s.user_id=target and
 (not keep_current or s.id::text<>(select auth.jwt()->>'session_id'));
 get diagnostics affected=row_count;
 return affected;
end;
$$;
revoke all on function buylist_private.revoke_sessions(uuid,boolean) from public,anon,authenticated;
grant execute on function buylist_private.revoke_sessions(uuid,boolean) to authenticated;
create or replace function public.buylist_session_valid() returns boolean language sql stable security invoker set search_path='' as $$
 select buylist_private.session_valid();
$$;
create or replace function public.buylist_revoke_sessions(target uuid, keep_current boolean) returns integer language sql security invoker set search_path='' as $$
 select buylist_private.revoke_sessions(target,keep_current);
$$;
revoke all on function public.buylist_session_valid(),public.buylist_revoke_sessions(uuid,boolean) from public,anon,authenticated;
grant execute on function public.buylist_session_valid(),public.buylist_revoke_sessions(uuid,boolean) to authenticated;
