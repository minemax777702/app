-- Migration candidate. Applied only to the disposable CI database until reviewed.
-- Keep read_catalog_rows_v2 unchanged so already installed V2 clients remain compatible.
create function buylist_private.read_catalog_rows_v2_incremental(
  since_revision bigint, since_digest text, known_rows jsonb
) returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare
  full_response jsonb;
  sections jsonb;
  section_name text;
  section_rows jsonb;
  previous jsonb;
  known_hashes jsonb;
  order_hashes jsonb;
  new_rows jsonb;
  patches jsonb := '{}'::jsonb;
  response jsonb;
begin
  -- Enforces active authenticated session, mode, revision and projection consistency.
  full_response := buylist_private.read_catalog_rows_v2(since_revision,since_digest);
  if full_response->>'mode' <> 'rows_v2' then return full_response; end if;
  if since_revision < 0 or since_revision >= (full_response->>'revision')::bigint
    or coalesce(since_digest,'') !~ '^[0-9a-f]{32}$'
    or jsonb_typeof(known_rows) is distinct from 'object'
    or octet_length(known_rows::text) > 2000000 then
    return full_response;
  end if;
  sections := (full_response->>'rows_text')::jsonb;
  if exists(select 1 from jsonb_object_keys(known_rows) k where k not in ('links','tombs','claims','stores','products'))
    or exists(select 1 from jsonb_object_keys(sections) k where jsonb_typeof(known_rows->k) is distinct from 'array') then
    return full_response;
  end if;
  for section_name,section_rows in select key,value from jsonb_each(sections) loop
    previous := known_rows->section_name;
    if exists(select 1 from jsonb_array_elements(previous) v
      where jsonb_typeof(v) <> 'string' or (v#>>'{}') !~ '^[0-9a-f]{32}$') then
      return full_response;
    end if;
    select coalesce(jsonb_object_agg(v,true),'{}'::jsonb)
      into known_hashes from jsonb_array_elements_text(previous) v;
    -- The exact row text is sent; no cross-platform JSON reserialization is assumed.
    select coalesce(jsonb_agg(digest order by ordinal),'[]'::jsonb),
      coalesce(jsonb_object_agg(digest,row_text) filter (where not (known_hashes ? digest)),'{}'::jsonb)
      into order_hashes,new_rows
      from (
        select n as ordinal, x::text as row_text, md5(x::text) as digest
        from jsonb_array_elements(section_rows) with ordinality t(x,n)
      ) q;
    if order_hashes <> previous then
      patches := patches || jsonb_build_object(section_name,jsonb_build_object('order',order_hashes,'rows',new_rows));
    end if;
  end loop;
  response := (full_response-'rows_text') || jsonb_build_object(
    'mode','delta_v2','base_revision',since_revision,'base_digest',since_digest,'sections',patches
  );
  -- An unfamiliar or very small catalog is cheaper as a full response.
  if octet_length(response::text) >= octet_length(full_response::text) then return full_response; end if;
  return response;
end;
$$;
revoke all on function buylist_private.read_catalog_rows_v2_incremental(bigint,text,jsonb) from public,anon,authenticated,service_role;
grant execute on function buylist_private.read_catalog_rows_v2_incremental(bigint,text,jsonb) to authenticated;
create function public.read_catalog_rows_v2_incremental(since_revision bigint,since_digest text,known_rows jsonb)
returns jsonb language sql stable security invoker set search_path = '' as $$
  select buylist_private.read_catalog_rows_v2_incremental(since_revision,since_digest,known_rows);
$$;
revoke all on function public.read_catalog_rows_v2_incremental(bigint,text,jsonb) from public,anon,authenticated,service_role;
grant execute on function public.read_catalog_rows_v2_incremental(bigint,text,jsonb) to authenticated;
