# Список покупок

Android-приложение для личных и общих списков покупок, единого каталога товаров, магазинов, цен, чеков, архива и статистики. Интерфейс на русском языке.

- Рабочая ветка — beta; стабильная — main.
- [Beta-релизы](https://github.com/minemax777702/app/releases?q=beta&expanded=true) · [Stable](https://github.com/minemax777702/app/releases/latest) · [CI](https://github.com/minemax777702/app/actions).
- [Рабочий дизайн Pixso](https://pixso.net/app/design/4T8MYI6qqkQjlqe3MKJY7Q?icon_type=1).
- Kotlin, Jetpack Compose, Room, Supabase; Android API 29+, compile/target SDK 37, JDK 25. Версии зависимостей берутся из gradle/libs.versions.toml и app/build.gradle.kts.

## Документация

| Документ | Назначение |
|---|---|
| [AGENTS.md](AGENTS.md) | Единые правила разработки для всех агентов |
| [CLAUDE.md](CLAUDE.md) | Входная точка Claude без дублирования правил |
| [Продукт](docs/PRODUCT.md) | Актуальные требования и пользовательские сценарии |
| [Архитектура](docs/ARCHITECTURE.md) | Модель данных, каталог, облако, синхронизация, безопасность |
| [Разработка](docs/DEVELOPMENT.md) | Сборка, подпись, CI, кэш и история запусков |
| [Приёмка](docs/ACCEPTANCE.md) | Проверяемое состояние, ограничения, незавершённые задачи |
| [Pixso](design/PIXSO_SYNC.md) | Визуальный контракт, компоненты, синхронизация |
| [Passkeys](docs/passkeys/SETUP.md) | Настройка домена и Auth для подписанной APK |

## Начало работы

Клонировать beta, настроить JDK 25 и Android SDK 37, прочитать AGENTS.md. Для подписанной сборки нужен существующий ключ приложения, не debug-ключ. Команды и параметры — в docs/DEVELOPMENT.md.

Исторические ТЗ, журналы, аудит и предыдущая документация доступны в [снимке Git до объединения документации](https://github.com/minemax777702/app/tree/44329f8865c8ebe8a76b4b35d570b013216e96e6). Их не использовать как описание текущей реализации без сверки с кодом. Новые параллельные журналы и копии документации не создавать.
