# Архитектура и данные

Актуализация: 02.12.2026, исходники beta на 44329f8. Версии и контракты определяются кодом; изменяемые состояния production фиксируются датированной проверкой в ACCEPTANCE.md.

## Стек и карта

Один модуль :app; package/applicationId com.mok.buylist. Android 29+, compile/target SDK 37, JDK 25, Java target 11. AGP 9.4.1, Kotlin 2.4.21, KSP 2.3.12, Compose BOM 2026.09.00, Room 2.8.5, Glance 1.2.0, CameraX 1.5.1, ZXing 3.5.3, Supabase Kotlin BOM 3.5.0. Источник точных версий — gradle/libs.versions.toml и app/build.gradle.kts.

В app/src/main/java/com/mok/buylist:

| Путь | Ответственность |
|---|---|
| data/AppDatabase.kt, Entities.kt, ShoppingDao.kt, ShoppingRepository.kt | Room, миграции, покупки, каталог, архив, транзакции |
| data/ShoppingTotals.kt, StorePriceHistory.kt, StoreProduct.kt | цены в копейках, вес, расчёты и ассортимент |
| data/LentaCatalog.kt, MagnitCatalog.kt, CatalogSearchSettings.kt | каталоги, стабильные ID, выбор источников |
| data/CatalogIdentity.kt, CatalogBarcodeIndex.kt, CatalogRedirects.kt, ProductMergePlan.kt, StoreMergePlan.kt | идентичность, связи, дубликаты, надгробия |
| cloud/SupabaseCloud.kt, CloudPasskeys.kt, CloudSyncObservation.kt | Auth, сессии, списки, роли, Realtime, offline-повтор |
| cloud/CatalogProjection.kt, CatalogRelational.kt, CatalogWireFeed.kt | V2, реляционные строки, CAS, контроль digest |
| sync/SyncModel.kt, SyncCodec.kt, SyncMerge.kt, MutationClock.kt, Backup.kt, data/LocalBackups.kt | снимки, слияние, время и резервные копии |
| data/ReceiptApi.kt, ReceiptNormalization.kt, ReceiptImport.kt, ReceiptArchiveImport.kt, ReceiptAttachments.kt | чеки, сопоставление продавцов, импорт |
| ui/ShoppingViewModel.kt, ShoppingScreen.kt, AddItemSheet.kt, ProductsScreen.kt, StoresScreen.kt | основные экраны |
| ui/CatalogSearchUi.kt, LentaSearchController.kt, MagnitSearchController.kt, LocalProductSearchIndex.kt, ProductFamilyCandidates.kt | общий поиск, локальный индекс, семейства фасовок |
| ui/ArchiveScreen.kt, ReceiptReviewScreen.kt, ProductHistoryScreen.kt, StatsScreen.kt | архив, чеки и аналитика |
| ui/SupabasePanel.kt, AdminDashboard.kt, AdminCatalogPanel.kt, McpDiagnosticPanel.kt | облако, управление и диагностика |
| ui/AppCard.kt, AppSheet.kt, AppStates.kt, FreshCutComponents.kt, theme/ | дизайн-система |
| widget/, update/ | виджет и обновления |

## Локальная модель

Room v27; миграции 1→27 зарегистрированы. 26→27 добавляет items.plannedStoreId и items.plannedStoreAt. В Git экспортированные схемы заканчиваются v24, отсутствует также v13. Не выдумывать JSON: получить отсутствующие актуальные схемы из реального KSP и проверять миграции без очистки данных.

Суммы — целые копейки, веса — граммы. Удаление и покупка имеют разное значение; история покупок сохраняет фактические цену и магазин. Удалённые связи и позиции не должны возрождаться от устаревшего снимка. Стабильные UUID и tombstones обязательны для новых синхронизируемых сущностей. Для смены схемы согласованно обновлять Room, модели снимка, кодирование, merge, read/write репозитория и тесты.

## Облако

[Проект Supabase](https://supabase.com/dashboard/project/fgklaqxwwfhjukxkxvja). GitHub используется как хост исходников и релизов. Серверный код: supabase/schema.sql — исходная схема; supabase/migrations/ — последовательные изменения; supabase/functions/manage-users и receipt-api — Edge Functions. Не считать исходный schema.sql полным снимком актуальной production БД.

Auth использует подтверждённый аккаунт и сохраняемые сессии. Публичный publishable key допускается в клиентской конфигурации; service-role, приватные ключи и секреты — только сервер. Отзыв сессий требует проверки реальных JWT, отключённый пользователь не должен получать доступ. Админы управляют профилями и метаданными; чтение покупок определяется членством/владением и RLS. Первичный личный список защищён от удаления. Группа — контейнер списков, владелец управляет членством, может передать владение и выйти атомарно. Участник может выйти из группы после синхронизации изменений; данные группы сохраняются.

Локальные базы и очереди привязаны к аккаунту/списку. REST и Realtime инициируют синхронизацию, периодический опрос страхует пропуски. Метаданные используют исходную отметку времени и идентификатор изменения; сервер отклоняет устаревшие операции. Локальный монотонный MutationClock наблюдает удалённое время. Не повторять старую запись с новым временем. История событий и tombstones сохраняются. Офлайн-изменения не должны смешивать аккаунты или открывать чужие приватные данные.

Адрес Ленты синхронизируется через user_lenta_settings с правами владельца. Настройки выбора источника поиска — локальные, по аккаунту. Почтовый callback Android — com.mok.buylist://auth-confirm; в Supabase Auth URL Configuration требуется точное разрешение этого redirect и корректный Site URL. Не утверждать, что внешний домен/почта настроены, без проверки. [Passkeys](passkeys/SETUP.md) имеют отдельные предпосылки.

## Общий каталог V2

В рабочей БД активирован rows:v2. Клиент использует реляционный обмен, проверяемую проекцию, CAS и digest. Инкрементальное чтение передаёт manifest хешей и изменённые строки с порядком; при несоответствии контрольной суммы используется безопасный полный V2-ответ. Это не журнал всех серверных событий. Общее содержимое каталога отделено от личных покупок; исторические цены и локальные фотографии/настройки не превращаются в общую пользовательскую информацию.

Админ-объединения сохраняют перенаправления, выполняют предварительный просмотр и проверяют конфликты. Продавцы чеков нормализуются через алиасы. Реляционные записи нельзя восстанавливать устаревшим снимком поверх новых изменений. Резерв перед cutover хранится закрыто и используется только для отдельной сверки/восстановления.

Лента и Магнит — действующие клиенты; Магнит использует отдельно проверенный код магазина 992105, пространство UUID для внешнего ID, цены в копейках и подтверждённые единицы. Внешний ID не является EAN. ProductFamilyCandidates предлагает группировку по нормализованному названию, фасовке и единице, не объединяет SKU автоматически. Подтверждённые семейства хранятся в локальных SharedPreferences, а не в V2; общая синхронизация семейства ещё не реализована.

## Резервные копии

BackupCodec: BLBK v2, старые файлы v1 не поддерживаются по решению пользователя. Текущий SyncCodec v15 сохраняет чтение предыдущих облачных снимков; это другой контракт, его нельзя удалять вместе со старым импортом файлов. При импорте проверять целостность, принадлежность, повторный импорт, связи и отсутствие дублей. Не восстанавливать реальные данные в тестовой среде.
