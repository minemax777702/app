-- Opt-in row-only protocol. Installation does not activate it.
-- The old snapshot is retained in the private repair backup at activation.
create or replace function buylist_private.commit_catalog_relational(expected_revision bigint,next_payload text,changes jsonb,row_patch jsonb,wire_meta jsonb)
returns text language plpgsql security definer set search_path = '' as $$
declare ready boolean; result text; rebuild boolean := coalesce(wire_meta->>'full_replace'='true',false);
declare meta jsonb := wire_meta-'full_replace';
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
      raise exception 'Active session required' using errcode='42501';
    end if;
    perform id from public.shared_catalog where id=1 and revision=expected_revision for update;
    if not found then return 'conflict'; end if;
    if next_payload like 'rows:v2%' or exists(select 1 from public.shared_catalog where id=1 and payload='rows:v2') then
      raise exception 'Catalog requires row protocol V2' using errcode='55000';
    end if;
    select exists(select 1 from public.catalog_projection_state s join public.shared_catalog c using(id)
      where s.id=1 and s.source_revision=expected_revision and s.wire_revision=expected_revision and s.source_digest=md5(c.payload)) into ready;
    if not exists(select 1 from public.catalog_projection_state s join public.shared_catalog c using(id)
      where s.id=1 and s.source_revision=expected_revision and s.source_digest=md5(c.payload)) then
      raise exception 'Catalog projection must be prepared before writing' using errcode='55000';
    end if;
    if not ready and not rebuild then
      raise exception 'Catalog metadata must be prepared before writing' using errcode='55000';
    end if;
    if rebuild then
      insert into buylist_private.catalog_repair_backups(revision,payload,source_digest,reason)
      select revision,payload,md5(payload),'Client repair of legacy catalog residue' from public.shared_catalog where id=1
      on conflict(revision) do nothing;
    end if;
    result := buylist_private.commit_catalog_feed(expected_revision,next_payload,changes,row_patch);
    if result <> 'projected' then raise exception 'Relational catalog write was not projected' using errcode='55000'; end if;
    if (ready or rebuild) and result='projected' then
      perform buylist_private.apply_catalog_wire_metadata(meta,rebuild);
      if rebuild then
        -- Only resolve deleted diagnostic records that are absent from the complete
        -- repaired wire metadata. Earlier revision diagnostics remain immutable.
        delete from public.catalog_migration_issues i
        where i.source_revision=expected_revision+1 and i.detail->>'deleted'='true' and (
          (i.issue_type='invalid_barcode_claim' and exists(
            select 1 from jsonb_to_recordset(changes->'claims') r(product_key text,code text,deleted boolean)
            where r.deleted and i.entity_key=r.product_key||'|'||r.code
            and not exists(select 1 from jsonb_to_recordset(meta->'claims') m(product_key text,code text,present boolean)
              where m.present and m.product_key=r.product_key and m.code=r.code)
            and not exists(select 1 from jsonb_to_recordset(meta->'products') p(product_key text,primary_code text,present boolean)
              where p.present and p.product_key=r.product_key and p.primary_code=r.code)))
          or (i.issue_type='orphan_store_product' and exists(
            select 1 from jsonb_to_recordset(changes->'links') r(store_id text,product_key text,deleted boolean,price_kopecks bigint)
            where r.deleted and r.price_kopecks is null and i.entity_key=r.store_id||'|'||r.product_key
            and not exists(select 1 from jsonb_to_recordset(meta->'links') m(store_id text,product_key text,present boolean)
              where m.present and m.store_id=r.store_id and m.product_key=r.product_key)))
        );
      end if;
      update public.catalog_projection_state set wire_revision=expected_revision+1 where id=1;
    end if;
    return result;
end;
$$;
create or replace function buylist_private.prepare_catalog_relational(expected_revision bigint,expected_digest text,source_rows jsonb,wire_meta jsonb)
returns boolean language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin()) then
      raise exception 'Administrator required' using errcode='42501';
    end if;
    perform id from public.shared_catalog where id=1 and revision=expected_revision and md5(payload)=expected_digest for update;
    if not found then return false; end if;
    if exists(select 1 from public.shared_catalog where id=1 and payload='rows:v2') then
      raise exception 'Catalog already uses row protocol V2' using errcode='55000';
    end if;
    delete from public.catalog_migration_issues where source_revision=expected_revision;
    if not buylist_private.refresh_catalog_projection(expected_revision,source_rows) then return false; end if;
    perform buylist_private.apply_catalog_wire_metadata(wire_meta,true);
    update public.catalog_projection_state set wire_revision=expected_revision where id=1;
    return true;
