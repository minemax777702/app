-- Keep a Lenta article as the surviving identity of an explicitly confirmed
-- cross-chain merge. Source IDs remain reserved in the protected ledger.
-- Existing grants, RLS, administrator checks, revision locking and conflict
-- checks are unchanged. No catalog rows or archived purchases are modified here.
do $$
declare constraint_row record;
begin
    for constraint_row in
        select conname, pg_get_constraintdef(oid) as definition
        from pg_constraint where conrelid='public.catalog_redirects'::regclass and contype='c'
    loop
        if constraint_row.definition like '%target_key%' and
           (constraint_row.definition like '%split_part%' or constraint_row.definition like '%~%') then
            execute format('alter table public.catalog_redirects drop constraint %I', constraint_row.conname);
        end if;
    end loop;
end;
$$;
alter table public.catalog_redirects add constraint catalog_redirect_target_v2_check
    check (target_key ~ '^(custom|store|lenta):[^>[:space:]]{1,160}$');
alter table public.catalog_redirects add constraint catalog_redirect_pair_v2_check
    check (source_key <> target_key and
        ((source_key like 'custom:%' and (target_key like 'custom:%' or target_key ~ '^lenta:[0-9]+$'))
        or (source_key like 'store:%' and target_key like 'store:%')));

create or replace function buylist_private.merge_catalog_rows_v2(
  expected_revision bigint,changes jsonb,wire_meta jsonb,
  p_source_key text,p_target_key text,p_source_alias text default null
) returns boolean language plpgsql security definer set search_path = '' as $$
declare source_store uuid; target_store uuid;
begin
  if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin()) then
    raise exception 'Administrator required' using errcode='42501';
  end if;
  if p_source_key is null or p_target_key is null or p_source_key=p_target_key
    or p_source_key !~ '^(custom|store):[^>[:space:]]{1,160}$'
    or p_target_key !~ '^(custom|store|lenta):[^>[:space:]]{1,160} then
    raise exception 'Invalid catalog identity' using errcode='22023';
  end if;
  perform id from public.shared_catalog where id=1 and revision=expected_revision for update;
  if not found then return false; end if;
  if not exists(select 1 from public.shared_catalog where id=1 and payload='rows:v2') then
    raise exception 'Row protocol V2 is not active' using errcode='55000';
  end if;
  if p_source_key like 'store:%' then
    source_store:=substring(p_source_key from 7)::uuid;
    target_store:=substring(p_target_key from 7)::uuid;
    if p_source_alias is null or char_length(p_source_alias) not between 1 and 200
      or (select count(*) from public.catalog_stores where store_id in (source_store,target_store) and not deleted and wire_present)<>2 then
      raise exception 'Invalid store merge' using errcode='22023';
    end if;
  elsif p_source_alias is not null or
    (select count(*) from public.catalog_products where product_key in (p_source_key,p_target_key) and not deleted and wire_present)<>2 then
    raise exception 'Invalid product merge' using errcode='22023';
  end if;
  -- Revalidate conflicting prices using the locked authoritative rows.
  if source_store is not null then
    if exists(select 1 from public.catalog_store_products a join public.catalog_store_products b on a.product_key=b.product_key
      join public.catalog_store_prices x on x.store_id=a.store_id and x.product_key=a.product_key
      join public.catalog_store_prices y on y.store_id=b.store_id and y.product_key=b.product_key
      where a.store_id=source_store and b.store_id=target_store and not a.deleted and not b.deleted and x.price_kopecks<>y.price_kopecks) then
      raise exception 'Conflicting store prices' using errcode='22023';
    end if;
  else
    if exists(select 1 from public.catalog_products a cross join public.catalog_products b
      where a.product_key=p_source_key and b.product_key=p_target_key and
      (a.weighted is distinct from b.weighted or (a.estimated_price_kopecks is not null and b.estimated_price_kopecks is not null and a.estimated_price_kopecks<>b.estimated_price_kopecks)))
      or exists(select 1 from public.catalog_store_products a join public.catalog_store_products b on a.store_id=b.store_id
        join public.catalog_store_prices x on x.store_id=a.store_id and x.product_key=a.product_key
        join public.catalog_store_prices y on y.store_id=b.store_id and y.product_key=b.product_key
        where a.product_key=p_source_key and b.product_key=p_target_key and not a.deleted and not b.deleted and x.price_kopecks<>y.price_kopecks) then
      raise exception 'Conflicting product attributes or prices' using errcode='22023';
    end if;
  end if;
  insert into public.catalog_redirects(source_key,target_key) values(p_source_key,p_target_key);
  if buylist_private.commit_catalog_rows_v2(expected_revision,changes,wire_meta)<>'projected' then
    raise exception 'Catalog merge failed' using errcode='40001';
  end if;
  if source_store is not null then
    update public.store_aliases set store_id=target_store where store_id=source_store and not deleted;
    insert into public.store_aliases(alias_key,store_id) values(p_source_alias,target_store) on conflict(alias_key) do nothing;
  end if;
  return true;
