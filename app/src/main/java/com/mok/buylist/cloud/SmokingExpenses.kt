package com.mok.buylist.cloud

import kotlinx.serialization.json.*
import java.time.LocalDate

internal data class SmokingTracking(val userId: String, val enabled: Boolean, val active: Boolean, val hasHistory: Boolean)
internal data class SmokingAccess(val account: String, val administrator: Boolean, val users: List<SmokingTracking>) {
    fun forPerson(person: CloudPerson?): SmokingAccess? =
        takeIf { person?.let { it.id == account && it.active && it.admin == administrator } == true }

    val canAdd: Boolean get() = users.any { it.active && it.enabled && (administrator || it.userId == account) }
    val showStatistics: Boolean get() = users.any { (administrator || it.userId == account) && (it.enabled || it.hasHistory) }
}

internal data class SmokingExpense(val id: String, val userId: String, val date: LocalDate, val amountKopecks: Long, val revision: Long = 0L)
internal data class SmokingExpensePage(val totalKopecks: Long, val count: Long,
    val entries: List<SmokingExpense>, val hasMore: Boolean)

internal fun decodeSmokingAccess(uid: String, admin: Boolean, raw: String): SmokingAccess =
    SmokingAccess(uid, admin, Json.parseToJsonElement(raw).jsonArray.map { element ->
        val row = element.jsonObject
        SmokingTracking(row.getValue("user_id").jsonPrimitive.content,
            row.getValue("enabled").jsonPrimitive.boolean, row.getValue("active").jsonPrimitive.boolean,
            row.getValue("has_history").jsonPrimitive.boolean)
    }.filter { admin || it.userId == uid })

internal fun decodeSmokingExpensePage(raw: String): SmokingExpensePage {
    val result = Json.parseToJsonElement(raw).jsonObject
    return SmokingExpensePage(result.getValue("total_kopecks").jsonPrimitive.long,
        result.getValue("count").jsonPrimitive.long,
        result.getValue("entries").jsonArray.map { element ->
            val row = element.jsonObject
            SmokingExpense(row.getValue("id").jsonPrimitive.content, row.getValue("user_id").jsonPrimitive.content,
                LocalDate.parse(row.getValue("expense_date").jsonPrimitive.content),
                row.getValue("amount_kopecks").jsonPrimitive.long, row["revision"]?.jsonPrimitive?.longOrNull ?: 0L)
        }, result.getValue("has_more").jsonPrimitive.boolean)
}
