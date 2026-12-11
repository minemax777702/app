package com.mok.buylist.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Local request binding only. The server still validates signature,
 * expiry, session revocation and RLS; these claims never grant permissions.
 */
internal fun tokenBelongsToAccount(token: String, account: String): Boolean {
    if (account.isBlank()) return false
    return runCatching {
        val parts = token.split('.')
        require(parts.size == 3 && parts[1].length <= 64_000)
        val claims = String(java.util.Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
        Json.parseToJsonElement(claims).jsonObject["sub"]?.jsonPrimitive?.contentOrNull == account
    }.getOrDefault(false)
}
