-- Close obsolete write routes; preserve the read fallback until clients are upgraded.
-- Only bootstrap the genuinely empty catalog (fresh CI or new installation).
insert into public.catalog_projection_state(id,source_revision,source_digest,wire_revision)
select 1,revision,md5(payload),revision from public.shared_catalog
where id=1 and revision=0 and payload=''
on conflict(id) do nothing;

-- An upgraded client can repair an old snapshot and rebuild compatibility
-- metadata in the same commit, even if a legacy client invalidated wire_revision.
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

create or replace function buylist_private.read_catalog_hybrid(since_revision bigint,since_digest text)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare response jsonb; rev bigint; rows jsonb; row_text text;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
      raise exception 'Active session required' using errcode='42501';
    end if;
    response := buylist_private.read_catalog_feed(since_revision,since_digest);
    if response->>'mode'<>'full' then return response; end if;
    rev := (response->>'revision')::bigint;
    if exists(select 1 from public.catalog_projection_state where id=1 and source_revision=rev and wire_revision=rev and source_digest=response->>'digest')
       and not exists(select 1 from public.catalog_migration_issues where source_revision=rev) then
      rows := buylist_private.read_catalog_relational_rows();
      -- Operator repair can use stored-block zlib, not the Android compressor.
      -- Bind the exact relational JSON text to its digest only for that case.
      if left(response->>'payload',3)='eAE' then
        row_text := rows::text;
        return (response-'payload')||jsonb_build_object('mode','rows','rows',rows,
          'repair_rows_text',row_text,'repair_rows_digest',md5(row_text));
      end if;
      return (response-'payload')||jsonb_build_object('mode','rows','rows',rows);
    end if;
    return response;
end;
$$;


create function buylist_private.merge_catalog_relational(
  expected_revision bigint,next_payload text,changes jsonb,row_patch jsonb,wire_meta jsonb,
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
  insert into public.catalog_redirects(source_key,target_key) values(p_source_key,p_target_key);
  if buylist_private.commit_catalog_relational(expected_revision,next_payload,changes,row_patch,wire_meta)<>'projected' then
    raise exception 'Catalog merge failed' using errcode='40001';
  end if;
  if source_store is not null then
    update public.store_aliases set store_id=target_store where store_id=source_store and not deleted;
    insert into public.store_aliases(alias_key,store_id) values(p_source_alias,target_store) on conflict(alias_key) do nothing;
  end if;
  return true;
end;
$$;
revoke all on function buylist_private.merge_catalog_relational(bigint,text,jsonb,jsonb,jsonb,text,text,text) from public,anon,authenticated;
grant execute on function buylist_private.merge_catalog_relational(bigint,text,jsonb,jsonb,jsonb,text,text,text) to authenticated;
create function public.merge_catalog_relational(
  expected_revision bigint,next_payload text,changes jsonb,row_patch jsonb,wire_meta jsonb,
  p_source_key text,p_target_key text,p_source_alias text default null
) returns boolean language sql security invoker set search_path = '' as $$
  select buylist_private.merge_catalog_relational(expected_revision,next_payload,changes,row_patch,wire_meta,p_source_key,p_target_key,p_source_alias);
$$;
revoke all on function public.merge_catalog_relational(bigint,text,jsonb,jsonb,jsonb,text,text,text) from public,anon,authenticated;
grant execute on function public.merge_catalog_relational(bigint,text,jsonb,jsonb,jsonb,text,text,text) to authenticated;

revoke execute on function public.commit_catalog_delta(bigint,text,jsonb), public.commit_catalog_feed(bigint,text,jsonb,jsonb), public.merge_catalog_identity(bigint,text,text,text,text), public.merge_catalog_stores(bigint,text,uuid,uuid,text), public.refresh_catalog_projection(bigint,jsonb) from public,anon,authenticated;
revoke execute on function buylist_private.commit_catalog_delta(bigint,text,jsonb), buylist_private.commit_catalog_feed(bigint,text,jsonb,jsonb), buylist_private.refresh_catalog_projection(bigint,jsonb) from public,anon,authenticated;
revoke insert (source_key,target_key) on public.catalog_redirects from authenticated;
