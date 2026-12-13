#!/usr/bin/env python3
import os, json, urllib.request, urllib.error, subprocess, uuid, time, zlib, base64, struct, hashlib
from contextlib import contextmanager
URL="http://127.0.0.1:54321"
key=os.environ["CAPTURE_SERVICE_KEY"]
def request(path, data, token=key):
    req=urllib.request.Request(URL+path, json.dumps(data).encode(), {"apikey":token,"Authorization":"Bearer "+token,"Content-Type":"application/json"})
    with urllib.request.urlopen(req,timeout=20) as r: return json.load(r)
def sql(query):
    return subprocess.check_output(["psql",os.environ["CAPTURE_DB_URL"],"-XAt","-v","ON_ERROR_STOP=1","-c",query],text=True).strip()
def quote(s): return "'"+str(s).replace("'","''")+"'"
def uid(): return str(uuid.uuid4())
def user(alias,name):
    r=request("/auth/v1/admin/users",{"email":alias+"@example.test","password":"CaptureOnly-2026!","email_confirm":True,"user_metadata":{"display_name":name}})
    return str(uuid.UUID(r["id"]))
admin=user("admin","Алексей")
member=user("member","Мария")
inactive=user("inactive","Олег")
sql(f"update public.profiles set role='admin' where id='{admin}'; update public.profiles set active=false where id='{inactive}'")
for name in ("Семья","Дача","Пустая группа"):
    g=uid()
    sql(f"insert into public.groups(id,owner_id,name) values('{g}','{admin}',{quote(name)})")
    if name!="Пустая группа":
        sql(f"insert into public.group_members(group_id,user_id) values('{g}','{member}')")
        sql(f"insert into public.shopping_lists(group_id,name) values('{g}','Покупки на неделю')")
# SyncCodec v15: zigzag integers, UTF-8 strings, zlib compression and attached receipts.
# Keep this fixture synchronized with SyncCodec.kt.
now=int(time.time()*1000)-10000
b=bytearray()
def n(v):
    v=(v<<1)^(v>>63)
    while v>127: b.append((v&127)|128); v>>=7
    b.append(v)
def s(v):
    v=v.encode();n(len(v));b.extend(v)
products=[("Молоко 1,4 л",12999,False),("Хлеб ржаной",8999,False),("Яблоки",11999,True),("Яйца С0",10999,False),("Пакет",-1,False)]
ids=[uid() for _ in products]
stores=[(uid(),name) for name in ("Лента","Магнит","Пятёрочка","Красное и Белое")]
archive_ids=[uid() for _ in range(3)]
def purchase_event(index, bought_at):
    # ShoppingTotals.kt uses Java DataOutputStream. Fixture strings contain
    # only non-NUL BMP characters, so ordinary UTF-8 matches modified UTF-8.
    def utf(value):
        data=value.encode("utf-8")
        assert "\x00" not in value and all(ord(c)<=0xffff for c in value)
        return struct.pack(">H",len(data))+data
    name,price,_=products[index]
    data=(utf(uid())+struct.pack(">q",0)+utf(name)+struct.pack(">q",price)
        +utf("manual")+struct.pack(">iq",1,bought_at)+utf(admin)+utf("")+utf("")
        +struct.pack(">q?i",0,False,-1)+utf(ids[index])+utf(stores[0][0])+struct.pack(">q",0))
    return base64.b64encode(data).decode("ascii")
# Every V3 payload is one complete current-codec record.
sections=("users","items","history","legacy_prices","hidden","archives","tombs","products",
          "product_barcodes","custom_products","stores","custom_barcodes","store_products","receipts","receipt_links")
fixture_rows=[]
def tuple_key(*parts):
    return "".join(str(len(part))+":"+part for part in parts)
def wire_row(section, row_key, body):
    assert section in sections
    encoded=bytearray([15])
    for current in sections:
        encoded.append(2 if current==section else 0)
        if current==section:
            encoded.extend(body)
    return dict(section=section,row_key=row_key,payload=base64.b64encode(zlib.compress(encoded,9)).decode("ascii"))
@contextmanager
def record(section, row_key):
    global b
    b=bytearray()
    yield
    fixture_rows.append(wire_row(section,row_key,b))
def sha256_text(value):
    return hashlib.sha256(value.encode("utf-8")).hexdigest()
def row_digest(rows):
    return sha256_text("".join(sorted(sha256_text(r["section"])+sha256_text(r["row_key"])+sha256_text(r["payload"]) for r in rows)))
def write_item(i, quantity):
    name,price,weighted=products[i]
    s(name);n(now);n(now);b.append(0);s(admin);n(quantity);s("");n(0);n(750 if weighted else -1);s(ids[i])
for u,name in ((admin,"Алексей"),(member,"Мария")):
    with record("users",u):
        s(u);s(name);n(now)
for i,(name,price,weighted) in enumerate(products):
    with record("items","custom:"+ids[i]):
        write_item(i,1 if i!=1 else 2)
for i in range(3):
    with record("archives",archive_ids[i]):
        completed=now-(i+1)*86400000
        b.append(0);s(archive_ids[i]);n(completed);n(1800000);n(1);n(0);n(2)
        for index,name in enumerate(("Молоко 1,4 л","Хлеб ржаной")):
            s(name);s(admin);n(1);s(purchase_event(index,completed-60000) if i==0 else "")
        n(0);s("")
receipt={"fiscalDriveNumber":"9990000000000001","fiscalDocumentNumber":"987","fiscalSign":"123456789",
         "operationType":1,"dateTime":time.strftime("%Y-%m-%dT%H:%M:%S",time.gmtime((now-86400000)/1000)),
         "user":"Лента","items":[{"name":name,"itemsQuantityMeasure":0,"quantity":1,"price":price,"sum":price}
         for name,price in (("Молоко 1,4 л",10999),("Хлеб ржаной",8999),("Яйца С0",10999))]}
receipt["totalSum"]=sum(row["sum"] for row in receipt["items"])
receipt_key="9990000000000001:987:123456789"
with record("receipts",receipt_key):
    s(receipt_key);s(archive_ids[0]);s(stores[0][0])
    s(json.dumps(receipt,ensure_ascii=False,separators=(",",":")));n(now);b.append(0)
