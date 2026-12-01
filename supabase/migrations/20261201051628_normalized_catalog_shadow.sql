-- Additive, read-only shadow of the existing global catalog. Legacy data remains intact.
create table public.catalog_products (
    product_key text primary key check (product_key ~ '^(custom|lenta):[^[:space:]]+$'),
    name text not null check (length(btrim(name)) > 0),
    weighted boolean,
    image text not null default '',
    pack text not null default '',
    estimated_price_kopecks bigint check (estimated_price_kopecks >= 0),
    updated_at_ms bigint not null check (updated_at_ms >= 0),
    deleted boolean not null default false
);
create table public.catalog_stores (
    store_id uuid primary key,
    name text not null check (length(btrim(name)) > 0),
    name_key text not null check (length(btrim(name_key)) > 0),
    updated_at_ms bigint not null check (updated_at_ms >= 0),
    deleted boolean not null default false
);
create index catalog_stores_name_key_idx on public.catalog_stores(name_key);
-- Validate GTIN-8/12/13/14; store GTINs as strings, not numbers.
create function buylist_private.valid_catalog_gtin(code text)
returns boolean language sql immutable strict set search_path = '' as $$
    select case when code ~ '^([0-9]{8}|[0-9]{12}|[0-9]{13}|[0-9]{14})$'
        then code !~ '^0+$' and (
            select sum(substr(code,i,1)::integer * case when (length(code)-i)%2=0 then 1 else 3 end)
            from generate_series(1,length(code)) i
        ) % 10 = 0 else false end;
$$;
revoke all on function buylist_private.valid_catalog_gtin(text) from public, anon, authenticated;
grant execute on function buylist_private.valid_catalog_gtin(text) to authenticated;
-- Raw source claims retain the old format and tombstones; no store ID.
create table public.catalog_barcode_claims (
    product_key text not null references public.catalog_products(product_key),
    code text not null check (buylist_private.valid_catalog_gtin(code)),
    gtin14 text generated always as (lpad(code,14,'0')) stored,
    updated_at_ms bigint not null check (updated_at_ms >= 0),
    deleted boolean not null default false,
    primary key(product_key,code)
);
create index catalog_barcode_claims_gtin_idx on public.catalog_barcode_claims(gtin14) where not deleted;
-- Exactly one resolved owner of each unambiguous active GTIN.
create table public.catalog_barcodes (
    gtin14 text primary key check (length(gtin14)=14 and buylist_private.valid_catalog_gtin(gtin14)),
    product_key text not null references public.catalog_products(product_key)
);
create index catalog_barcodes_product_idx on public.catalog_barcodes(product_key);
create table public.catalog_store_products (
    store_id uuid not null references public.catalog_stores(store_id),
    product_key text not null references public.catalog_products(product_key),
    updated_at_ms bigint not null check (updated_at_ms >= 0),
    deleted boolean not null default false,
    primary key(store_id,product_key)
);
create index catalog_store_products_product_idx on public.catalog_store_products(product_key);
create table public.catalog_store_prices (
    store_id uuid not null,
    product_key text not null,
    price_kopecks bigint not null check (price_kopecks >= 0),
    updated_at_ms bigint not null check (updated_at_ms >= 0),
    source text not null default 'manual' check(source in ('manual','receipt','api','import')),
    primary key(store_id,product_key),
    foreign key(store_id,product_key) references public.catalog_store_products(store_id,product_key)
);
-- Price history is additive: never fabricate past observations from current prices.
create table public.catalog_price_history (
    store_id uuid not null,
    product_key text not null,
    observed_at_ms bigint not null check(observed_at_ms >= 0),
    source text not null check(source in ('manual','receipt','api','import')),
    price_kopecks bigint not null check(price_kopecks >= 0),
    primary key(store_id,product_key,observed_at_ms,source),
    foreign key(store_id,product_key) references public.catalog_store_products(store_id,product_key)
);
create table public.catalog_migration_issues (
    source_revision bigint not null,
    issue_type text not null,
    entity_key text not null,
    detail jsonb not null,
    primary key(source_revision,issue_type,entity_key)
);
create table public.catalog_projection_state (
    id integer primary key check(id=1),
    source_revision bigint not null check(source_revision>=0),
    source_digest text not null check(source_digest ~ '^[0-9a-f]{32}$'),
    imported_at timestamptz not null default now()
);
-- Staged data is not writable by client roles; only enabled users can read
-- normalized catalog rows. Migration diagnostics are admin-only.
do $$
declare t text;
begin
    foreach t in array array['catalog_products','catalog_stores','catalog_barcode_claims','catalog_barcodes','catalog_store_products','catalog_store_prices','catalog_price_history','catalog_migration_issues','catalog_projection_state'] loop
        execute format('alter table public.%I enable row level security',t);
        execute format('revoke all on table public.%I from public, anon, authenticated',t);
        execute format('grant select on table public.%I to authenticated',t);
        if t = 'catalog_migration_issues' then
            execute format('create policy catalog_admin_read on public.%I for select to authenticated using ((select buylist_private.enabled()) and (select buylist_private.is_admin()))',t);
        else
            execute format('create policy catalog_active_read on public.%I for select to authenticated using ((select buylist_private.enabled()))',t);
        end if;
    end loop;
end $$;
