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
    select exists(select 1 from public.catalog_projection_state where id=1 and source_revision=expected_revision and wire_revision=expected_revision) into ready;
    if rebuild then
      insert into buylist_private.catalog_repair_backups(revision,payload,source_digest,reason)
      select revision,payload,md5(payload),'Client repair of legacy catalog residue' from public.shared_catalog where id=1
      on conflict(revision) do nothing;
    end if;
    result := buylist_private.commit_catalog_feed(expected_revision,next_payload,changes,row_patch);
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
-- A repeated admin preparation must re-evaluate the current revision, not retain
-- diagnostics from a previous failed projection of that same revision.
create or replace function buylist_private.prepare_catalog_relational(expected_revision bigint,expected_digest text,source_rows jsonb,wire_meta jsonb)
returns boolean language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null or not (select buylist_private.enabled()) or not (select buylist_private.is_admin()) then
      raise exception 'Administrator required' using errcode='42501';
    end if;
    perform id from public.shared_catalog where id=1 and revision=expected_revision and md5(payload)=expected_digest for update;
    if not found then return false; end if;
    delete from public.catalog_migration_issues where source_revision=expected_revision;
    if not buylist_private.refresh_catalog_projection(expected_revision,source_rows) then return false; end if;
    perform buylist_private.apply_catalog_wire_metadata(wire_meta,true);
    update public.catalog_projection_state set wire_revision=expected_revision where id=1;
    return true;
end;
$$;