fixture_digest=row_digest(fixture_rows)
sql(f"""do $seed_v3$
declare target uuid;
begin
    for target in select id from public.shopping_lists where owner_id='{admin}'
       or group_id in (select id from public.groups where owner_id='{admin}')
    loop
        perform buylist_private.apply_list_row_changes_v3(target,{quote(json.dumps(fixture_rows,ensure_ascii=False))}::jsonb,true);
        if buylist_private.list_rows_digest_v3(target)<>{quote(fixture_digest)}
            then raise exception 'Fixture digest mismatch'; end if;
        update buylist_private.list_rows_state_v3 set revision=1,digest={quote(fixture_digest)}
            where list_id=target and active and revision=0;
        if not found then raise exception 'Fixture must start in V3'; end if;
        update public.list_states set revision=1 where list_id=target and revision=0;
        if not found then raise exception 'Fixture anchor mismatch'; end if;
    end loop;
end $seed_v3$;""")
assert sql("select count(*) from public.profiles")=="3"
assert sql("select count(*) from public.groups")=="3"
assert sql("select count(*) from public.shopping_lists where is_primary and not archived")=="3"
# Exercise the server invariant in rolled-back transactions. Never mutate the
# seeded fixtures used by the capture emulator.
sql(f"""begin;
do $primary_list_test$ declare primary_id uuid; test_group uuid; child uuid;
begin
  select id into strict primary_id from public.shopping_lists where owner_id='{admin}' and is_primary;
  update public.shopping_lists set name='Переименован' where id=primary_id;
  if not exists(select 1 from public.shopping_lists where id=primary_id and is_primary and name='Переименован') then
    raise exception 'Primary rename failed';
  end if;
  begin
    update public.shopping_lists set archived=true where id=primary_id;
    raise exception 'Primary archive unexpectedly allowed' using errcode='P0002';
  exception when raise_exception or check_violation then null;
  end;
  if not exists(select 1 from public.shopping_lists where id=primary_id and is_primary and not archived) then raise exception 'Primary list lost'; end if;
  insert into public.shopping_lists(owner_id,name) values('{admin}','Дополнительный');
  insert into public.groups(owner_id,name) values('{admin}','Temporary') returning id into test_group;
  insert into public.shopping_lists(group_id,name) values(test_group,'Temporary list') returning id into child;
  update public.groups set archived=true where id=test_group;
  if not exists(select 1 from public.shopping_lists where id=child and archived) then raise exception 'Group cascade failed'; end if;
  if not exists(select 1 from public.list_states where list_id=child) then raise exception 'Group history lost'; end if;
end $primary_list_test$;
rollback;""")
# Prove the same anon key and confirmed credentials used by Android work
# through Auth and the RLS-protected REST API before launching the emulator.
anon=os.environ["CAPTURE_SUPABASE_KEY"]
login=request("/auth/v1/token?grant_type=password",{"email":"admin@example.test","password":"CaptureOnly-2026!"},anon)
assert login["user"]["id"]==admin and login.get("access_token"), "Fixture authentication failed"
def read(path, token):
    req=urllib.request.Request(URL+path, headers={"apikey":anon,"Authorization":"Bearer "+token})
    with urllib.request.urlopen(req,timeout=20) as r: return json.load(r)
token=login["access_token"]
profiles=read("/rest/v1/profiles?select=id,role,active&id=eq."+admin,token)
assert len(profiles)==1 and profiles[0]["role"]=="admin" and profiles[0]["active"], "Admin profile unavailable through RLS"
groups=read("/rest/v1/groups?select=name",token)
assert {g["name"] for g in groups}=={"Семья","Дача","Пустая группа"}, "Fixture groups unavailable through RLS"

# Shared catalog: unrelated active accounts see the same revision, but not one
# another's private list. A stale CAS and an inactive user cannot write.
def catalog_rpc(token, method, data):
    req=urllib.request.Request(URL+"/rest/v1/rpc/"+method,json.dumps(data).encode(),
        {"apikey":anon,"Authorization":"Bearer "+token,"Content-Type":"application/json"})
    with urllib.request.urlopen(req,timeout=20) as r: return json.load(r)
admin_fixture_list=sql(f"select id from public.shopping_lists where owner_id='{admin}' and is_primary")
fixture_reply=catalog_rpc(token,"read_list_rows_v3",dict(p_list_id=admin_fixture_list,p_known_revision=-1,p_known_digest=""))
assert fixture_reply["mode"]=="rows_full" and fixture_reply["digest"]==fixture_digest
assert len(fixture_reply["rows"])==len(fixture_rows)
assert row_digest(fixture_reply["rows"])==fixture_digest
print("Isolated V3 fixture seeded; password authentication and RLS verified")
def denied(call):
    try:
        call()
    except urllib.error.HTTPError as error:
        assert error.code in (401,403,404),error.code
    else:
        raise AssertionError("Unauthorized catalog write unexpectedly allowed")
def catalog_commit(token, expected):
    return catalog_rpc(token,"commit_catalog_relational",dict(
        expected_revision=expected,next_payload=empty_catalog,
        changes={k:[] for k in ("products","stores","claims","links")},
        row_patch=None,wire_meta={k:[] for k in ("products","stores","claims","links","tombs")}))
empty_catalog=base64.b64encode(zlib.compress(bytes([14]+[0]*13),9)).decode("ascii")
member_token=request("/auth/v1/token?grant_type=password",{"email":"member@example.test","password":"CaptureOnly-2026!"},anon)["access_token"]
inactive_token=request("/auth/v1/token?grant_type=password",{"email":"inactive@example.test","password":"CaptureOnly-2026!"},anon)["access_token"]
# Direct SQL simulations use real disposable Auth sessions, not invented claims.
def session_claims(access_token):
    encoded=access_token.split(".")[1]
    claims=json.loads(base64.urlsafe_b64decode(encoded+"="*((-len(encoded))%4)))
    assert claims.get("session_id") and claims.get("sub")
    return quote(json.dumps({"sub":claims["sub"],"session_id":claims["session_id"],"role":"authenticated"}))