end;
$$;
create or replace function buylist_private.read_catalog_feed(since_revision bigint,since_digest text)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare current_revision bigint; current_payload text; current_digest text; patches jsonb; n bigint;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    select revision,payload,md5(payload) into strict current_revision,current_payload,current_digest from public.shared_catalog where id=1;
    if current_payload='rows:v2' then raise exception 'Catalog requires row protocol V2' using errcode='55000'; end if;
    if since_revision=current_revision and since_digest=current_digest then
        return jsonb_build_object('mode','unchanged','revision',current_revision,'digest',current_digest);
    end if;
    if since_revision>=0 and since_revision<current_revision and current_revision-since_revision<=64 and since_digest ~ '^[0-9a-f]{32}$' then
        select count(*),jsonb_agg(jsonb_build_object('revision',revision,'base_digest',base_digest,'digest',target_digest,'patch',patch) order by revision)
        into n,patches from buylist_private.catalog_revision_feed where revision>since_revision and revision<=current_revision;
        if n=current_revision-since_revision
            and patches->0->>'base_digest'=since_digest
            and patches->(-1)->>'digest'=current_digest
            and octet_length(patches::text)<least(octet_length(current_payload),1048576)
            and not exists(
                select 1 from (
                    select base_digest,lag(target_digest) over(order by revision) as previous
                    from buylist_private.catalog_revision_feed where revision>since_revision and revision<=current_revision
                ) f where f.previous is not null and f.base_digest<>f.previous
            ) then
            return jsonb_build_object('mode','delta','revision',current_revision,'digest',current_digest,'patches',patches);
        end if;
    end if;
    return jsonb_build_object('mode','full','revision',current_revision,'digest',current_digest,'payload',current_payload);
end;
$$;

create function buylist_private.activate_catalog_rows_v2(expected_revision bigint,expected_payload_digest text,expected_rows_digest text)
returns boolean language plpgsql security invoker set search_path = '' as $$
declare old_payload text; row_text text;
begin
  select payload into old_payload from public.shared_catalog where id=1 and revision=expected_revision for update;
  if not found or old_payload='rows:v2' or md5(old_payload) is distinct from expected_payload_digest then return false; end if;
  if not exists(select 1 from public.catalog_projection_state where id=1 and source_revision=expected_revision and wire_revision=expected_revision and source_digest=md5(old_payload))
    or exists(select 1 from public.catalog_migration_issues where source_revision=expected_revision) then
    raise exception 'Catalog must be reconciled before activation' using errcode='55000';
  end if;
  row_text := buylist_private.read_catalog_relational_rows()::text;
  if md5(row_text) is distinct from expected_rows_digest then return false; end if;
  insert into buylist_private.catalog_repair_backups(revision,payload,source_digest,reason)
    values(expected_revision,old_payload,md5(old_payload),'Before row protocol V2 activation') on conflict(revision) do nothing;
  if not exists(select 1 from buylist_private.catalog_repair_backups where revision=expected_revision and payload=old_payload) then
    raise exception 'Catalog backup mismatch' using errcode='55000';
  end if;
  update public.shared_catalog set revision=expected_revision+1,payload='rows:v2' where id=1;
  update public.catalog_projection_state set source_revision=expected_revision+1,wire_revision=expected_revision+1,source_digest=md5('rows:v2'),imported_at=now() where id=1;
  return true;
end;
$$;
revoke all on function buylist_private.activate_catalog_rows_v2(bigint,text,text) from public,anon,authenticated,service_role;

create function buylist_private.read_catalog_rows_v2(since_revision bigint,since_digest text)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare rev bigint; marker text; row_text text; digest text;
begin
  if auth.uid() is null or not (select buylist_private.enabled()) then raise exception 'Active session required' using errcode='42501'; end if;
  select revision,payload into strict rev,marker from public.shared_catalog where id=1;
  if marker<>'rows:v2' then return jsonb_build_object('mode','legacy'); end if;
  if not exists(select 1 from public.catalog_projection_state where id=1 and source_revision=rev and wire_revision=rev and source_digest=md5(marker)) then
    raise exception 'Row catalog state is inconsistent' using errcode='55000';
  end if;
  row_text := buylist_private.read_catalog_relational_rows()::text;
  digest := md5(row_text);
  if since_revision=rev and since_digest=digest then return jsonb_build_object('mode','unchanged_v2','revision',rev,'digest',digest); end if;
  return jsonb_build_object('mode','rows_v2','revision',rev,'digest',digest,'rows_text',row_text);
end;
$$;
revoke all on function buylist_private.read_catalog_rows_v2(bigint,text) from public,anon,authenticated;
grant execute on function buylist_private.read_catalog_rows_v2(bigint,text) to authenticated;
create function public.read_catalog_rows_v2(since_revision bigint,since_digest text)
returns jsonb language sql stable security invoker set search_path = '' as $$
  select buylist_private.read_catalog_rows_v2(since_revision,since_digest);
