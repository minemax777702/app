#!/usr/bin/env python3
"""Capture actual UI from the isolated Android fixture build via ADB."""
import hashlib
import json
import os
import pathlib
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET

OUT = pathlib.Path("ui-handoff")
OUT.mkdir(exist_ok=True)
FIXTURE = os.getenv("CAPTURE_FIXTURE") == "1"
PKG = "com.mok.buylist.capture" if FIXTURE else "com.mok.buylist"
ACT = PKG + "/com.mok.buylist.ui.MainActivity"
records = []
theme = "light"
SELECTED = set(filter(None, os.getenv("CAPTURE_SCREENS", "").split(","))) or None
AUTHENTICATED = set()
ADMIN_CAPTURE_SCENARIOS = ["admin-users","admin-lists","admin-catalog-empty","admin-catalog-duplicates","admin-alias-create","admin-catalog","admin-catalog-duplicates-found","admin-alias-edit","admin-merge-stores","admin-merge-stores-conflict","admin-merge-products","admin-merge-products-preview","admin-merge-stores-preview","admin-merge-products-conflict","admin-mcp","admin-mcp-fields","admin-mcp-json","admin-mcp-request"]


def capture_themes():
    # Light is canonical for beta, stable, full and adaptive audits.
    return ("light",)

def wants(*names):
    return SELECTED is None or bool(SELECTED.intersection(names))

def adb(*args, binary=False):
    return subprocess.check_output(["adb", *args], timeout=35, text=not binary)

def shell(*args):
    return adb("shell", *args)

def hierarchy():
    # uiautomator can return success after a failed dump. Never read an old XML.
    path = "/sdcard/buylist-ui.xml"
    shell("rm", "-f", path)
    result = shell("uiautomator", "dump", path)
    if re.search(r"\b(?:error|exception|failed)\b", result, re.I):
        raise RuntimeError("UI hierarchy dump failed: " + result.strip())
    raw = adb("exec-out", "cat", path, binary=True)
    return raw, ET.fromstring(raw)

def system_error_title(root):
    return next((n.get("text", "") for n in root.iter("node")
                 if n.get("package") == "android" and n.get("resource-id") == "android:id/alertTitle"
                 and re.search(r"isn['’]t responding|keeps stopping|has stopped", n.get("text", ""), re.I)), "")

