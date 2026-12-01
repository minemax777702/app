-- Transitional incremental protocol. Snapshot is still the compatibility authority.
-- A client sends a revision-checked delta and a backward-compatible snapshot.
-- The two representations advance atomically when the projection baseline is current.
create function buylist_private.commit_catalog_delta(expected_revision bigint, next_payload text, changes jsonb)
returns text language plpgsql security definer set search_path = '' as $$
declare old_digest text; next_revision bigint; projected boolean; stamp bigint := floor(extract(epoch from clock_timestamp())*1000)::bigint;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    if next_payload is null or octet_length(next_payload) not between 1 and 8388608
       or jsonb_typeof(changes) is distinct from 'object' or octet_length(changes::text)>16777216
       or exists(select 1 from unnest(array['products','stores','claims','links']) as k where jsonb_typeof(changes->k) is distinct from 'array')
       or exists(select 1 from jsonb_object_keys(changes) k where k not in ('products','stores','claims','links')) then
        raise exception 'Invalid catalog delta' using errcode='22023';
    end if;
    select md5(payload) into old_digest from public.shared_catalog where id=1 and revision=expected_revision for update;
    if not found then return 'conflict'; end if;
    next_revision := expected_revision+1;
    select exists(select 1 from public.catalog_projection_state where id=1 and source_revision=expected_revision and source_digest=old_digest) into projected;
    update public.shared_catalog set revision=next_revision,payload=next_payload where id=1;
    -- Old clients may advance the snapshot independently. Do not pretend a
    -- delta can repair an unknown baseline; preserve their changes and flag it stale.
    if not projected then return 'legacy_only'; end if;

    -- Retain unresolved diagnostics across revisions; touched entities are revalidated.
    insert into public.catalog_migration_issues(source_revision,issue_type,entity_key,detail)
    select next_revision,issue_type,entity_key,detail from public.catalog_migration_issues where source_revision=expected_revision
    on conflict do nothing;
    delete from public.catalog_migration_issues i where i.source_revision=next_revision and (
      (i.issue_type='invalid_barcode_claim' and exists(
        select 1 from jsonb_to_recordset(changes->'claims') r(product_key text,code text) where i.entity_key=r.product_key||'|'||r.code))
      or (i.issue_type='orphan_store_product' and exists(
        select 1 from jsonb_to_recordset(changes->'links') r(store_id text,product_key text) where i.entity_key=r.store_id||'|'||r.product_key))
      or i.issue_type='ambiguous_gtin');

    insert into public.catalog_products(product_key,name,weighted,image,pack,estimated_price_kopecks,updated_at_ms,deleted)
    select r.* from jsonb_to_recordset(changes->'products') r(product_key text,name text,weighted boolean,image text,pack text,estimated_price_kopecks bigint,updated_at_ms bigint,deleted boolean)
    on conflict(product_key) do update set name=excluded.name,weighted=excluded.weighted,image=excluded.image,
      pack=excluded.pack,estimated_price_kopecks=excluded.estimated_price_kopecks,updated_at_ms=excluded.updated_at_ms,deleted=excluded.deleted;
    insert into public.catalog_stores(store_id,name,name_key,updated_at_ms,deleted)
    select r.* from jsonb_to_recordset(changes->'stores') r(store_id uuid,name text,name_key text,updated_at_ms bigint,deleted boolean)
    on conflict(store_id) do update set name=excluded.name,name_key=excluded.name_key,updated_at_ms=excluded.updated_at_ms,deleted=excluded.deleted;

    update public.catalog_products p set deleted=true from public.catalog_redirects d where d.source_key=p.product_key and not p.deleted;
    update public.catalog_stores s set deleted=true from public.catalog_redirects d where d.source_key='store:'||s.store_id::text and not s.deleted;

    insert into public.catalog_migration_issues(source_revision,issue_type,entity_key,detail)
    select next_revision,'invalid_barcode_claim',r.product_key||'|'||r.code,to_jsonb(r)
    from jsonb_to_recordset(changes->'claims') r(product_key text,code text,updated_at_ms bigint,deleted boolean)
    where not coalesce(buylist_private.valid_catalog_gtin(r.code),false) or not exists(select 1 from public.catalog_products p where p.product_key=r.product_key)
    on conflict(source_revision,issue_type,entity_key) do update set detail=excluded.detail;
    insert into public.catalog_barcode_claims(product_key,code,updated_at_ms,deleted)
    select r.product_key,r.code,r.updated_at_ms,r.deleted
    from jsonb_to_recordset(changes->'claims') r(product_key text,code text,updated_at_ms bigint,deleted boolean)
    join public.catalog_products p on p.product_key=r.product_key where buylist_private.valid_catalog_gtin(r.code)
    on conflict(product_key,code) do update set updated_at_ms=excluded.updated_at_ms,deleted=excluded.deleted;

    -- Reconcile ownership without choosing a winner for ambiguous claims.
    delete from public.catalog_barcodes b where not exists(
      select 1 from public.catalog_barcode_claims c join public.catalog_products p on p.product_key=c.product_key
      where c.gtin14=b.gtin14 and not c.deleted and not p.deleted
      group by c.gtin14 having count(distinct c.product_key)=1 and min(c.product_key)=b.product_key);
    insert into public.catalog_barcodes(gtin14,product_key)
    select c.gtin14,min(c.product_key) from public.catalog_barcode_claims c join public.catalog_products p on p.product_key=c.product_key
    where not c.deleted and not p.deleted group by c.gtin14 having count(distinct c.product_key)=1
    on conflict(gtin14) do nothing;
    insert into public.catalog_migration_issues(source_revision,issue_type,entity_key,detail)
    select next_revision,'ambiguous_gtin',c.gtin14,jsonb_build_object('owners',jsonb_agg(distinct c.product_key))
    from public.catalog_barcode_claims c join public.catalog_products p on p.product_key=c.product_key
    where not c.deleted and not p.deleted group by c.gtin14 having count(distinct c.product_key)>1
    on conflict(source_revision,issue_type,entity_key) do update set detail=excluded.detail;

    insert into public.catalog_migration_issues(source_revision,issue_type,entity_key,detail)
    select next_revision,'orphan_store_product',r.store_id||'|'||r.product_key,to_jsonb(r)
    from jsonb_to_recordset(changes->'links') r(store_id text,product_key text,price_kopecks bigint,updated_at_ms bigint,deleted boolean)
    where not exists(select 1 from public.catalog_stores s where s.store_id::text=r.store_id)
       or not exists(select 1 from public.catalog_products p where p.product_key=r.product_key)
    on conflict(source_revision,issue_type,entity_key) do update set detail=excluded.detail;
    insert into public.catalog_store_products(store_id,product_key,updated_at_ms,deleted)
    select s.store_id,r.product_key,r.updated_at_ms,r.deleted
    from jsonb_to_recordset(changes->'links') r(store_id text,product_key text,price_kopecks bigint,updated_at_ms bigint,deleted boolean)
    join public.catalog_stores s on s.store_id::text=r.store_id join public.catalog_products p on p.product_key=r.product_key
    on conflict(store_id,product_key) do update set updated_at_ms=excluded.updated_at_ms,deleted=excluded.deleted;
    update public.catalog_store_products l set deleted=true where not l.deleted and (
       exists(select 1 from public.catalog_redirects d where d.source_key=l.product_key)
       or exists(select 1 from public.catalog_redirects d where d.source_key='store:'||l.store_id::text));

    -- Current price and its observed history are independent of the product.
    insert into public.catalog_price_history(store_id,product_key,observed_at_ms,source,price_kopecks)
    select l.store_id,l.product_key,stamp,'manual',r.price_kopecks
    from jsonb_to_recordset(changes->'links') r(store_id text,product_key text,price_kopecks bigint,deleted boolean)
    join public.catalog_store_products l on l.store_id::text=r.store_id and l.product_key=r.product_key
    join public.catalog_products p on p.product_key=l.product_key join public.catalog_stores s on s.store_id=l.store_id
    left join public.catalog_store_prices old on old.store_id=l.store_id and old.product_key=l.product_key
    where r.price_kopecks is not null and not l.deleted and not p.deleted and not s.deleted and old.price_kopecks is distinct from r.price_kopecks
    on conflict do nothing;
    delete from public.catalog_store_prices old using jsonb_to_recordset(changes->'links') r(store_id text,product_key text,price_kopecks bigint)
    where old.store_id::text=r.store_id and old.product_key=r.product_key and r.price_kopecks is null;
    insert into public.catalog_store_prices(store_id,product_key,price_kopecks,updated_at_ms,source)
    select l.store_id,l.product_key,r.price_kopecks,r.updated_at_ms,'manual'
    from jsonb_to_recordset(changes->'links') r(store_id text,product_key text,price_kopecks bigint,updated_at_ms bigint)
    join public.catalog_store_products l on l.store_id::text=r.store_id and l.product_key=r.product_key
    where r.price_kopecks is not null
    on conflict(store_id,product_key) do update set price_kopecks=excluded.price_kopecks,updated_at_ms=excluded.updated_at_ms,
       source=case when catalog_store_prices.price_kopecks is distinct from excluded.price_kopecks then excluded.source else catalog_store_prices.source end;
    update public.catalog_projection_state set source_revision=next_revision,source_digest=md5(next_payload),imported_at=now() where id=1;
    return 'projected';
end;
$$;
revoke all on function buylist_private.commit_catalog_delta(bigint,text,jsonb) from public, anon, authenticated;
grant execute on function buylist_private.commit_catalog_delta(bigint,text,jsonb) to authenticated;
create function public.commit_catalog_delta(expected_revision bigint,next_payload text,changes jsonb)
returns text language sql security invoker set search_path = '' as $$
 select buylist_private.commit_catalog_delta(expected_revision,next_payload,changes);
$$;
revoke all on function public.commit_catalog_delta(bigint,text,jsonb) from public, anon, authenticated;
grant execute on function public.commit_catalog_delta(bigint,text,jsonb) to authenticated;
