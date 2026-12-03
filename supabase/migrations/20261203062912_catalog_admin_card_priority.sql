-- Field-level administrator authority is separate from all price tables and purchase history.
-- The extra product columns travel in the existing V2 JSON row; older clients ignore them.
alter table public.catalog_products
    add column admin_card_fields text[] not null default '{}',
    add column admin_card_codes text[] not null default '{}',
    add column admin_card_revision bigint not null default 0,
    add constraint catalog_admin_fields_valid check (
        admin_card_fields <@ array['name','pack','weighted','barcodes']::text[]
        and admin_card_revision >= 0
    );

create function buylist_private.guard_admin_catalog_card()
returns trigger language plpgsql set search_path = '' as $$
begin
    -- Only the explicit admin RPC updates this revision. Normal sync, including
    -- sync initiated from an administrator's offline device, does not change it.
    if new.admin_card_revision <> old.admin_card_revision then
        if new.admin_card_revision <> old.admin_card_revision + 1
            or auth.uid() is null or not (select buylist_private.enabled())
            or not (select buylist_private.is_admin()) then
            raise exception 'Administrator card revision required' using errcode='42501';
        end if;
        return new;
    end if;
    new.admin_card_fields := old.admin_card_fields;
    new.admin_card_codes := old.admin_card_codes;
    if 'name' = any(old.admin_card_fields) then new.name := old.name; end if;
    if 'pack' = any(old.admin_card_fields) then new.pack := old.pack; end if;
    if 'weighted' = any(old.admin_card_fields) then new.weighted := old.weighted; end if;
    if 'barcodes' = any(old.admin_card_fields) then new.primary_code := old.primary_code; end if;
    -- Deliberately do not override estimated_price_kopecks, updated_at_ms or
    -- any store-price row. Identity deletion/redirect has its existing semantics.
    return new;
end;
$$;
revoke all on function buylist_private.guard_admin_catalog_card() from public,anon,authenticated,service_role;
create trigger guard_admin_catalog_card before update on public.catalog_products
    for each row execute function buylist_private.guard_admin_catalog_card();

create function buylist_private.guard_admin_catalog_claim()
returns trigger language plpgsql set search_path = '' as $$
declare fields text[]; codes text[];
begin
    select admin_card_fields,admin_card_codes into fields,codes
        from public.catalog_products where product_key=new.product_key;
    if 'barcodes'=any(fields) and not exists(
        select 1 from public.catalog_redirects where source_key=new.product_key
    ) then
        new.deleted := not (new.code=any(codes));
        if not new.deleted then new.wire_present := true; end if;
    end if;
    return new;
end;
$$;
revoke all on function buylist_private.guard_admin_catalog_claim() from public,anon,authenticated,service_role;
create trigger guard_admin_catalog_claim before insert or update on public.catalog_barcode_claims
    for each row execute function buylist_private.guard_admin_catalog_claim();

-- A confirmed duplicate merge is an explicit administrator action. Keep the
-- target's protected code set complete when its source identity is redirected.
create function buylist_private.extend_protected_codes_on_merge()
returns trigger language plpgsql set search_path = '' as $$
declare combined text[];
begin
    if new.source_key not like 'custom:%' then return new; end if;
    if not exists(select 1 from public.catalog_products where product_key=new.target_key
        and 'barcodes'=any(admin_card_fields)) then return new; end if;
    select coalesce(array_agg(distinct code order by code),'{}'::text[]) into combined
    from (
        select unnest(admin_card_codes) as code from public.catalog_products where product_key=new.target_key
        union
        select c.code from public.catalog_barcode_claims c where c.product_key=new.source_key and c.wire_present and not c.deleted
    ) q;
    update public.catalog_products set admin_card_codes=combined,
        primary_code=case when primary_code=any(combined) then primary_code else coalesce(combined[1],'') end,
        admin_card_revision=admin_card_revision+1 where product_key=new.target_key;
    return new;
end;
$$;
revoke all on function buylist_private.extend_protected_codes_on_merge() from public,anon,authenticated,service_role;
create trigger extend_protected_codes_on_merge after insert on public.catalog_redirects
    for each row execute function buylist_private.extend_protected_codes_on_merge();

create function buylist_private.admin_save_catalog_card(expected_revision bigint, target_key text, patch jsonb)
returns boolean language plpgsql security definer set search_path = '' as $$
declare
    card public.catalog_products%rowtype;
    fields text[];
    codes text[];
    claim_rows jsonb := '[]'::jsonb;
    claim_meta jsonb := '[]'::jsonb;
    stamp bigint;