admin_claims=session_claims(token)
member_claims=session_claims(member_token)
assert catalog_rpc(token,"buylist_session_valid",{}) is True
assert catalog_rpc(member_token,"buylist_session_valid",{}) is True
# Expense permissions and integer-money totals, isolated and rolled back.
expense_id=uid()
second_expense_id=uid()
sql(f"""begin;
set local role authenticated;
do $smoking_check$
declare access jsonb; result jsonb;
begin
    perform set_config('request.jwt.claims',{member_claims},true);
    begin
        perform public.set_smoking_tracking({quote(member)},true);
        raise exception 'Member enabled tracking';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.add_smoking_expense({quote(expense_id)},{quote(member)},current_date,100);
        raise exception 'Disabled user added expense';
    exception when insufficient_privilege then null;
    end;
    perform set_config('request.jwt.claims',{admin_claims},true);
    perform public.set_smoking_tracking({quote(admin)},true);
    perform public.set_smoking_tracking({quote(member)},true);
    perform public.add_smoking_expense({quote(expense_id)},{quote(member)},current_date,27550);
    perform public.add_smoking_expense({quote(expense_id)},{quote(member)},current_date,27550);
    perform public.add_smoking_expense({quote(second_expense_id)},{quote(admin)},current_date,12000);
    result:=public.read_smoking_expenses(null,current_date);
    if (result->>'total_kopecks')::bigint<>39550 or (result->>'count')::int<>2 then
        raise exception 'Admin sum or idempotency incorrect'; end if;
    perform set_config('request.jwt.claims',{member_claims},true);
    access:=public.read_smoking_access();
    if jsonb_array_length(access)<>1 or access->0->>'user_id'<>{quote(member)} then raise exception 'Tracking visibility leak'; end if;
    result:=public.read_smoking_expenses(null,current_date);
    if (result->>'total_kopecks')::bigint<>27550 or (result->>'count')::int<>1 then raise exception 'Member sees other expenses'; end if;
    begin
        perform public.read_smoking_expenses(null,current_date,{quote(admin)});
        raise exception 'Member read another profile';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.add_smoking_expense({quote(uid())},{quote(admin)},current_date,100);
        raise exception 'Member entered another profile expense';
    exception when insufficient_privilege then null;
    end;
    perform set_config('request.jwt.claims',{admin_claims},true);
    perform public.set_smoking_tracking({quote(member)},false);
    perform set_config('request.jwt.claims',{member_claims},true);
    result:=public.read_smoking_expenses(null,current_date);
    if (result->>'total_kopecks')::bigint<>27550 then raise exception 'Disabled history lost'; end if;
    begin
        perform public.add_smoking_expense({quote(uid())},{quote(member)},current_date,100);
        raise exception 'Disabled tracking accepted';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.update_smoking_expense({quote(second_expense_id)},0,{quote(admin)},current_date,100);
        raise exception 'Member changed other user expense';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.delete_smoking_expense({quote(second_expense_id)},0);
        raise exception 'Member deleted other user expense';
    exception when insufficient_privilege then null;
    end;
    if not public.update_smoking_expense({quote(expense_id)},0,{quote(member)},current_date,30000)
        then raise exception 'Own history update failed'; end if;
    if public.update_smoking_expense({quote(expense_id)},0,{quote(member)},current_date,31000)
        then raise exception 'Stale update accepted'; end if;
    if not public.update_smoking_expense({quote(expense_id)},0,{quote(member)},current_date,30000)
        then raise exception 'Update retry failed'; end if;
    if public.delete_smoking_expense({quote(expense_id)},0) then raise exception 'Stale delete accepted'; end if;
    result:=public.read_smoking_expenses(null,current_date);
    if (result->>'total_kopecks')::bigint<>30000 or (result->'entries'->0->>'revision')::bigint<>1
        then raise exception 'Edited totals incorrect'; end if;
    if not public.delete_smoking_expense({quote(expense_id)},1) then raise exception 'Own delete failed'; end if;
    if not public.delete_smoking_expense({quote(expense_id)},1) then raise exception 'Delete retry failed'; end if;
    result:=public.read_smoking_expenses(null,current_date);
    if (result->>'count')::int<>0 then raise exception 'Deleted entry visible'; end if;
    perform set_config('request.jwt.claims',{admin_claims},true);
    perform public.add_smoking_expense({quote(expense_id)},{quote(member)},current_date,30000);
    result:=public.read_smoking_expenses(null,current_date);
    if (result->>'total_kopecks')::bigint<>12000 then raise exception 'Deleted expense resurrected'; end if;
    if not public.update_smoking_expense({quote(second_expense_id)},0,{quote(admin)},current_date,12500)
        then raise exception 'Admin update failed'; end if;
end $smoking_check$;
rollback;""")
denied(lambda: catalog_rpc(inactive_token,"read_smoking_access",{}))
denied(lambda: catalog_rpc(anon,"read_smoking_access",{}))
print("Smoking expenses: admin/self settings, role isolation, idempotency, exact totals, retained disabled history, edit/delete revisions and tombstones verified")
# Configurable categories, station identity and exact fuel statistics.
fuel_one=uid()
fuel_two=uid()
sql(f"""begin;
set local role authenticated;
do $expense_check$
declare station text; custom_category text; result jsonb; attrs jsonb;
begin
    perform set_config('request.jwt.claims',{admin_claims},true);
    perform public.set_expense_access('fuel',{quote(member)},true);
    custom_category:=public.create_expense_category('Тест расходов','[{{"key":"units","kind":"decimal","label":"Количество","required":true,"unit":"шт"}}]'::jsonb,'units');
    perform public.set_expense_access(custom_category,{quote(member)},true);
    station:=public.add_expense_directory('fuel','station','АЗС CI','Адрес');
    if public.add_expense_directory('fuel','station','азс ci','Адрес')<>station then raise exception 'Duplicate station'; end if;
    perform set_config('request.jwt.claims',{member_claims},true);
    attrs:=jsonb_build_object('fuel','АИ-95','station',station,'litres','10.000');
    perform public.save_expense('fuel',{quote(fuel_one)},{quote(member)},current_date,60000,attrs);
    perform public.save_expense('fuel',{quote(fuel_two)},{quote(member)},current_date,132000,attrs||jsonb_build_object('litres','20'));
    result:=public.read_expenses('fuel',null,current_date);
    if (result->>'count')::int<>2 or (result->>'quantity')::numeric<>30 or (result->>'average_price')::bigint<>6400
        or (result->>'total_kopecks')::bigint<>192000 then raise exception 'Incorrect fuel totals'; end if;
    if (public.read_smoking_expenses(null,current_date)->>'count')::int<>0 then raise exception 'Legacy category leak'; end if;
    begin
        perform public.delete_smoking_expense({quote(fuel_one)},0);
        raise exception 'Legacy RPC deleted fuel';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.save_expense('fuel',{quote(uid())},{quote(member)},current_date,100,attrs||jsonb_build_object('litres','0'));
        raise exception 'Zero quantity accepted';
    exception when invalid_parameter_value then null;
    end;
    begin
        perform public.create_expense_category('Unauthorized','[]'::jsonb);
        raise exception 'Member created category';
    exception when insufficient_privilege then null;
    end;
    perform public.save_expense(custom_category,{quote(uid())},{quote(member)},current_date,2000,jsonb_build_object('units','2'));
    if (public.read_expenses(custom_category,null,current_date)->>'average_price')::bigint<>1000 then raise exception 'Dynamic schema failed'; end if;
end $expense_check$;
rollback;""")
print("Configurable expense categories, station reuse, fuel totals and legacy compatibility verified")

# Mixed-version clients must edit the same record, not duplicate it.
mixed_expense=uid()
sql(f"""begin;
set local role authenticated;
do $expense_parity$
declare legacy jsonb; ledger jsonb;
begin
    perform set_config('request.jwt.claims',{admin_claims},true);
    perform public.set_expense_access('smoking',{quote(member)},true);
    perform set_config('request.jwt.claims',{member_claims},true);
    perform public.add_smoking_expense({quote(mixed_expense)},{quote(member)},current_date,10000);
    if not public.save_expense('smoking',{quote(mixed_expense)},{quote(member)},current_date,12000,'{{}}',0)
        then raise exception 'Generic edit of legacy expense failed'; end if;
    legacy:=public.read_smoking_expenses(null,current_date);
    ledger:=public.read_expenses('smoking',null,current_date);
    if legacy->>'total_kopecks' is distinct from ledger->>'total_kopecks'
        or legacy->>'count' is distinct from ledger->>'count'
        or legacy->'entries'->0->>'id' is distinct from ledger->'entries'->0->>'id'
        or legacy->'entries'->0->>'revision' is distinct from ledger->'entries'->0->>'revision'
        or ledger->>'total_kopecks'<>'12000' then raise exception 'Mixed client ledger mismatch'; end if;
    if not public.update_smoking_expense({quote(mixed_expense)},1,{quote(member)},current_date,13000)
        then raise exception 'Legacy edit of generic expense failed'; end if;
    if (public.read_expenses('smoking',null,current_date)->>'total_kopecks')::bigint<>13000
        then raise exception 'Legacy update absent in ledger'; end if;
    -- Separate the volatile mutation from the STABLE reader: SQL expression
    -- evaluation order and statement snapshots are not a write/read barrier.
    if not public.delete_expense('smoking',{quote(mixed_expense)},2)
        then raise exception 'Generic delete failed'; end if;
    legacy:=public.read_smoking_expenses(null,current_date);
    ledger:=public.read_expenses('smoking',null,current_date);
    if legacy->>'count' is distinct from ledger->>'count'
        or legacy->>'total_kopecks' is distinct from ledger->>'total_kopecks'
        or exists(select 1 from jsonb_array_elements(legacy->'entries') e where e->>'id'={quote(mixed_expense)})
        or exists(select 1 from jsonb_array_elements(ledger->'entries') e where e->>'id'={quote(mixed_expense)})
        then raise exception 'Generic delete not reflected in legacy view'; end if;
    if not public.delete_smoking_expense({quote(mixed_expense)},2)
        then raise exception 'Legacy retry of generic deletion failed'; end if;
end $expense_parity$;
rollback;""")
print("Expense ledger: mixed legacy and generic CRUD, stable IDs, revisions and totals verified")


