-- Migration bridge only. The legacy snapshot remains authoritative until cutover.
-- Rebuild the constrained projection without deleting source records or price history.
create function buylist_private.refresh_catalog_projection(expected_revision bigint, source_rows jsonb)
returns boolean language plpgsql security definer set search_path = '' as $$
declare legacy_digest text; stamp bigint := floor(extract(epoch from clock_timestamp()) * 1000)::bigint;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin()) then
        raise exception 'Administrator required' using errcode = '42501';
    end if;
    select md5(payload) into legacy_digest from public.shared_catalog where id=1 and revision=expected_revision for update;
    if not found then return false; end if;
    if jsonb_typeof(source_rows) <> 'object' or octet_length(source_rows::text) > 33554432
       or exists(select 1 from unnest(array['products','stores','claims','links']) as k where jsonb_typeof(source_rows->k) is distinct from 'array') then
        raise exception 'Invalid catalog projection' using errcode='22023';
    end if;

    -- Keep removed identities for historic foreign keys; absence is not a hard delete.
    update public.catalog_products set deleted=true where not deleted and product_key not in
        (select r.product_key from jsonb_to_recordset(source_rows->'products') r(product_key text));
    insert into public.catalog_products(product_key,name,weighted,image,pack,estimated_price_kopecks,updated_at_ms,deleted)
    select r.* from jsonb_to_recordset(source_rows->'products') r(product_key text,name text,weighted boolean,image text,pack text,estimated_price_kopecks bigint,updated_at_ms bigint,deleted boolean)
    on conflict(product_key) do update set name=excluded.name,weighted=excluded.weighted,image=excluded.image,
        pack=excluded.pack,estimated_price_kopecks=excluded.estimated_price_kopecks,updated_at_ms=excluded.updated_at_ms,deleted=excluded.deleted;

    update public.catalog_stores set deleted=true where not deleted and store_id not in
        (select r.store_id from jsonb_to_recordset(source_rows->'stores') r(store_id uuid));
    insert into public.catalog_stores(store_id,name,name_key,updated_at_ms,deleted)
    select r.* from jsonb_to_recordset(source_rows->'stores') r(store_id uuid,name text,name_key text,updated_at_ms bigint,deleted boolean)
    on conflict(store_id) do update set name=excluded.name,name_key=excluded.name_key,updated_at_ms=excluded.updated_at_ms,deleted=excluded.deleted;

    -- Registered redirects win even if an old client resurrected a source row.
    update public.catalog_products p set deleted=true from public.catalog_redirects d where d.source_key=p.product_key;
    update public.catalog_stores s set deleted=true from public.catalog_redirects d where d.source_key='store:'||s.store_id::text;

    insert into public.catalog_migration_issues(source_revision,issue_type,entity_key,detail)
    select expected_revision,'invalid_barcode_claim',r.product_key||'|'||r.code,to_jsonb(r)
    from jsonb_to_recordset(source_rows->'claims') r(product_key text,code text,updated_at_ms bigint,deleted boolean)
    where not coalesce(buylist_private.valid_catalog_gtin(r.code),false) or not exists(select 1 from public.catalog_products p where p.product_key=r.product_key)
    on conflict(source_revision,issue_type,entity_key) do update set detail=excluded.detail;

    update public.catalog_barcode_claims set deleted=true where not deleted and (product_key,code) not in
        (select r.product_key,r.code from jsonb_to_recordset(source_rows->'claims') r(product_key text,code text));
    insert into public.catalog_barcode_claims(product_key,code,updated_at_ms,deleted)
    select r.product_key,r.code,r.updated_at_ms,r.deleted
    from jsonb_to_recordset(source_rows->'claims') r(product_key text,code text,updated_at_ms bigint,deleted boolean)
    join public.catalog_products p on p.product_key=r.product_key
    where buylist_private.valid_catalog_gtin(r.code)
    on conflict(product_key,code) do update set updated_at_ms=excluded.updated_at_ms,deleted=excluded.deleted;

    delete from public.catalog_barcodes;
    insert into public.catalog_barcodes(gtin14,product_key)
    select c.gtin14,min(c.product_key) from public.catalog_barcode_claims c
    join public.catalog_products p on p.product_key=c.product_key
    where not c.deleted and not p.deleted group by c.gtin14 having count(distinct c.product_key)=1;
    insert into public.catalog_migration_issues(source_revision,issue_type,entity_key,detail)
    select expected_revision,'ambiguous_gtin',c.gtin14,jsonb_build_object('owners',jsonb_agg(distinct c.product_key))
    from public.catalog_barcode_claims c join public.catalog_products p on p.product_key=c.product_key
    where not c.deleted and not p.deleted group by c.gtin14 having count(distinct c.product_key)>1
    on conflict(source_revision,issue_type,entity_key) do update set detail=excluded.detail;

    insert into public.catalog_migration_issues(source_revision,issue_type,entity_key,detail)
    select expected_revision,'orphan_store_product',r.store_id||'|'||r.product_key,to_jsonb(r)
    from jsonb_to_recordset(source_rows->'links') r(store_id text,product_key text,price_kopecks bigint,updated_at_ms bigint,deleted boolean)
    where not exists(select 1 from public.catalog_stores s where s.store_id::text=r.store_id)
       or not exists(select 1 from public.catalog_products p where p.product_key=r.product_key)
    on conflict(source_revision,issue_type,entity_key) do update set detail=excluded.detail;

    update public.catalog_store_products set deleted=true where not deleted and (store_id::text,product_key) not in
        (select r.store_id,r.product_key from jsonb_to_recordset(source_rows->'links') r(store_id text,product_key text));
    insert into public.catalog_store_products(store_id,product_key,updated_at_ms,deleted)
    select s.store_id,r.product_key,r.updated_at_ms,r.deleted
    from jsonb_to_recordset(source_rows->'links') r(store_id text,product_key text,price_kopecks bigint,updated_at_ms bigint,deleted boolean)
    join public.catalog_stores s on s.store_id::text=r.store_id join public.catalog_products p on p.product_key=r.product_key
    on conflict(store_id,product_key) do update set updated_at_ms=excluded.updated_at_ms,deleted=excluded.deleted;
    update public.catalog_store_products l set deleted=true
    where exists(select 1 from public.catalog_products p where p.product_key=l.product_key and p.deleted)
       or exists(select 1 from public.catalog_stores s where s.store_id=l.store_id and s.deleted);

    -- Observe changed current catalog prices at import time, not a fictional historical receipt time.
    insert into public.catalog_price_history(store_id,product_key,observed_at_ms,source,price_kopecks)
    select l.store_id,l.product_key,stamp,'import',r.price_kopecks
    from jsonb_to_recordset(source_rows->'links') r(store_id text,product_key text,price_kopecks bigint,updated_at_ms bigint,deleted boolean)
    join public.catalog_store_products l on l.store_id::text=r.store_id and l.product_key=r.product_key
    left join public.catalog_store_prices old on old.store_id=l.store_id and old.product_key=l.product_key
    where r.price_kopecks is not null and not l.deleted and old.price_kopecks is distinct from r.price_kopecks
    on conflict do nothing;
    delete from public.catalog_store_prices old where not exists(
        select 1 from jsonb_to_recordset(source_rows->'links') r(store_id text,product_key text,price_kopecks bigint)
        where r.store_id=old.store_id::text and r.product_key=old.product_key and r.price_kopecks is not null);
    insert into public.catalog_store_prices(store_id,product_key,price_kopecks,updated_at_ms,source)
    select l.store_id,l.product_key,r.price_kopecks,r.updated_at_ms,'import'
    from jsonb_to_recordset(source_rows->'links') r(store_id text,product_key text,price_kopecks bigint,updated_at_ms bigint)
    join public.catalog_store_products l on l.store_id::text=r.store_id and l.product_key=r.product_key
    where r.price_kopecks is not null
    on conflict(store_id,product_key) do update set price_kopecks=excluded.price_kopecks,updated_at_ms=excluded.updated_at_ms,source=excluded.source;

    insert into public.catalog_projection_state(id,source_revision,source_digest) values(1,expected_revision,legacy_digest)
    on conflict(id) do update set source_revision=excluded.source_revision,source_digest=excluded.source_digest,imported_at=now();
    return true;