$$;
revoke all on function public.read_catalog_rows_v2(bigint,text) from public,anon,authenticated;
grant execute on function public.read_catalog_rows_v2(bigint,text) to authenticated;

create function buylist_private.commit_catalog_rows_v2(expected_revision bigint,changes jsonb,wire_meta jsonb)
returns text language plpgsql security definer set search_path = '' as $$
declare marker text;
begin
  if auth.uid() is null or not (select buylist_private.enabled()) then raise exception 'Active session required' using errcode='42501'; end if;
  select payload into marker from public.shared_catalog where id=1 and revision=expected_revision for update;
  if not found then return 'conflict'; end if;
  if marker<>'rows:v2' or not exists(select 1 from public.catalog_projection_state where id=1 and source_revision=expected_revision and wire_revision=expected_revision and source_digest=md5(marker)) then
    raise exception 'Row protocol V2 not ready' using errcode='55000';
  end if;
  -- Reuse the audited SQL row upsert, FK/GTIN validation and price history.
  -- No client payload is accepted, transmitted, or reconstructed on the server.
  if buylist_private.commit_catalog_delta(expected_revision,'rows:v2',changes)<>'projected' then
    raise exception 'Row commit failed' using errcode='40001';
  end if;
  perform buylist_private.apply_catalog_wire_metadata(wire_meta,false);
  if exists(select 1 from public.catalog_migration_issues where source_revision=expected_revision+1 and issue_type in ('invalid_barcode_claim','orphan_store_product')) then
    raise exception 'Invalid catalog row references' using errcode='22023';
  end if;
  if exists(select 1 from public.catalog_products where wire_present and primary_code<>'' and not coalesce(buylist_private.valid_catalog_gtin(primary_code),false))
    or exists(select 1 from jsonb_to_recordset(wire_meta->'products') r(product_key text,present boolean)
      where r.present and not exists(select 1 from public.catalog_products p where p.product_key=r.product_key and p.wire_present))
    or exists(select 1 from jsonb_to_recordset(wire_meta->'stores') r(store_id text,present boolean)
      where r.present and not exists(select 1 from public.catalog_stores s where s.store_id::text=r.store_id and s.wire_present))
    or exists(select 1 from jsonb_to_recordset(wire_meta->'claims') r(product_key text,code text,present boolean)
      where r.present and not exists(select 1 from public.catalog_barcode_claims c where c.product_key=r.product_key and c.code=r.code and c.wire_present))
    or exists(select 1 from jsonb_to_recordset(wire_meta->'links') r(store_id text,product_key text,present boolean)
      where r.present and not exists(select 1 from public.catalog_store_products l where l.store_id::text=r.store_id and l.product_key=r.product_key and l.wire_present))
  then raise exception 'Invalid catalog row metadata' using errcode='22023'; end if;
  update public.catalog_projection_state set wire_revision=expected_revision+1 where id=1;
  return 'projected';
end;
$$;
revoke all on function buylist_private.commit_catalog_rows_v2(bigint,jsonb,jsonb) from public,anon,authenticated;
grant execute on function buylist_private.commit_catalog_rows_v2(bigint,jsonb,jsonb) to authenticated;
create function public.commit_catalog_rows_v2(expected_revision bigint,changes jsonb,wire_meta jsonb)
returns text language sql security invoker set search_path = '' as $$
  select buylist_private.commit_catalog_rows_v2(expected_revision,changes,wire_meta);
$$;
revoke all on function public.commit_catalog_rows_v2(bigint,jsonb,jsonb) from public,anon,authenticated;
grant execute on function public.commit_catalog_rows_v2(bigint,jsonb,jsonb) to authenticated;

create function buylist_private.merge_catalog_rows_v2(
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
    or p_target_key !~ '^(custom|store):[^>[:space:]]{1,160}$'
    or split_part(p_source_key,':',1)<>split_part(p_target_key,':',1) then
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
revoke all on function buylist_private.merge_catalog_rows_v2(bigint,jsonb,jsonb,text,text,text) from public,anon,authenticated;
grant execute on function buylist_private.merge_catalog_rows_v2(bigint,jsonb,jsonb,text,text,text) to authenticated;
create function public.merge_catalog_rows_v2(expected_revision bigint,changes jsonb,wire_meta jsonb,p_source_key text,p_target_key text,p_source_alias text default null)
returns boolean language sql security invoker set search_path = '' as $$
  select buylist_private.merge_catalog_rows_v2(expected_revision,changes,wire_meta,p_source_key,p_target_key,p_source_alias);
$$;
revoke all on function public.merge_catalog_rows_v2(bigint,jsonb,jsonb,text,text,text) from public,anon,authenticated;
grant execute on function public.merge_catalog_rows_v2(bigint,jsonb,jsonb,text,text,text) to authenticated;