catalog_path="/rest/v1/shared_catalog?select=id,revision,payload&id=eq.1"
assert read(catalog_path,token)==read(catalog_path,member_token)==[{"id":1,"revision":0,"payload":""}]
assert read(catalog_path,inactive_token)==[]
denied(lambda: read(catalog_path,anon))
assert catalog_commit(token,0)=="projected"
assert read(catalog_path,member_token)[0]["revision"]==1
assert catalog_commit(member_token,0)=="conflict"
denied(lambda: catalog_commit(inactive_token,1))
denied(lambda: catalog_rpc(token,"commit_catalog_delta",dict(expected_revision=1,next_payload=empty_catalog,changes={k:[] for k in ("products","stores","claims","links")})))
assert catalog_commit(member_token,1)=="projected"
response=catalog_rpc(member_token,"read_catalog_hybrid",dict(since_revision=-1,since_digest=""))
assert response["mode"]=="rows" and response["revision"]==2
personal_id=sql(f"select id from public.shopping_lists where owner_id='{admin}' and is_primary")
denied(lambda: read("/rest/v1/list_states?select=list_id&list_id=eq."+personal_id,member_token))
print("Shared catalog RLS, cross-account read/write, revision CAS and private-list isolation verified")


# Seed extra shared rows only for administration captures. The CI stack is
# disposable; the existing fixture and RLS checks above are kept intact.
from pathlib import Path
plan_file = Path(os.environ.get("GITHUB_WORKSPACE", ".")) / "ci-plan.json"
selected = set(json.loads(plan_file.read_text(encoding="utf-8"))["screens"]) if plan_file.is_file() else set(filter(None, os.getenv("CAPTURE_SCREENS", "").split(",")))
if selected & {"admin-catalog", "admin-catalog-duplicates-found", "admin-alias-edit",
               "admin-merge-stores", "admin-merge-stores-conflict",
               "admin-merge-products", "admin-merge-products-preview", "admin-merge-stores-preview", "admin-merge-products-conflict"}:
    demo_stores = sorted([(uid(), "Альфа М"), (uid(), "КБ")])
    demo_products = sorted([(uid(), "Тестовый товар"), (uid(), "Тестовый товар")])
    demo_links = [(store_id, "custom:" + product_id, 1000 if name == "Альфа М" else 1200)
                  for store_id, name in demo_stores for product_id, _ in demo_products]
    product_prices = {ident: 1000 for ident, _ in demo_products}
    # Independent duplicate groups preserve the original conflict/preview cases.
    # Names sort after the original Russian groups; new routes select by ASCII search.
    if selected & {"admin-merge-stores-preview", "admin-merge-products-conflict"}:
        preview_stores = [
            ("00000000-0000-4000-8000-000000000101", "Я StorePreview"),
            ("00000000-0000-4000-8000-000000000102", "Я-StorePreview"),
        ]
        conflict_products = [
            ("00000000-0000-4000-8000-000001a2b3c4", "Я ProductConflict"),
            ("00000000-0000-4000-8000-000005d6e7f8", "Я ProductConflict"),
        ]
        demo_stores += preview_stores
        demo_products += conflict_products
        product_prices.update({conflict_products[0][0]: 1000, conflict_products[1][0]: 1200})
        demo_links += [(store_id, "custom:" + product_id, 1000)
                       for store_id, _ in preview_stores for product_id, _ in conflict_products]
    demo_stores.sort()
    demo_products.sort()
    demo_links.sort()
    b = bytearray([14])
    for _ in range(9): n(0)
    n(len(demo_products))
    for ident, name in demo_products:
        s(ident); s(name); s(""); n(now); b.append(0); n(product_prices[ident]); b.append(0)
    n(len(demo_stores))
    for ident, name in demo_stores:
        s(ident); s(name); s(name.lower()); n(now); b.append(0)
    n(0)
    n(len(demo_links))
    for store_id, product_key, price in demo_links:
        s(store_id); s(product_key); n(price); n(now); b.append(0)
    # Stored-block zlib is accepted by the relational repair read bridge.
    encoded = base64.b64encode(zlib.compress(b, 0)).decode()
    rows = {
        "products": [dict(product_key="custom:"+ident, name=name, weighted=False, image="", pack="",
                          estimated_price_kopecks=product_prices[ident], updated_at_ms=now, deleted=False) for ident,name in demo_products],
        "stores": [dict(store_id=ident, name=name, name_key=name.lower(), updated_at_ms=now, deleted=False)
                   for ident,name in demo_stores],
        "claims": [],
        "links": [dict(store_id=store_id, product_key=product_key, price_kopecks=price, updated_at_ms=now, deleted=False)
                  for store_id,product_key,price in demo_links],
    }
    meta = {
        "products": [dict(product_key=row["product_key"], primary_code="", present=True) for row in rows["products"]],
        "stores": [dict(store_id=row["store_id"], present=True) for row in rows["stores"]],
        "claims": [],
        "links": [dict(store_id=row["store_id"], product_key=row["product_key"], present=True, deleted=False) for row in rows["links"]],
        "tombs": [],
    }
    assert catalog_rpc(token, "commit_catalog_relational", dict(expected_revision=2, next_payload=encoded,
                       changes=rows, row_patch=None, wire_meta=meta)) == "projected"
    store_id = next(ident for ident, name in demo_stores if name == "КБ")
    sql("insert into public.store_aliases(alias_key,store_id) values('тестовый продавец',"+quote(store_id)+")")
    response = catalog_rpc(token, "read_catalog_hybrid", dict(since_revision=-1, since_digest=""))
    assert response["mode"] == "rows" and response["revision"] == 3
    assert len(response["rows"]["products"]) == len(demo_products) and len(response["rows"]["links"]) == len(demo_links)
    aliases = read("/rest/v1/store_aliases?select=alias_key,store_id",token)
    assert any(a["alias_key"]=="тестовый продавец" and a["store_id"]==store_id for a in aliases)
    print("Isolated catalog administration fixtures verified")


# Exercise the new protocol on the disposable stack, never on production.
# Existing fixtures and legacy checks above intentionally run before activation.
v2_read = dict(since_revision=-1, since_digest="")
assert catalog_rpc(member_token,"read_catalog_rows_v2",v2_read)=={"mode":"legacy"}
denied(lambda: catalog_rpc(inactive_token,"read_catalog_rows_v2",v2_read))
assert sql("select buylist_private.activate_catalog_rows_v2(revision,md5(payload),md5(buylist_private.read_catalog_relational_rows()::text)) from public.shared_catalog where id=1")=="t"
first=catalog_rpc(token,"read_catalog_rows_v2",v2_read)
assert first["mode"]=="rows_v2" and "payload" not in first
import hashlib
assert hashlib.md5(first["rows_text"].encode("utf-8")).hexdigest()==first["digest"]
assert catalog_rpc(member_token,"read_catalog_rows_v2",dict(since_revision=first["revision"],since_digest=first["digest"]))["mode"]=="unchanged_v2"
v2_delta={k:[] for k in ("products","stores","claims","links")}
v2_meta={k:[] for k in ("products","stores","claims","links","tombs")}
def v2_commit(who, revision, changes=v2_delta, metadata=v2_meta):
    return catalog_rpc(who,"commit_catalog_rows_v2",dict(expected_revision=revision,changes=changes,wire_meta=metadata))
assert v2_commit(token,first["revision"])=="projected"
assert v2_commit(member_token,first["revision"])=="conflict"
assert v2_commit(member_token,first["revision"]+1)=="projected"
denied(lambda: v2_commit(inactive_token,first["revision"]+2))
def legacy_blocked(call):
    try:
        call()
    except urllib.error.HTTPError as error:
        body=json.loads(error.read())
        assert body["code"]=="55000",body
    else:
        raise AssertionError("Legacy endpoint accepted after row activation")