end;
$$;
revoke all on function buylist_private.refresh_catalog_projection(bigint,jsonb) from public, anon, authenticated;
grant execute on function buylist_private.refresh_catalog_projection(bigint,jsonb) to authenticated;
create function public.refresh_catalog_projection(expected_revision bigint, source_rows jsonb)
returns boolean language sql security invoker set search_path = '' as $$
    select buylist_private.refresh_catalog_projection(expected_revision,source_rows);
$$;
revoke all on function public.refresh_catalog_projection(bigint,jsonb) from public, anon, authenticated;
grant execute on function public.refresh_catalog_projection(bigint,jsonb) to authenticated;

create function public.catalog_projection_status()
returns jsonb language sql stable security invoker set search_path = '' as $$
    select jsonb_build_object(
        'revision', c.revision,
        'imported_revision', s.source_revision,
        'current', coalesce(s.source_revision=c.revision and s.source_digest=md5(c.payload),false),
        'products', (select count(*) from public.catalog_products where not deleted),
        'stores', (select count(*) from public.catalog_stores where not deleted),
        'gtins', (select count(*) from public.catalog_barcodes),
        'links', (select count(*) from public.catalog_store_products l join public.catalog_stores s on s.store_id=l.store_id join public.catalog_products p on p.product_key=l.product_key where not l.deleted and not s.deleted and not p.deleted),
        'prices', (select count(*) from public.catalog_store_prices),
        'issues', (select count(*) from public.catalog_migration_issues i where i.source_revision=s.source_revision)
    ) from public.shared_catalog c left join public.catalog_projection_state s on s.id=c.id
    where c.id=1 and (select buylist_private.enabled()) and (select buylist_private.is_admin());
$$;
revoke all on function public.catalog_projection_status() from public, anon, authenticated;
grant execute on function public.catalog_projection_status() to authenticated;
