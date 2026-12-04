-- A product card, a chain link, an outlet quote and a fiscal purchase are
-- separate facts. Outlet observations contain no user addresses or receipt data.
create table buylist_private.catalog_outlet_price_observations (
    provider text not null check (provider in ('lenta','magnit')),
    outlet_id text not null check (outlet_id ~ '^[0-9]{1,20}$' and outlet_id !~ '^0+$'),
    product_key text not null,
    observed_at_ms bigint not null check (observed_at_ms > 0),
    price_kopecks bigint not null check (price_kopecks >= 0 and price_kopecks <= 1000000000),
    weighted boolean not null,
    price_type text not null check (char_length(price_type)<=40),
    primary key(provider,outlet_id,product_key,observed_at_ms),
    check ((provider='lenta' and product_key ~ '^lenta:[1-9][0-9]{0,18}$') or
           (provider='magnit' and product_key ~ '^custom:6d61676e-6974-8000-8000-[0-9a-f]{12}$'))
);
alter table buylist_private.catalog_outlet_price_observations enable row level security;
revoke all on buylist_private.catalog_outlet_price_observations from public,anon,authenticated,service_role;

create function buylist_private.sync_catalog_outlet_prices(p_observations jsonb,p_scopes jsonb)
returns jsonb language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null or not (select buylist_private.enabled()) then
        raise exception 'Active session required' using errcode='42501';
    end if;
    if jsonb_typeof(p_observations) is distinct from 'array' or jsonb_array_length(p_observations)>200
       or jsonb_typeof(p_scopes) is distinct from 'array' or jsonb_array_length(p_scopes)>20
       or octet_length(p_observations::text)>131072 or octet_length(p_scopes::text)>4096 then
        raise exception 'Invalid observation batch' using errcode='22023';
    end if;
    insert into buylist_private.catalog_outlet_price_observations
        (provider,outlet_id,product_key,observed_at_ms,price_kopecks,weighted,price_type)
    select o.provider,o.outlet_id,o.product_key,o.observed_at_ms,o.price_kopecks,o.weighted,o.price_type
    from jsonb_to_recordset(p_observations) as o(provider text,outlet_id text,product_key text,
        observed_at_ms bigint,price_kopecks bigint,weighted boolean,price_type text)
    left join public.catalog_redirects d on d.source_key=o.product_key
    join public.catalog_products p on p.product_key=coalesce(d.target_key,o.product_key)
    where p.wire_present and not p.deleted and p.weighted=o.weighted
        and o.observed_at_ms between 1 and (extract(epoch from clock_timestamp())*1000)::bigint+300000
        and o.price_kopecks between 0 and 1000000000
        and o.outlet_id ~ '^[0-9]{1,20}$' and o.outlet_id !~ '^0+$'
        and char_length(o.price_type)<=40
        and ((o.provider='lenta' and o.product_key ~ '^lenta:[1-9][0-9]{0,18}$') or
             (o.provider='magnit' and o.product_key ~ '^custom:6d61676e-6974-8000-8000-[0-9a-f]{12}$'))
    on conflict do nothing;
    return coalesce((
        select jsonb_agg(to_jsonb(latest)) from (
            select distinct on (o.provider,o.outlet_id,o.product_key) o.*
            from buylist_private.catalog_outlet_price_observations o
            join (select distinct provider,outlet_id from jsonb_to_recordset(p_scopes)
                as s(provider text,outlet_id text)) scope using(provider,outlet_id)
            left join public.catalog_redirects d on d.source_key=o.product_key
            join public.catalog_products p on p.product_key=coalesce(d.target_key,o.product_key)
            where p.wire_present and not p.deleted and p.weighted=o.weighted
            order by o.provider,o.outlet_id,o.product_key,o.observed_at_ms desc
        ) latest
    ),'[]'::jsonb);
end;
$$;
revoke all on function buylist_private.sync_catalog_outlet_prices(jsonb,jsonb) from public,anon,authenticated,service_role;
grant execute on function buylist_private.sync_catalog_outlet_prices(jsonb,jsonb) to authenticated;
create function public.sync_catalog_outlet_prices(p_observations jsonb,p_scopes jsonb)
returns jsonb language sql security invoker set search_path = '' as $$
    select buylist_private.sync_catalog_outlet_prices(p_observations,p_scopes);
$$;
revoke all on function public.sync_catalog_outlet_prices(jsonb,jsonb) from public,anon,authenticated,service_role;
grant execute on function public.sync_catalog_outlet_prices(jsonb,jsonb) to authenticated;