legacy_blocked(lambda: catalog_commit(token,first["revision"]+2))
legacy_blocked(lambda: catalog_rpc(token,"read_catalog_feed",v2_read))
last=catalog_rpc(member_token,"read_catalog_rows_v2",v2_read)
assert last["revision"]==first["revision"]+2
assert json.loads(last["rows_text"])==json.loads(first["rows_text"])
assert read(catalog_path,token)[0]["payload"]=="rows:v2"
denied(lambda: read("/rest/v1/list_states?select=list_id&list_id=eq."+personal_id,member_token))
print("Row protocol V2 activated in isolated CI; cross-account CAS, digest, legacy denial, RLS verified")

# Two authenticated clients, real row mutations, no impact on UI fixtures.
# Run in a single transaction on the disposable database and roll back all rows.
product_key = "custom:" + uid()
test_store = uid()
def scenario_delta(**sections):
    return {k: sections.get(k, []) for k in ("products","stores","claims","links")}
def scenario_meta(**sections):
    return {k: sections.get(k, []) for k in ("products","stores","claims","links","tombs")}
def json_sql(value):
    return quote(json.dumps(value, ensure_ascii=False)) + "::jsonb"
def commit_sql(rev, changes, metadata):
    return f"public.commit_catalog_rows_v2({rev},{json_sql(changes)},{json_sql(metadata)})"
product = dict(product_key=product_key,name="CI catalog product",weighted=False,image="",pack="",
               estimated_price_kopecks=1000,updated_at_ms=now,deleted=False)
store = dict(store_id=test_store,name="CI catalog store",name_key="ci catalog store",
             updated_at_ms=now,deleted=False)
link = dict(store_id=test_store,product_key=product_key,price_kopecks=1000,updated_at_ms=now,deleted=False)
initial = scenario_delta(products=[product],stores=[store],links=[link])
initial_meta = scenario_meta(products=[dict(product_key=product_key,primary_code="",present=True)],
    stores=[dict(store_id=test_store,present=True)],
    links=[dict(store_id=test_store,product_key=product_key,present=True,deleted=False)])
edit_product = scenario_delta(products=[dict(product,name="CI renamed product",updated_at_ms=now+1)])
edit_store = scenario_delta(stores=[dict(store,name="CI renamed store",name_key="ci renamed store",updated_at_ms=now+2)],
                            links=[dict(link,price_kopecks=1700,updated_at_ms=now+2)])
delete_product = scenario_delta(products=[dict(product,name="CI renamed product",deleted=True,updated_at_ms=now+3)],
                                links=[dict(link,price_kopecks=1700,deleted=True,updated_at_ms=now+3)])
delete_meta = scenario_meta(links=[dict(store_id=test_store,product_key=product_key,present=True,deleted=True)])
sql(f"""begin;
set local role authenticated;
do $catalog_two_clients$
declare rev bigint; rows jsonb;
begin
  perform set_config('request.jwt.claims',{admin_claims},true);
  rev := (public.read_catalog_rows_v2(-1,'')->>'revision')::bigint;
  if {commit_sql("rev",initial,initial_meta)} <> 'projected' then raise exception 'Initial rows failed'; end if;
  rev := rev+1;
  if {commit_sql("rev",edit_product,scenario_meta())} <> 'projected' then raise exception 'Product edit failed'; end if;
  perform set_config('request.jwt.claims',{member_claims},true);
  if {commit_sql("rev",edit_store,scenario_meta())} <> 'conflict' then raise exception 'Stale store edit accepted'; end if;
  if {commit_sql("rev+1",edit_store,scenario_meta())} <> 'projected' then raise exception 'Retried store edit failed'; end if;
  rows := (public.read_catalog_rows_v2(-1,'')->>'rows_text')::jsonb;
  if not (rows->'products' @> {json_sql([dict(product_key=product_key,name="CI renamed product")])}
    and rows->'stores' @> {json_sql([dict(store_id=test_store,name="CI renamed store")])}
    and rows->'links' @> {json_sql([dict(store_id=test_store,product_key=product_key,price_kopecks=1700)])})
  then raise exception 'Concurrent edits lost'; end if;
  perform set_config('request.jwt.claims',{admin_claims},true);
  if {commit_sql("rev+2",delete_product,delete_meta)} <> 'projected' then raise exception 'Delete failed'; end if;
  perform set_config('request.jwt.claims',{member_claims},true);
  if {commit_sql("rev+2",edit_product,scenario_meta())} <> 'conflict' then raise exception 'Stale resurrection accepted'; end if;
  rows := (public.read_catalog_rows_v2(-1,'')->>'rows_text')::jsonb;
  if not (rows->'products' @> {json_sql([dict(product_key=product_key,deleted=True)])}
    and rows->'links' @> {json_sql([dict(store_id=test_store,product_key=product_key,deleted=True)])})
  then raise exception 'Deletion lost'; end if;
end $catalog_two_clients$;
rollback;""")
assert catalog_rpc(member_token,"read_catalog_rows_v2",v2_read)==last, "Scenario modified capture fixtures"
print("V2 two-client row mutations, conflict retry, price, deletion and rollback verified")

# Actual V2 CAS path: an older client deletes a product without updating its
# memberships. The server closes the wire links and retains the last price.
parent_only_delete = scenario_delta(products=[dict(product,deleted=True,updated_at_ms=now+3)])
sql(f"""begin;
set local role authenticated;
do $catalog_membership_guard$
declare rev bigint; rows jsonb;
begin
    perform set_config('request.jwt.claims',{admin_claims},true);
    rev := (public.read_catalog_rows_v2(-1,'')->>'revision')::bigint;
    if {commit_sql("rev",initial,initial_meta)} <> 'projected'
        then raise exception 'Parent-only setup failed'; end if;
    perform set_config('request.jwt.claims',{member_claims},true);
    if {commit_sql("rev+1",parent_only_delete,scenario_meta())} <> 'projected'
        then raise exception 'Parent-only deletion failed'; end if;
    rows := (public.read_catalog_rows_v2(-1,'')->>'rows_text')::jsonb;
    if (rows->'links' @> {json_sql([dict(store_id=test_store,product_key=product_key,deleted=True,price_kopecks=1000)])}) is not true
        then raise exception 'V2 CAS failed to retire link or preserve price'; end if;
    if {commit_sql("rev+1",edit_product,scenario_meta())} <> 'conflict'
        then raise exception 'Stale product edit accepted'; end if;
end $catalog_membership_guard$;
reset role;
do $catalog_membership_audit$
begin
    if not exists(select 1 from buylist_private.catalog_identity_map_v3
        where legacy_key={quote(product_key)} and product_uuid=substring({quote(product_key)} from 8)::uuid)
        or not exists(select 1 from buylist_private.catalog_membership_retirement_v3
            where product_key={quote(product_key)} and store_id={quote(test_store)}::uuid
              and before_price->>'price_kopecks'='1000')
        then raise exception 'Persistent V2 registry or repair audit missing'; end if;
end $catalog_membership_audit$;
rollback;""")
assert catalog_rpc(member_token,"read_catalog_rows_v2",v2_read)==last, "Membership guard scenario changed fixtures"
print("V3 catalog registry: fresh V2 cutover, actual CAS parent deletion, audit and rollback verified")





# Administrator corrections and variant permissions: run against actual JWT-backed
# roles and transactional V2 state. No production rows and no fixture mutations.
variant_key = "custom:" + uid()
third_key = "custom:" + uid()
governance_products = [product, dict(product, product_key=variant_key, name="CI variant"),
    dict(product, product_key=third_key, name="CI other variant")]