end;
$$;

    or not ((p_source_key like 'custom:%' and (p_target_key like 'custom:%' or p_target_key ~ '^lenta:[0-9]+ then
    raise exception 'Invalid catalog identity' using errcode='22023';
  end if;
  perform id from public.shared_catalog where id=1 and revision=expected_revision for update;
  if not found then return false; end if;
  if not exists(select 1 from public.shared_catalog where id=1 and payload='rows:v2') then
    raise exception 'Row protocol V2 is not active' using errcode='55000';
  end if;
  if p_source_key like 'store:%' then
    source_store:=substring(p_source_key from 7)::uuid;
    target_store:=substring(p_target_key from 7)::uuid;
    if p_source_alias is null or char_length(p_source_alias) not between 1 and 200
      or (select count(*) from public.catalog_stores where store_id in (source_store,target_store) and not deleted and wire_present)<>2 then
      raise exception 'Invalid store merge' using errcode='22023';
    end if;
  elsif p_source_alias is not null or
    (select count(*) from public.catalog_products where product_key in (p_source_key,p_target_key) and not deleted and wire_present)<>2 then
    raise exception 'Invalid product merge' using errcode='22023';
  end if;
  -- Revalidate conflicting prices using the locked authoritative rows.
  if source_store is not null then
    if exists(select 1 from public.catalog_store_products a join public.catalog_store_products b on a.product_key=b.product_key
      join public.catalog_store_prices x on x.store_id=a.store_id and x.product_key=a.product_key
      join public.catalog_store_prices y on y.store_id=b.store_id and y.product_key=b.product_key
      where a.store_id=source_store and b.store_id=target_store and not a.deleted and not b.deleted and x.price_kopecks<>y.price_kopecks) then
      raise exception 'Conflicting store prices' using errcode='22023';
    end if;
  else
    if exists(select 1 from public.catalog_products a cross join public.catalog_products b
      where a.product_key=p_source_key and b.product_key=p_target_key and
      (a.weighted is distinct from b.weighted or (a.estimated_price_kopecks is not null and b.estimated_price_kopecks is not null and a.estimated_price_kopecks<>b.estimated_price_kopecks)))
      or exists(select 1 from public.catalog_store_products a join public.catalog_store_products b on a.store_id=b.store_id
        join public.catalog_store_prices x on x.store_id=a.store_id and x.product_key=a.product_key
        join public.catalog_store_prices y on y.store_id=b.store_id and y.product_key=b.product_key
        where a.product_key=p_source_key and b.product_key=p_target_key and not a.deleted and not b.deleted and x.price_kopecks<>y.price_kopecks) then
      raise exception 'Conflicting product attributes or prices' using errcode='22023';
    end if;
  end if;
  insert into public.catalog_redirects(source_key,target_key) values(p_source_key,p_target_key);
  if buylist_private.commit_catalog_rows_v2(expected_revision,changes,wire_meta)<>'projected' then
    raise exception 'Catalog merge failed' using errcode='40001';
  end if;
  if source_store is not null then
    update public.store_aliases set store_id=target_store where store_id=source_store and not deleted;
    insert into public.store_aliases(alias_key,store_id) values(p_source_alias,target_store) on conflict(alias_key) do nothing;
  end if;
  return true;
end;
$$;
))
      or (p_source_key like 'store:%' and p_target_key like 'store:%')) then
    raise exception 'Invalid catalog identity' using errcode='22023';
  end if;
  perform id from public.shared_catalog where id=1 and revision=expected_revision for update;
  if not found then return false; end if;
  if not exists(select 1 from public.shared_catalog where id=1 and payload='rows:v2') then
    raise exception 'Row protocol V2 is not active' using errcode='55000';
  end if;
  if p_source_key like 'store:%' then
    source_store:=substring(p_source_key from 7)::uuid;
    target_store:=substring(p_target_key from 7)::uuid;
    if p_source_alias is null or char_length(p_source_alias) not between 1 and 200
      or (select count(*) from public.catalog_stores where store_id in (source_store,target_store) and not deleted and wire_present)<>2 then
      raise exception 'Invalid store merge' using errcode='22023';
    end if;
  elsif p_source_alias is not null or
    (select count(*) from public.catalog_products where product_key in (p_source_key,p_target_key) and not deleted and wire_present)<>2 then
    raise exception 'Invalid product merge' using errcode='22023';
  end if;
  -- Revalidate conflicting prices using the locked authoritative rows.
  if source_store is not null then
    if exists(select 1 from public.catalog_store_products a join public.catalog_store_products b on a.product_key=b.product_key
      join public.catalog_store_prices x on x.store_id=a.store_id and x.product_key=a.product_key
      join public.catalog_store_prices y on y.store_id=b.store_id and y.product_key=b.product_key
      where a.store_id=source_store and b.store_id=target_store and not a.deleted and not b.deleted and x.price_kopecks<>y.price_kopecks) then
      raise exception 'Conflicting store prices' using errcode='22023';
    end if;
  else
    if exists(select 1 from public.catalog_products a cross join public.catalog_products b
      where a.product_key=p_source_key and b.product_key=p_target_key and
      (a.weighted is distinct from b.weighted or (a.estimated_price_kopecks is not null and b.estimated_price_kopecks is not null and a.estimated_price_kopecks<>b.estimated_price_kopecks)))
      or exists(select 1 from public.catalog_store_products a join public.catalog_store_products b on a.store_id=b.store_id
        join public.catalog_store_prices x on x.store_id=a.store_id and x.product_key=a.product_key
        join public.catalog_store_prices y on y.store_id=b.store_id and y.product_key=b.product_key
        where a.product_key=p_source_key and b.product_key=p_target_key and not a.deleted and not b.deleted and x.price_kopecks<>y.price_kopecks) then
      raise exception 'Conflicting product attributes or prices' using errcode='22023';
    end if;
  end if;
  insert into public.catalog_redirects(source_key,target_key) values(p_source_key,p_target_key);
  if buylist_private.commit_catalog_rows_v2(expected_revision,changes,wire_meta)<>'projected' then
    raise exception 'Catalog merge failed' using errcode='40001';
  end if;
  if source_store is not null then
    update public.store_aliases set store_id=target_store where store_id=source_store and not deleted;
    insert into public.store_aliases(alias_key,store_id) values(p_source_alias,target_store) on conflict(alias_key) do nothing;
  end if;
  return true;
end;
$$;
