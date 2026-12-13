package com.mok.buylist.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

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
internal fun legacyListPath(listId: String, expectedRevision: Long? = null): String {
    val id = UUID.fromString(listId).toString()
    require(id.equals(listId, ignoreCase = true)) { "Invalid list identity" }
    require(expectedRevision == null || expectedRevision in 0L until Long.MAX_VALUE) { "Invalid list revision" }
    val selection = if (expectedRevision == null) "revision,payload" else "revision"
    val revision = expectedRevision?.let { "&revision=eq.$it" }.orEmpty()
    return "/rest/v1/list_states?select=$selection&list_id=eq.$id$revision"
}