governance_initial = scenario_delta(products=governance_products, stores=[store], links=[link])
governance_meta = scenario_meta(products=[dict(product_key=p["product_key"],primary_code="",present=True) for p in governance_products],
    stores=[dict(store_id=test_store,present=True)],links=[dict(store_id=test_store,product_key=product_key,present=True,deleted=False)])
stale_card_price = scenario_delta(products=[dict(product,name="Offline name",estimated_price_kopecks=2300,updated_at_ms=now+100000)],
    links=[dict(link,price_kopecks=2300,updated_at_ms=now+100000)])
barcode = "4601234567893"
removed_code = "4601234567886"
stale_barcode = scenario_delta(claims=[dict(product_key=product_key,code=removed_code,updated_at_ms=now+100001,deleted=False)])
stale_barcode_meta = scenario_meta(products=[dict(product_key=product_key,primary_code=removed_code,present=True)],
    claims=[dict(product_key=product_key,code=removed_code,present=True)])
sql(f"""begin;
set local role authenticated;
do $catalog_governance$
declare rev bigint; rows jsonb; family_reply jsonb; family_id text;
begin
    perform set_config('request.jwt.claims',{admin_claims},true);
    rev := (public.read_catalog_rows_v2(-1,'')->>'revision')::bigint;
    if {commit_sql("rev",governance_initial,governance_meta)} <> 'projected' then raise exception 'Governance setup failed'; end if;
    rev := rev+1;
    perform set_config('request.jwt.claims',{member_claims},true);
    begin
        perform public.admin_save_catalog_card(rev,{quote(product_key)},{json_sql(dict(name="Unauthorized"))});
        raise exception 'Nonadmin card authority accepted';
    exception when insufficient_privilege then null;
    end;
    perform set_config('request.jwt.claims',{admin_claims},true);
    if not public.admin_save_catalog_card(rev,{quote(product_key)},{json_sql(dict(name="Admin name",barcodes=[barcode]))})
        then raise exception 'Card authority failed'; end if;
    rev := rev+1;
    perform set_config('request.jwt.claims',{member_claims},true);
    if {commit_sql("rev",stale_card_price,scenario_meta())} <> 'projected' then raise exception 'Price edit failed'; end if;
    rev := rev+1;
    if {commit_sql("rev",stale_barcode,stale_barcode_meta)} <> 'projected' then raise exception 'Stale barcode submit failed'; end if;
    rev := rev+1;
    rows := (public.read_catalog_rows_v2(-1,'')->>'rows_text')::jsonb;
    if not (rows->'products' @> {json_sql([dict(product_key=product_key,name="Admin name",estimated_price_kopecks=2300,primary_code=barcode)])}
        and rows->'links' @> {json_sql([dict(product_key=product_key,store_id=test_store,price_kopecks=2300)])}
        and rows->'claims' @> {json_sql([dict(product_key=product_key,code=removed_code,deleted=True),dict(product_key=product_key,code=barcode,deleted=False)])})
        then raise exception 'Card authority or independent price lost'; end if;
    family_reply := public.mutate_catalog_family('confirm',{json_sql([product_key,variant_key,third_key])});
    if (family_reply->>'accepted')::boolean is not true then raise exception 'Member confirmation failed'; end if;
    select key into family_id from jsonb_each(family_reply->'groups') where value @> {json_sql([product_key,variant_key,third_key])};
    if family_id is null then raise exception 'Family missing'; end if;
    begin
        perform public.mutate_catalog_family('exclude',{json_sql([variant_key])});
        raise exception 'Member exclusion accepted';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.mutate_catalog_family('ungroup','[]'::jsonb,family_id);
        raise exception 'Member ungroup accepted';
    exception when insufficient_privilege then null;
    end;
    perform set_config('request.jwt.claims',{admin_claims},true);
    family_reply := public.mutate_catalog_family('exclude',{json_sql([variant_key])});
    -- Contextual exclusion removes this variant from the selected family,
    -- but does not globally exclude it from unrelated future families.
    if (family_reply->>'accepted')::boolean is not true
        or (family_reply->'rejected' @> {json_sql([[product_key,variant_key],[third_key,variant_key]])}) is not true
        or (family_reply->'groups'->family_id @> {json_sql([product_key,third_key])}) is not true
        or (family_reply->'groups'->family_id @> {json_sql([variant_key])}) is true
        or (family_reply->'excluded' @> {json_sql([variant_key])}) is true
        then raise exception 'Contextual admin exclusion failed'; end if;
    perform set_config('request.jwt.claims',{member_claims},true);
    family_reply := public.mutate_catalog_family('confirm',{json_sql([product_key,variant_key])});
    if family_reply->>'reason' is distinct from 'rejected' then raise exception 'Stale confirmation resurrected rejected variants'; end if;
    perform set_config('request.jwt.claims',{admin_claims},true);
    family_reply := public.mutate_catalog_family('ungroup','[]'::jsonb,family_id);
    if family_reply->'groups' ? family_id then raise exception 'Ungroup failed'; end if;
    family_reply := public.mutate_catalog_family('restore','[]'::jsonb);
    if family_reply->'excluded' is distinct from '[]'::jsonb or family_reply->'rejected' is distinct from '[]'::jsonb then raise exception 'Restore failed'; end if;
    rev := (public.read_catalog_rows_v2(-1,'')->>'revision')::bigint;
    if not public.admin_save_catalog_card(rev,{quote(product_key)},{json_sql(dict(release_fields=["name"]))})
        then raise exception 'Release field failed'; end if;
    perform set_config('request.jwt.claims',{member_claims},true);
    if {commit_sql("rev+1",stale_card_price,scenario_meta())} <> 'projected'
        then raise exception 'Released card edit failed'; end if;
    rows := (public.read_catalog_rows_v2(-1,'')->>'rows_text')::jsonb;
    if not (rows->'products' @> {json_sql([dict(product_key=product_key,name="Offline name",primary_code=barcode)])})
        then raise exception 'Released field or protected barcode incorrect'; end if;
end $catalog_governance$;
rollback;""")
assert catalog_rpc(member_token,"read_catalog_rows_v2",v2_read)==last, "Governance test changed capture fixtures"
denied(lambda: catalog_rpc(inactive_token,"read_catalog_families",{}))
print("Administrator card priority, independent prices, cross-account variants, role restrictions and rollback verified")

