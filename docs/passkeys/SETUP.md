# Passkeys на Android

Клиент CloudPasskeys.kt использует Supabase Auth и Android Credential Manager. Обычный вход остаётся доступен; ключи и пароль не хранятся приложением в открытом виде. Вход должен использовать выданную сервером сессию существующего аккаунта, не создавать новую личность.

## Настройка

1. Выбрать постоянный HTTPS-домен под контролем проекта как RP ID. Не менять RP ID после регистрации ключей.
2. Разместить [assetlinks.json](assetlinks.json) по https://YOUR-RP-DOMAIN/.well-known/assetlinks.json с HTTP 200 и application/json без редиректа. Перед размещением сверить package com.mok.buylist и отпечаток с фактическим CI Release сертификатом.
3. В Supabase Auth включить passkeys, задать имя и RP ID, разрешить только требуемые origins. Native origin из прежней настройки: android:apk-key-hash:iEhkYQYhzcOKvf1hqxc3-GaWUtvx_RlRmhKQQHl67a8. Проверить его соответствие текущему сертификату. Если hosted Auth не принимает native origin, не ослаблять проверки.
4. На подписанной APK зарегистрировать ключ после обычного входа, выйти и войти, проверить второй телефон и отзыв сессии. Не включать принудительную блокировку, оставлять fallback обычного входа.

Фактические настройки Auth, домена и реальные тесты passkeys не подтверждены в ходе актуализации документации. Сверять действующие требования с [Supabase](https://supabase.com/docs/guides/auth/passkeys) и [Android](https://developer.android.com/identity/credential-manager/prerequisites). Не сохранять приватные ключи или JWT в Git.
