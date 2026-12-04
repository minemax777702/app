-- One narrowly verified receipt duplicate in the Magnit chain. Keep the
-- original identity as a redirect so all existing purchase events still resolve.
-- This maintenance is a no-op on a fresh installation.
do $$
declare
    src constant text := 'custom:b972b264-fbc7-3a83-94fa-d66e70c41994';
    dst constant text := 'custom:6d61676e-6974-8000-8000-00021cc5acef';
    shop constant uuid := '4fb736da-9ef4-3f13-b849-a89bb8fbaedb';
    rev bigint;
    stamp bigint;
    before_lists text;
begin
    if not exists(select 1 from public.catalog_products where product_key=src) then return; end if;
    select revision into rev from public.shared_catalog where id=1 and payload='rows:v2' for update;
    if rev is null or not exists(select 1 from public.catalog_projection_state
        where id=1 and source_revision=rev and wire_revision=rev and source_digest=md5('rows:v2')) then
        raise exception 'Catalog revision is not consistent';
    end if;
    if exists(select 1 from public.catalog_redirects where source_key=src and target_key=dst) then return; end if;
    if exists(select 1 from public.catalog_redirects where source_key in (src,dst)) then
        raise exception 'Unexpected catalog redirect';
    end if;
    if not exists(select 1 from public.catalog_products where product_key=src and name='АПЕЛЬСИНЫ 1кг'
        and weighted and wire_present and not deleted and primary_code='' and estimated_price_kopecks is null and cardinality(admin_card_fields)=0)
       or not exists(select 1 from public.catalog_products where product_key=dst and name='Апельсины'
        and weighted and wire_present and not deleted and primary_code='' and estimated_price_kopecks is null and cardinality(admin_card_fields)=0)
       or not exists(select 1 from public.catalog_stores where store_id=shop and name='Магнит' and not deleted)
       or (select count(*) from public.catalog_store_products where product_key=src and not deleted)<>1
       or not exists(select 1 from public.catalog_store_products where product_key=src and store_id=shop and not deleted and wire_present)
       or not exists(select 1 from public.catalog_store_products where product_key=dst and store_id=shop and not deleted and wire_present)
       or exists(select 1 from public.catalog_barcode_claims where product_key=src and not deleted)
       or exists(select 1 from public.catalog_store_prices where product_key=src)
       or exists(select 1 from public.catalog_price_history where product_key=src)
       or not exists(select 1 from public.catalog_store_prices where product_key=dst and store_id=shop and price_kopecks=12999)
       or exists(select 1 from buylist_private.catalog_family_members a join buylist_private.catalog_family_members b
           on a.product_key=src and b.product_key=dst where a.family_id<>b.family_id) then
        raise exception 'Duplicate evidence changed; review manually';
    end if;
    select md5(coalesce(string_agg(list_id::text||':'||revision::text||':'||md5(payload),',' order by list_id),'')) into before_lists from public.list_states;
    select greatest((extract(epoch from clock_timestamp())*1000)::bigint,
        coalesce((select max(updated_at_ms)+1 from public.catalog_products where product_key in(src,dst)),0),
        coalesce((select max(updated_at_ms)+1 from public.catalog_store_products where product_key in(src,dst)),0)) into stamp;
    insert into public.catalog_redirects(source_key,target_key,at_ms) values(src,dst,stamp);
    update public.catalog_products set deleted=true,updated_at_ms=stamp where product_key=src;
    update public.catalog_store_products set deleted=true,wire_deleted=true,updated_at_ms=stamp where product_key=src and not deleted;
    update public.shared_catalog set revision=rev+1 where id=1;
    update public.catalog_projection_state set source_revision=rev+1,wire_revision=rev+1,source_digest=md5('rows:v2'),imported_at=clock_timestamp() where id=1;
    if before_lists is distinct from (select md5(coalesce(string_agg(list_id::text||':'||revision::text||':'||md5(payload),',' order by list_id),'')) from public.list_states) then
        raise exception 'List states changed during maintenance';
    end if;
end;
$$;