# Incremental reader: multiple revisions, unchanged rows, stale client, full fallback and session guard.
incremental_rpc = "read_catalog_rows_v2_incremental"
assert catalog_rpc(member_token,incremental_rpc,dict(since_revision=-1,since_digest="",known_rows={}))["mode"]=="rows_v2"
denied(lambda: catalog_rpc(inactive_token,incremental_rpc,dict(since_revision=-1,since_digest="",known_rows={})))
bulk_products=[dict(product,product_key="custom:"+uid(),name="CI incremental item "+str(i)+" / Молоко",updated_at_ms=now) for i in range(40)]
bulk_meta=scenario_meta(products=[dict(product_key=p["product_key"],primary_code="",present=True) for p in bulk_products])
bulk_change=scenario_delta(products=bulk_products)
bulk_edit=scenario_delta(products=[dict(bulk_products[0],name="CI changed item 🥛",updated_at_ms=now+1)])
sql(f"""begin;
set local role authenticated;
do $catalog_incremental$
declare base jsonb; current_rows jsonb; manifest jsonb; reply jsonb; rev bigint;
begin
  perform set_config('request.jwt.claims',{admin_claims},true);
  rev := (public.read_catalog_rows_v2(-1,'')->>'revision')::bigint;
  if {commit_sql("rev",bulk_change,bulk_meta)} <> 'projected' then raise exception 'Bulk insert failed'; end if;
  base := public.read_catalog_rows_v2(-1,'');
  select jsonb_object_agg(key,hashes) into manifest
  from (
    select key,coalesce((select jsonb_agg(md5(x::text) order by n)
      from jsonb_array_elements(value) with ordinality t(x,n)),'[]'::jsonb) hashes
    from jsonb_each((base->>'rows_text')::jsonb)
  ) s;
  if public.read_catalog_rows_v2_incremental(rev+1,base->>'digest',manifest)->>'mode' <> 'unchanged_v2'
    then raise exception 'Unchanged response failed'; end if;
  if {commit_sql("rev+1",bulk_edit,scenario_meta())} <> 'projected' then raise exception 'Bulk edit failed'; end if;
  if {commit_sql("rev+2",scenario_delta(),scenario_meta())} <> 'projected' then raise exception 'Second revision failed'; end if;
  perform set_config('request.jwt.claims',{member_claims},true);
  current_rows := public.read_catalog_rows_v2(-1,'');
  reply := public.read_catalog_rows_v2_incremental(rev+1,base->>'digest',manifest);
  if reply->>'mode' <> 'delta_v2' or reply->>'digest' <> current_rows->>'digest'
    or (reply->>'revision')::bigint <> rev+3 or (reply->>'base_revision')::bigint <> rev+1
    or (select count(*) from jsonb_object_keys(reply->'sections')) <> 1
    or (select count(*) from jsonb_object_keys(reply->'sections'->'products'->'rows')) <> 1
    or jsonb_array_length(reply->'sections'->'products'->'order') < 40
    then raise exception 'Incremental response mismatch'; end if;
  if public.read_catalog_rows_v2_incremental(rev+1,base->>'digest','{{}}'::jsonb)->>'mode' <> 'rows_v2'
    then raise exception 'Invalid manifest fallback failed'; end if;
end $catalog_incremental$;
rollback;""")
assert catalog_rpc(member_token,"read_catalog_rows_v2",v2_read)==last, "Incremental scenario changed fixtures"
print("V2 incremental reader: changed rows, multiple revisions, full fallback, RLS and rollback verified")


# Outlet acknowledgement protocol: latest is not a receipt for every uploaded row.
# An older accepted row is returned by exact key even outside requested scopes.
sql(f"""begin;
insert into public.catalog_products(product_key,name,weighted,updated_at_ms,deleted,wire_present)
values('lenta:987654320','CI outlet acknowledgement',false,100,false,true);
set local role authenticated;
do $outlet_ack$
declare reply jsonb; rows jsonb; scopes jsonb;
begin
    perform set_config('request.jwt.claims',{member_claims},true);
    rows := '[{{"provider":"lenta","outlet_id":"50","product_key":"lenta:987654320","observed_at_ms":100,"price_kopecks":1000,"weighted":false,"price_type":"card"}},
              {{"provider":"lenta","outlet_id":"50","product_key":"lenta:987654320","observed_at_ms":200,"price_kopecks":2000,"weighted":false,"price_type":"card"}},
              {{"provider":"lenta","outlet_id":"51","product_key":"lenta:987654320","observed_at_ms":300,"price_kopecks":3000,"weighted":true,"price_type":"card"}},
              {{"provider":"lenta","outlet_id":"51","product_key":"lenta:987654319","observed_at_ms":400,"price_kopecks":4000,"weighted":false,"price_type":"card"}}]'::jsonb;
    scopes := '[{{"provider":"lenta","outlet_id":"50"}}]'::jsonb;
    reply := public.sync_catalog_outlet_prices_v2(rows,scopes);
    if jsonb_array_length(reply->'accepted')<>2 or jsonb_array_length(reply->'latest')<>1
        or (reply->'latest'->0->>'observed_at_ms')::bigint<>200
        then raise exception 'Invalid exact acknowledgement or latest selection'; end if;
    rows := jsonb_build_array(jsonb_set(rows->0,'{{price_kopecks}}','9999'));
    reply := public.sync_catalog_outlet_prices_v2(rows,'[]');
    if jsonb_array_length(reply->'accepted')<>1
        or (reply->'accepted'->0->>'price_kopecks')::bigint<>1000
        or jsonb_array_length(reply->'latest')<>0
        then raise exception 'First-writer acknowledgement or scope isolation failed'; end if;
    if jsonb_typeof(public.sync_catalog_outlet_prices('[]',scopes)) <> 'array'
        then raise exception 'V1 protocol changed'; end if;
end $outlet_ack$;
rollback;""")
denied(lambda: catalog_rpc(inactive_token,"sync_catalog_outlet_prices_v2",dict(p_observations=[],p_scopes=[])))
print("Outlet V2: exact acknowledgement, rejected observations, first-writer rule, V1 and RLS verified")


# List V3 is mandatory, including new lists and all authenticated clients.
private_admin_list=sql(f"select id from public.shopping_lists where owner_id='{admin}' and is_primary")
shared_list=sql(f"select l.id from public.shopping_lists l join public.groups g on g.id=l.group_id where g.name='Семья' limit 1")
member_personal=sql(f"select id from public.shopping_lists where owner_id='{member}' and is_primary")
assert private_admin_list and shared_list and member_personal
def list_read(token,list_id,revision=-1,digest=""):
    return catalog_rpc(token,"read_list_rows_v3",dict(p_list_id=list_id,p_known_revision=revision,p_known_digest=digest))