def launcher_close_target(root):
    # Never dismiss an application crash, permission prompt or arbitrary system dialog.
    if system_error_title(root).replace("’", "'").lower() not in {
        "pixel launcher isn't responding",
        "com.google.android.googlesdksetup isn't responding",
    }:
        return None
    for node in root.iter("node"):
        if (node.get("package") == "android" and node.get("resource-id") == "android:id/aerr_close"
                and node.get("clickable") == "true" and node.get("enabled") == "true"):
            bounds = list(map(int, re.findall(r"\d+", node.get("bounds", ""))))
            if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
                return ((bounds[0] + bounds[2]) // 2, (bounds[1] + bounds[3]) // 2)
    return None

def disposable_emulator():
    return FIXTURE and any(shell("getprop", prop).strip() == "1"
                           for prop in ("ro.kernel.qemu", "ro.boot.qemu"))

def wait_until_booted():
    for _ in range(45):
        if shell("getprop", "sys.boot_completed").strip() == "1":
            if shell("getprop", "init.svc.bootanim").strip() in ("", "stopped"):
                return
        time.sleep(2)
    raise RuntimeError("Emulator did not finish booting")

def tap(*labels):
    for _ in range(3):
        _, root = hierarchy()
        for label in labels:
            for n in root.iter("node"):
                if n.get("package") != PKG:
                    continue
                if label not in (n.get("text"), n.get("content-desc")):
                    continue
                b = list(map(int, re.findall(r"\d+", n.get("bounds", ""))))
                if len(b) == 4 and b[2] > b[0] and b[3] > b[1]:
                    shell("input", "tap", str((b[0]+b[2])//2), str((b[1]+b[3])//2))
                    time.sleep(.4)
                    return True
        time.sleep(.5)
    return False

def action_target(root, label):
    """Match an enabled clickable control, never an EditText with the same value."""
    parents = {child: parent for parent in root.iter() for child in parent}
    for node in root.iter("node"):
        if node.get("package") != PKG or label not in (node.get("text"), node.get("content-desc")):
            continue
        target = node
        while target is not None and target.get("package") == PKG:
            if target.get("class") == "android.widget.EditText" or target.get("enabled") == "false":
                break
            if target.get("clickable") == "true" and target.get("enabled") == "true":
                bounds = list(map(int, re.findall(r"\d+", target.get("bounds", ""))))
                if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
                    return ((bounds[0]+bounds[2])//2, (bounds[1]+bounds[3])//2)
                break
            target = parents.get(target)
    return None


def tap_action(label, attempts=8):
    for _ in range(attempts):
        _, root = hierarchy()
        point = action_target(root, label)
        if point is not None:
            shell("input", "tap", *map(str, point))
            time.sleep(.4)
            return True
        time.sleep(.4)
    return False


def edit_field(index):
    _, root = hierarchy()
    fields = [n for n in root.iter("node") if n.get("package") == PKG and n.get("class") == "android.widget.EditText"]
    return fields[index] if 0 <= index < len(fields) else None


def fill_verified_ascii(index, value):
    """Type a synthetic QR into a real input, with pacing and exact readback.

    Compose and the IME may drop events during a large input-text command.
    Only append to a verified prefix, retry boundedly, and fail if it differs.
    """
    if not value.isascii() or not value:
        raise ValueError("Expected a non-empty ASCII fixture value")
    field = edit_field(index)
    if field is None or field.get("text", ""):
        return False
    bounds = list(map(int, re.findall(r"\d+", field.get("bounds", ""))))
    if len(bounds) != 4 or bounds[2] <= bounds[0] or bounds[3] <= bounds[1]:
        return False
    shell("input", "tap", str((bounds[0]+bounds[2])//2), str((bounds[1]+bounds[3])//2))
    time.sleep(1)
    offset = 0
    stalled = 0
    # Short chunks also keep shell quoting of ampersands unambiguous.
    while offset < len(value) and stalled < 3:
        field = edit_field(index)
        if field is None or field.get("text", "") != value[:offset] or field.get("focused") != "true":
            return False
        shell("input", "keyevent", "KEYCODE_MOVE_END")
        shell("input", "text", shlex.quote(value[offset:offset+8]))
        time.sleep(.25)
        field = edit_field(index)
        if field is None:
            return False
        observed = field.get("text", "")
        if not value.startswith(observed) or len(observed) < offset:
            return False
        stalled = stalled + 1 if len(observed) == offset else 0
        offset = len(observed)
    return offset == len(value)


def capture(name, expected=()):
    raw, root = hierarchy()
    error = system_error_title(root)
    if error:
        raise RuntimeError("System error dialog blocks capture: " + error)
    nodes = [n for n in root.iter("node") if n.get("package") == PKG]
    labels = list(dict.fromkeys(v for n in nodes for v in (n.get("text"), n.get("content-desc")) if v))
    if not nodes or (expected and not any(x in labels for x in expected)):
        records.append(dict(theme=theme, screen=name, status="not_reached", expected=list(expected), visible=labels))
        return False
    if not wants(name):
        return True  # prerequisite reached; do not capture an unselected screen
    folder = OUT / theme
    folder.mkdir(exist_ok=True)
    layout_name = None
    if FIXTURE:
        shell("run-as", PKG, "rm", "-f", "files/compose-layout.json")
        shell("am", "broadcast", "-n", PKG+"/com.mok.buylist.capture.LayoutCaptureReceiver")
        data = adb("exec-out", "run-as", PKG, "cat", "files/compose-layout.json", binary=True)
        layout = json.loads(data)
        if layout.get("schema") != 1 or not layout.get("roots"):
            raise RuntimeError("Compose layout export unavailable")
        layout_name = f"{theme}/{name}.layout.json"
        (OUT/layout_name).write_bytes(data)
    png = adb("exec-out", "screencap", "-p", binary=True)
    if not png.startswith(b"\x89PNG\r\n\x1a\n"):
        raise RuntimeError("Invalid screenshot")
    (folder / (name+".png")).write_bytes(png)
    (folder / (name+".xml")).write_bytes(raw)
    print(f"UI captured: {theme}/{name}", flush=True)
    records.append(dict(theme=theme, screen=name, status="captured", screenshot=f"{theme}/{name}.png", hierarchy=f"{theme}/{name}.xml", sha256=hashlib.sha256(png).hexdigest(), visible=labels, layout=layout_name))
    return True

def save_launch_diagnostics(attempt, result):
    # Only disposable test-device data; retain diagnostics, not a design capture.
    folder = OUT / "diagnostics" / theme
    folder.mkdir(parents=True, exist_ok=True)
    prefix = folder / f"launch-{attempt}"
    prefix.with_suffix(".txt").write_text(result, encoding="utf-8")
    for suffix, command in (
        (".activity.txt", ("shell", "dumpsys", "activity", "activities")),
        (".crash.txt", ("logcat", "-b", "crash", "-d", "-t", "100")),
    ):
        try:
            prefix.with_suffix(suffix).write_text(adb(*command), encoding="utf-8")
        except subprocess.SubprocessError:
            pass
    try:
        raw, _ = hierarchy()
        prefix.with_suffix(".xml").write_bytes(raw)
        prefix.with_suffix(".png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))
    except (subprocess.SubprocessError, ET.ParseError, RuntimeError):
        pass

def start():
    # Pixel Launcher ANR can obscure an otherwise correctly resumed capture Activity.
    # Close only the known launcher error, only on an isolated emulator, and keep evidence.
    allow_recovery = disposable_emulator()
    recovered = False
    for attempt in range(1, 4):
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")
        shell("am", "force-stop", PKG)
        result = shell("am", "start", "-W", "-n", ACT)
        print(f"[{theme}] launch {attempt}: {result.strip()}", flush=True)
        for _ in range(12):
            try:
                _, root = hierarchy()
            except (subprocess.SubprocessError, ET.ParseError, RuntimeError):
                time.sleep(1)
                continue
            error = system_error_title(root)
            if error:
                save_launch_diagnostics(f"{attempt}-system-error", result + "\n" + error)
                point = launcher_close_target(root)
                if allow_recovery and not recovered and point:
                    recovered = True
                    print(f"[{theme}] Recovering known system setup/launcher ANR on fixture emulator", flush=True)
                    shell("input", "tap", str(point[0]), str(point[1]))
                    time.sleep(2)
                    continue
                raise RuntimeError("System error dialog blocks launch: " + error)
            if any(n.get("package") == PKG for n in root.iter("node")):
                return
            time.sleep(1)
        save_launch_diagnostics(attempt, result)
    raise RuntimeError("Application window unavailable after three launches; see diagnostics")

def back():
    shell("input", "keyevent", "4")
    time.sleep(.4)

def route(name, labels, expected=()):
    if tap(*labels):
        return capture(name, expected or labels)
    records.append(dict(theme=theme, screen=name, status="not_reached", expected=list(labels)))
    return False

def close_sheet():
    _, root = hierarchy()
    labels = {v for n in root.iter("node") if n.get("package") == PKG
              for v in (n.get("text"), n.get("content-desc")) if v}
    if "Close sheet" in labels or "Закрыть" in labels:
        if not tap("Close sheet", "Закрыть"):
            return False
        # Editors with drafts now require explicit discard. Do not leave that
        # confirmation covering the next scenario or save fixture changes.
        _, root = hierarchy()
        labels = {v for n in root.iter("node") if n.get("package") == PKG
                  for v in (n.get("text"), n.get("content-desc")) if v}
        if "Не сохранять" in labels:
            return tap("Не сохранять")
        return True
    return False

def wait_visible(label, attempts=8):
    for _ in range(attempts):
        _, root = hierarchy()
        if any(n.get("package") == PKG and label in (n.get("text"), n.get("content-desc"))
               for n in root.iter("node")):
            return True
        time.sleep(.4)
    return False


def scroll_until_visible(label, attempts=8):
    size = re.findall(r"(\d+)x(\d+)", shell("wm", "size"))
    if not size:
        return False
    width, height = map(int, size[-1])
    for _ in range(attempts):
        if wait_visible(label, attempts=1):
            return True
        shell("input", "swipe", str(width//2), str(int(height*.70)),
              str(width//2), str(int(height*.33)), "350")
        time.sleep(.4)
    return wait_visible(label, attempts=1)


def visible_labels():
    _, root = hierarchy()
    return {v for n in root.iter("node") if n.get("package")==PKG
            for v in (n.get("text"), n.get("content-desc")) if v}


def capture_exact(name, labels):
    # All contextual markers must appear in the same hierarchy.
    for _ in range(4):
        visible = visible_labels()
        if set(labels) <= visible:
            return capture(name, labels)
        time.sleep(.4)
    records.append(dict(theme=theme, screen=name, status="not_reached",
                        expected=list(labels), visible=sorted(visible)))
    return False


def fixture_failure(name, reason):
    if not wants(name):
        return
    records.append(dict(theme=theme, screen=name, status="not_reached",
                        reason=reason, visible=sorted(visible_labels())))
    save_launch_diagnostics(name, reason)


def open_archive_trip():
    # Independently enter the first seeded trip; no fragile Back stack.
    start()
    if not tap("Архив") or not wait_visible("Архив списков"):
        return False
    if wait_visible("Состав и штрихкоды", attempts=1):
        return True
    return tap("Развернуть") and wait_visible("Состав и штрихкоды")


def capture_receipt_missing():
    steps = [
        ("find missing item", lambda: scroll_until_visible("Найти или создать товар")),
        ("open picker", lambda: tap("Найти или создать товар") and wait_visible("Выбрать товар")),
        ("find local result", lambda: scroll_until_visible("Яйца С0")),
        ("select local result", lambda: tap_action("Яйца С0") and wait_visible("Добавить покупку из чека")),
    ]
    for reason, action in steps:
        if not action():
            fixture_failure("receipt-missing", reason)
            return
    capture_exact("receipt-missing", ("Добавить покупку из чека", "Выбрать другой товар", "Добавить в архив"))


def capture_receipt_api_scenarios():
    if not wants("receipt-import", "receipt-create-preview"):
        return
    if not FIXTURE or not disposable_emulator():
        raise RuntimeError("Receipt API fixture requires a disposable capture emulator")
    marker = "files/capture-receipt-api.enabled"
    shell("run-as", PKG, "mkdir", "-p", "files")
    shell("run-as", PKG, "touch", marker)
    try:
        if wants("receipt-import"):
            if open_archive_trip() and tap("Чеки похода") and tap("Кассовые чеки") and scroll_until_visible("Сканировать QR чека"):
                capture_exact("receipt-import", ("Чеки похода", "Кассовые чеки", "Добавить чек", "Сканировать QR чека"))
            else:
                fixture_failure("receipt-import", "Configured receipt list unavailable")
        if wants("receipt-create-preview"):
            start()
            if not (tap("Архив") and tap("Импортировать чек") and wait_visible("Сканировать QR чека")):
                fixture_failure("receipt-create-preview", "Import screen unavailable")
                return
            shell("pm", "grant", PKG, "android.permission.CAMERA")
            if not (tap("Сканировать QR чека") and wait_visible("QR-код чека")):
                fixture_failure("receipt-create-preview", "QR sheet unavailable")
                return
            qr = "t=20261129T1200&s=199.98&fn=9990000000000002&i=988&fp=123456790&n=1"
            if not fill_verified_ascii(0, qr):
                fixture_failure("receipt-create-preview", "QR input incomplete or mismatched")
                return
            ime = shell("dumpsys", "input_method")
            if re.search(r"mInputShown=true|mIsInputViewShown=true|isInputViewShown=true", ime):
                back()
            if not (tap_action("Подтвердить") and wait_visible("Итого по чеку", attempts=12)):
                fixture_failure("receipt-create-preview", "Synthetic receipt response unavailable")
                return
            capture_exact("receipt-create-preview", ("Импорт чека", "Красное & Белое", "Итого по чеку"))
    finally:
        shell("run-as", PKG, "rm", "-f", marker)
        start()


def child(name, labels, expected=()):
    if route(name, labels, expected):
        if not close_sheet():
            back()
    else:
        close_sheet()

def selected_stats_tab(root, label):
    """Use Compose's explicit test resource ID, not text or unreliable XML selected flags."""
    index = ("Обзор", "Магазины", "Товары", "Динамика").index(label)
    prefix = f"stats-tab-{index}-"
    matches = []
    for node in root.iter("node"):
        if node.get("package") != PKG or node.get("enabled") != "true":
            continue
        tag = node.get("resource-id", "")
        if tag not in (prefix + "idle", prefix + "selected"):
            continue
        bounds = list(map(int, re.findall(r"\d+", node.get("bounds", ""))))
        if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
            matches.append(((bounds[0]+bounds[2])//2, (bounds[1]+bounds[3])//2, tag.endswith("-selected")))
    return matches[0] if len(matches) == 1 else None


def capture_empty_stats_tab(label, name):
    start()
    if not tap_action("Профиль") or not scroll_until_visible("Статистика") or not tap_action("Статистика") or not wait_visible("Обзор"):
        return fixture_failure(name, "Statistics screen unavailable")
    for _ in range(5):
        _, root = hierarchy()
        tab = selected_stats_tab(root, label)
        if tab is not None:
            if tab[2] and {"Обзор", "Нет данных"} <= visible_labels():
                return capture_exact(name, ("Обзор", "Нет данных", label))
            if not tab[2]:
                shell("input", "tap", str(tab[0]), str(tab[1]))
        time.sleep(.5)
    _, root = hierarchy()
    tags = [n.get("resource-id") for n in root.iter("node") if n.get("resource-id", "").startswith("stats-tab-")]
    fixture_failure(name, "Empty statistics tab not selected: " + label + "; resource IDs: " + repr(tags))


def open_group_for_capture():
    start()
    return (tap_action("Профиль") and (tap_action("Личный профиль", attempts=2) or tap_action("Алексей"))
            and tap_action("Группы") and tap_action("Семья") and wait_visible("Участники · 2"))


def open_store_for_capture():
    start()
    return (tap_action("Товары") and tap_action("Магазины") and tap_action("Магнит")
            and wait_visible("Добавить товар") and wait_visible("Действия с ценой"))


def capture_group_editors():
    for name in ("group-add-member", "group-create-user", "group-list-edit"):
        if not wants(name):
            continue
        if not open_group_for_capture():
            fixture_failure(name, "Independent group detail unavailable")
            continue
        if name == "group-list-edit":
            if scroll_until_visible("Покупки на неделю") and tap_action("Покупки на неделю"):
                capture_exact(name, ("Видимость участников", "Сохранить"))
            else:
                fixture_failure(name, "Group list editor unavailable")
        elif tap_action("Добавить участников") and wait_visible("Создать пользователя"):
            if name == "group-add-member":
                capture_exact(name, ("Добавить участников", "Создать пользователя"))
            elif tap_action("Создать пользователя"):
                capture_exact(name, ("Новый пользователь", "Создать"))
            else:
                fixture_failure(name, "Create user action unavailable")
        else:
            fixture_failure(name, "Add members sheet unavailable")


def capture_store_editors():
    for name in ("store-product-picker-no-results", "store-custom-product", "store-remove-product"):
        if not wants(name):
            continue
        if not open_store_for_capture():
            fixture_failure(name, "Independent store detail unavailable")
            continue
        if name == "store-remove-product":
            if tap_action("Действия с ценой") and tap_action("Убрать из магазина"):
                capture_exact(name, ("Убрать товар из магазина?", "Убрать"))
            else:
                fixture_failure(name, "Attached product removal unavailable")
            continue
        if not tap_action("Добавить товар") or not wait_visible("Товар магазина"):
            fixture_failure(name, "Store product picker unavailable")
            continue
        if name == "store-custom-product":
            if tap_action("Создать свой товар"):
                capture_exact(name, ("Свой товар", "Название товара"))
            else:
                fixture_failure(name, "Custom product action unavailable")
            continue
        query = "zzzznotfound"
        if not fill_field(0, query):
            fixture_failure(name, "Store product search field unavailable")
            continue
        for _ in range(5):
            field = edit_field(0)
            if field is not None and field.get("text") == query:
                break
            time.sleep(.4)
        else:
            fixture_failure(name, "Store product search query not entered exactly")
            continue
        # The Search IME action hides the keyboard without dismissing the modal.
        shell("input", "keyevent", "KEYCODE_ENTER")
        capture_exact(name, ("Товар магазина", "Товары не найдены", "Создать свой товар"))


def run_theme(mode):
    global theme
    theme = mode
    shell("cmd", "uimode", "night", "yes" if mode == "dark" else "no")
    start()
    if capture("welcome", ("Продолжить без входа",)):
        if wants("registration"):
            child("registration", ("Регистрация",), ("Зарегистрироваться",))
            start()
        tap("Продолжить без входа")
    if wants("shopping", "notifications", "add", "custom-product"):
        capture("shopping", ("Добавить", "Добавить товар", "Список"))
        if wants("notifications"):
            child("notifications", ("Уведомления",), ("Уведомления", "Нет уведомлений"))
        if wants("add", "custom-product") and route("add", ("Добавить", "Добавить товар"), ("Создать свой товар", "Введите название или штрихкод", "Что нужно купить?")):
            if wants("custom-product"):
                child("custom-product", ("Добавить вручную",), ("Название товара", "Свой товар"))
            start()
    if wants("catalog", "stores", "store-edit", "store-detail-empty", "store-product-picker-empty"):
        if route("catalog", ("Товары",), ("Нет товаров", "Действия каталога", "Магазины")):
            if wants("stores", "store-edit", "store-detail-empty", "store-product-picker-empty") and route("stores", ("Магазины",), ("Магазины",)) and FIXTURE:
                if wants("store-edit"):
                    child("store-edit", ("Добавить магазин",), ("Новый магазин",))
                if wants("store-detail-empty", "store-product-picker-empty") and route("store-detail-empty", ("Лента",), ("Нет товаров",)):
                    if wants("store-product-picker-empty") and route("store-product-picker-empty", ("Добавить товар",), ("Товар магазина",)):
                        close_sheet()
                    back()
    if wants("archive"):
        start()
        route("archive", ("Архив",), ("Архив списков", "Архив пуст"))
    if wants("statistics", "stats-filters", "stats-stores", "stats-products", "stats-trend"):
        start()
        if tap_action("Профиль") and scroll_until_visible("Статистика") and tap_action("Статистика") and capture("statistics", ("Фильтры", "Обзор")):
            if wants("stats-filters"):
                child("stats-filters", ("Фильтры",), ("Фильтры статистики", "Применить"))
        for tab, name in (("Магазины", "stats-stores"), ("Товары", "stats-products"), ("Динамика", "stats-trend")):
            if wants(name):
                capture_empty_stats_tab(tab, name)
    if wants("profile", "account", "account-registration", "theme", "backup", "updates", "profile-search-settings"):
        start()
        if route("profile", ("Профиль",), ("Оформление", "Обновления приложения")):
            if wants("account", "account-registration") and route("account", ("Личный профиль",), ("Войти",)):
                if wants("account-registration"):
                    route("account-registration", ("Регистрация",), ("Зарегистрироваться",))
            for name, label, expected in (
                ("theme", "Оформление", ("Светлая", "Тёмная", "Тема оформления", "Системная")),
                ("backup", "Резервная копия", ("Сохранить в файл", "Восстановить из файла")),
                ("profile-search-settings", "Настройки магазинов", ("Магазин по умолчанию", "Поиск во всех магазинах", "Выбранный магазин")),
                ("updates", "Обновления приложения", ("Текущая версия",)),
            ):
                if wants(name):
                    start()
                    close_sheet()
                    tap("Профиль")
                    child(name, (label,), expected)


def fill_field(index, value):
    _, root = hierarchy()
    fields = [n for n in root.iter("node") if n.get("package") == PKG and n.get("class") == "android.widget.EditText"]
    if len(fields) <= index:
        return False
    b = list(map(int, re.findall(r"\d+", fields[index].get("bounds", ""))))
    shell("input", "tap", str((b[0]+b[2])//2), str((b[1]+b[3])//2))
    shell("input", "text", value)
    return True


def capture_admin_scenario(name):
    start()
    section = ("Пользователи" if name == "admin-users" else "Списки" if name == "admin-lists"
               else "MCP" if name.startswith("admin-mcp") else "Каталог")
    if not (tap_action("Профиль") and tap_action("Администрирование") and tap_action(section)):
        return fixture_failure(name, "Administrative section unavailable: " + section)
    if name == "admin-users":
        if wait_visible("Поиск пользователей", attempts=16):
            return capture_exact(name, ("Поиск пользователей", "Алексей", "Мария"))
    elif name == "admin-lists":
        if wait_visible("Поиск списков", attempts=16):
            return capture_exact(name, ("Поиск списков", "Покупки на неделю"))
    elif name.startswith("admin-mcp"):
        return capture_admin_mcp(name)
    elif wait_visible("Обновить", attempts=24):
        if name == "admin-alias-create":
            if tap_action("Добавить соответствие"):
                return capture_exact(name, ("Новое соответствие", "Название продавца", "Выберите магазин"))
        elif name == "admin-alias-edit":
            if wait_visible("тестовый продавец") and tap_action("тестовый продавец"):
                return capture_exact(name, ("Соответствие продавца", "Магазин", "Состояние", "Активно"))
        elif name == "admin-catalog":
            if wait_visible("тестовый продавец"):
                return capture_exact(name, ("Поиск продавцов", "тестовый продавец", "КБ"))
        elif name in ("admin-catalog-empty", "admin-catalog-duplicates"):
            duplicates = name == "admin-catalog-duplicates"
            hint = "Поиск дубликатов" if duplicates else "Поиск продавцов"
            empty = "Дубликаты не найдены" if duplicates else "Соответствия не найдены"
            if (not duplicates or tap_action("Дубликаты")) and wait_visible(hint):
                if fill_field(0, "zzzznotfound") and wait_visible("zzzznotfound"):
                    # ProductSearch handles IME Search itself. Never follow it
                    # with Back, which can pop the admin destination.
                    shell("input", "keyevent", "KEYCODE_ENTER")
                    return capture_exact(name, ("zzzznotfound", empty))
        elif tap_action("Дубликаты") and wait_visible("Поиск дубликатов", attempts=16):
            if name == "admin-catalog-duplicates-found":
                return capture_exact(name, ("Поиск дубликатов", "Тестовый товар", "Объединить товары"))
            stores = name.startswith("admin-merge-stores")
            query = {"admin-merge-stores-preview": "StorePreview", "admin-merge-products-conflict": "ProductConflict"}.get(name)
            if query:
                if not fill_field(0, query) or not wait_visible(query):
                    return fixture_failure(name, "Specific merge fixture not found")
                shell("input", "keyevent", "KEYCODE_ENTER")
                if not wait_visible("Я " + query, attempts=16):
                    return fixture_failure(name, "Specific duplicate group not visible")
            title = "Объединить магазины" if stores else "Объединить товары"
            target = "Перенести в" if stores else "Основной товар"
            if scroll_until_visible(title) and tap_action(title) and wait_visible("Проверить"):
                if name in ("admin-merge-stores", "admin-merge-products"):
                    return capture_exact(name, (title, "Перенести из", target, "Проверить"))
                # Preview is read-only. Never confirm the actual merge.
                if tap_action("Проверить"):
                    expected = {
                        "admin-merge-stores-conflict": ("Связей для переноса: 2", "Разные цены. Сначала устраните конфликт:"),
                        "admin-merge-stores-preview": ("Связей для переноса: 2",),
                        "admin-merge-products-preview": ("Связей магазинов: 2 · Штрихкодов: 0",),
                        "admin-merge-products-conflict": ("Связей магазинов: 2 · Штрихкодов: 0", "Разные базовые цены"),
                    }[name]
                    if wait_visible(expected[-1], attempts=24) and wait_visible("Объединить"):
                        _, root = hierarchy()
                        enabled = action_target(root, "Объединить") is not None
                        if enabled != name.endswith("-preview"):
                            return fixture_failure(name, "Merge confirmation enabled state mismatch")
                        return capture_exact(name, (title, *expected, "Объединить"))
    fixture_failure(name, "Administrative capture context unavailable")


def mcp_response_matches(labels, tab):
    """Verify response contents, not just the presence of the tabs."""
    if tab == "Поля":
        return any("response.jsonrpc" in label for label in labels)
    if tab == "JSON":
        return any('"response"' in label and '"jsonrpc": "2.0"' in label for label in labels)
    return any('"name": "storefront_products_search"' in label and '"query": "milk"' in label
               for label in labels)


def capture_mcp_result(name, tab):
    context = {"Поля", "JSON", "Запрос", "Копировать полный лог", "Поделиться логом"}
    size = re.findall(r"(\d+)x(\d+)", shell("wm", "size"))
    if not size:
        return fixture_failure(name, "Diagnostic display size unavailable")
    width, height = map(int, size[-1])
    for _ in range(10):
        labels = visible_labels()
        if context <= labels and mcp_response_matches(labels, tab):
            return capture_exact(name, tuple(sorted(context)))
        # A small scroll keeps the response tabs and the first result visible.
        shell("input", "swipe", str(int(width*.78)), str(int(height*.70)),
              str(int(width*.78)), str(int(height*.56)), "350")
        time.sleep(.4)
    return fixture_failure(name, "Diagnostic response content not verified: " + tab)


def capture_admin_mcp(name):
    if not wait_visible("storefront_products_search", attempts=24):
        return fixture_failure(name, "Diagnostic fixture method unavailable")
    if name == "admin-mcp":
        return capture_exact(name, ("Лента MCP", "Метод", "storefront_products_search"))
    # The isolated schema has a non-empty default query. Read it from the real
    # form and do not focus an EditText: this prevents swipes hitting the IME.
    if not scroll_until_visible("milk"):
        return fixture_failure(name, "Diagnostic fixture query default unavailable")
    if not scroll_until_visible("Выполнить запрос") or not tap_action("Выполнить запрос"):
        return fixture_failure(name, "Diagnostic request unavailable")
    if not scroll_until_visible("Поля"):
        return fixture_failure(name, "Diagnostic response unavailable")
    tab = {"admin-mcp-fields": "Поля", "admin-mcp-json": "JSON", "admin-mcp-request": "Запрос"}[name]
    if tab != "Поля" and not tap_action(tab):
        return fixture_failure(name, "Diagnostic response tab unavailable: " + tab)
    return capture_mcp_result(name, tab)


def capture_admin_routes():
    for name in ADMIN_CAPTURE_SCENARIOS:
        if wants(name):
            capture_admin_scenario(name)


def capture_authenticated():
    # Start from the actual first-run login sheet, not the profile navigation.
    shell("pm", "clear", PKG)
    shell("pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
    start()
    if not capture("login-form", ("Войти", "Электронная почта")):
        records.append(dict(theme=theme, screen="authenticated", status="not_reached", reason="Welcome login form unavailable"))
        return
    if not fill_field(0,"admin@example.test") or not fill_field(1,"CaptureOnly-2026!"):
        records.append(dict(theme=theme, screen="authenticated", status="not_reached", reason="Login fields unavailable"))
        return
    # Back only when the IME is shown; otherwise it dismisses the welcome sheet.
    ime = shell("dumpsys", "input_method")
    if re.search(r"mInputShown=true|mIsInputViewShown=true|isInputViewShown=true", ime):
        back()
    if not tap("Войти"):
        records.append(dict(theme=theme, screen="authenticated", status="not_reached", reason="Login button unavailable"))
        return
    # Successful authentication closes onboarding and loads the cloud directory.
    for _ in range(15):
        time.sleep(1)
        _, root = hierarchy()
        labels = [n.get("text") for n in root.iter("node")]
        if "Войти" not in labels and "Профиль" in labels:
            break
    else:
        capture("login-failure")
        records.append(dict(theme=theme, screen="authenticated", status="not_reached", reason="Welcome did not close after login"))
        return
    for _ in range(8):
        if tap("Профиль"):
            break
        time.sleep(1)
    if not tap("Личный профиль", "Алексей"):
        records.append(dict(theme=theme, screen="authenticated", status="not_reached", reason="Cloud profile unavailable"))
        return
    for _ in range(15):
        _, root = hierarchy()
        labels = [n.get("text") for n in root.iter("node")]
        if "Алексей" in labels and "Группы" in labels:
            break
        time.sleep(1)
    if not capture("authenticated", ("Группы",)):
        return
    AUTHENTICATED.add(theme)
    if wants("cloud-groups", "group-detail", "group-remove-member-confirm"):
        if route("cloud-groups", ("Группы",), ("Семья","Дача","Пустая группа")):
            if wants("group-detail", "group-remove-member-confirm") and route("group-detail", ("Семья",), ("Участники · 2","Мария")):
                if wants("group-remove-member-confirm") and route("group-remove-member-confirm", ("Исключить из группы",), ("Исключить участника?",)):
                    # Closing confirmation must return to the still-open group editor.
                    close_sheet()
                    wait_visible("Добавить участников")
                back()
    capture_group_editors()
    if wants("administration", "admin-user"):
        start()
        tap("Профиль")
        if route("administration", ("Администрирование",), ("API проверки чека",)):
            if wants("admin-user") and tap("Пользователи"):
                child("admin-user", ("Мария",), ("Роль","Доступ","Группы"))
                back()
    if wants("admin-groups"):
        start()
        if tap_action("Профиль") and tap_action("Администрирование") and tap_action("Группы"):
            capture_exact("admin-groups", ("Поиск групп", "Семья", "Дача"))
        else:
            fixture_failure("admin-groups", "Administrative groups route unavailable")
    if wants("security"):
        start()
        tap("Профиль")
        tap("Личный профиль","Алексей")
        child("security", ("Безопасность",), ("Вход без пароля","Сеансы"))
    if wants("shopping-populated", "notifications-populated"):
        start()
        tap("Список")
        for _ in range(10):
            _, root = hierarchy()
            if any(n.get("text") == "Молоко 1,4 л" for n in root.iter("node")):
                break
            time.sleep(1)
        capture("shopping-populated", ("Молоко 1,4 л","Хлеб ржаной","Яблоки"))
        if wants("notifications-populated"):
            _, root = hierarchy()
            menu = next((n.get("content-desc") for n in root.iter("node") if n.get("package") == PKG and "Действия с товаром" in (n.get("content-desc") or "")), None)
            if menu and tap(menu) and tap("Удалить"):
                wait_visible("Уведомления")
                if tap("Уведомления"):
                    capture("notifications-populated", ("Можно отменить", "Товар удалён"))
                    back()
    if wants("catalog-populated", "product-detail"):
        start()
        if route("catalog-populated", ("Товары",), ("Молоко 1,4 л","Хлеб ржаной","Яблоки")):
            if wants("product-detail"):
                child("product-detail", ("Молоко 1,4 л",), ("Молоко 1,4 л",))
    if wants("store-detail", "store-product-picker", "store-product-price"):
        start()
        if tap("Товары") and tap("Магазины"):
            if route("store-detail", ("Магнит",), ("Молоко 1,4 л", "Хлеб ржаной")):
                if wants("store-product-picker", "store-product-price") and route("store-product-picker", ("Добавить товар",), ("Товар магазина",)):
                    if wants("store-product-price"):
                        route("store-product-price", ("Молоко 1,4 л",), ("Цена в магазине",))
                    close_sheet()
    capture_store_editors()
    if wants("archive-populated", "archive-expanded", "archive-edit", "archive-purchase-edit", "archive-product-picker", "receipt-create", "receipt-print", "receipt-list", "receipt-review", "receipt-missing", "archive-barcodes"):
        start()
        # Collapsed archive rows only expose date and summary, not product names.
        if route("archive-populated", ("Архив",), ("Личный список · 3 похода",)):
            if wants("receipt-create"):
                if route("receipt-create", ("Импортировать чек",), ("Импорт чека",)):
                    back()
            if wants("archive-expanded", "archive-edit", "archive-purchase-edit", "archive-product-picker", "receipt-print", "receipt-list", "receipt-review", "receipt-missing", "archive-barcodes"):
                if route("archive-expanded", ("Развернуть",), ("Молоко 1,4 л", "Хлеб ржаной")):
                    if wants("receipt-print", "receipt-list", "receipt-review", "receipt-missing"):
                        if route("receipt-print", ("Чеки похода",), ("Чек приложения",)):
                            if wants("receipt-list", "receipt-review", "receipt-missing"):
                                if route("receipt-list", ("Кассовые чеки",), ("Открыть чек", "Добавить чек")):
                                    if wants("receipt-review", "receipt-missing"):
                                        if scroll_until_visible("Открыть чек") and tap("Открыть чек") and wait_visible("Сверка чека"):
                                            if wants("receipt-review"):
                                                capture_exact("receipt-review", ("Сверка чека", "Сопоставлено с чеком", "Разница"))
                                            if wants("receipt-missing"):
                                                capture_receipt_missing()
                                            back()
                                        else:
                                            if wants("receipt-review"):
                                                records.append(dict(theme=theme, screen="receipt-review", status="not_reached", reason="Attached fixture receipt unavailable"))
                                            if wants("receipt-missing"):
                                                records.append(dict(theme=theme, screen="receipt-missing", status="not_reached", reason="Attached fixture receipt unavailable"))
                            back()
                    if wants("archive-edit", "archive-purchase-edit", "archive-product-picker", "archive-barcodes"):
                        if open_archive_trip() and route("archive-edit", ("Состав и штрихкоды",), ("Состав архива",)):
                            if wants("archive-purchase-edit"):
                                if tap_action("Изменить покупку") and wait_visible("Редактировать покупку"):
                                    capture_exact("archive-purchase-edit", ("Редактировать покупку", "Магазин", "Количество, шт.", "Цена за штуку"))
                                    close_sheet()
                                else:
                                    fixture_failure("archive-purchase-edit", "Archive purchase editor unavailable")
                            if wants("archive-barcodes"):
                                if open_archive_trip() and tap("Состав и штрихкоды") and wait_visible("Состав архива") and tap("Без штрихкода"):
                                    capture_exact("archive-barcodes", ("Состав архива", "Без штрихкода", "Штрихкод не указан"))
                                else:
                                    fixture_failure("archive-barcodes", "Missing barcode filter unavailable")
                            if wants("archive-product-picker"):
                                if open_archive_trip() and tap("Состав и штрихкоды") and wait_visible("Состав архива") and tap("Добавить покупку"):
                                    if fill_field(0, "1,4") and wait_visible("Молоко 1,4 л"):
                                        ime = shell("dumpsys", "input_method")
                                        if re.search(r"mInputShown=true|mIsInputViewShown=true|isInputViewShown=true", ime):
                                            back()
                                        capture("archive-product-picker", ("Молоко 1,4 л",))
                                    else:
                                        fixture_failure("archive-product-picker", "Local catalog search result unavailable")
                                    close_sheet()
                                else:
                                    fixture_failure("archive-product-picker", "Archive picker unavailable")
    capture_receipt_api_scenarios()
    if wants("profile-admin-receipt-api"):
        start()
        # Keep the existing capture key for the authenticated administrator's profile.
        # The receipt API entry now belongs exclusively to the administration dashboard.
        if tap("Профиль") and wait_visible("Администрирование") and not wait_visible("API проверки чека", attempts=1):
            if tap_action("Администрирование") and tap_action("API проверки чека") and wait_visible("Открыть сервис"):
                if not close_sheet():
                    back()
                back()
                capture_exact("profile-admin-receipt-api", ("Профиль", "Администрирование"))
            else:
                fixture_failure("profile-admin-receipt-api", "Receipt API editor unavailable in administration")
        else:
            fixture_failure("profile-admin-receipt-api", "Receipt API must not be exposed on the profile screen")
    if wants("statistics-populated", "stats-stores-populated", "stats-products-populated", "stats-trend-populated"):
        start()
        if tap_action("Профиль") and scroll_until_visible("Статистика") and tap_action("Статистика") and capture("statistics-populated", ("Что купили","Расходы за выбранный период")):
            for name, tab, expected in (
                ("stats-stores-populated", "Магазины", "По магазинам"),
                ("stats-products-populated", "Товары", "Чаще всего покупаю"),
                ("stats-trend-populated", "Динамика", "Динамика расходов"),
            ):
                if wants(name):
                    route(name, (tab,), (expected,))

    capture_admin_routes()


def main():
    # The emulator is disposable. No production credentials or account mutations.
    wait_until_booted()
    shell("settings", "put", "global", "window_animation_scale", "0")
    shell("settings", "put", "global", "transition_animation_scale", "0")
    shell("settings", "put", "global", "animator_duration_scale", "0")
    shell("settings", "put", "system", "font_scale", "1.0")
    shell("settings", "put", "global", "sysui_demo_allowed", "1")
    for command in [("enter",), ("clock","hhmm","0941"), ("battery","level","100","plugged","false")]:
        shell("am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", command[0], *[v for k,vv in zip(command[1::2],command[2::2]) for v in ("-e",k,vv)])
    # Prevent cloud/catalog writes and avoid capturing personal data.
    if not FIXTURE:
        shell("svc", "wifi", "disable")
        shell("svc", "data", "disable")
    shell("pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
    themes = capture_themes()
    for mode in themes:
        try:
            if FIXTURE:
                shell("pm", "clear", PKG)
                shell("pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS")
            if wants("welcome", "registration", "shopping", "notifications", "add", "custom-product", "catalog", "stores", "store-edit", "store-detail-empty", "store-product-picker-empty", "archive", "statistics", "stats-filters", "stats-stores", "stats-products", "stats-trend", "profile", "account", "account-registration", "theme", "backup", "updates", "profile-search-settings"):
                run_theme(mode)
            else:
                globals()["theme"] = mode
                shell("cmd", "uimode", "night", "yes" if mode == "dark" else "no")
            if FIXTURE and wants(*ADMIN_CAPTURE_SCENARIOS, "login-form", "authenticated", "cloud-groups", "group-detail", "group-list-edit", "group-remove-member-confirm", "group-add-member", "group-create-user", "administration", "admin-user", "admin-groups", "security", "shopping-populated", "notifications-populated", "catalog-populated", "product-detail", "store-detail", "store-product-picker", "store-product-price", "store-product-picker-no-results", "store-custom-product", "store-remove-product", "archive-populated", "archive-expanded", "archive-edit", "archive-purchase-edit", "archive-product-picker", "receipt-create", "receipt-print", "receipt-list", "receipt-review", "receipt-missing", "archive-barcodes", "receipt-import", "receipt-create-preview", "profile-admin-receipt-api", "statistics-populated", "stats-stores-populated", "stats-products-populated", "stats-trend-populated"):
                capture_authenticated()
        except (subprocess.SubprocessError, ET.ParseError, RuntimeError, ValueError) as e:
            records.append(dict(theme=mode, screen="capture-error", status="error", reason=str(e)))
    required = {"profile-search-settings", "welcome", "registration", "shopping", "notifications", "add", "custom-product", "catalog", "stores", "archive", "statistics", "stats-filters", "stats-stores", "stats-products", "stats-trend", "profile", "theme", "updates", "backup", "account", "account-registration", "login-form", "authenticated", "cloud-groups", "group-detail", "group-list-edit", "group-add-member", "administration", "admin-user", "admin-groups", "security", "shopping-populated", "notifications-populated", "catalog-populated", "product-detail", "archive-populated", "archive-expanded", "statistics-populated"}
    if FIXTURE:
        required.update({"store-detail", "store-detail-empty", "store-product-picker", "store-product-picker-empty",
                         "store-product-picker-no-results", "store-product-price", "store-custom-product",
                         "store-edit", "store-remove-product", "stats-stores-populated",
                         "stats-products-populated", "stats-trend-populated",
                         "group-remove-member-confirm", "group-create-user",
                         "archive-edit", "archive-purchase-edit", "archive-product-picker", "receipt-create", "receipt-print", "receipt-list",
                         "receipt-review", "receipt-missing", "archive-barcodes", "receipt-import", "receipt-create-preview", "profile-admin-receipt-api"})
        required.update(ADMIN_CAPTURE_SCENARIOS)
    if SELECTED is not None and not SELECTED <= required:
        raise SystemExit("Unknown selected capture scenario")
    selected = required if SELECTED is None else SELECTED
    records[:] = [r for r in records if r["screen"] in selected or r["status"] == "error"]
    captured = {(r["theme"], r["screen"]) for r in records if r["status"] == "captured"}
    auth_required = FIXTURE and bool(selected & (set(ADMIN_CAPTURE_SCENARIOS) | {"login-form", "authenticated", "cloud-groups", "group-detail", "group-list-edit", "group-remove-member-confirm", "group-add-member", "group-create-user", "administration", "admin-user", "admin-groups", "security", "shopping-populated", "notifications-populated", "catalog-populated", "product-detail", "store-detail", "store-product-picker", "store-product-price", "store-product-picker-no-results", "store-custom-product", "store-remove-product", "archive-populated", "archive-expanded", "archive-edit", "archive-purchase-edit", "archive-product-picker", "receipt-create", "receipt-print", "receipt-list", "receipt-review", "receipt-missing", "archive-barcodes", "receipt-import", "receipt-create-preview", "profile-admin-receipt-api", "statistics-populated", "stats-stores-populated", "stats-products-populated", "stats-trend-populated"}))
    auth_complete = AUTHENTICATED == set(themes)
    scope_complete = (not auth_required or auth_complete) and all((mode, screen) in captured for mode in themes for screen in selected) and len(records) == len(themes) * len(selected) and all(r["status"] == "captured" for r in records)
    coverage_complete = scope_complete and selected == required and auth_complete
    metadata = {"capture_themes": list(themes), "auth_complete": auth_complete, "auth_required": auth_required, "scope_complete": scope_complete, "selected_screens": sorted(selected), "coverage_complete": coverage_complete, "commit":os.getenv("GITHUB_SHA"),"version":os.getenv("CAPTURE_VERSION"),"device":shell("wm","size").strip(),"density":shell("wm","density").strip(),"api":shell("getprop","ro.build.version.sdk").strip(),"screens":records}
    (OUT/"manifest.json").write_text(json.dumps(metadata,ensure_ascii=False,indent=2),encoding="utf-8")
    lines=["# UI handoff — real APK", "", f"Commit: {metadata['commit']}", f"Version: {metadata['version']}", f"Device: {metadata['device']}; {metadata['density']}; API {metadata['api']}", "", "Capture uses a disposable emulator and isolated synthetic fixtures when enabled. XML bounds are physical pixels, not editable Figma layers.", "", "## Screens"]
    for r in records:
        lines.append(f"\n### {r['theme']} / {r['screen']} — {r['status']}")
        if "screenshot" in r:
            lines.append(f"![Screenshot]({r['screenshot']})")
            lines.append(f"Hierarchy: [{r['hierarchy']}]({r['hierarchy']})")
        lines.append("Visible labels: "+ " · ".join(r.get("visible",[])))
    (OUT/"README.md").write_text("\n".join(lines),encoding="utf-8")
    if not scope_complete:
        for record in records:
            if record["status"] != "captured":
                print("UI capture failure: " + json.dumps(record, ensure_ascii=False), flush=True)
        for missing in sorted((mode, screen) for mode in themes for screen in selected if (mode, screen) not in captured):
            print("UI capture missing: " + "/".join(missing), flush=True)
    if not any(r["status"]=="captured" for r in records):
        raise SystemExit("No real app screenshots captured")
    if FIXTURE and auth_required and not auth_complete:
        raise SystemExit("Fixture UI authentication failed; see manifest and screenshots")
    if FIXTURE and not scope_complete:
        raise SystemExit("Incomplete selected fixture UI coverage; see manifest and screenshots")

if __name__ == "__main__":
    main()
