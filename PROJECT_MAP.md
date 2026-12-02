# Карта проекта «Список покупок» — beta, 02.12.2026

Android-приложение покупок, групповых и личных списков, общего каталога, цен, истории и чеков. Kotlin, Jetpack Compose, Room 2.8.5 (схема v26), Supabase Auth/PostgreSQL/Realtime. minSdk 29, compile/targetSdk 37, JDK 25. Ветка beta — разработка, main — stable.

## Архитектура

- `data/AppDatabase.kt`, `Entities.kt`, `ShoppingDao.kt`, `ShoppingRepository.kt` — Room, миграции 1→26, локальные действия, покупки и архив. Не применять destructive migration.
- `cloud/SupabaseCloud.kt` — авторизация, сессии, рабочие области и списки, синхронизация, offline-повтор операций; `CloudPasskeys.kt` — passkeys.
- `cloud/CatalogProjection.kt`, `CatalogRelational.kt`, `CatalogWireFeed.kt` — проекция, wire metadata, CAS и проверка целостности общего каталога. V2 активирован в production 02.12.2026 (ревизия 16); прежний снимок сохранён в закрытом резерве.
- `sync/SharedCatalog.kt`, `data/SharedCatalog.kt`, `CatalogIdentity.kt`, `CatalogRedirects.kt`, `ProductMergePlan.kt`, `StoreMergePlan.kt` — сходимость, стабильные идентификаторы, штрихкоды, объединения и запрет возрождения удалённых записей.
- `data/LentaCatalog.kt` — внешний каталог Ленты. `StoreProduct.kt`, `StorePriceHistory.kt`, `ShoppingTotals.kt` — цены в копейках, связи магазина и товара, итог покупки.
- `data/ReceiptApi.kt`, `ReceiptNormalization.kt`, `ReceiptImport.kt`, `ReceiptArchiveImport.kt`, `ReceiptAttachments.kt` — работа с чеками; секрет API защищён сервером.
- `sync/SyncCodec.kt`, `SyncMerge.kt`, `MutationClock.kt`, `Backup.kt`, `data/LocalBackups.kt` — совместимость снимков, merge, время изменений и резервные копии.
- `ui/` — Compose-экраны, общие компоненты, администрирование; `widget/` — Glance.
- `supabase/schema.sql`, `supabase/migrations/`, `supabase/functions/` — серверная схема, RLS и функции. Кандидаты SQL в `scripts/` не считаются развёрнутыми миграциями.
- `design/pixso-sync.json`, `design/PIXSO_SYNC.md` — реестр и отчёт Android ↔ Pixso; общий набор компонентов и две темы.
- `scripts/ci-scope.py`, `scripts/capture-ui.py`, `scripts/prepare-capture-supabase.sh` — инкрементальные проверки и одноразовая Supabase. `.github/workflows/figma-redesign-apk.yml` — APK, JVM, UI и релизы.

## Проверки

- `app/src/test/` — JVM, кодеки, конфликты, расчёты и каталог.
- `app/src/androidTest/` — Room и два локальных репозитория; для изолированных миграционных проверок использовать `-Pbuylist.roomMigrationCheck=true`.
- Экспорт Room хранится в `app/schemas/`. В beta на момент актуализации схема v26, последний отслеживаемый JSON v24; v25/v26 необходимо получить от KSP реальной сборки и проверить.
- Подписанная APK — только CI с постоянным ключом. Beta обычно проверяет изменившиеся сценарии Light; Stable — все JVM и Light.
- После V2 cutover: обновить все APK, проверить физические устройства, затем убрать legacy код. Не восстанавливать устаревший снимок после новых записей. См. `docs/RELEASE_READINESS.md` и `design/UI_UNIFICATION.md`.

02.12.2026: клиентский каталог V2-only; кеш реляционных строк проверяется по digest, старый кеш отбрасывается без изменения Room. BLBK v2 — только текущий формат; SyncCodec сохраняет декодирование старых облачных списков. Админ-каталог: Продавцы/Дубликаты.
