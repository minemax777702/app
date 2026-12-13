# Архитектурный аудит приложения «Список покупок»

Проверка 11 декабря 2026 года, UTC. Репозиторий `minemax777702/app`, ветка `beta`, точный SHA `92c4e574071455fc02e8f19c63bf4bce4849547e`. HEAD проверен через GitHub и локальный checkout. Серверное состояние зафиксировано отдельно через Supabase проекта `buylist` (PostgreSQL 17.12). Ссылки на файлы ниже относятся к этому SHA. [Исходники](https://github.com/minemax777702/app/tree/92c4e574071455fc02e8f19c63bf4bce4849547e)

## Резюме и порядок работ

1. **P0.** Ветка содержит миграцию Room до v28, но тест ждёт v27, а последняя экспортированная схема — v24. Исправить контроль миграций до изменения формата данных.
2. **P0.** Серверный каталог V2 уже работает поверх `public.catalog_*`. Развивать эти таблицы. Изолированная схема `catalog` практически пуста и отсутствует в контракте Android. Проверить владельцев и зависимости перед выводом этой схемы из эксплуатации.
3. **P0.** В действующем каталоге две активные связи ведут к отсутствующим или удалённым объектам, один GTIN имеет несколько активных заявок. Сохранять конфликтные записи и происхождение до проверки, затем устранять причину на пути записи.
4. **P1.** Карточки зависят от ключей источников, а покупки хранятся внутри архивов. Ввести стабильный UUID товара, разрешение идентичности и собственные записи покупок. Сохранить исходные чеки, ссылки, историю изменений и суммы. Мигрировать по спискам под сверкой.
5. **P1.** Для списков оставить действующий CAS до готовности инкрементального протокола. В аккаунте вести одну локальную копию каталога, с отдельной гостевой областью. Развязать визуальный CI и проверки данных.

## Карта и границы текущей реализации

Пути Kotlin сокращены относительно `app/src/main/java/com/mok/buylist/`. Привязка приведена к классам и именам функций, чтобы находить код и после сдвига строк.

| Подсистема | Цепочка и состояние |
|---|---|
| Компоновка и список | `ShoppingApp`, `MainActivity`, `CloudShoppingRoot` → `ShoppingScreen` / `AddItemSheet` → `ShoppingViewModel` → `ShoppingRepository` → `ShoppingDao` → Room. Гостевой файл и файлы облачных списков содержат одну схему |
| Каталог и штрихкод | `ProductsScreen`, `ProductPickerSheet`, `CatalogSearchUi`, `BarcodeScannerSheet` → `LocalProductSearchIndex`, `CatalogBarcodeIndex`, контроллеры поиска → карточки и репозиторий. `ProductBarcodeDecoder` и `BarcodeFrameConfirmation` отвечают за декодирование и подтверждение кадра |
| Лента / Магнит | `LentaSearchController` → `LentaCatalog` → Room / внешний каталог, `MagnitSearchController` → `MagnitCatalog` → `saveMagnitProduct`. Адрес и филиал привязаны к аккаунту в настройках. `McpDiagnosticPanel` диагностирует внешнюю интеграцию |
| Чеки | `ReceiptQrActions`, `ReceiptCreateScreen`, `ReceiptReviewScreen` → `ReceiptApi` → Supabase Edge `receipt-api` при облачном сценарии → `ReceiptImport`, `ReceiptCatalogMatching` → репозиторий. `ReceiptAttachments` используется при переносе исторических вложений, `ReceiptPrintScreen`/ `ReceiptTemplate` формируют представление |
| Поход и статистика | `ShoppingScreen` → `buy`/ `buyScanned*` → `finishTrip` → `archiveFinishedTrip`. `ArchiveScreen` и `ArchiveEditScreen` работают через `ArchivedList` и события. `Stats`, `UserStats`, `ExtendedPurchaseStats` и `ProductHistoryScreen` повторно используют историю, в том числе через разбор событий |
| Вход и права | `SupabasePanel`, `ProfileDialog`, `PasskeySheet` → `SupabaseCloud` / `CloudPasskeys` → Supabase Auth, профили, группы и списки. `manage-users` обслуживает административные операции. Проверка сессии и отзыв заведены отдельными RPC |
| Администрирование | `AdminDashboard`, `AdminCatalogPanel`, `ExpenseCategoryAdminPanel` → методы `SupabaseCloud` → защищённые RPC. Правка администратором передаётся вместе с авторитетными полями карточки |
| Расходы | `ExpenseLedgerScreen`, `ExpenseStatsPanel` и `SmokingExpenseScreen` → `ExpenseLedger` / `SmokingExpenses` и `SupabaseCloud`. Серверные `expense_categories`, `expense_category_access`, `expense_directory`, `expense_entries` обслуживают универсальную модель, включая специализированные категории |
| Настройки и уведомления | `SettingsScreen`, `ThemeSettings`, `LentaAddressSettings`, `CatalogSearchSettings`, `ReceiptApiSettingsSheet`; часть настроек локальна. `NoticeBanner`, `NotificationsScreen`, `NoticePresentation` и `UpdateNotifications` обслуживают разные причины уведомлений |
| Обмен, backup, виджет | `SyncScreen` / `SyncController` → `SyncTransfer`, QR-кодеки и `SyncMerge`; `LocalBackups`, `Backup` и `restoreBackup` используют снимки. `ShoppingWidget`, `ShoppingWidgetReceiver` читают рабочее пространство и обновляются после операций |
| Обновление | `AppUpdateSheet` → `AppUpdater`, `UpdateVersion`, `ReleaseChangelog`, `DownloadProgress` и `UpdateCacheKey`; различать канал release и диагностику, сохранять проверку пакета и подписи |

### Kotlin, состояние и границы транзакций

- Один Android-модуль. `ShoppingRepository` — 1934 строки, `SupabaseCloud` — 1922, `ShoppingViewModel` — 998. У репозитория общие транзакции для архива, карточек, магазина, импорта и восстановления. `SupabaseCloud.open/sync/syncSharedCatalog` совмещают Auth, жизненный цикл рабочих пространств и обмен. `ShoppingViewModel` помимо UI координирует сеть и запись данных. Выделить границы по операциям и таблицам с сохранением общих транзакций.
- `ShoppingViewModel.createArchiveFromReceipt` проверяет план и держит `actionMutex`, затем по одному сохраняет внешние карточки и изображения. Транзакция `ShoppingRepository.createArchiveFromReceipt` начинается позже. Ошибка на последней строке либо расхождение суммы откатывают архив и чек, а уже сохранённые карточки могут остаться. Подготовить сеть вне блокировки, повторно проверить версию плана и зафиксировать данные одной Room-транзакцией. Кэш изображений обновлять после коммита.
- `SupabaseCloud.open` создаёт `SupervisorJob` и Room-файл для пары аккаунт–список. Поток инвалидирования 12 таблиц с debounce 400 мс вызывает `exportSnapshot` под `refreshMutex`. Есть защита от своего эха через `CloudSyncObservation`, повторный экспорт перед отправкой и отмена при смене сессии. При большом числе открытых списков увеличивается число наблюдателей, чтений и копий каталога. Измерить до утверждений о задержках.
- `data` знает про `sync.Snapshot`, а `sync` использует доменные данные и преобразования; `ShoppingRepository` также вызывает обновление виджета. Это связанный граф пакетов внутри одного модуля. Перенести кодеки и уведомления на границу операций. Разные mutex у UI и облака сохраняют локальную последовательность, гарантию между параллельными путями даёт Room-транзакция и проверка версии строки.
- `ShoppingRepository.claimLegacyData()` — публичный no-op, рядом есть приватная перегрузка. Проверить вызовы обеих и историю гостевого переноса до удаления. Старые backup/QR-декодеры являются контрактами чтения. Их возраст сам по себе не доказывает недостижимость.

### Идентичность и причины дубликатов

| Источник | Нынешняя граница решения | Последствие |
|---|---|---|
| Ручной ввод | `addManualProduct`, `createStoreProduct`, `addCustomToListInTransaction`; отдельные ID карточек и уникальный `items.nameKey` | Равные названия в одном списке конкурируют за один ключ, а одинаковый SKU, введённый под разными названиями, требует иных доказательств |
| Локальная карточка | `addCustomToList` / `addProduct`, `hasActiveIdentity`, редиректы | Идентичность позиции проверяется отдельно от создания товара; представление зависит от префикса |
| Внешний каталог / цена | Лента в `lenta_products` с числовым ID, Магнит через `saveMagnitProduct` в custom-варианте или в уже разрешённой карточке Ленты; `refreshMagnitPrice` проверяет артикул и единицу | Источник одновременно задаёт ключ и форму хранения. Отдельная связь для нескольких внешних артикулов отсутствует в модели карточки Room |
| Штрихкод и покупка | `CatalogBarcodeIndex`, `BarcodeRules`, `buyScannedCustom` / `buyScanned`; код в карточке и в таблицах соответствий | Правила кода и идентичности нужно согласовывать на нескольких путях, а неоднозначное владение GTIN существует и на сервере |
| Чек / редактирование | `receiptCatalogMatch` ищет кандидатов, `archiveCatalogProduct` разрешает выбор и создаёт детерминированный UUID из магазина, веса, имени и кода | Повтор в одном магазине частично дедуплицируется. Для записей без доказательств другая сеть или другая нормализация создаёт другой ID. `match.suggested` используется непосредственно на архивном пути |
| Повтор покупки | `repeatItems` читает событие архива и восстанавливает позицию через прежние ключи | Нужен общий lookup по UUID/старому ключу и явное решение для удалённого товара |
| Backup / QR / другой пользователь | `restoreBackup` / `applyRemote` → `SyncMerge` → `write`; `applyProtectedSharedCatalog` и `SharedCatalog` согласуют копии | Смешение legacy-ключей, tombstones и проекций переносит неоднозначности между устройствами |
| Админское объединение | `ProductMergePlan`, `CatalogRedirects`, RPC, триггеры `guard_catalog_redirect`, `redirect_catalog_family_member`, `extend_protected_codes_on_merge` | Постоянные редиректы уже есть. Их нужно распространить на каждую ссылку, сохраняя исходные данные покупки и след объединения |

`CatalogIdentity.sharedCatalogIdentities` связывает записи по кодам, `receiptAwareCatalogIdentities` добавляет эвристику чеков, `ReceiptCatalogMatching` и `ReceiptNormalization` имеют свой разбор. `ShoppingViewModel.lookupReceiptProviderProduct` проверяет сеть, адрес, выбранный магазин и состояние карточки до записи. Автоматический проход использует `HashSet` попыток в ViewModel. После пересоздания попытки теряются, а длительная ошибка сети не имеет долговечной индивидуальной очереди. Ручной retry в проверяемом SHA — отдельный вход. Две адресные серверные миграции по апельсинам и проверенным дубликатам подтверждают наличие практических ремонтов. Они не дают оценки частоты или полноты.

## Room и история данных

Источник `data/AppDatabase.kt`, `data/ShoppingDao.kt`, аннотации `@Entity`, экспорт `app/schemas/com.mok.buylist.data.AppDatabase`. В v28 13 сущностей. Для проверенной текущей модели связи между таблицами по большей части программные. Первичные ключи и индексы являются ограничениями отдельных таблиц, ссылки архивных строк и receipt events вложены в текст.

| Таблица | Ключ / индекс | Целевое решение |
|---|---|---|
| items | ID, уникальный nameKey | Позиция списка и отдельная покупка. Проверку активных дублей проводить по политике списка и UUID, разрешать одинаковые названия разных SKU |
| archived_lists | ID, уникальный uid | Поход с сохранением uid, разбор событий в покупки и отдельно сохранённый legacy-снимок на переходе |
| tombstones | kind,target | Перевести удаления в типизированные записи/ревизии, отдельно хранить редиректы |
| users | ID | Локальная проекция профилей, сохранять отображение исторических участников, включая удалённых |
| lenta_products | ID | Перенести карточку, артикул, медиа, признаки фасовки и контекст цены в отдельные сущности |
| product_barcodes | productId,code; code | Объединить с custom_product_barcodes в учёт заявок и подтверждённых штрихкодов |
| custom_products | ID | Объединить со стабильной моделью карточки, сохранить прежние ключи, в том числе артикулы Магнита |
| stores | ID; nameKey | Справочник магазинов с явным разделением сети/филиала и алиасов |
| custom_product_barcodes | productId,code; code | Сохранить историю привязок и удаления, сверить дублирование primary barcode |
| store_products | storeId,productKey; productKey | Членство ассортимента и отдельная ручная цена |
| archive_receipts | key; archiveUid | Чек и строки; сохранить фискальные данные, текущий JSON и контрольную сумму |
| receipt_links | receiptKey,lineIndex | Связь покупок со строками чека через FK; сегодня eventIds сериализованы |
| outlet_price_observations | provider,outletId,productKey,observedAt; synced; provider,outletId,productKey | Сохранить историю наблюдений; разнести виды цен и синхронизацию |

Цепочка ручных миграций зарегистрирована 1→28, destructive fallback в `AppDatabase.create` отсутствует. Экспортированы 1–12, 14–24. Пропущены 13 и 25–28. `RoomMigrationTest.checkUpgrade` начинает с 24 или симулированной 25, открывает штатную v28 и содержит `assertEquals(27, db.version)`. Это статически подтверждённое расхождение. Android-тест локально не исполнен. `MIGRATION_27_28` переносит валидные цены Ленты только при известной единице, положительном контексте филиала и канале locc. Перед миграцией посчитать исключённые строки по каждому условию, сохранить исходное поле, сверить причину исключения. Исторические таблицы `purchases`, `product_prices`, `hidden_products` встречаются в цепочке миграций, но не являются текущими Room entities. Старые миграции оставить в таблице путей обновления.

`ArchivedList.names/events/remaining/quantities/buyers` разбирает строки с разделителями и восстанавливает длины/значения. `ShoppingRepository.archiveFinishedTrip` генерирует эти массивы. `SyncMerge.joinOverlappingTrips/mergeArchiveVersions` снова сводит версии по событиям. `createArchiveFromReceipt` проверяет итог архива по чеку; сохранённое имя карточки может меняться независимо от фискального имени (`receiptPurchaseCatalogName`, `archiveWithCatalogNames`). Для переноса использовать типизированные исходные суммы и отдельно сохранять восстановленные значения и расхождения. Формат строки сам по себе не позволяет восстановить отсутствующую цену, вес, покупателя или точный timestamp. Помечать такие значения как неизвестные и сохранять сырые строки.

Резервные копии: `Backup` и `SyncCodec` декодируют снимки, `LocalBackups` читает файловые копии, `restoreBackup` совмещает снимок и переназначение профиля. Перед использованием нового формата дополнить действующую защиту распаковки проверкой размера входного файла, убедиться в единственной атомарной публикации после валидации, сохранить идентификаторы и область доступа, проверять повторное восстановление. Пользовательские файлы Room и реальные резервные копии в среде аудита отсутствуют. Local `PRAGMA integrity_check` и `foreign_key_check` требуются на репликах поддерживаемых версий.

## Рабочий PostgreSQL

Метаданные получены SELECT по системным каталогам и агрегатам: `pg_class`, `pg_constraint`, `pg_index`, `pg_proc`, `pg_policies`, `pg_views`, `pg_publication_tables`, статистика таблиц и история миграций Supabase. Проверены 41 таблица, 106 сигнатур функций, 45 SECURITY DEFINER в `buylist_private`, 43 записи миграций. Для проверенных схем обычных и материализованных представлений не найдено. Невалидированных ограничений в `pg_constraint` нет. Прямых табличных grants для anon/authenticated в `catalog` и `buylist_private` в проверенном представлении прав нет. Все проверенные таблицы имеют RLS. У `anon` нет эффективного EXECUTE на проверенные SECURITY DEFINER. Это снимок метаданных; сопоставление каждой ветки RPC с действующим пользователем, ролью и отзывом сессии требует тестовой среды. Данные профилей, чеки, токены и payload списков не извлекались.

### Инвентаризация таблиц

| Схема / таблицы | Действующая роль и ключи | Решение |
|---|---|---|
| public.profiles, groups, group_members | PK ID/ID/(group_id,user_id), FK к auth/profiles/groups | Сохранить; доступ и архивирование проверять в RPC и RLS |
| public.shopping_lists, list_states | PK id, list_id; FK owner/group и list_id соответственно; revision CAS | Сохранить список; list_states — адаптер и архив совместимости до завершения миграции всех активных клиентов |
| public.user_lenta_settings | PK/FK user_id | Сохранить настройки аккаунта, типизировать контекст филиала и проверять синхронизацию |
| public.receipt_api_config, receipt_api_usage | PK id/user_id; FK к auth | Сохранить назначение и закрытый доступ Edge, проверить обращение с секретом |
| public.catalog_products | PK product_key | Развить на месте до стабильного UUID и отдельного отображения прежних идентификаторов |
| public.catalog_barcode_claims, catalog_barcodes | PK (product_key,code) и gtin14; FK товары | Сохранить доказательства и единый подтверждённый код; пересчитывать после разрешения конфликтов |
| public.catalog_stores, store_aliases | PK store_id / alias_key | Сохранить справочник, добавить типы магазина и алиаса. У алиаса нет типизированного FK магазина, проверить разрешение |
| public.catalog_store_products | PK (store_id,product_key), FK обоих полей, индекс product_key | Сохранить связь, устранить семантические сироты, убрать wire-флаги после вывода V2 wire-контракта |
| public.catalog_store_prices, catalog_price_history | PK магазин+товар и магазин+товар+время+источник; FK к связи | Сохранить ручную цену и историю, консолидировать типы цен с наблюдениями, сохранив происхождение |
| public.catalog_redirects, catalog_product_tombstones | PK source_key / entity_key | Сохранить историю удаления и редиректов, дополнить UUID/FK и защитой от циклов |
| public.shared_catalog, catalog_projection_state | PK id, marker+ревизия / source_digest и wire_revision | Оставить для V2 и Realtime, после перехода оставить только метаданные ревизий/совместимости |
| public.catalog_migration_issues | PK revision+тип+ключ | Сохранить на период сверки, архивировать после закрытия ошибок |
| buylist_private.catalog_revision_feed | PK revision | Сохранить как основу каталожного журнала, определить retention и протокол полной пересинхронизации |
| buylist_private.catalog_repair_backups | PK revision | Сохранить до проверенного восстановления и согласования срока хранения |
| buylist_private.catalog_outlet_price_observations | PK provider+outlet+product+timestamp | Сохранить наблюдения, добавить FK и явный вид/валюту/единицу, отделить от ручной цены |
| buylist_private.catalog_family_members, catalog_family_exclusions | PK/FK product_key | Сохранить правила членства и исключения, перенести ссылки на UUID |
| buylist_private.catalog_family_last_confirmation | PK singleton; FK actor → auth | Сохранить возможность безопасного undo; перевести в журнал при доказанной необходимости нескольких подтверждений |
| buylist_private.catalog_family_covers, catalog_family_titles, catalog_family_variant_titles | PK family_id, family_id, product_key | Объединить cover/title в семейство, variant title — в членство, ввести FK |
| buylist_private.catalog_family_personal_rejections, catalog_family_rejections | PK (user_id,fingerprint) и fingerprint | Сохранить персональные и глобальные решения, версионировать fingerprint при смене ID |
| buylist_private.expense_categories, expense_category_access, expense_directory, expense_entries | PK id, (category_id,user_id), id, id; FK категорий и профилей, 4 вторичных индекса у entries | Сохранить универсальный журнал и ACL; специализированные RPC вывести после сверки, сохранить переходную проекцию |
| catalog.sources, products, stores, source_items, product_barcodes, price_observations, sync_runs | Изолированный контур: источники→филиалы/внешние записи→товары; FK наблюдений к филиалу и записи источника | Сверить потребителей вне репозитория и сохранить DDL/справочник; вывести все семь таблиц после подтверждения. Идею source_items применить внутри действующей модели |

### Целостность, дрейф и нагрузка

| Проверка | Результат |
|---|---|
| Согласованность V2 | `shared_catalog.revision = source_revision = wire_revision = 102`; payload маркера `rows:v2` подтверждён запросом, 7 байт; 123 активные карточки и 6 редиректов. Клиент читает V2, текущая V2 SQL-функция требует marker `rows:v2` и сверяет дайджест |
| Редиректы | Рекурсивный обход `source_key → target_key`: 0 циклов, 0 цепочек без живой конечной карточки |
| Членство магазина | 2 активных связи с отсутствующим или soft-deleted товаром/магазином. FK удостоверяет существование физической строки, а не её активность |
| Штрихкоды | 0 orphan-записей в подтверждённом индексе `catalog_barcodes`; 1 GTIN с несколькими активными заявками `catalog_barcode_claims` |
| Журнал расхождений | `catalog_migration_issues`: 2 `orphan_store_product`, 2 `invalid_barcode_claim`. Записи журнала нельзя автоматически приравнять к результатам текущего join |
| Списки | 0 списков без `list_states`; общий объём текстовых payload 84 416 байт на дату проверки. Это размер представления, а не сетевой трафик |
| Изолированный каталог | Точный COUNT: sources 3, products, source_items, price_observations, product_barcodes, stores, sync_runs — по 0. В телах функций public/buylist_private ссылок вида catalog. не найдено; внешние потребители остаются предметом проверки |
| Расходы | По метаданным текущие четыре таблицы универсального журнала. Специализированной таблицы `smoking_expenses` среди действующих нет; старые имена остались в истории миграций, FK и клиентских путях |

Сервер содержит `20261128075131_create_isolated_store_catalog`, которой нет в checkout. Базовый `buylist_initial_schema` соответствует отдельному `supabase/schema.sql`, ряд старых миграций в Git без timestamp. По именам расходятся версии шести миграций от 03.12: admin_card_priority `062912 → 070321`, families `063502 → 070335`, smoking `081500 → 082106`, smoking_editing `111500 → 091320`, ledger `123000 → 091329`, directory `123500 → 101029` (все с префиксом даты 20261203). Совпадение имени не доказывает идентичность SQL. Зафиксировать baseline из репозитория и production, сверить определения и хэши миграций, прогнать clean install и upgrade на изолированной копии.

Realtime публикует `group_members`, `groups`, `profiles`, `shopping_lists`, `shared_catalog`, `user_lenta_settings`. `list_states.advance_revision` обновляет `shopping_lists.revision`, то есть уведомление отделено от самих снимков. Ключевые проверенные триггерные семейства: stamps метаданных, создание state, архивирование группы, защита владельца/видимости, V2 marker, каталог-редиректы, приоритет админской правки, активность справочника расходов. `advance_revision` требует точного увеличения на 1. `commit_catalog_rows_v2` блокирует строку маркера на ожидаемой ревизии и отклоняет новые явно обнаруженные невалидные связи. Для новой модели сохранить проверки полномочий внутри RPC и актуальность роли при обработке очереди; отделить административные и пользовательские поля.

Advisors на дату проверки: **WARN** leaked-password protection выключена; **INFO** 24 таблицы с RLS без policy (15 private, 7 catalog, 2 receipt API); закрытый доступ через RPC/Edge сам по себе допустим. **INFO** 7 FK без покрытия: actor у last_confirmation, user_id у expense_category_access, created_by у expense_entries, два FK изолированных price_observations, source у sync_runs, updated_by у receipt_api_config. 9 unused-index: groups_owner_idx, shopping_lists_owner_idx, действующий catalog_stores_name_key_idx, два индекса expense_entries и четыре индекса изолированного каталога. Health — 0 findings. Не удалять индексы по этому снимку. [RLS без policy](https://supabase.com/docs/guides/database/database-linter?lint=0008_rls_enabled_no_policy) · [Защита паролей](https://supabase.com/docs/guides/auth/password-security#password-strength-and-leaked-password-protection) · [FK](https://supabase.com/docs/guides/database/database-linter?lint=0001_unindexed_foreign_keys) · [Unused index](https://supabase.com/docs/guides/database/database-linter?lint=0005_unused_index)

Из `pg_stat_user_tables`: list_states 448 КиБ с индексами и TOAST, shared_catalog 264 КиБ, catalog_products 136 КиБ. У profiles около 381 тыс. seq_scan и у groups около 83 тыс. с момента сброса статистики (19.11.2026 UTC в `pg_stat_database`). Это накопленные счётчики, включая возможную работу RLS и служебные операции. CPU, сетевой расход, задержки запросов, блокировки в динамике и нагрузка Realtime не измерены. Перед оптимизацией снять p50/p95 операций, bytes/request, частоту sync на активный список и `EXPLAIN (ANALYZE, BUFFERS)` на staging с репрезентативным объёмом.

## Протоколы и источники истины

| Данные | Текущая авторитетность и риск | Цель |
|---|---|---|
| Общий каталог | Серверные реляционные строки V2; клиент держит baseline в AtomicFile и реплики каждого списка. `syncSharedCatalog` один раз импортирует legacy-каталог из разрешённых списков (признак в prefs), накладывает server redirects и admin protection, коммитит CAS, перечитывает, распространяет в открытые кэши | Одна база каталога на аккаунт с общим feed и локальными неподтверждёнными изменениями |
| Списки, архивы, чеки | `list_states` под CAS, с локальным snapshot Room. `SyncCodec` кодирует сжатые снимки v14 или v15 по наличию чеков/связей/planned store. `SyncMerge` применяет временные метки, tombstone и специальные правила слияния архивов | Сервер авторитетен для подтверждённой версии, Room — для видимого состояния и локальных операций до подтверждения |
| Каталог V2 и филиалы | `read_catalog_rows_v2_incremental` принимает known_rows manifest, при недействительном ответе `readCatalogRemote` перечитывает полный V2. `syncOutletPrices` работает отдельно, `withoutOutletPrices` исключает филиальные данные из снимка | Сохранить V2 как переходный контракт. Синхронизация цен по отдельному курсору и ключу наблюдения |
| Метаданные | Группы, списки, профили, часть настроек — серверные строки; `enqueue/flushPending` хранят очередь и время изменения по аккаунту в preferences. `guard_change_stamp` защищает порядок обновления | Сохранить серверное владение и перенести исходящие операции в транзакционный outbox при переходе аккаунта |
| Семейства | `CatalogFamilies`, локальный кэш/очередь и семейные RPC; откаты и отказы имеют собственный жизненный цикл | Сохранить права, подтверждения/отказы, локально кэшировать отдельное членство с UUID |
| Расходы | Серверные `expense_*`, профиль и категория определяют права; `SmokingExpenses` и `ExpenseLedger` имеют собственные облачные методы | Серверные записи универсального журнала с проекцией специализированных экранов и единым способом ввода/редактирования |
| Настройки устройства | UI-тема и часть контекста поиска/кэшей — локальные. Адрес Ленты синхронизируется `syncLentaAddress` | Разделить настройки устройства, аккаунта и филиала по их фактическому жизненному циклу |
| Гость/backup/QR | Room и локальные файлы; QR передаёт части снимка; `MutationClock` наблюдает версии и обеспечивает локальную монотонность | Read-only декодеры совместимости, одна операция импорта с проверкой владельца, scope, версий и tombstones |

`SupabaseCloud.sync` читает полный снимок, объединяет его локально, применяет транзакционно, заново экспортирует, отправляет полный payload с ожидаемой ревизией и подтверждает ровно отправленный снимок. Повтор CAS до четырёх раз. Предел полезной нагрузки в клиенте 8 388 608 символов; `SyncCodec` ограничивает распаковку 16 МиБ. Сохранить эти защитные пределы до квот следующего протокола. Риск: CAS сериализует записи, а итог разрешается правилами клиента. Старый клиент при сохранённом доступе к `list_states` может сформировать снимок, которому неизвестны новые поля; защита V2 marker относится к каталогу, совместимость списков требует отдельного барьера. Возможность воскрешения проверять при повторном импорте старой копии, ошибке часов, ретенции tombstones, удалении карточки vs редиректе и офлайн выходе из списка. Это сценарии проверки, успешное воспроизведение потери не установлено.

## Целевая архитектура

Оставить один Android-модуль и имеющиеся технологии. Границы размещения: `ui/<feature>` для экранов, ViewModel и общих компонентов; `data/catalog` для каталога и разрешения идентичности; `data/purchases` для позиций, походов и чеков; `data/room` для сущностей, DAO и миграций; `data/providers` для адаптеров Ленты и Магнита; `cloud` для Auth, серверных API и управления аккаунтом; `sync` для outbox, курсоров, переходных кодеков. Переносить файлы при изменении ответственности. Разделить `ShoppingDao` по транзакционным областям, сохранив одну Room-транзакцию на многотабличную команду. Главные операции — добавить позицию, купить, импортировать чек, объединить товар, восстановить backup — выполняются общими функциями для своих входов. Вызов сети завершать до короткой транзакции; валидировать контекст и версию перед коммитом. Виджет и уведомления подписывать на подтверждённые изменения, UI получает типизированный статус операции.

Рассмотрены полная замена на `catalog`, долгосрочное сохранение ключей источников и развитие активной модели. Первая увеличивает объём переноса двух копий и создаёт ещё один контракт, вторая оставляет ключ поставщика в покупках и правилах слияния. Развитие `public.catalog_*` сохраняет текущие серверные данные, журнал и V2. Для списков предпочтительны серверные ревизии и идемпотентные типизированные операции. CRDT всех полей увеличил бы сложность сверки архивов, чеков и ACL; операции с финансовыми инвариантами требуют транзакционной проверки на сервере.

```mermaid
flowchart LR
  UI[Compose и виджет] --> VM[Состояние экрана и команды]
  VM --> Ops[Операции каталога, покупок и чеков]
  Ops --> Resolver[Определение идентичности]
  Resolver --> Room[(Room аккаунта)]
  Resolver --> Providers[Адаптеры Ленты и Магнита]
  Ops --> Room
  Room --> Sync[Обмен по курсорам и исходящая очередь]
  Sync --> RPC[Supabase Auth и RPC]
  RPC --> PG[(PostgreSQL)]
  PG --> Hint[Realtime уведомляет о новой ревизии]
  Hint --> Sync
```

### Целевая реляционная структура

Имена логические. На сервере сохранять действующие таблицы, поэтапно добавляя колонки и связи. В Room использовать те же идентификаторы, компактные локальные проекции и индексы чтения. UUID в PostgreSQL и текстовый UUID в SQLite; суммы bigint/Long в копейках, массы в граммах, объём в миллилитрах, количество в целых штуках либо отдельное точное масштабированное значение для дробной единицы. Время наблюдения UTC, исходная дата/часовой пояс чека хранятся отдельно. Для исторических связей FK RESTRICT, для зависимых строк без самостоятельной истории CASCADE только при согласованной очистке. При мультиарендности применять составные FK по scope/list там, где простого FK недостаточно для изоляции.

| Отношение | Ключи и ограничения |
|---|---|
| product | PK uuid; name, normalized_name, brand, variety, sale_unit, pack_amount/unit, status, revision. IDX normalized_name, status. Имя не уникально. `unknown` допустимо и запрещает автоматическое совпадение по единице |
| product_legacy_key, product_redirect | PK (namespace,legacy_key) → product; PK source_id → product, target_id → product, CHECK different; проверка цикла и конечной активной карточки при коммите. Сохранять историю и доказательство решения |
| product_external_id | PK (provider,scope,external_id) → product, IDX product_id; scope включает регион/канал только где у поставщика локальная область артикула |
| barcode_claim, verified_barcode | PK (product_id,scheme,namespace,code) + provenance/status; PK (scheme,namespace,code) → product, IDX product_id. GTIN-14 с контрольной цифрой, внутренние коды по namespace. Спорные коды остаются заявками |
| product_alias | PK (product_id,scope,normalized_alias,source), IDX (scope,normalized_alias); нормализованный текст, исходное написание, evidence и статус, без глобальной уникальности названия |
| product_family, family_member | PK family_id, PK product_id → product, FK family_id, IDX family_id. Заголовок/обложка у семейства, вариант у членства; отдельные таблицы отказов с правами и версиями |
| retail_chain, outlet, fiscal_seller, store_alias | PK id; outlet FK chain (nullable для независимого магазина), UNIQUE (provider,external_outlet_id) у привязки филиала; fiscal_seller сохраняет юридическое имя и идентификатор при наличии. Алиас по scope и нормализованному имени; переход к магазину подтверждается отдельно |
| outlet_product | PK (outlet_id,product_id), FK обеих сторон, IDX product_id; отдельно возможен общий ассортимент сети при отсутствии конкретного филиала |
| price_observation | PK observation_id, FK product и outlet при известном филиале; для источника UNIQUE по provider+outlet+external item+observation key+kind. Индекс (product_id,outlet_id,kind,observed_at DESC). CHECK nonnegative amount, currency, единица; ручная цена имеет владельца и область применения |
| shopping_list, list_item | PK list_id и item_id; FK owner/group и list_id/product_id, индекс (list_id,state,sort_order) и product_id; хранить введённый текст и необязательный product для неразрешённой позиции |
| shopping_trip, purchase | PK trip_id, purchase_id; FK list_id, trip_id, optional list_item_id/product_id, store/seller и покупатель. IDX (list_id,completed_at), (trip_id,purchased_at), (product_id,purchased_at). Неизменные факт цены/суммы/валюты/количества, имя на момент покупки, версия исправления |
| receipt, receipt_line, purchase_receipt_line | PK receipt_id + UNIQUE по (scope, fiscal identity), FK trip_id/seller_id, raw or sanitized fiscal payload по согласованному правилу хранения; PK (receipt_id,line_no); мост PK (purchase_id,receipt_id,line_no), FK покупки и составной FK строки; индекс (receipt_id,line_no). При распределении фиксировать количество и сумму распределения |
| sync_outbox, sync_cursor, normalization_job | Room: PK op_id, IDX (account_id,scope,next_attempt_at); PK account+scope+stream; PK (account_id,evidence_key,rule_version), IDX (state,next_attempt_at). Исходящая операция пишется вместе с локальной записью |
| applied_operation, change_feed | PostgreSQL: PK (actor,op_id) с результатом, PK (scope,revision,ordinal); каждая ревизия выдаётся в той же транзакции, что и данные. Курсор не перескакивает незакоммиченные записи |

```mermaid
erDiagram
  PRODUCT ||--o{ PRODUCT_EXTERNAL_ID : has
  PRODUCT ||--o{ PRODUCT_ALIAS : has
  PRODUCT ||--o{ BARCODE_CLAIM : has
  PRODUCT ||--o{ PRODUCT_REDIRECT : resolves
  PRODUCT_FAMILY ||--o{ FAMILY_MEMBER : contains
  PRODUCT ||--o| FAMILY_MEMBER : joins
  RETAIL_CHAIN o|--o{ OUTLET : owns
  OUTLET ||--o{ OUTLET_PRODUCT : offers
  PRODUCT ||--o{ OUTLET_PRODUCT : stocked
  PRODUCT ||--o{ PRICE_OBSERVATION : priced
  OUTLET o|--o{ PRICE_OBSERVATION : observed
  SHOPPING_LIST ||--o{ LIST_ITEM : contains
  PRODUCT o|--o{ LIST_ITEM : identifies
  SHOPPING_LIST ||--o{ SHOPPING_TRIP : records
  SHOPPING_TRIP ||--o{ PURCHASE : contains
  PRODUCT o|--o{ PURCHASE : identifies
  SHOPPING_TRIP ||--o{ RECEIPT : records
  FISCAL_SELLER o|--o{ RECEIPT : issued
  RECEIPT ||--|{ RECEIPT_LINE : contains
  RECEIPT_LINE ||--o{ PURCHASE_RECEIPT_LINE : allocated
  PURCHASE ||--o{ PURCHASE_RECEIPT_LINE : allocated
```

### Один механизм определения товара

1. Разрешить старый/новый ID и редирект локально с учётом scope и tombstone. Проверить локальный доказанный внешний артикул и подтверждённый код. Если они указывают на разные карточки, создать конфликт, оставить обе.
2. Найти подтверждённый алиас по магазину/источнику и атрибутам. Сравнить бренд, сорт, фасовку, единицу продажи и контекст весового кода. Сырой текст, расстояние редактирования, токены и совпадение цены лишь ранжируют кандидатов. Уникальность результата поиска сама по себе не подтверждает SKU.
3. При согласии проверенных атрибутов вернуть карточку; при неоднозначности показать кандидатов/ручное подтверждение; при разрешённом создании выдать независимый UUID и зафиксировать источник. Мнение пользователя о совпадении хранить в разрешённой области и перед переводом в общий каталог проверять ролями.
4. Онлайн-запрос опционален по настройке и наличию контекста. Для Ленты и Магнита использовать общую выдачу кандидатов и единый commit результатов. Рабочий процесс очереди имеет states pending/running/retry/needs-review/confirmed; lease, backoff с jitter и лимит на provider+outlet; восстановление после смерти процесса, отмена по смене аккаунта, идемпотентность по evidence key и версии правил. Повторный запуск подтверждённой записи только при изменении доказательств, версии правила или явном исправлении. Сеть и таймер не держат транзакцию.
5. Все пути из матрицы используют одинаковое разрешение: ручной/локальный/внешний ввод, скан и покупка, чек, архивная правка, повтор, backup, QR и записи другого пользователя, цены и admin merge. Для импортов принимать исходные ключи и алиасы как доказательства ограниченной области, сохранять их для повторной обработки. При изменении цены разрешать точный внешний артикул и филиал без создания нового товара.

| Регрессия для приёмки | Условие |
|---|---|
| ВИНОГРАД Кишмиш белый 1кг | Разобрать сорт и тип продажи; весовая продажа и упаковка 1 кг остаются разными при несогласованных атрибутах |
| ЯБЛОКИ Гала 1кг | Сорт Гала сохраняется при нормализации, другой сорт не связывается автоматически |
| Апельсины Ленты, Магнита и чека | Один UUID после подтверждения SKU, три независимых записи происхождения и раздельные цены филиалов |
| Бананы из чека и сети | Подтверждение связывает события с товаром, фискальное написание и старые суммы сохраняются |
| Мандарины Надоркотт | Сорт участвует в конфликте, допускается семейство с другим вариантом по явному правилу |
| Неопределённая единица | Черновик/кандидат с unknown; расчёт за кг/шт и автоматическое объединение ждут доказательства |
| Удаление, спорный код и старый backup | Tombstone имеет приоритет, конфликт видим, подтверждённый редирект остаётся разрешимым без воскрешения источника |

### Цены и провайдеры

Текущая разница подтверждается `StoredLentaProduct`, `CustomProduct`, `StoreProduct`, `OutletPriceObservation`, `ShoppingTotals`, `ProductStorePriceSummary`, `latestStorePrice`. Цена карточки-оценка, ручная цена магазина, наблюдение филиала и историческая цена используются в разных цепочках. `isWeighted` у локальной Ленты может быть null, у пользовательской записи это Boolean. `LentaCatalog` имеет поиск по page и адресный контекст, `MagnitCatalog` — offset и код магазина; повтор обновления Магнита учитывает внешний артикул, refresh Ленты выделен отдельно. Цена за кг переводится из граммов с явным округлением до копеек. Исторический итог и чек не пересчитывать по новой цене/единице. При неизвестной единице отображать исходную цену с источником и статусом, не вычислять цену за кг/литр.

Выбор в активном списке: явная цена пользователя для позиции → ручная цена этого магазина в scope → свежая подходящая цена того филиала и канала → помеченная оценка/историческая подсказка. Акционная и по карте доступны только с выполненными условиями; отображать регулярную и доступную льготную отдельно. Время действия и допустимая свежесть относятся к источнику и типу, пороги задаются на основании контрактов и наблюдения, просроченная цена помечается. Хранить отдельно ручные изменения, фискальные факты и краткоживущие наблюдения. При коллизии одинакового timestamp разные price kind не должны перезаписывать друг друга. Для адаптеров единый контракт `search(query,outlet,cursor)`, `lookup(externalId,outlet)`, `offers`; payload, пагинация и кодирование URL изолированы. Кэш по провайдеру/филиалу/каналу, отмена при замене запроса, retry только временных ошибок. Сохранить семантику пустой выдачи и отказа; тестировать на fixtures имеющихся адаптеров.

### Инкрементальная синхронизация и совместимость

```mermaid
sequenceDiagram
  participant U as Пользователь
  participant R as Room
  participant S as Координатор синхронизации
  participant P as PostgreSQL RPC
  U->>R: Команда и outbox в одной транзакции
  S->>R: Прочитать исходящие операции и курсор
  S->>P: op_id, scope, ожидаемая версия
  P->>P: ACL, дедупликация, запись и ревизия
  P-->>S: Подтверждение или конфликт
  S->>P: Изменения после курсора
  P-->>S: Пакет с версией и tombstones
  S->>R: Применить пакет, ack и курсор атомарно
  R-->>U: Обновить представление
```

- Контракт: create идемпотентен по UUID/op_id, update проверяет base version; независимые поля допускают безопасное слияние, финансовые правки и замена товара требуют явной проверки состояния и пересчёта только исправляемой записи. Delete побеждает устаревшие правки, восстановление — новая авторизованная операция, редиректы не стирают tombstone.
- Сервер генерирует ревизии по области, публикация Realtime служит сигналом; pull по курсору после reconnect и холодного старта. После retention вернуть требование полного bootstrap, при локальных изменениях применить baseline и переиграть outbox. Для rollbacks списков нужен тот же журнал версий, а не переиспользование устаревшего payload.
- Сервер каждый раз проверяет текущую сессию и членство. Очередь и локальные ключи разделены аккаунтами. При отзыве доступа стоп обмена, запрет отображения кэша и очистка по политике хранения, при смене списка операция всё ещё относится к исходному list_id. Отдельно проверять отзыв между fetch и локальным apply.
- Пока V2 и старые списки активны, для каждой области выбрать один источник записи. До cutover legacy-снимки авторитетны, новая схема — сверяемая проекция. При переключении блокировать legacy-записи для конкретной области серверным capability/barrier, согласовать состояние старых клиентов, выдавать контролируемое требование обновления. Переходная read-проекция только при представимости данных. Откат — повторное переключение на legacy только после воспроизведения новых операций до согласованного watermark; иначе сохранить новый серверный источник и откатить новый UI/обработчик. Не допускать двусторонних независимых записей и одновременного изменения двух источников.

## UI, производительность и CI

- Уже используются `AppCard`, `AppSheet`, `AppStates`, `FreshCutComponents`, токены в `ui/theme`. Кандидат на переиспользование — строка товара, общее поле поиска и представление результатов из `ProductPickerSheet`, `ArchiveProductPicker`, `ReceiptMissingProductSheet`, `ProductsScreen`, `AddItemSheet`. Сохранить различия выбора, сканирования, ручной настройки магазина, полномочий, подсказок и загрузки. Уменьшить экран `ProductHistoryScreen` (885 строк) через общие карточки истории и модель чтения; `ShoppingScreen` (804) — через состояния и команды, сохранив swipe/undo и клавиатуру.
- Статический UX-контроль по `design/PIXSO_SYNC.md` и `design/pixso-sync.json`: 61 target, 164 capture key, зафиксированный последний Light capture на `cf7a7f42b2d757ed28960d0e0c76336234aaf73d` с указанием повторно использованных сценариев. Это более ранний SHA. Два инструмента Pixso вернули unknown tool, поэтому сверка живых слоёв, overflow, семантических цветов и размеров на устройствах остаётся открытой. Покрыть отдельно список/архив/каталог, формы и шторки, empty/loading/error, длинные русские подписи, IME и масштаб шрифта. Контракт Light и Dark берётся из общей темы, проверку Dark Android действующий Light capture не подтверждает. [Макет](https://pixso.net/app/design/4T8MYI6qqkQjlqe3MKJY7Q?icon_type=1)
- Потоки `rows`, `progress`, `totals` используют `WhileSubscribed(5000)`; уведомления действий, предложения Магнита и часть каталоговых индексов держат eager подписки. `catalogIdentityInputs` и `LocalProductSearchIndex` строят производные представления по изменениям наборов. Приоритеты измерений — время индексации при серии изменений, повторное чтение каталога по спискам, стоимость декодирования истории, скроллинг и рекомпозиции на большом наборе, пропуски/повторы сети и изображения. Оптимизировать через одно версионированное представление каталога и страницы запросов. Измерить холодный запуск, память, объём изображений, размер и composition APK на release-профиле. Удаление зависимостей подтверждать dependency graph, R8 и сборкой вариантов. Статический аудит не установил измерения APK или доказанно неиспользуемую библиотеку.
- `figma-redesign-apk.yml` использует scope/evidence, конфигурацию кэшей Gradle и capture APK, по запросу запускает UI beta и по условиям публикацию. Проверка Room в `ui-handoff` зависит одновременно от запуска визуального job и флага миграции: отдельно выставленный флаг не делает job обязательным для обычной beta. `multi-catalog-checks.yml` запускает JVM/сборку тестового APK, экспорт схем и при соответствующем scope проверку PostgreSQL fixtures. Сборка AndroidTest APK не доказывает исполнение instrumentation.
- Для точного SHA GitHub Actions вернул failure в `build / Test changed code (stable runs all JVM tests)`, `publish` и `ui-handoff` skipped, доступны артефакты plan/evidence. Pixso workflow имеет успешные прогоны, у последнего доступен `pixso-sync-report`; успех job не является доказательством визуального совпадения. Первопричина упавшего JVM шага не установлена. Локально проверены скрипты CI: 23 capture, 49 scope, 14 Pixso, 9 release gate и 7 cache-manager — всего 102. Kotlin/JVM, Android instrumentation и управляемые сценарии двух устройств в локальной среде не запускались: нет заданного Android SDK 37 и JDK 25. [Сборочный прогон](https://github.com/minemax777702/app/actions/runs/48242022164) · [Pixso-прогон](https://github.com/minemax777702/app/actions/runs/48614581470)

## План реализации и критерии завершения

Работы ниже выполняются после согласования. P0 — обязательные предохранители для данных и доступа, P1 — корректность модели и обмен, P2 — консолидация и эксплуатация. S/M/L/XL — относительная трудоёмкость.

| ID | Приоритет / объём | Зависит от | Состояние после этапа |
|---|---|---|---|
| A01 | P0 / M | — | Миграции и доказательства CI под контролем |
| A02 | P0 / M | A01 | Серверный baseline, закрыты или изолированы проблемы целостности |
| A03 | P1 / XL | A02 | UUID, карта legacy-ключей, переходное чтение V2 |
| A04 | P1 / L | A03 | Единый resolver, долговечная очередь и адаптеры |
| A05 | P1 / L | A03 | Нормализованные филиалы и цены |
| A06 | P1 / XL | A03 | Походы, покупки и чеки сверяются с архивами |
| A07 | P1 / XL | A04, A05, A06 | Один каталог на аккаунт и инкрементальная синхронизация по областям |
| A08 | P2 / L | A06, A07 | Универсальный журнал расходов и сохранённые права |
| A09 | P2 / M | A04, A05, A06 | Общие Compose-компоненты и замеры |
| A10 | P2 / L | A07, A08, A09 | Наследуемые записи и механизмы выведены после периода совместимости |

### A01. Миграционный барьер и CI

Проблема и причина — версия и тест разошлись, экспорт не покрывает последние миграции, instrumentation зависит от визуального gate. Код — `AppDatabase`, `RoomMigrationTest`, Room schemas, оба Android workflow, `scripts/ci-scope.py`. Восстановить подлинные экспорты из соответствующих ревизий, если доступна сборка, и закрепить штатный KSP-экспорт v28. Для v13/v25 при отсутствии подлинного экспорта пометить реконструированную SQLite fixture. Добавить независимый job с миграционным тестом для изменений базы/импорта. Риск — сравнить синтетическую схему с собой или переиспользовать устаревший evidence. Приёмка — все поддерживаемые исходные версии проходят upgrade до текущей на репрезентативных fixture, контроль чеков/цен/tombstones, `integrity_check`, доказательство на том же SHA. Тесты — Room 1–28 по поддерживаемым переходам, upgrade beta fixture, clean install, Python scope, отдельно JVM. Откатить изменение job при проблемах инфраструктуры с сохранением отдельного выполнения и артефактов. Удалить проверку v27 в текущем тесте после принятия правильного матричного теста. Миграций данных в этом этапе нет.

### A02. Production baseline и целостность

Причина — раздельная история SQL и soft delete, который не охвачен существующими FK. Зона — `supabase/schema.sql`, migration files, `catalog_migration_issues`, product/store links, claims, RPC и grants. Зафиксировать baseline из метаданных, воспроизвести на staging, классифицировать 2 ссылки и 1 спорный GTIN без удаления или автоматического объединения, проверить причину расхождений. Для ремонта создать обратимый mapping/audit batch; внести проверку нового активного членства и арбитража GTIN транзакционно через имеющийся V2 API. Риск — ложное лечение исторической ссылки или блокирование легального редиректа. Приёмка — 0 необъяснённых семантических сирот, каждая спорная запись имеет статус и provenance, известен владелец schema catalog. Тесты — fresh/upgrade SQL, fixture deleted+redirect, active/revoked ACL, legacy V2 CAS, контроль advisors. Откат отдельного repair batch по журналу с проверкой новых зависимых изменений. Старый SQL в истории остаётся, временный repair код выводится после контрольной сверки. Оценить доступность leaked-password protection и политику Auth отдельно перед изменением.

### A03. UUID и переходное отображение

Причина — ключ товара выполняет роль внешнего артикула, типа сущности и внутренней ссылки. Код — `Entities`, `data/SharedCatalog`, `CatalogIdentity`, `CatalogRedirects`, `ProductMergePlan`, `ShoppingRepository`, `CatalogWireFeed`, `catalog_products`, `catalog_redirects`, таблицы Room и V2. Миграция расширения: UUID колонка и идемпотентная карта (legacy namespace,key) → UUID, таблица внешних ID. Существующий custom UUID сохранить, когда он валиден и однозначен; для иных ключей сгенерировать UUID один раз по стабильной карте. Разные ключи с сомнительным совпадением переносить как разные UUID. Для авторитетного merge записывать источник, цель, решение и версию, не менять ID покупок. Для custom-записей Магнита, Ленты, ручных и чековых ключей сохранить происхождение. Пройти items, archives, remaining events, receipt links, membership, price histories, barcode claims, aliases, families/exclusions/rejections, admin protection, redirects и tombstones. Сопоставить checkpoint по каждой области, переиграть конкурентные изменения с watermark, обновить ссылки только после верификации.

Риск — повтор генерации UUID, ошибочный merge, активный клиент записывает старый ключ или перепутан scope. Приёмка — 100% известных ключей имеют стабильное отображение либо запись карантина; 0 потерянных ссылок, 0 циклов, сверены суммы до/после; повтор миграции не создаёт строк. Тесты — старые backup/QR, V2, несколько SKU одного имени, конкурентный редирект, все исторические сценарии из матрицы. Откат — выключить новое чтение, сохранить таблицу соответствий и исходные ключи, восстановить legacy-проекцию без потери новых версий. Удаление веток по префиксу — после A07/A10 и телеметрии legacy writes.

### A04. Resolver, поиск и очередь нормализации

Причина — отдельные источники имеют собственный matching и жизненный цикл попыток. Зона — `ReceiptCatalogMatching`, `CatalogIdentity`, `CatalogBarcodeIndex`, `ShoppingViewModel.lookupReceiptProviderProduct`, archive/manual/barcode методы, контроллеры Ленты/Магнита. Миграция — таблицы alias, evidence и normalization jobs, backfill существующих неподтверждённых ссылок с дедупликацией. Вынести чистые решения resolver из UI, применить единый маршрут записи товара и отдельно поиск кандидатов; ограничить фоновый поток по филиалу, сохранять attempts. Риск — ложные совпадения и повторный запрос при смене контекста. Приёмка — входы из матрицы разрешают один подтверждённый товар, ambiguous/unknown остаются видимыми, повторы безопасны, сеть не нужна для локального подтверждения. Тесты — регрессии из раздела идентичности, перенос pending после рестарта, ограничение частоты, отмена, одновременная ручная правка. Откат — приостановить воркер, держать evidence и прежний путь чтения, ручной retry работает. Удалить параллельные lookup и in-memory attempted после достижения паритета.

### A05. Магазины, измерения и цены

Причина — роли `StoreProduct`, оценки карточки и филиального наблюдения пересекаются; nullable weighted и текст pack неоднозначны. Файлы — `LentaCatalog`, `MagnitCatalog`, `OutletPriceObservation`, `StorePriceHistory`, `ProductStorePriceSummary`, `ShoppingTotals`, таблицы price/history. Миграция — outlets и типы цен, индекс выборки последней подходящей цены; перенос source/time/unit без выдумывания отсутствующих значений. Риск — изменение выставленной пользователем цены или ошибочный пересчёт за кг. Приёмка — изменение предложения филиала A не изменяет B; ручная и историческая цена сохраняются, акции и карта различимы. Тесты — две сети, два филиала, смешанные условия цены, округления и лишённые единицы строки. Откат — переключить отображение на прежнее правило, сохранить observations. Прежние embedded/current поля удалить после сверки и отключения V2-пути записи.

### A06. Покупки, архив и фискальные факты

Причина — `ArchivedList` хранит параллельные строки, а `createArchiveFromReceipt` имеет раздельный commit карточек и архива. Зона — `Entities`, `ReceiptImport`, `StoredReceipt`, `ReceiptAttachments`, `ShoppingRepository.archiveFinishedTrip/createArchiveFromReceipt`, архив/статистика. Миграция — additive trip, purchase, receipt, receipt_line и мост; backfill по archive uid и purchase event id, детерминированная карта для строк без ID с сохранением происхождения. Переносить разночтения и неразбираемые строки в карантин. Чек, покупки, ссылки и целевые карточки фиксировать одной транзакцией. Сопоставить количество покупок/чеков, сумму копеек по списку/магазину/валюте/дню, вес и исходный фискальный хэш; авторизованные корректировки сохранять в истории. Риск — несовпадение ID, дубль фискальной строки, потеря фискального payload. Приёмка — сверка суммы без округления на миграции, 0 новых дубликатов и потерянных ссылок, сбой посередине не создаёт архива или лишней карточки. Тесты — импорт дважды, дробные единицы, split/link/detach, конкурентная правка архива, смена даты и merge SKU, старый backup. Откат — старое представление через сохранённый snapshot + журнал изменений. Старые колонки вывести после A07/A10, если весь диапазон старых снимков читается.

### A07. Локальная база аккаунта и обмен

Причина — `SupabaseCloud.open` создаёт реплики на каждый список, `sync` отправляет полный снимок. Зона — `SupabaseCloud`, `CloudSyncObservation`, `SyncMerge`, `SyncCodec`, `MutationClock`, `list_states`, `shopping_lists`, catalog feed. Миграция — outbox/cursors, idempotency ledger, feed, account-scoped Room, перенос каждого локального файла с резервной копией и прогрессом. V2-каталог и legacy списки вести по watermark; раскатывать по спискам/аккаунтам. Риск — потеря локальных правок при выходе, push старого клиента, рост журнала. Приёмка — два клиента сходятся, повтор ACK и повторная доставка безопасны, старый write после cutover контролируемо отклоняется, доступ отзывается без утечки, синхронизация после разрыва с сохранением очереди. Тесты — обрыв до/после коммита, CAS race, очистка feed, удаление vs поздняя правка, аккаунт A/B, offline revoke и повторный вход. Откат — cutover switch по области после replay новых операций, старые Room-файлы держать на переходе. Удалить `mergeLocalCatalogs` и list snapshot writes только после A10.

### A08. Расходы, аккаунт и административные границы

Причина — общий журнал уже реализован, специализированные методы и интерфейсы всё ещё требуют отдельной синхронизации. Зона — `SmokingExpenses`, `ExpenseLedger`, `SmokingExpenseScreen`, методы `SupabaseCloud`, ACL `expense_*`, `manage-users`. Сохранить специализированные формы как проекции категории при необходимости. Операции CRUD и права перевести на единый журнал, сохранить исторические ID и данные курения/заправок. Миграция — совместимость формы и RPC, отдельная миграция данных только при расхождении сверки. Риск — утрата per-category ACL или дубли при смешанных версиях. Приёмка — суммы и права совпадают по категории, профилю и периоду, пасскеи/отзыв сессии и группы сохраняют поведение. Тесты — роли, запрет чтения чужого чека/расхода, CRUD старой/новой формы, удалённая справочная категория. Откат — сохранить legacy façade к единой записи. Вывод специализированных RPC после нулевого использования и подтверждённого паритета, названия исторических SQL-файлов сохраняются.

### A09. UI и стоимость чтения

Причина — несколько похожих поисков и состояний потребляют производные данных независимо. Код — экраны, общие компоненты, локальные индексы, Pixso registry и CI dependency map. Сначала измерить baseline, затем переиспользовать компоненты и состояния; SQL-индексы вводить только для подтверждённых путей запросов, Room-индексы через штатную миграцию. Риск — нарушение выбора варианта/магазина, откат жеста, фокус/IME. Приёмка — соответствующие Light captures и семантика Dark, сохранение навигации и accessibility, p95 измеряется на одинаковых данных и устройстве. Тесты — сценарии прерывания поиска, состояния, длинный текст, размеры, keyboard, render выбранных сценариев без автопубликации beta. Откат — вернуть прежний компонент с тем же contract; удалять локальные аналоги только после выравнивания соответствующих экранов.

### A10. Вывод переходных механизмов

Причина — длительное coexistence сохраняет лишний storage и поверхности записи. Зона — `catalog.*`, `list_states`, `catalog_projection_state`, marker `shared_catalog`, функции V1/bridge, `mergeLocalCatalogs`, `SharedCatalog.sanitizeLegacyResidue`, параллельные строки архивов, старые price fields, старые expense RPC, no-op и файлы legacy receipts. Миграция — отключить запись → оставить совместимое чтение → архивировать DDL/aggregate/checksums → удалить по конкретной области. Сохранить read adapters QR/backup, начиная от поддерживаемых версий, permanent redirect/tombstones и пройденные файлы миграций. Риск — неизвестный старый клиент, внешний потребитель или невозможность восстановления. Приёмка — нулевые обращения к удаляемому write-пути за согласованное окно, проверка всех зарегистрированных клиентов, повторное восстановление из архивного пакета и сверка купленных сумм. Тесты — read/restore архивного backup, bootstrap старого разрешённого клиента, откат cutover. Откат — восстановить адаптер из сохранённого DDL, forward-replay по watermark. Удаление отдельных таблиц и RPC — только после подписанной сверки соответствующей подсистемы.

## Процедура сверки и эксплуатационные блокеры

- Перед каждой миграцией взять проверяемую копию каталога, списков и пользователей согласно доступу, сохранить ID отсечки, версию схемы и контрольные суммы. Проверить восстановление копии в изолированное окружение. На Room делать экспорт/снимок с учётом WAL через согласованный backup механизм. Полный production restore как откат без учёта новых записей приведёт к потере данных.
- Сверить количества entity IDs, связей, активных/удалённых строк, quarantine; отдельно суммы покупки/чека в копейках с группировкой по валюте, списку и периоду; исходный фискальный хэш, журнал ассортимента/цен, claim/redirect/family integrity, отсутствие сирот/циклов. Заморозить переключение области при необъяснённой дельте. Проверить повторяемость и восстановление после kill/retry.
- Приёмка доступа: тестовые гость, обычный владелец, член группы, бывший член, администратор, отозванная сессия; чтение, запись, realtime и синхронизация. Проверять RLS и effective grants в тестовом проекте после upgrade, а не только DDL. Проверить срок хранения и ротацию архивов, чеков с fiscal payload, outbox, idempotency ledger и tombstones. Определить согласованный минимальный поддерживаемый клиент.
- Открыто: дифф живого Pixso и Android на текущем SHA, причины конкретного падения JVM шага, Android migration fixtures пользователей, performance/APK baseline, серверные логи и расход ресурсов за период, владельцы/потребители изолированной схемы вне Git, точная SQL-эквивалентность разноимённых версий history, динамическая проверка ролей. Статический аудит не является доказательством поведения всех ответвлений кода в рантайме.

### Актуальная сверка

См. [состояние на 13.12.2026](ACCEPTANCE.md#актуальная-сверка-13122026-после-beta1633). A01 подтверждён успешным релизом beta.1633, A02 закрыт серверной SQL-регрессией; A03: реестр и исторические товарные ссылки production сверены, локальная проекция обновлена, CI и физическая приёмка ещё не подтверждены, Серверный переход списков V3 завершён: 10 из 10, V2 RPC списков удалены; [актуальная сверка](ACCEPTANCE.md#завершение-серверного-перехода-списков-v3--13122026). A07/A10 остаются открытыми для физической приёмки, восстановления backup и других переходных механизмов (включая отдельный каталог V2). A09: дальнейшая оптимизация проекций отправлена в CI, измерение p95 и физическая регрессия не выполнены. Не закрывать пункты на основании одного коммита или старой документации.

### Чек-лист

- [x] A01. Kotlin/JVM и миграции Room обязательны при изменении данных; визуальный beta gate запускается по запросу. Подтверждено CI для `9142e36e`: build и room-migrations успешны, 12 instrumented tests, UI skipped ([run 48723160715](https://github.com/minemax777702/app/actions/runs/48723160715)).
- [x] A02. PostgreSQL 17.12, исторические сироты и спорные заявки классифицированы; действующие связи, подтверждённый GTIN и цены сверены. Production SQL-регрессия с ROLLBACK прошла 13.12.2026, миграция `20261213142509`. [Подробности](ACCEPTANCE.md#a02--целостность-каталога-и-бд-13122026). Свежая CI-проверка ещё не подтверждена.
- [ ] A03. Production: 158/158 UUID, 106/106 исторических покупок сопоставлены, 0 циклов и конфликтов; расширенная SQL-регрессия прошла. Room 33 и JVM-регрессии отправлены в CI. Осталась проверка локальных файлов на устройствах; 11 ссылок чеков требуют сверки A06. [Подробности](ACCEPTANCE.md#a03--uuid-и-исторические-ссылки-13122026).
- [ ] A04. Единые правила локального поиска и активных GTIN, локальная проверка Resolver при записи, сохранение противоречивых данных провайдера, устойчивые попытки и throttling филиала реализованы. CI и проверка живых каталогов/рестарта на устройствах ещё не подтверждены. [Сверка](ACCEPTANCE.md#a04--поиск-и-нормализация-13122026).
- [ ] A05. Общая политика выбора цены, совместимые единицы, изоляция филиала, условие акции и неизменность покупки реализованы; добавлены регрессии. Свежий CI и проверка живых филиалов ещё не подтверждены. [Сверка](ACCEPTANCE.md#a05--магазины-измерения-и-цены-13122026).
- [ ] A06. Атомарный импорт, защита фискального payload, обработка tombstones связей, доступ к чекам удалённых походов и регрессии. Production read-only: 11 ссылок подтверждены tombstones, 30 действительны по существованию события. CI и фактическая синхронизация ещё не подтверждены.
- [ ] A07. Единая Room 34 включена в beta.1659; scoped list rows, общие карточки, штрихкоды, цены и очереди. CI кандидата: 41 интеграционный тест, JVM и миграции прошли; релизный CI beta.1659 успешен. На production старые копии каталога выведены из списков V3. Приёмка на физических устройствах и проверка восстановления старых локальных файлов остаются открытыми.
- [ ] A08. Единый серверный ledger, собственный офлайн-журнал, очередь CAS и переносимая копия реализованы; production: 10 действующих и 3 удалённых записи, 0 сирот/некорректных записей, 4 закрытые таблицы, 8 RPC с ограниченными grants. Старые smoking RPC делегируют ledger. Предыдущий CI прошёл, новый CI и физическая приёмка остаются открытыми.
- [ ] A09. Разделены фоновые расчёты цен и строк списка, сохранены готовые результаты в границах ViewModel, повторно используются индекс штрихкодов и расчёты цен, добавлен ограниченный кэш изображений. Ранжирование вычисляется один раз на совпадение. CI и замеры p95 на одном физическом устройстве ещё нужны; визуальная проверка только по запросу/stable.
- [ ] A10. V2 списков, клиентские копии каталога и истории цен, повторный импорт очередей, V1 fallback удалены. Production: 1169 старых записей выведены из активных списков, исходные bytes сохранены в закрытом recovery archive; 0 некорректных хэшей, 0 активных catalog rows; повторная запись запрещена ограничением БД. Серверный каталог V2 остаётся действующим протоколом. Старые compatibility RPC других подсистем и физическая проверка восстановления не подтверждены.

### Официальные материалы

- Android Room: экспорт схем, ручные миграции и проверка тестами. [Android Developers](https://developer.android.com/training/data-storage/room/migrating-db-versions)
- Android offline-first: локальный источник чтения и долговечная очередь задач. [Android Developers](https://developer.android.com/topic/architecture/data-layer/offline-first)
- Compose: контроль перерисовок, ключи Lazy-списков и измерение. [Android Developers](https://developer.android.com/develop/ui/compose/performance/bestpractices)
- PostgreSQL 17: FK, CHECK, уникальность и индексы. [PostgreSQL](https://www.postgresql.org/docs/17/ddl-constraints.html)
- Supabase: RLS и разграничение PostgreSQL-ролей. [Supabase](https://supabase.com/docs/guides/database/postgres/row-level-security) · [Changelog](https://supabase.com/changelog)
