-- Preserve only the legacy fields omitted from the normalized business rows.
-- No data is switched until a complete relational reconstruction is verified.
alter table public.catalog_products add column primary_code text not null default '';
alter table public.catalog_products add column wire_present boolean not null default false;
alter table public.catalog_stores add column wire_present boolean not null default false;
alter table public.catalog_barcode_claims add column wire_present boolean not null default false;
alter table public.catalog_store_products add column wire_present boolean not null default false;
alter table public.catalog_projection_state add column wire_revision bigint check(wire_revision>=0);

create table public.catalog_product_tombstones (
    entity_key text primary key,
    at_ms bigint not null check(at_ms>=0)
);
alter table public.catalog_product_tombstones enable row level security;
revoke all on table public.catalog_product_tombstones from public, anon, authenticated;
grant select on table public.catalog_product_tombstones to authenticated;
create policy catalog_tombstones_read on public.catalog_product_tombstones for select to authenticated using ((select buylist_private.enabled()));

-- Called only inside the guarded migration/write transactions. Presence distinguishes
-- retained historical rows from rows actually included in the compatibility format.
create function buylist_private.apply_catalog_wire_metadata(meta jsonb, full_replace boolean)
returns void language plpgsql set search_path = '' as $$
begin
    if jsonb_typeof(meta) is distinct from 'object' or octet_length(meta::text)>16777216
      or exists(select 1 from unnest(array['products','stores','claims','links','tombs']) k where jsonb_typeof(meta->k) is distinct from 'array')
      or exists(select 1 from jsonb_object_keys(meta) k where k not in ('products','stores','claims','links','tombs')) then
        raise exception 'Invalid catalog metadata' using errcode='22023';
    end if;
    if full_replace then
      update public.catalog_products set wire_present=false,primary_code='';
      update public.catalog_stores set wire_present=false;
      update public.catalog_barcode_claims set wire_present=false;
      update public.catalog_store_products set wire_present=false;
      delete from public.catalog_product_tombstones;
    end if;
    update public.catalog_products p set wire_present=r.present,primary_code=r.primary_code
      from jsonb_to_recordset(meta->'products') r(product_key text,present boolean,primary_code text)
      where p.product_key=r.product_key;
    update public.catalog_stores s set wire_present=r.present
      from jsonb_to_recordset(meta->'stores') r(store_id text,present boolean) where s.store_id::text=r.store_id;
    update public.catalog_barcode_claims c set wire_present=r.present
      from jsonb_to_recordset(meta->'claims') r(product_key text,code text,present boolean)
      where c.product_key=r.product_key and c.code=r.code;
    update public.catalog_store_products l set wire_present=r.present
      from jsonb_to_recordset(meta->'links') r(store_id text,product_key text,present boolean)
      where l.store_id::text=r.store_id and l.product_key=r.product_key;
    delete from public.catalog_product_tombstones t using jsonb_to_recordset(meta->'tombs') r(entity_key text,present boolean,at_ms bigint)
      where t.entity_key=r.entity_key and not r.present;
    insert into public.catalog_product_tombstones(entity_key,at_ms)
      select r.entity_key,r.at_ms from jsonb_to_recordset(meta->'tombs') r(entity_key text,present boolean,at_ms bigint) where r.present
      on conflict(entity_key) do update set at_ms=excluded.at_ms;
end;
$$;
revoke all on function buylist_private.apply_catalog_wire_metadata(jsonb,boolean) from public, anon, authenticated;

create function buylist_private.prepare_catalog_relational(expected_revision bigint,expected_digest text,source_rows jsonb,wire_meta jsonb)
returns boolean language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin()) then
      raise exception 'Administrator required' using errcode='42501';
    end if;
    perform id from public.shared_catalog where id=1 and revision=expected_revision and md5(payload)=expected_digest for update;
    if not found then return false; end if;
    if not buylist_private.refresh_catalog_projection(expected_revision,source_rows) then return false; end if;
    perform buylist_private.apply_catalog_wire_metadata(wire_meta,true);
    update public.catalog_projection_state set wire_revision=expected_revision where id=1;
    return true;
end;
$$;
revoke all on function buylist_private.prepare_catalog_relational(bigint,text,jsonb,jsonb) from public, anon, authenticated;
grant execute on function buylist_private.prepare_catalog_relational(bigint,text,jsonb,jsonb) to authenticated;
create function public.prepare_catalog_relational(expected_revision bigint,expected_digest text,source_rows jsonb,wire_meta jsonb)
returns boolean language sql security invoker set search_path = '' as $$
    select buylist_private.prepare_catalog_relational(expected_revision,expected_digest,source_rows,wire_meta);
$$;
revoke all on function public.prepare_catalog_relational(bigint,text,jsonb,jsonb) from public, anon, authenticated;
grant execute on function public.prepare_catalog_relational(bigint,text,jsonb,jsonb) to authenticated;

