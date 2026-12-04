package com.mok.buylist.cloud

import kotlinx.serialization.json.*

internal data class CatalogFamilyState(
    val revision: Long = -1L,
    val groups: Map<String, Set<String>> = emptyMap(),
    val excluded: Set<String> = emptySet(),
    val titles: Map<String, String> = emptyMap(),
    val rejected: Set<Set<String>> = emptySet(),
    val personalRejected: Set<Set<String>> = emptySet(),
    val canUndo: Boolean = false,
    val covers: Map<String, String> = emptyMap(),
    val variantTitles: Map<String, String> = emptyMap(),
) {
    fun withPending(pending: List<Set<String>>): CatalogFamilyState {
        var result = groups
        for (members in pending) {
            if (members.size < 2 || members.any(excluded::contains)) continue
            val overlapping = result.filterValues { it.any(members::contains) }
            val combined = members + overlapping.values.flatten()
            if (combined.size > 100 || rejected.any { combined.containsAll(it) }) continue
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
    val pendingRejections: List<Set<String>> = emptyList(),
) {
    val visible = (server ?: CatalogFamilyState()).let { saved ->
        saved.copy(personalRejected = saved.personalRejected + pendingRejections).withPending(pending)
    }
}

internal fun decodeCatalogFamilies(json: JsonObject): CatalogFamilyState = CatalogFamilyState(
    revision = json.getValue("revision").jsonPrimitive.long,
    groups = json.getValue("groups").jsonObject.mapValues { (_, value) ->
        value.jsonArray.map { it.jsonPrimitive.content }.toSet()
    },
    excluded = json.getValue("excluded").jsonArray.map { it.jsonPrimitive.content }.toSet(),
    titles = (json["titles"] as? JsonObject).orEmpty().mapValues { (_, value) -> value.jsonPrimitive.content },
    rejected = (json["rejected"] as? JsonArray).orEmpty().map { row -> row.jsonArray.map { it.jsonPrimitive.content }.toSet() }.toSet(),
    personalRejected = (json["personal_rejected"] as? JsonArray).orEmpty().map { row -> row.jsonArray.map { it.jsonPrimitive.content }.toSet() }.toSet(),
    canUndo = json["can_undo"]?.jsonPrimitive?.booleanOrNull == true,
    covers = (json["covers"] as? JsonObject).orEmpty().mapValues { (_, value) -> value.jsonPrimitive.content },
    variantTitles = (json["variant_titles"] as? JsonObject).orEmpty().mapValues { (_, value) -> value.jsonPrimitive.content },
)

internal fun encodeCatalogFamilies(state: CatalogFamilyState): String = buildJsonObject {
    put("revision", state.revision)
    put("groups", buildJsonObject {
        state.groups.forEach { (key, members) -> put(key, JsonArray(members.sorted().map(::JsonPrimitive))) }
    })
    put("excluded", JsonArray(state.excluded.sorted().map(::JsonPrimitive)))
    put("titles", JsonObject(state.titles.mapValues { JsonPrimitive(it.value) }))
    put("rejected", JsonArray(state.rejected.map { JsonArray(it.sorted().map(::JsonPrimitive)) }))
    put("personal_rejected", JsonArray(state.personalRejected.map { JsonArray(it.sorted().map(::JsonPrimitive)) }))
    put("can_undo", state.canUndo)
    put("covers", JsonObject(state.covers.mapValues { JsonPrimitive(it.value) }))
    put("variant_titles", JsonObject(state.variantTitles.mapValues { JsonPrimitive(it.value) }))
}.toString()

internal fun encodePendingFamilies(pending: List<Set<String>>): String =
    JsonArray(pending.map { members -> JsonArray(members.sorted().map(::JsonPrimitive)) }).toString()

internal fun decodePendingFamilies(raw: String): List<Set<String>> =
    Json.parseToJsonElement(raw).jsonArray.map { row -> row.jsonArray.map { it.jsonPrimitive.content }.toSet() }
        .filter { it.size in 2..100 }.distinct()

/** Old device-wide groups are considered once, without reapplying local admin
 * exclusions. Missing products remain in the legacy store until available.
 * A server exclusion or a previous acknowledgement always wins. */
internal data class LegacyFamilyImport(val pending: List<Set<String>>, val processed: Set<String>)

internal fun planLegacyFamilyImport(
    groups: Map<String, Set<String>>,
    available: Set<String>,
    localExcluded: Set<String>,
    server: CatalogFamilyState,
    pending: List<Set<String>>,
    processed: Set<String>,
): LegacyFamilyImport {
    val next = pending.toMutableList()
    val done = processed.toMutableSet()
    for ((key, members) in groups.toSortedMap()) {
        val fingerprint = catalogPayloadDigest(key + "|" + members.sorted().joinToString("|"))
        if (fingerprint in done) continue
        if (members.size !in 2..100 || members.any { it in server.excluded || it in localExcluded } ||
            server.groups.values.any { it.containsAll(members) } || next.any { it.containsAll(members) }) {
            done += fingerprint
            continue
        }
        if (!available.containsAll(members) || next.size >= 100) continue
        next += members
        done += fingerprint
    }
    return LegacyFamilyImport(next, done)
}
