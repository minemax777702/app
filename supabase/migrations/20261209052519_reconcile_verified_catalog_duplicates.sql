-- Reconcile all currently verified weighted duplicates; no private list or
-- fiscal data is rewritten. The old identities remain reserved in the same
-- protected redirect ledger used by manual merges.
do $$
declare
    pair record;
    rev bigint;
    stamp bigint;
    merged integer := 0;
    before_lists text;
begin
    select revision into rev from public.shared_catalog where id=1 and payload='rows:v2' for update;
    if rev is null then return; end if;
    if not exists(select 1 from public.catalog_projection_state where id=1
        and source_revision=rev and wire_revision=rev and source_digest=md5('rows:v2')) then
        raise exception 'Catalog revision is not consistent';
    end if;
    select md5(coalesce(string_agg(list_id::text||':'||revision::text||':'||md5(payload),',' order by list_id),'')) into before_lists from public.list_states;
    for pair in
        with normalized as (
            select p.*, trim(regexp_replace(regexp_replace(lower(translate(p.name,'Ёё','Ее')),
                '[[:space:],;()\-]+(весов[[:alpha:]]*|развес[[:alpha:]]*|на[[:space:]]+вес|вес\.?|1([.,]0+)?[[:space:]]*(кг|kg))[[:space:],;.)]*$', '', 'i'),
                '[^[:alnum:].%]+', ' ', 'g')) as normalized_name,
                case when p.product_key like 'lenta:%' then 'lenta'
                when p.product_key like 'custom:6d61676e-6974-8000-8000-%' or exists(
                    select 1 from public.catalog_redirects d where d.target_key=p.product_key and d.source_key like 'custom:6d61676e-6974-8000-8000-%') then 'magnit'
                else null end as provider
            from public.catalog_products p where p.wire_present and not p.deleted and p.weighted is true
        ), eligible as (
            select a.product_key as source_key,b.product_key as target_key,a.provider as source_provider
            from normalized a join normalized b on a.normalized_name=b.normalized_name and a.product_key<>b.product_key
            where a.product_key like 'custom:%' and b.provider is not null and length(a.normalized_name)>1
            and a.primary_code='' and a.estimated_price_kopecks is null and cardinality(a.admin_card_fields)=0
            and not exists(select 1 from public.catalog_barcode_claims c where c.product_key=a.product_key and not c.deleted)
            and not exists(select 1 from public.catalog_redirects d where d.source_key in(a.product_key,b.product_key))
            and (select count(*) from normalized x where x.provider=b.provider and x.normalized_name=b.normalized_name)=1
            and (
                (a.provider='magnit' and b.provider='lenta'
                and (select count(*) from normalized x where x.provider='magnit' and x.normalized_name=a.normalized_name)=1
                and not exists(select 1 from public.catalog_redirects d where d.target_key=b.product_key and d.source_key like 'custom:6d61676e-6974-8000-8000-%')
                and exists(select 1 from public.catalog_store_products l join public.catalog_stores s using(store_id)
                    where l.product_key=a.product_key and not l.deleted and not s.deleted and lower(s.name)='магнит'))
                or (a.provider is null and a.product_key ~ '^custom:[0-9a-f]{8}-[0-9a-f]{4}-3[0-9a-f]{3}-[0-9a-f]{4}-[0-9a-f]{12}$'
                and not exists(select 1 from public.catalog_store_prices pr where pr.product_key=a.product_key)
                and (select count(*) from public.catalog_store_products l join public.catalog_stores s using(store_id)
                    where l.product_key=a.product_key and not l.deleted and not s.deleted)=1
                and exists(select 1 from public.catalog_store_products l join public.catalog_stores s using(store_id)
                    where l.product_key=a.product_key and not l.deleted and not s.deleted
                    and lower(s.name)=case b.provider when 'magnit' then 'магнит' else 'лента' end)))
            and not exists(select 1 from public.catalog_store_prices x join public.catalog_store_prices y using(store_id)
                where x.product_key=a.product_key and y.product_key=b.product_key and x.price_kopecks<>y.price_kopecks)
            and not exists(select 1 from buylist_private.catalog_family_members x join buylist_private.catalog_family_members y on x.family_id<>y.family_id
                where x.product_key=a.product_key and y.product_key=b.product_key)
        )
        select * from eligible e where (select count(*) from eligible x where x.source_key=e.source_key)=1
        order by (source_provider is not null), source_key
    loop
        -- Recheck after each merge, since a prior candidate may have changed a link.
        if exists(select 1 from public.catalog_redirects d where d.source_key in(pair.source_key,pair.target_key))
           or exists(select 1 from public.catalog_store_prices x join public.catalog_store_prices y using(store_id)
               where x.product_key=pair.source_key and y.product_key=pair.target_key and x.price_kopecks<>y.price_kopecks)
           or exists(select 1 from public.catalog_price_history x join public.catalog_price_history y
                on x.store_id=y.store_id and x.observed_at_ms=y.observed_at_ms and x.source=y.source
                where x.product_key=pair.source_key and y.product_key=pair.target_key and x.price_kopecks<>y.price_kopecks)
        then continue; end if;
        select greatest((extract(epoch from clock_timestamp())*1000)::bigint,
            coalesce((select max(updated_at_ms)+1 from public.catalog_products where product_key in(pair.source_key,pair.target_key)),0),
            coalesce((select max(updated_at_ms)+1 from public.catalog_store_products where product_key in(pair.source_key,pair.target_key)),0)) into stamp;

        insert into public.catalog_store_products(store_id,product_key,updated_at_ms,deleted,wire_present,wire_deleted)
            select l.store_id,pair.target_key,stamp,false,true,false
            from public.catalog_store_products l join public.catalog_stores s using(store_id)
            where l.product_key=pair.source_key and not l.deleted and not s.deleted
            on conflict(store_id,product_key) do update set updated_at_ms=excluded.updated_at_ms,deleted=false,wire_present=true,wire_deleted=false;
        insert into public.catalog_store_prices(store_id,product_key,price_kopecks,updated_at_ms,source)
            select x.store_id,pair.target_key,x.price_kopecks,x.updated_at_ms,x.source
            from public.catalog_store_prices x join public.catalog_store_products l on l.store_id=x.store_id and l.product_key=pair.target_key
            where x.product_key=pair.source_key and not l.deleted
            on conflict(store_id,product_key) do nothing;
        insert into public.catalog_price_history(store_id,product_key,observed_at_ms,source,price_kopecks)
            select x.store_id,pair.target_key,x.observed_at_ms,x.source,x.price_kopecks
            from public.catalog_price_history x join public.catalog_store_products l on l.store_id=x.store_id and l.product_key=pair.target_key
            where x.product_key=pair.source_key
            on conflict(store_id,product_key,observed_at_ms,source) do nothing;
        insert into public.catalog_redirects(source_key,target_key,at_ms) values(pair.source_key,pair.target_key,stamp);
        update public.catalog_products set deleted=true,updated_at_ms=stamp where product_key=pair.source_key;
        update public.catalog_store_products set deleted=true,wire_deleted=true,updated_at_ms=stamp
            where product_key=pair.source_key and not deleted;
        merged:=merged+1;
    end loop;
    if merged>0 then
        update public.shared_catalog set revision=rev+1 where id=1;
        update public.catalog_projection_state set source_revision=rev+1,wire_revision=rev+1,source_digest=md5('rows:v2'),imported_at=clock_timestamp() where id=1;
    end if;
    if before_lists is distinct from (select md5(coalesce(string_agg(list_id::text||':'||revision::text||':'||md5(payload),',' order by list_id),'')) from public.list_states) then
        raise exception 'List states changed during reconciliation';
    end if;
end;
$$;
