begin;
alter table public.shopping_lists add column is_primary boolean not null default false;
-- Preserve the original list ID, including a previously archived default list.
do $$
begin
  if exists (
    select 1 from public.profiles p
    join public.shopping_lists l on l.owner_id=p.id and l.group_id is null
    group by p.id
    having count(*) > 1 and count(*) filter (where l.name='Личный список') <> 1
  ) then raise exception 'Ambiguous primary personal list; identify it before migration'; end if;
end $$;
with candidates as (
  select distinct on (owner_id) id from public.shopping_lists
  where owner_id is not null and group_id is null
  order by owner_id, (name='Личный список') desc, id
)
update public.shopping_lists l set is_primary=true, archived=false from candidates c where l.id=c.id;
insert into public.shopping_lists(owner_id,name,is_primary)
select p.id,'Личный список',true from public.profiles p
where not exists(select 1 from public.shopping_lists l where l.owner_id=p.id and l.is_primary);
alter table public.shopping_lists add constraint primary_personal_list_valid check (not is_primary or (owner_id is not null and group_id is null and not archived));
create unique index shopping_lists_one_primary on public.shopping_lists(owner_id) where is_primary;
create or replace function buylist_private.register_profile() returns trigger language plpgsql security definer set search_path='' as $$
begin
  insert into public.profiles(id,display_name)
    values(new.id,coalesce(nullif(left(trim(new.raw_user_meta_data->>'display_name'),50),''),'Пользователь'));
  insert into public.shopping_lists(owner_id,name,is_primary) values(new.id,'Личный список',true);
  return new;
end $$;
create function buylist_private.guard_primary_list() returns trigger language plpgsql set search_path='' as $$
begin
  if old.is_primary then
    if tg_op='DELETE' then raise exception 'Primary personal list cannot be deleted'; end if;
    if not new.is_primary or new.archived or new.owner_id is distinct from old.owner_id or new.group_id is distinct from old.group_id or new.id is distinct from old.id then
      raise exception 'Primary personal list cannot be removed or reassigned';
    end if;
  end if;
  if tg_op='DELETE' then return old; end if;
  return new;
end $$;
create trigger guard_primary_list before update or delete on public.shopping_lists for each row execute function buylist_private.guard_primary_list();
create function buylist_private.guard_live_list_group() returns trigger language plpgsql security definer set search_path='' as $$
declare needs_check boolean;
begin
  needs_check := tg_op='INSERT';
  if tg_op='UPDATE' then needs_check := new.group_id is distinct from old.group_id or old.archived; end if;
  if new.group_id is not null and not new.archived and needs_check then
    perform 1 from public.groups where id=new.group_id and not archived for share;
    if not found then raise exception 'Group is archived or missing'; end if;
  end if;
  return new;
end $$;
create trigger guard_live_list_group before insert or update on public.shopping_lists for each row execute function buylist_private.guard_live_list_group();
create function buylist_private.archive_group_lists() returns trigger language plpgsql security definer set search_path='' as $$
begin
  update public.shopping_lists set archived=true where group_id=new.id and not archived;
  return new;
end $$;
create trigger archive_group_lists after update of archived on public.groups for each row when (new.archived and not old.archived) execute function buylist_private.archive_group_lists();
update public.shopping_lists l set archived=true from public.groups g where l.group_id=g.id and g.archived and not l.archived;
revoke all on function buylist_private.guard_primary_list(),buylist_private.guard_live_list_group(),buylist_private.archive_group_lists() from public,anon,authenticated;
commit;
