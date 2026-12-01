-- Original catalog snapshots are retained before operator repairs.
create table buylist_private.catalog_repair_backups (
    revision bigint primary key,
    payload text not null,
    source_digest text not null check(source_digest=md5(payload)),
    reason text not null,
    created_at timestamptz not null default now()
);
alter table buylist_private.catalog_repair_backups enable row level security;
revoke all on table buylist_private.catalog_repair_backups from public, anon, authenticated;
-- Business-facing deleted flag can be forced by an inactive parent. Preserve the
-- exact original link flag for compatibility reconstruction and restoration.
alter table public.catalog_store_products add column wire_deleted boolean;
create or replace function buylist_private.apply_catalog_wire_metadata(meta jsonb, full_replace boolean)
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
      update public.catalog_store_products set wire_present=false,wire_deleted=null;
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
    update public.catalog_store_products l set wire_present=r.present,wire_deleted=case when r.present then coalesce(r.deleted,l.deleted) else null end
      from jsonb_to_recordset(meta->'links') r(store_id text,product_key text,present boolean,deleted boolean)
      where l.store_id::text=r.store_id and l.product_key=r.product_key;
    delete from public.catalog_product_tombstones t using jsonb_to_recordset(meta->'tombs') r(entity_key text,present boolean,at_ms bigint)
      where t.entity_key=r.entity_key and not r.present;
    insert into public.catalog_product_tombstones(entity_key,at_ms)
      select r.entity_key,r.at_ms from jsonb_to_recordset(meta->'tombs') r(entity_key text,present boolean,at_ms bigint) where r.present
      on conflict(entity_key) do update set at_ms=excluded.at_ms;
end;
$$;

create or replace function buylist_private.read_catalog_relational_rows()
returns jsonb language sql stable set search_path = '' as $$
  select jsonb_build_object(
    'products',coalesce((select jsonb_agg(to_jsonb(p)-'wire_present' order by product_key) from public.catalog_products p where wire_present),'[]'::jsonb),
    'stores',coalesce((select jsonb_agg(to_jsonb(s)-'wire_present' order by store_id) from public.catalog_stores s where wire_present),'[]'::jsonb),
    'claims',coalesce((select jsonb_agg(to_jsonb(c)-'wire_present'-'gtin14' order by product_key,code) from public.catalog_barcode_claims c where wire_present),'[]'::jsonb),
    'links',coalesce((select jsonb_agg(jsonb_build_object('store_id',l.store_id,'product_key',l.product_key,'updated_at_ms',l.updated_at_ms,'deleted',coalesce(l.wire_deleted,l.deleted),'price_kopecks',p.price_kopecks) order by l.store_id,l.product_key) from public.catalog_store_products l left join public.catalog_store_prices p using(store_id,product_key) where l.wire_present),'[]'::jsonb),
    'tombs',coalesce((select jsonb_agg(to_jsonb(t) order by entity_key) from public.catalog_product_tombstones t),'[]'::jsonb)
  );
$$;

