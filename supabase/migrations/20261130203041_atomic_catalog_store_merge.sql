-- Atomic administrative catalog update and seller-alias transfer.
-- Catalog payload uses the existing versioned binary format; the client builds
-- the merge plan and the server protects against concurrent revision changes.
create function public.merge_catalog_stores(
    expected_revision bigint, merged_payload text, source_store uuid,
    target_store uuid, source_alias text
) returns boolean language plpgsql security invoker set search_path = '' as $$
begin
    if not (select buylist_private.is_admin()) or not (select buylist_private.enabled()) then
        raise exception 'Administrator required' using errcode = '42501';
    end if;
    if source_store = target_store or source_alias is null
       or char_length(source_alias) not between 1 and 200 then
        raise exception 'Invalid store merge' using errcode = '22023';
    end if;
    update public.shared_catalog set revision = expected_revision + 1, payload = merged_payload
      where id = 1 and revision = expected_revision;
    if not found then return false; end if;
    update public.store_aliases set store_id = target_store
      where store_id = source_store and not deleted;
    insert into public.store_aliases(alias_key, store_id) values (source_alias, target_store)
      on conflict (alias_key) do nothing;
    return true;
end;
$$;
revoke all on function public.merge_catalog_stores(bigint,text,uuid,uuid,text) from public, anon, authenticated;
grant execute on function public.merge_catalog_stores(bigint,text,uuid,uuid,text) to authenticated;