full_list=list_read(member_token,shared_list)
assert full_list["mode"]=="rows_full" and full_list["digest"]==fixture_digest
assert row_digest(full_list["rows"])==fixture_digest
rev=full_list["revision"]
assert list_read(member_token,shared_list,rev,fixture_digest)==dict(mode="rows_unchanged",revision=rev,digest=fixture_digest)
empty_list=list_read(member_token,member_personal)
assert empty_list==dict(mode="rows_full",revision=0,digest=row_digest([]),rows=[])
denied(lambda: list_read(member_token,private_admin_list))
denied(lambda: list_read(inactive_token,shared_list))
denied(lambda: list_read(anon,shared_list))
denied(lambda: read("/rest/v1/list_states?select=list_id,revision",member_token))
denied(lambda: catalog_rpc(member_token,"read_list_snapshot_v2",dict(p_list_id=shared_list,p_known_revision=-1)))
denied(lambda: catalog_rpc(member_token,"commit_list_snapshot_v2",dict(p_list_id=shared_list,p_expected_revision=rev,p_payload="")))
denied(lambda: catalog_rpc(token,"rollback_list_rows_v3",dict(p_list_id=shared_list,p_expected_revision=rev,p_digest=fixture_digest,p_payload="")))
row_a=next(r for r in fixture_rows if r["section"]=="items" and r["row_key"]=="custom:"+ids[0])
row_b=next(r for r in fixture_rows if r["section"]=="archives" and r["row_key"]==archive_ids[1])
b=bytearray()
write_item(0,3)
row_c=wire_row("items","custom:"+ids[0],b)
next_rows=[row_c if r==row_a else r for r in fixture_rows]
next_digest=row_digest(next_rows)
final_digest=row_digest([r for r in next_rows if r!=row_b])
base_digest=fixture_digest
b=bytearray()
s(ids[0]);s(products[0][0]);s("");n(now);b.append(0);n(products[0][1]);b.append(0)
forbidden_card=wire_row("custom_products",ids[0],b)
b=bytearray()
b.append(5);s("123");n(now)
forbidden_tomb=wire_row("tombs",tuple_key("5","123"),b)
sql(f"""begin;
set local role authenticated;
do $list_rows_v3$
declare answer jsonb; revision bigint := {rev};
begin
    perform set_config('request.jwt.claims',{member_claims},true);
    begin
        perform public.commit_list_rows_v3({quote(shared_list)},revision,{quote(base_digest)},
            {quote(row_digest(fixture_rows+[forbidden_card]))},{json_sql([forbidden_card])});
        raise exception 'A10 accepted a catalog card in a list';
    exception when check_violation then null;
    end;
    begin
        perform public.commit_list_rows_v3({quote(shared_list)},revision,{quote(base_digest)},
            {quote(row_digest(fixture_rows+[forbidden_tomb]))},{json_sql([forbidden_tomb])});
        raise exception 'A10 accepted a catalog tombstone in a list';
    exception when check_violation then null;
    end;
    answer:=public.read_list_rows_v3({quote(shared_list)},revision,{quote(base_digest)});
    if answer->>'mode'<>'rows_unchanged' then raise exception 'A10 rejection changed list'; end if;
    answer:=public.commit_list_rows_v3({quote(shared_list)},revision,{quote(base_digest)},{quote(next_digest)},{json_sql([row_c])});
    if answer->>'status'<>'committed' then raise exception 'V3 commit failed'; end if;
    answer:=public.commit_list_rows_v3({quote(shared_list)},revision,{quote(base_digest)},{quote(next_digest)},{json_sql([row_c])});
    if answer->>'status'<>'replayed' then raise exception 'V3 replay failed'; end if;
    answer:=public.read_list_rows_v3({quote(shared_list)},revision,{quote(base_digest)});
    if answer->>'mode'<>'rows_delta' or answer->'changes' is distinct from {json_sql([row_c])}
        then raise exception 'V3 delta did not isolate changed row'; end if;
    begin
        perform public.commit_list_rows_v3({quote(shared_list)},revision+1,{quote(next_digest)},{quote("0"*64)},{json_sql([dict(row_b,payload=None)])});
        raise exception 'Bad digest committed';
    exception when invalid_parameter_value then null;
    end;
    perform set_config('request.jwt.claims',{admin_claims},true);
    answer:=public.commit_list_rows_v3({quote(shared_list)},revision+1,{quote(next_digest)},{quote(final_digest)},{json_sql([dict(row_b,payload=None)])});
    if answer->>'status'<>'committed' then raise exception 'V3 delete failed'; end if;
    perform set_config('request.jwt.claims',{member_claims},true);
    answer:=public.commit_list_rows_v3({quote(shared_list)},revision,{quote(base_digest)},{quote(next_digest)},{json_sql([row_c])});
    if answer->>'status'<>'conflict' then raise exception 'Stale writer accepted'; end if;
    answer:=public.read_list_rows_v3({quote(shared_list)},revision,{quote(base_digest)});
    if answer->>'digest'<>{quote(final_digest)} or jsonb_array_length(answer->'changes')<>2
        then raise exception 'V3 multi-revision feed failed'; end if;
    begin
        perform public.read_list_rows_v3({quote(private_admin_list)},-1,'');
        raise exception 'Private list read allowed';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.commit_list_rows_v3({quote(private_admin_list)},revision,{quote(base_digest)},{quote(next_digest)},{json_sql([row_c])});
        raise exception 'Private list write allowed';
    exception when insufficient_privilege then null;
    end;
end $list_rows_v3$;
rollback;""")
assert list_read(member_token,shared_list)==full_list
print("List V3: new lists, retired V2 RPCs, digest, delta, replay, conflicts and RLS verified")

# Verify revocation against real JWTs, rather than only an inactive profile.
second_member=request("/auth/v1/token?grant_type=password",{"email":"member@example.test","password":"CaptureOnly-2026!"},anon)["access_token"]
assert catalog_rpc(second_member,"buylist_session_valid",{}) is True
denied(lambda: catalog_rpc(member_token,"buylist_revoke_sessions",dict(target=admin,keep_current=False)))
assert catalog_rpc(member_token,"buylist_revoke_sessions",dict(target=member,keep_current=True))>=1
assert catalog_rpc(member_token,"buylist_session_valid",{}) is True
assert catalog_rpc(second_member,"buylist_session_valid",{}) is False
denied(lambda: catalog_rpc(second_member,"read_catalog_rows_v2",v2_read))
denied(lambda: catalog_rpc(second_member,"sync_catalog_outlet_prices_v2",dict(p_observations=[],p_scopes=[])))
denied(lambda: catalog_rpc(second_member,"read_expenses",dict(category="smoking",from_date=None,through_date="2026-12-11")))
denied(lambda: catalog_rpc(second_member,"save_expense",dict(category="smoking",entry_id=uid(),target=member,spent_on="2026-12-11",amount=100,values_json={})))
denied(lambda: list_read(second_member,shared_list))
denied(lambda: catalog_rpc(second_member,"commit_list_rows_v3",dict(p_list_id=shared_list,p_expected_revision=rev,p_base_digest=base_digest,p_next_digest=next_digest,p_changes=[row_c])))
assert catalog_rpc(token,"buylist_revoke_sessions",dict(target=member,keep_current=False))>=1
assert catalog_rpc(member_token,"buylist_session_valid",{}) is False
denied(lambda: catalog_rpc(member_token,"read_catalog_rows_v2",v2_read))
assert read(catalog_path,member_token)==[]
assert catalog_rpc(token,"buylist_session_valid",{}) is True
print("Session guard verified: own other sessions, administrator revoke, revoked JWT RLS and RPC denial")

# Seed the common catalog once for every capture list. V3 list rows contain
# only purchases, users, receipts and list mutations; product data never
# enters a list again after the A10 constraint.
fixture_catalog={
    "products":[dict(product_key="custom:"+ident,name=name,weighted=weighted,image="",pack="",
        estimated_price_kopecks=price if price>=0 else None,updated_at_ms=now,deleted=False)
        for ident,(name,price,weighted) in zip(ids,products)],
    "stores":[dict(store_id=ident,name=name,name_key=name.lower(),updated_at_ms=now,deleted=False)
        for ident,name in stores],
    "claims":[],
    "links":[dict(store_id=stores[j][0],product_key="custom:"+ident,
        price_kopecks=price+j*100 if price>=0 else None,updated_at_ms=now,deleted=False)
        for ident,(_,price,_) in zip(ids,products) for j in range(2)],
}
fixture_metadata={
    "products":[dict(product_key=row["product_key"],primary_code="",present=True) for row in fixture_catalog["products"]],
    "stores":[dict(store_id=row["store_id"],present=True) for row in fixture_catalog["stores"]],
    "claims":[],
    "links":[dict(store_id=row["store_id"],product_key=row["product_key"],present=True,deleted=False)
        for row in fixture_catalog["links"]],
    "tombs":[],
}
fixture_catalog_revision=catalog_rpc(token,"read_catalog_rows_v2",v2_read)["revision"]
assert v2_commit(token,fixture_catalog_revision,fixture_catalog,fixture_metadata)=="projected"
fixture_catalog_result=json.loads(catalog_rpc(token,"read_catalog_rows_v2",v2_read)["rows_text"])
assert set("custom:"+ident for ident in ids)<=set(row["product_key"] for row in fixture_catalog_result["products"])
assert set(ident for ident,_ in stores)<=set(row["store_id"] for row in fixture_catalog_result["stores"])
assert all(row["section"] not in ("products","product_barcodes","custom_products","stores","custom_barcodes","store_products")
    for row in list_read(token,private_admin_list)["rows"])
print("A10: account catalog fixtures seeded once; catalog writes in V3 lists rejected atomically")
