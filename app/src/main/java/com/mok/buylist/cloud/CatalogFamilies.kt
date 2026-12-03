package com.mok.buylist.cloud

import kotlinx.serialization.json.*

internal data class CatalogFamilyState(
    val revision: Long = -1L,
    val groups: Map<String, Set<String>> = emptyMap(),
    val excluded: Set<String> = emptySet(),
) {
    fun withPending(pending: List<Set<String>>): CatalogFamilyState {
        var result = groups
        for (members in pending) {
            if (members.size < 2 || members.any(excluded::contains)) continue
            val overlapping = result.filterValues { it.any(members::contains) }
            val groupKey = overlapping.keys.minOrNull() ?: ("pending:" + catalogPayloadDigest(members.sorted().joinToString("|")))
            result = result.filterKeys { it !in overlapping } +
                (groupKey to (members + overlapping.values.flatten()))
        }
        return copy(groups = result)
    }
}

internal data class CatalogFamilyAccountState(
    val account: String,
    val server: CatalogFamilyState?,
    val pending: List<Set<String>>,
    val issue: String? = null,
) {
    val visible = (server ?: CatalogFamilyState()).withPending(pending)
}

internal fun decodeCatalogFamilies(json: JsonObject): CatalogFamilyState = CatalogFamilyState(
    revision = json.getValue("revision").jsonPrimitive.long,
    groups = json.getValue("groups").jsonObject.mapValues { (_, value) ->
        value.jsonArray.map { it.jsonPrimitive.content }.toSet()
    },
    excluded = json.getValue("excluded").jsonArray.map { it.jsonPrimitive.content }.toSet(),
)

internal fun encodeCatalogFamilies(state: CatalogFamilyState): String = buildJsonObject {
    put("revision", state.revision)
    put("groups", buildJsonObject {
        state.groups.forEach { (key, members) -> put(key, JsonArray(members.sorted().map(::JsonPrimitive))) }
    })
    put("excluded", JsonArray(state.excluded.sorted().map(::JsonPrimitive)))
}.toString()

internal fun encodePendingFamilies(pending: List<Set<String>>): String =
    JsonArray(pending.map { members -> JsonArray(members.sorted().map(::JsonPrimitive)) }).toString()

internal fun decodePendingFamilies(raw: String): List<Set<String>> =
    Json.parseToJsonElement(raw).jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.content }.toSet() }
        .filter { it.size in 2..100 }.distinct()
