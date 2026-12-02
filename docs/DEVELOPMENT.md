# Разработка, сборка и CI

## Локальная среда

JDK 25 (gradle/gradle-daemon-jvm.properties), Android SDK 37, Gradle Wrapper из репозитория. Java source/target 11 не отменяет требования JDK 25. В проекте один модуль :app. Не менять compileSdk из-за временной подстановки SDK 36 в отдельном PR-процессе.

- JVM: ./gradlew :app:testDebugUnitTest
- KSP/Room: ./gradlew :app:kspDebugKotlin
- Release: ./gradlew :app:assembleRelease
- При необходимости AAB: ./gradlew :app:bundleRelease
- Windows: использовать .\gradlew.bat вместо ./gradlew.
- Артефакт: app/build/outputs/apk/release/app-release.apk.

Локальный release использует параметры окружения BUYLIST_VERSION_CODE и BUYLIST_VERSION_NAME; без них действует локальный fallback (code 3, 1.2.0-beta.local), который не подходит для публикации поверх более новой версии. CI назначает монотонный код и имя канала. Не изменять версию вручную без необходимости. Не применять clean как обязательный шаг.

## Подпись

Один постоянный сертификат для beta/stable, applicationId com.mok.buylist. Локальные значения BUYLIST_STORE_FILE, BUYLIST_STORE_PASSWORD, BUYLIST_KEY_ALIAS, BUYLIST_KEY_PASSWORD — в личном ~/.gradle/gradle.properties или окружении. Для CI используются Repository secrets BUYLIST_KEYSTORE_BASE64, BUYLIST_STORE_PASSWORD, BUYLIST_KEY_ALIAS, BUYLIST_KEY_PASSWORD. Base64 не шифрует ключ. Хранить keystore отдельно, с защищённой резервной копией. Проверка через apksigner, R8 оптимизация и mapping-артефакты. Не менять ключ и не подписывать чужим debug-ключом. Не публиковать пароли.

## Три действующих workflow beta

| Workflow | Назначение |
|---|---|
| figma-redesign-apk.yml | scope, build, ui-handoff, publish, cache-manager |
| multi-catalog-checks.yml | PR-проверки Android, тесты инфраструктуры и disposable Supabase |
| pixso-sync.yml | двусторонняя синхронизация палитры и контроль структуры |

Состояние файлов main отличается от beta: изменения в main поступают только при согласованном выпуске stable. Не удалять из main действующие проверки в рамках обслуживания beta.

### Запуск

В GitHub Actions открыть Сборка, тесты и выпуск APK, выбрать beta и Run workflow. При наличии gh CLI и полномочий:

- Кандидат: gh workflow run figma-redesign-apk.yml --ref beta -f publish=false -f candidate=true
- Beta-релиз: gh workflow run figma-redesign-apk.yml --ref beta -f publish=true
- UI по изменённым сценариям: gh workflow run figma-redesign-apk.yml --ref beta -f publish=false -f ui_check=true
- Полный Light-аудит: gh workflow run figma-redesign-apk.yml --ref beta -f publish=false -f full_ui_audit=true
- Адаптивный/IME-аудит: gh workflow run figma-redesign-apk.yml --ref beta -f publish=false -f adaptive_audit=true
- Просмотр кэшей/истории: gh workflow run figma-redesign-apk.yml --ref beta -f publish=false -f cache_only=preview
- Очистка кэшей: gh workflow run figma-redesign-apk.yml --ref beta -f publish=false -f cache_only=cleanup
- Массовая очистка истории: gh workflow run figma-redesign-apk.yml --ref beta -f publish=false -f cache_only=history

Маркеры push: [release] — публикация после проверок; [beta-candidate] — кандидат; [ui-check] — проверка затронутых UI-сценариев; [ui-audit] — полный захват Light; [history-cleanup] — отдельная очистка истории без APK. Для чисто документационных правок не инициировать релиз. Факт запуска не равен успешной сборке или публикации.

### Инкрементальная проверка

Обычная beta не запускает эмулятор, ui-handoff, UI-захваты или подготовку disposable Supabase для UI. JVM и подписанная APK сохраняются. UI включается только явно через ui_check, full_ui_audit, adaptive_audit или соответствующие маркеры. Инструментальные Room-тесты, находящиеся в ui-handoff, не выполняются при обычной beta; обязательны при stable в актуальной конфигурации, а для beta-кандидата их можно запустить с явным UI-запросом. Независимые проверки Supabase/Android в multi-catalog-checks.yml сохраняются.

