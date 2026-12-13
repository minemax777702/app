package com.mok.buylist.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Только отсутствие сигнатуры RPC позволяет перейти на старый контракт.
 * Ошибка доступа, шлюза или неизвестный ответ не разрешают legacy-запись.
 */
internal class SessionRpcException(val status: Int, private val code: String? = null) :
    IllegalStateException("Session request failed: $status") {
    val missingRpc: Boolean get() = status == 404 && code == "PGRST202"
}

internal fun postgrestErrorCode(body: String): String? =
    runCatching { Json.parseToJsonElement(body).jsonObject["code"]?.jsonPrimitive?.contentOrNull }.getOrNull()

/** В URL попадают только проверенный идентификатор списка и ревизия CAS. */
