package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ReceiptApiSettingsSheet(configured: Boolean, onDismiss: () -> Unit, onOpenService: () -> Unit,
    onSave: suspend (String) -> Unit, onRemove: suspend () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    AppSheet(onDismissRequest = { if (!busy) onDismiss() }, required = busy, containerColor = p.sheet,
        hasUnsavedChanges = token.isNotBlank(),
        title = { SheetHeader("API проверки чека") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (configured) "API настроен для всех пользователей." else "Укажите общий API-токен ProverkaCheka. Он хранится на сервере и доступен только сервису проверки чеков.",
                    color = p.textSecondary, fontSize = 13.sp)
                FreshCutSecondaryButton("Открыть сервис", onOpenService, enabled = !busy)
                SheetTextField(token, { token = it.take(1024); error = false }, if (configured) "Новый API-токен" else "API-токен",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = PasswordVisualTransformation(), isError = error)
                SheetFormError(if (error) "Не удалось изменить настройки" else null)
                if (configured) FreshCutSecondaryButton("Удалить токен", {
                    scope.launch {
                        busy = true
                        try { onRemove(); onDismiss() }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = true }
                        finally { busy = false }
                    }
                }, enabled = !busy)
            }
        },
        confirmButton = {
            SheetSaveAction(valid = token.isNotBlank(), busy = busy, onSave = {
                busy = true
                error = false
                scope.launch {
                    try { onSave(token); token = ""; onDismiss() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = true }
                    finally { busy = false }
                }
            })
        })
}