create function buylist_private.commit_catalog_relational(expected_revision bigint,next_payload text,changes jsonb,row_patch jsonb,wire_meta jsonb)
returns text language plpgsql security definer set search_path = '' as $$
declare ready boolean; result text;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
      raise exception 'Active session required' using errcode='42501';
    end if;
    perform id from public.shared_catalog where id=1 and revision=expected_revision for update;
    if not found then return 'conflict'; end if;
    select exists(select 1 from public.catalog_projection_state where id=1 and source_revision=expected_revision and wire_revision=expected_revision) into ready;
    result := buylist_private.commit_catalog_feed(expected_revision,next_payload,changes,row_patch);
    if ready and result='projected' then
      perform buylist_private.apply_catalog_wire_metadata(wire_meta,false);
      update public.catalog_projection_state set wire_revision=expected_revision+1 where id=1;
    end if;
    return result;
end;
$$;
revoke all on function buylist_private.commit_catalog_relational(bigint,text,jsonb,jsonb,jsonb) from public, anon, authenticated;
grant execute on function buylist_private.commit_catalog_relational(bigint,text,jsonb,jsonb,jsonb) to authenticated;
create function public.commit_catalog_relational(expected_revision bigint,next_payload text,changes jsonb,row_patch jsonb,wire_meta jsonb)
returns text language sql security invoker set search_path = '' as $$
    select buylist_private.commit_catalog_relational(expected_revision,next_payload,changes,row_patch,wire_meta);
$$;
revoke all on function public.commit_catalog_relational(bigint,text,jsonb,jsonb,jsonb) from public, anon, authenticated;
grant execute on function public.commit_catalog_relational(bigint,text,jsonb,jsonb,jsonb) to authenticated;

-- Ordinary clients receive only global catalog records. The migration issue
-- details remain admin-only. Exact payload digest is checked by the client.
create function buylist_private.read_catalog_relational_rows()
returns jsonb language sql stable set search_path = '' as $$
  select jsonb_build_object(
    'products',coalesce((select jsonb_agg(to_jsonb(p)-'wire_present' order by product_key) from public.catalog_products p where wire_present),'[]'::jsonb),
    'stores',coalesce((select jsonb_agg(to_jsonb(s)-'wire_present' order by store_id) from public.catalog_stores s where wire_present),'[]'::jsonb),
    'claims',coalesce((select jsonb_agg(to_jsonb(c)-'wire_present'-'gtin14' order by product_key,code) from public.catalog_barcode_claims c where wire_present),'[]'::jsonb),
    'links',coalesce((select jsonb_agg(jsonb_build_object('store_id',l.store_id,'product_key',l.product_key,'updated_at_ms',l.updated_at_ms,'deleted',l.deleted,'price_kopecks',p.price_kopecks) order by l.store_id,l.product_key) from public.catalog_store_products l left join public.catalog_store_prices p using(store_id,product_key) where l.wire_present),'[]'::jsonb),
    'tombs',coalesce((select jsonb_agg(to_jsonb(t) order by entity_key) from public.catalog_product_tombstones t),'[]'::jsonb)
  );
$$;
revoke all on function buylist_private.read_catalog_relational_rows() from public, anon, authenticated;

create function buylist_private.read_catalog_hybrid(since_revision bigint,since_digest text)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare response jsonb; rev bigint;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
      raise exception 'Active session required' using errcode='42501';
    end if;
    response := buylist_private.read_catalog_feed(since_revision,since_digest);
    if response->>'mode'<>'full' then return response; end if;
    rev := (response->>'revision')::bigint;
    if exists(select 1 from public.catalog_projection_state where id=1 and source_revision=rev and wire_revision=rev and source_digest=response->>'digest')
       and not exists(select 1 from public.catalog_migration_issues where source_revision=rev) then
      return (response-'payload')||jsonb_build_object('mode','rows','rows',buylist_private.read_catalog_relational_rows());
    end if;
    return response;
end;
$$;
revoke all on function buylist_private.read_catalog_hybrid(bigint,text) from public, anon, authenticated;
grant execute on function buylist_private.read_catalog_hybrid(bigint,text) to authenticated;
create function public.read_catalog_hybrid(since_revision bigint,since_digest text)
returns jsonb language sql stable security invoker set search_path = '' as $$
    select buylist_private.read_catalog_hybrid(since_revision,since_digest);
$$;
revoke all on function public.read_catalog_hybrid(bigint,text) from public, anon, authenticated;
grant execute on function public.read_catalog_hybrid(bigint,text) to authenticated;

create function public.catalog_cutover_report()
returns jsonb language sql stable security invoker set search_path = '' as $$
    select jsonb_build_object(
      'revision',c.revision,'wire_revision',s.wire_revision,
      'projection_current',coalesce(s.source_revision=c.revision and s.source_digest=md5(c.payload),false),
      'metadata_current',coalesce(s.wire_revision=c.revision and s.source_revision=c.revision and s.source_digest=md5(c.payload),false),
      'issues',coalesce((select jsonb_agg(jsonb_build_object('type',i.issue_type,'key',i.entity_key,'detail',i.detail) order by i.issue_type,i.entity_key) from public.catalog_migration_issues i where i.source_revision=s.source_revision),'[]'::jsonb)
    ) from public.shared_catalog c left join public.catalog_projection_state s on s.id=c.id
    where c.id=1 and (select buylist_private.enabled()) and (select buylist_private.is_admin());
$$;
revoke all on function public.catalog_cutover_report() from public, anon, authenticated;
grant execute on function public.catalog_cutover_report() to authenticated;