scripts/ci-scope.py + ci-member-scope.py + ci-ui-dependencies.json выбирают затронутые JVM-группы и, при запросе UI, сценарии. Неизвестные/общие изменения расширяют охват. Beta ищет последний доступный артефакт JVM, а для запрошенного инкрементального UI — также UI-доказательства среди 30 недавних запусков, даже если их Cache Manager ещё работает. Неуспешные сценарии не восстанавливаются из старого артефакта. Пустое доказательство требует проверки; известный legacy evidence используется только как резерв. Название workflow и комментарии gradle.properties не инвалидируют UI, если сравнение подтверждает отсутствие иных изменений. Stable в актуальной beta-конфигурации требует полный набор. Android захватывает только Light. Для адаптивности предусмотрен отдельный запуск. На 02.12.2026 реестр CI содержит 82 сценария; не хардкодить число в новых тестах, проверять по реестру.

uiCapture — отдельная APK com.mok.buylist.capture, с одноразовыми фикстурами, без рабочей Supabase. Контроль Room и синхронизации в release-проверках: 5 инструментальных тестов в актуальном workflow. Для захвата используются PNG/XML/layout.json, manifest и gate. Не считать визуальную сверку автоматически пройденной по успешному gate.

### Disposable Supabase и ускорение

scripts/capture-supabase.py выбирает local/slim/full по сценариям; unknown/empty/adaptive и Stable используют full. Slim исключает вспомогательные сервисы, сохраняет Auth/RLS/REST/Realtime и проверку фикстур; при сбое выполняется fallback full. Docker prefetch параллельно, PostgreSQL-образ кэшируется по версии CLI/архитектуре/манифесту (лимит архива 1 GiB). Данные и сессии не кэшируются. Подготовка идёт параллельно SDK и Gradle, захват ждёт готовности. Не обещать ускорение без измерения cold/warm.

## Хранение кэшей и истории

scripts/cache-manager.py: целевой размер Gradle/UI/Docker кэшей 8 десятичных GB, защитный интервал 30 минут. Учитываются активные refs, существующие ветки и закрытые PR; неизвестные ключи защищены. Сохраняются свежие home/component-кэши, 2 UI APK и 1 PostgreSQL-архив на долгоживущую ветку; не удалять защищённые записи ради достижения цели.

История запусков: 30 завершённых APK runs на main и beta, 10 Pixso и 10 multi-catalog на каждую ветку, последний успех, текущие/незавершённые и обновлённые за последний час, legacy evidence run 46170249896. Неизвестные живые ветки защищены. Обычная очистка — до 20 старых записей; bulk использует последовательные DELETE с паузой, контроль статуса и остатка API-бюджета. Старые runs удаляются вместе с их логами/артефактами; GitHub Releases и коммиты не удаляются этой процедурой. При лимите остаток обрабатывается следующими проходами. Политика применяется в beta; не считать автоматически развёрнутой в main.

Публикация beta: существующий repository Actions secret RELEASE_PAT (при отсутствии используется BUYLIST_RELEASE_TOKEN) — fine-grained PAT владельца репозитория, ограниченный только minemax777702/app, Contents и Workflows: Read and write. GitHub требует Workflows: write, если целевой коммит изменяет .github/workflows относительно основной ветки. Встроенный GITHUB_TOKEN не может получить это разрешение. Токен используется только в publish для выпуска и удаления старых beta-релизов; сборка, stable, работа с Actions-артефактами продолжают использовать штатный токен. Не передавать секрет в чат и не сохранять в Git. При отсутствии секрета публикация beta завершается явной ошибкой; подписанная APK остаётся в fresh-cut-release.

Beta-релизы ротируются отдельно: последние 10 опубликованных beta. Stable не удалять политикой beta. Проверять актуальный статус через Actions и Releases, а не хранить вечную ссылку на старый артефакт.

Версия APK вычисляется в scope; если UI запрошен, build и ui-handoff выполняются параллельно. Обычная beta может публиковаться после успешного build без ui-handoff. Запрошенный аудит должен пройти, а stable требует полного UI независимо от параметров. В логе UI выводится отметка каждого захваченного сценария. Полный stable gate и Light-контракт сохранены.

02.12.2026: все зарегистрированные сценарии beta классифицируются local/slim, неизвестные — full. Registry pull: максимум два параллельных загрузчика, до трёх попыток каждого образа, повтор запуска той же конфигурации перед fallback full. Пустое UI-доказательство после подтверждённого сбоя до запуска эмулятора не вытесняет прежние доказательства; проверка изменений и предков остаётся обязательной.