begin
    if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin()) then
        raise exception 'Administrator required' using errcode='42501';
    end if;
    if jsonb_typeof(patch) is distinct from 'object' or patch='{}'::jsonb or octet_length(patch::text)>16384
        or exists(select 1 from jsonb_object_keys(patch) k where k not in ('name','pack','weighted','barcodes','release_fields')) then
        raise exception 'Invalid card patch' using errcode='22023';
    end if;
    perform id from public.shared_catalog where id=1 and revision=expected_revision and payload='rows:v2' for update;
    if not found then return false; end if;
    select * into card from public.catalog_products
        where product_key=target_key and wire_present and not deleted for update;
    if not found then raise exception 'Product not found' using errcode='22023'; end if;
    fields:=card.admin_card_fields;
    codes:=card.admin_card_codes;
    if patch ? 'release_fields' then
        if jsonb_typeof(patch->'release_fields') is distinct from 'array' or exists(
            select 1 from jsonb_array_elements(patch->'release_fields') v
            where jsonb_typeof(v) <> 'string' or (v#>>'{}') not in ('name','pack','weighted','barcodes')
        ) then raise exception 'Invalid released fields' using errcode='22023'; end if;
        select coalesce(array_agg(f order by f),'{}'::text[]) into fields
            from unnest(fields) f where not (patch->'release_fields' ? f);
        if not ('barcodes'=any(fields)) then codes:='{}'; end if;
    end if;
    if patch ? 'name' then
        if jsonb_typeof(patch->'name') <> 'string' or char_length(btrim(patch->>'name')) not between 1 and 200 then
            raise exception 'Invalid product name' using errcode='22023';
        end if;
        card.name:=btrim(patch->>'name');
        fields:=array_append(fields,'name');
    end if;
    if patch ? 'pack' then
        if target_key not like 'lenta:%' or jsonb_typeof(patch->'pack') <> 'string' or char_length(patch->>'pack')>200 then
            raise exception 'Invalid package' using errcode='22023';
        end if;
        card.pack:=btrim(patch->>'pack');
        fields:=array_append(fields,'pack');
    end if;
    if patch ? 'weighted' then
        if jsonb_typeof(patch->'weighted') <> 'boolean' then
            raise exception 'Invalid unit' using errcode='22023';
        end if;
        card.weighted:=(patch->>'weighted')::boolean;
        fields:=array_append(fields,'weighted');
    end if;
    if patch ? 'barcodes' then
        if jsonb_typeof(patch->'barcodes') is distinct from 'array' or jsonb_array_length(patch->'barcodes')>100 or exists(
            select 1 from jsonb_array_elements(patch->'barcodes') v
            where jsonb_typeof(v) <> 'string' or not coalesce(buylist_private.valid_catalog_gtin(v#>>'{}'),false)
        ) then raise exception 'Invalid barcode' using errcode='22023'; end if;
        select coalesce(array_agg(distinct code order by code),'{}'::text[]) into codes
            from jsonb_array_elements_text(patch->'barcodes') code;
        if exists(select 1 from public.catalog_barcode_claims c
            join public.catalog_products p using(product_key)
            where c.product_key<>target_key and not c.deleted and not p.deleted and c.wire_present and p.wire_present
                and c.gtin14 in (select lpad(code,14,'0') from unnest(codes) code)) then
            raise exception 'Barcode belongs to another product' using errcode='22023';
        end if;
        card.primary_code:=case when card.primary_code=any(codes) then card.primary_code else coalesce(codes[1],'') end;
        fields:=array_append(fields,'barcodes');
    end if;
    select coalesce(array_agg(distinct f order by f),'{}'::text[]) into fields from unnest(fields) f;
    stamp:=greatest(floor(extract(epoch from clock_timestamp())*1000)::bigint,card.updated_at_ms+1,
        coalesce((select max(updated_at_ms)+1 from public.catalog_barcode_claims where product_key=target_key),0));
    update public.catalog_products set name=card.name,pack=card.pack,weighted=card.weighted,
        primary_code=card.primary_code,admin_card_fields=fields,admin_card_codes=codes,
        admin_card_revision=admin_card_revision+1,updated_at_ms=stamp where product_key=target_key;
    if patch ? 'barcodes' then
        select coalesce(jsonb_agg(jsonb_build_object('product_key',target_key,'code',code,'updated_at_ms',stamp,
            'deleted',not (code=any(codes))) order by code),'[]'::jsonb),
            coalesce(jsonb_agg(jsonb_build_object('product_key',target_key,'code',code,'present',true) order by code),'[]'::jsonb)
        into claim_rows,claim_meta
        from (select c.code from public.catalog_barcode_claims c where c.product_key=target_key
            union select unnest(codes)) q;
    end if;
    -- The regular V2 transaction advances the revision and rebuilds barcode
    -- ownership and diagnostics. No links or price rows are submitted.
    if buylist_private.commit_catalog_rows_v2(expected_revision,
        jsonb_build_object('products','[]'::jsonb,'stores','[]'::jsonb,'claims',claim_rows,'links','[]'::jsonb),
        jsonb_build_object('products','[]'::jsonb,'stores','[]'::jsonb,'claims',claim_meta,'links','[]'::jsonb,'tombs','[]'::jsonb)
    ) <> 'projected' then raise exception 'Catalog card commit failed' using errcode='40001'; end if;
    return true;
end;
$$;
revoke all on function buylist_private.admin_save_catalog_card(bigint,text,jsonb) from public,anon,authenticated,service_role;
grant execute on function buylist_private.admin_save_catalog_card(bigint,text,jsonb) to authenticated;
create function public.admin_save_catalog_card(expected_revision bigint,target_key text,patch jsonb)
returns boolean language sql security invoker set search_path = '' as $$
    select buylist_private.admin_save_catalog_card(expected_revision,target_key,patch);
$$;
revoke all on function public.admin_save_catalog_card(bigint,text,jsonb) from public,anon,authenticated,service_role;
grant execute on function public.admin_save_catalog_card(bigint,text,jsonb) to authenticated;
