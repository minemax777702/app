package com.mok.buylist.cloud

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.mok.buylist.BuildConfig
import com.mok.buylist.data.AppDatabase
import com.mok.buylist.data.LentaCatalog
import com.mok.buylist.data.LentaAddressSettings
import com.mok.buylist.data.LentaAddressVersion
import com.mok.buylist.data.ShoppingRepository
import com.mok.buylist.data.OutletPriceObservation
import com.mok.buylist.data.confirmedOutletPrices
import com.mok.buylist.data.observationKey
import com.mok.buylist.data.UserProfile
import com.mok.buylist.sync.Snapshot
import com.mok.buylist.sync.MutationClock
import com.mok.buylist.sync.SyncCodec
import com.mok.buylist.sync.SyncMerge
import com.mok.buylist.sync.SharedCatalog
import com.mok.buylist.sync.ListWireKey
import com.mok.buylist.sync.ListWireChange
import com.mok.buylist.sync.ListWireManifest
import com.mok.buylist.widget.ShoppingWidget
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.FlowType
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.result.PostgrestResult
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.PostgresAction
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.postgresChangeFlow
import io.github.jan.supabase.realtime.realtime
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

internal data class CloudPerson(val id: String, val name: String, val admin: Boolean, val active: Boolean)
internal data class CloudGroup(val id: String, val name: String, val owner: String)
internal data class CloudList(val id: String, val name: String, val owner: String?, val group: String?, val revision: Long, val membersVisibility: String = "all_members", val isPrimary: Boolean = false)
internal data class CloudMember(val group: String, val user: String)
internal data class CreatedCloudPerson(val id: String, val confirmationSent: Boolean)
internal data class CloudDirectory(
    val me: CloudPerson? = null, val people: List<CloudPerson> = emptyList(),
    val groups: List<CloudGroup> = emptyList(), val lists: List<CloudList> = emptyList(),
    val members: List<CloudMember> = emptyList(),
) {
    fun manages(group: CloudGroup) = me?.let { it.active && (it.id == group.owner || it.admin) } == true
    fun participates(group: CloudGroup) = me?.let { person -> person.active && (group.owner == person.id || members.any { it.group == group.id && it.user == person.id }) } == true
    fun canEditMemberVisibility(groupId: String?) = groupId != null && groups.any { it.id == groupId && manages(it) }
    fun visibleMembers(group: CloudGroup, list: CloudList? = null): List<CloudPerson> {
        val current = me ?: return emptyList()
        val all = manages(group) || if (list != null) list.membersVisibility == "all_members"
            else lists.filter { it.group == group.id }.all { it.membersVisibility == "all_members" }
        return people.filter { user ->
            (user.id == group.owner || members.any { it.group == group.id && it.user == user.id }) &&
                (all || user.id == group.owner || user.id == current.id)
        }.sortedWith(compareByDescending<CloudPerson> { it.id == group.owner }
            .thenByDescending { it.id == current.id }.thenBy { it.name })
    }
    fun canOpen(list: CloudList) = me?.let { person ->
        person.active && (list.owner == person.id || groups.any { it.id == list.group && participates(it) })
    } == true
    fun manages(list: CloudList) = (me?.let { it.active && it.admin } == true) || canOpen(list)
    fun canRemove(list: CloudList) = !list.isPrimary && manages(list)
    val accessibleLists get() = lists.filter(::canOpen)
}
internal data class CloudWorkspace(val namespace: String, val userId: String, val listId: String,
    val db: AppDatabase, val profile: UserProfile, val repository: ShoppingRepository, val catalog: LentaCatalog,
    val job: Job) {
    // Доступ только под refreshMutex: подтверждение и проверка Room не гоняются.
    val syncObservation = CloudSyncObservation()
    // Used only by the list synchronization path. This checkpoint is an
    // optimization, never a substitute for the durable account transaction.
    var capturedCatalog: Pair<Snapshot, Snapshot>? = null
    // A previously displayed workspace can still have cancelling UI operations.
    // Never compact its catalog in this process.
    @Volatile var wasPublished = false
    // Access only under refreshMutex. A rejected historical quote must not
    // permanently occupy the first page of the durable pending queue.
    var outletPendingOffset: Int = 0
}

// PostgREST returns a JSON array even for one row. Avoid generic KType/reflection
// resolution in the mobile release: all values already have a concrete JSON type.
private fun PostgrestResult.rows(): List<JsonObject> =
    Json.parseToJsonElement(data).jsonArray.map { it.jsonObject }

private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
private fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.booleanOrNull == true
private fun JsonObject.person() = CloudPerson(string("id")!!, string("display_name")!!, string("role") == "admin", flag("active"))
private fun JsonObject.group() = CloudGroup(string("id")!!, string("name")!!, string("owner_id")!!)
private fun JsonObject.list() = CloudList(string("id")!!, string("name")!!, string("owner_id"), string("group_id"), getValue("revision").jsonPrimitive.long, string("members_visibility") ?: "all_members", flag("is_primary"))

/** Only complete, validated server ledgers may replace the offline copy. */
internal class CatalogRedirectLedgerCache(private val preferences: android.content.SharedPreferences) {
    private fun key(account: String): String {
        require(account.isNotBlank())
        return "catalog_redirect_ledger:$account"
    }

    private fun decode(payload: String): List<com.mok.buylist.sync.SyncTomb> =
        Json.parseToJsonElement(payload).jsonArray.map { element ->
            val row = element.jsonObject
            com.mok.buylist.data.catalogRedirect(
                requireNotNull(row.string("source_key")),
                requireNotNull(row.string("target_key")),
                row.getValue("at_ms").jsonPrimitive.long,
            )
        }

    fun read(account: String): List<com.mok.buylist.sync.SyncTomb> =
        preferences.getString(key(account), null)?.let(::decode).orEmpty()

    fun replace(account: String, payload: String): List<com.mok.buylist.sync.SyncTomb> {
        val redirects = decode(payload)
        check(preferences.edit().putString(key(account), payload).commit())
        return redirects
    }
}

/** Auth owns the persisted session. Room is a separate offline cache for each account/list. */
@OptIn(FlowPreview::class)
internal class SupabaseCloud(private val context: Context, parentScope: CoroutineScope,
    private val lentaSettings: LentaAddressSettings) {
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.Default +
        CoroutineExceptionHandler { _, error -> reportFailure("worker", error) })
    val configured = (BuildConfig.SUPABASE_URL.startsWith("https://") || (BuildConfig.UI_CAPTURE && BuildConfig.SUPABASE_URL == "http://10.0.2.2:54321")) && BuildConfig.SUPABASE_KEY.isNotBlank()
    private val client = if (configured) createSupabaseClient(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY) {
        httpEngine = OkHttp.create {
            config {
                connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                writeTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                callTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
        install(Auth) {
            flowType = FlowType.PKCE
            scheme = "com.mok.buylist"
            host = "auth-confirm"
            // Keep the persisted session stable across Activity/background transitions.
            enableLifecycleCallbacks = false
        }
        install(Postgrest)
        install(Realtime)
    } else null
    private fun api() = checkNotNull(client) { "Облако не настроено" }
    private val prefs = context.getSharedPreferences("buylist_supabase", Context.MODE_PRIVATE)
    private val mutex = Mutex() // local cache and pending mutations; no network calls under this lock
    private val refreshMutex = Mutex()
    private val catalogReadMutex = Mutex()
    private val catalogRedirectReadMutex = Mutex()
    private val catalogRedirectCache = CatalogRedirectLedgerCache(prefs)
    private val accountCatalog = com.mok.buylist.data.AccountCatalogStore(context)

    internal suspend fun importCatalogNormalization(uid: String, jobs: List<com.mok.buylist.data.NormalizationJob>) {
        check(authenticated(uid))
        accountCatalog.importNormalization(uid, jobs)
    }

    internal suspend fun claimCatalogNormalization(uid: String,
        candidates: List<com.mok.buylist.data.NormalizationCandidate>, now: Long): String? {
        if (!authenticated(uid)) return null
        val claimed = accountCatalog.claimNormalization(uid, candidates, now)
        return claimed.takeIf { authenticated(uid) }
    }

    internal suspend fun completeCatalogNormalization(uid: String, key: String, now: Long) {
        if (authenticated(uid)) accountCatalog.completeNormalization(uid, key, now)
    }
    private val _expenseConfig = MutableStateFlow<ExpenseConfig?>(null)
    internal val expenseConfig = _expenseConfig.asStateFlow()
    private val expenseJournal = ExpenseOfflineJournal(context)
    private val _expenseSyncState = MutableStateFlow<ExpenseSyncState?>(null)
    internal val expenseSyncState = _expenseSyncState.asStateFlow()

    private fun publishExpenseState(person: CloudPerson, state: ExpenseLocalState) {
        if (authenticated(person.id) && directory.value.me?.let {
                it.id == person.id && it.admin == person.admin && it.active
            } == true) _expenseSyncState.value = state.status(person.id)
    }

    private suspend fun writeExpenseState(person: CloudPerson, state: ExpenseLocalState) {
        expenseJournal.write(person.id, state)
        publishExpenseState(person, state)
    }

    private suspend fun readCachedExpenseConfig(person: CloudPerson) {
        checkExpensePerson(person)
        val state = expenseJournal.read(person.id)
        checkExpensePerson(person)
        val config = state.config?.takeIf { state.admin == person.admin }?.let {
            decodeExpenseConfig(person.id, person.admin, it.toString())
        }
        _expenseConfig.value = config
        publishExpenseState(person, state)
    }

    /** Do not rebase a conflicting edit onto a different server revision.
     * Failed requests remain on disk; transport retries use the exact same UUID
     * and expected revision. Administrative changes always remain online-only. */
    private suspend fun sendExpenseMutation(person: CloudPerson, mutation: ExpenseMutation): Boolean =
        sessionRpc(if (mutation.deleted) "delete_expense" else "save_expense", mutation.args(),
            expectedAccount = person.id).trim().toBooleanStrict()

    private suspend fun flushExpenseMutations(person: CloudPerson) {
        var state = expenseJournal.read(person.id)
        for (mutation in state.mutations.filter { it.blocked == null }) {
            checkExpensePerson(person)
            val accepted = try { sendExpenseMutation(person, mutation) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e.expenseRetryable() || e is SessionRpcException && e.status == 401) break
                if (e !is SessionRpcException || e.status !in setOf(400, 403, 404, 409, 422)) throw e
                state = state.block(mutation, "Сервер отклонил изменение: ${e.status}")
                writeExpenseState(person, state)
                continue
            }
            checkExpensePerson(person)
            state = if (accepted) state.acknowledge(mutation)
                else state.block(mutation, "Запись изменена на другом устройстве")
            writeExpenseState(person, state)
        }
        publishExpenseState(person, state)
    }

    private suspend fun queueOwnExpense(person: CloudPerson, mutation: ExpenseMutation) {
        checkExpensePerson(person)
        var state = expenseJournal.read(person.id)
        state = state.enqueue(mutation)
        // Persist before the request, including the case of a lost response.
        writeExpenseState(person, state)
        val accepted = try { sendExpenseMutation(person, mutation) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e.expenseRetryable()) return
            if (e is SessionRpcException && e.status in setOf(400, 403, 404, 409, 422)) {
                state = state.block(mutation, "Сервер отклонил изменение: ${e.status}")
                writeExpenseState(person, state)
            }
            throw e
        }
        checkExpensePerson(person)
        state = if (accepted) state.acknowledge(mutation)
            else state.block(mutation, "Запись изменена на другом устройстве")
        writeExpenseState(person, state)
        check(accepted) { "Запись изменилась. Обновите журнал." }
    }

    internal suspend fun exportExpenseBackup(expectedAccount: String): ByteArray {
        val me = expensePerson()
        check(me.id == expectedAccount) { "Аккаунт изменился" }
        return refreshMutex.withLock {
            checkExpensePerson(me)
            var state = expenseJournal.read(me.id)
            val config = _expenseConfig.value?.forPerson(me) ?: error("Категории расходов недоступны")
            val categories = config.visibleCategories.filter { category ->
                category.users.any { it.userId == me.id && (it.enabled || it.hasHistory) }
            }
            val today = java.time.LocalDate.now()
            for (category in categories) {
                val fresh = try { cacheOwnExpenseCategory(me, category.id, today) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (!e.expenseRetryable()) throw e
                    null
                }
                checkExpensePerson(me)
                if (fresh != null) state = state.copy(categories = state.categories + (category.id to fresh))
                else check(category.id in state.categories) { "Нет полного снимка категории: ${category.name}" }
            }
            writeExpenseState(me, state)
            checkExpensePerson(me)
            encodeExpenseBackup(me.id, state)
        }
    }

    internal suspend fun importExpenseBackup(expectedAccount: String, bytes: ByteArray): ExpenseRestoreResult {
        val me = expensePerson()
        check(me.id == expectedAccount) { "Аккаунт изменился" }
        val backup = withContext(Dispatchers.Default) { decodeExpenseBackup(me.id, bytes) }
        val result = refreshMutex.withLock {
            checkExpensePerson(me)
            val config = _expenseConfig.value?.forPerson(me) ?: error("Категории расходов недоступны")
            val allowed = config.categories.filter { category ->
                category.users.any { it.userId == me.id && (it.enabled || it.hasHistory) }
            }.mapTo(hashSetOf()) { it.id }
            val restored = restoreExpenseBackup(expenseJournal.read(me.id), backup, allowed)
            writeExpenseState(me, restored.state)
            checkExpensePerson(me)
            restored
        }
        signal()
        return result
    }

    internal suspend fun discardBlockedExpenseChanges() {
        val me = expensePerson()
        refreshMutex.withLock {
            checkExpensePerson(me)
            val state = expenseJournal.read(me.id)
            writeExpenseState(me, state.copy(mutations = state.mutations.filter { it.blocked == null }))
        }
    }

    private suspend fun syncExpenseConfig(uid: String) {
        val me = directory.value.me?.takeIf { it.id == uid && it.active } ?: return
        val raw = try { sessionRpc("read_expense_config", expectedAccount = uid) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (authenticated(uid) && e.expenseRetryable()) {
                try { readCachedExpenseConfig(me) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { _expenseConfig.value = null }
            } else if (account == uid) {
                _expenseConfig.value = null
            }
            return
        }
        checkExpensePerson(me)
        val config = decodeExpenseConfig(uid, me.admin, raw)
        _expenseConfig.value = config
        try {
            val state = expenseJournal.read(uid)
            writeExpenseState(me, state.copy(config = privateExpenseConfig(raw, uid), admin = me.admin))
            flushExpenseMutations(me)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { reportFailure("expense journal", e) }
    }

    private fun expensePerson(): CloudPerson = requireNotNull(directory.value.me).also {
        check(it.active && authenticated(it.id))
    }
    private fun checkExpensePerson(person: CloudPerson) {
        check(authenticated(person.id) && directory.value.me?.let { it.id == person.id && it.admin == person.admin && it.active } == true)
    }
    internal suspend fun refreshExpenseConfig() {
        val me = expensePerson()
        refreshMutex.withLock { checkExpensePerson(me); syncExpenseConfig(me.id) }
    }
    internal suspend fun setExpenseAccess(category: String, target: String, enabled: Boolean) {
        val uid = requireCatalogAdmin()
        refreshMutex.withLock {
            check(requireCatalogAdmin() == uid)
            check(sessionRpc("set_expense_access", buildJsonObject {
                put("category", category); put("target", target); put("tracking_enabled", enabled)
            }, expectedAccount = uid).trim().toBooleanStrict())
            check(requireCatalogAdmin() == uid)
            syncExpenseConfig(uid)
        }
        signal()
    }
    internal suspend fun createExpenseCategory(name: String, fields: List<ExpenseField>, quantityKey: String?) {
        val uid = requireCatalogAdmin()
        refreshMutex.withLock {
            check(requireCatalogAdmin() == uid)
            sessionRpc("create_expense_category", buildJsonObject {
                put("title", name); put("definitions", JsonArray(fields.map { it.json() }))
                put("quantity_key", quantityKey?.let(::JsonPrimitive) ?: JsonNull)
            }, expectedAccount = uid)
            check(requireCatalogAdmin() == uid)
            syncExpenseConfig(uid)
        }
        signal()
    }
    internal suspend fun addExpenseDirectory(category: String, field: String, name: String, detail: String): ExpenseDirectoryEntry {
        val me = expensePerson()
        return refreshMutex.withLock {
            checkExpensePerson(me)
            val id = Json.parseToJsonElement(sessionRpc("add_expense_directory", buildJsonObject {
                put("category", category); put("field_key", field); put("title", name); put("description", detail)
            }, expectedAccount = me.id)).jsonPrimitive.content
            checkExpensePerson(me)
            syncExpenseConfig(me.id)
            _expenseConfig.value?.categories?.firstOrNull { it.id == category }?.directory?.firstOrNull { it.id == id }
                ?: ExpenseDirectoryEntry(id, field, name, detail)
        }
    }
    internal suspend fun manageExpenseDirectory(category: String, row: ExpenseDirectoryEntry, name: String, detail: String, active: Boolean) {
        val uid = requireCatalogAdmin()
        refreshMutex.withLock {
            check(requireCatalogAdmin() == uid)
            check(sessionRpc("manage_expense_directory", buildJsonObject {
                put("category", category); put("entry_id", row.id); put("title", name)
                put("description", detail); put("available", active)
            }, expectedAccount = uid).trim().toBooleanStrict())
            check(requireCatalogAdmin() == uid)
            syncExpenseConfig(uid)
        }
        signal()
    }
    internal suspend fun saveExpense(category: String, entryId: String, target: String, date: java.time.LocalDate,
        amount: Long, attributes: Map<String, String>, original: LedgerExpense?) {
        val me = expensePerson()
        check(me.admin || target == me.id && (original == null || original.userId == me.id))
        require(amount in 1L..100_000_000L && !date.isBefore(java.time.LocalDate.of(1900,1,1)) &&
            !date.isAfter(java.time.LocalDate.now()))
        require(original == null || original.id == entryId) { "Запись расхода изменилась" }
        require(original == null || original.revision >= 0)
        refreshMutex.withLock {
            checkExpensePerson(me)
            if (target == me.id && (original == null || original.userId == me.id)) {
                val definition = _expenseConfig.value?.forPerson(me)?.categories?.firstOrNull { it.id == category }
                    ?: error("Категория расходов недоступна")
                if (original == null) check(me.id in definition.writableUsers(me.id, me.admin)) { "Учёт отключён" }
                require(attributes.keys.all { key -> definition.fields.any { it.key == key } })
                require(definition.fields.all { field ->
                    val value = attributes[field.key].orEmpty()
                    if (value.isBlank()) !field.required else when (field.kind) {
                        "decimal" -> parseExpenseQuantity(value) != null
                        "choice" -> value in field.options
                        "directory" -> definition.directory.any { it.id == value && it.key == field.key &&
                            (it.active || original?.attributes?.get(field.key) == value) }
                        else -> value.length <= 200
                    }
                }) { "Проверьте поля расхода" }
                queueOwnExpense(me, ExpenseMutation(category,
                    LedgerExpense(entryId, target, date, amount, original?.revision ?: 0, attributes),
                    original?.revision))
                return@withLock
            }
            check(expenseJournal.read(me.id).mutations.none { it.row.id == entryId }) { "Дождитесь синхронизации" }
            check(sessionRpc("save_expense", buildJsonObject {
                put("category", category); put("entry_id", entryId); put("target", target)
                put("spent_on", date.toString()); put("amount", amount)
                put("values_json", JsonObject(attributes.mapValues { JsonPrimitive(it.value) }))
                put("expected_revision", original?.revision?.let(::JsonPrimitive) ?: JsonNull)
            }, expectedAccount = me.id).trim().toBooleanStrict()) { "Запись изменилась. Обновите журнал." }
            checkExpensePerson(me)
            syncExpenseConfig(me.id)
        }
        signal()
    }
    internal suspend fun deleteExpense(category: String, original: LedgerExpense) {
        val me = expensePerson()
        check(me.admin || original.userId == me.id)
        refreshMutex.withLock {
            checkExpensePerson(me)
            if (original.userId == me.id) {
                queueOwnExpense(me, ExpenseMutation(category, original, original.revision, deleted = true))
                return@withLock
            }
            check(sessionRpc("delete_expense", buildJsonObject {
                put("category", category); put("entry_id", original.id); put("expected_revision", original.revision)
            }, expectedAccount = me.id).trim().toBooleanStrict()) { "Запись изменилась. Обновите журнал." }
            checkExpensePerson(me)
            syncExpenseConfig(me.id)
        }
        signal()
    }
    private suspend fun readExpensePage(person: CloudPerson, category: String,
        from: java.time.LocalDate?, through: java.time.LocalDate, target: String?,
        filters: Map<String, String>, before: LedgerExpense?): LedgerPage {
        val page = decodeLedgerPage(sessionRpc("read_expenses", buildJsonObject {
            put("category", category); put("from_date", from?.toString()?.let(::JsonPrimitive) ?: JsonNull)
            put("through_date", through.toString()); put("filters", JsonObject(filters.mapValues { JsonPrimitive(it.value) }))
            if (target != null) put("target", target)
            if (before != null) { put("before_day", before.date.toString()); put("before_id", before.id) }
        }, expectedAccount = person.id))
        checkExpensePerson(person)
        check(person.admin || page.entries.all { it.userId == person.id })
        check(target == null || page.entries.all { it.userId == target })
        return page
    }

    /** Only complete, bounded own-account snapshots are cached. A partial
     * page is never used to invent an offline total. */
    private suspend fun cacheOwnExpenseCategory(person: CloudPerson, category: String,
        through: java.time.LocalDate): ExpenseCachedCategory? {
        val first = readExpensePage(person, category, null, through, person.id, emptyMap(), null)
        if (first.count > 2000L) return null
        val rows = first.entries.toMutableList()
        var page = first
        repeat(20) {
            if (!page.hasMore) {
                if (rows.size.toLong() != first.count || rows.map { it.id }.distinct().size != rows.size ||
                    rows.fold(0L) { total, row -> Math.addExact(total, row.amount) } != first.amount) return null
                return ExpenseCachedCategory(through, rows.toList())
            }
            val cursor = rows.lastOrNull() ?: return null
            page = readExpensePage(person, category, null, through, person.id, emptyMap(), cursor)
            if (page.count != first.count || page.amount != first.amount || page.entries.isEmpty()) return null
            rows += page.entries
        }
        return null
    }

    internal suspend fun readExpenses(category: String, from: java.time.LocalDate?, through: java.time.LocalDate,
        target: String?, filters: Map<String, String>, before: LedgerExpense? = null): LedgerPage {
        val me = expensePerson()
        check(me.admin || target == null || target == me.id)
        // Never cache or serve other users' administrative reports offline.
        if (me.admin && target != me.id) return readExpensePage(me, category, from, through, target, filters, before)
        return refreshMutex.withLock {
            checkExpensePerson(me)
            var state = expenseJournal.read(me.id)
            val definition = _expenseConfig.value?.forPerson(me)?.categories?.firstOrNull { it.id == category }
            if (definition == null) return@withLock readExpensePage(me, category, from, through, target, filters, before)
            try {
                // Capture all pages for an own-account category before using
                // the same local filter and aggregate for history or statistics.
                val full = cacheOwnExpenseCategory(me, category, maxOf(through, java.time.LocalDate.now()))
                if (full == null) return@withLock readExpensePage(me, category, from, through, target, filters, before)
                checkExpensePerson(me)
                state = state.copy(categories = state.categories + (category to full))
                writeExpenseState(me, state)
                localExpensePage(requireNotNull(state.projected(category)), from, through, filters, before,
                    definition.quantityField, offline = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (!e.expenseRetryable()) throw e
                checkExpensePerson(me)
                val rows = state.projected(category) ?: throw e
                localExpensePage(rows, from, through, filters, before, definition.quantityField, offline = true)
            }
        }
    }
    private val familyLock = Any()
    private var lastFamilyRead: Pair<String, Long>? = null
    private val _catalogFamilies = MutableStateFlow<CatalogFamilyAccountState?>(null)
    internal data class CardAuthority(val account: String, val revision: Long, val fields: Map<String, Set<String>>)
    private val _catalogCardAuthority = MutableStateFlow<CardAuthority?>(null)
    internal val catalogCardAuthority = _catalogCardAuthority.asStateFlow()

    private fun publishCardAuthority(uid: String, remote: CatalogRemote) {
        if (account != uid) return
        val current = _catalogCardAuthority.value
        if (current?.account == uid && current.revision > remote.revision) return
        _catalogCardAuthority.value = CardAuthority(uid, remote.revision, remote.cardProtection.fields)
    }

    internal suspend fun restoreCatalogCardAuthority(uid: String) {
        if (account != uid || _catalogCardAuthority.value?.account == uid) return
        loadCatalogBaseline(uid)?.let { publishCardAuthority(uid, it) }
    }
    internal val catalogFamilies = _catalogFamilies.asStateFlow()

    private fun loadFamilyState(uid: String): CatalogFamilyAccountState {
        val server = prefs.getString("catalog_families:$uid", null)?.let {
            runCatching {
                val json = Json.parseToJsonElement(it).jsonObject
                val state = decodeCatalogFamilies(json)
                // Preserve offline groups while forcing a refresh of the pre-metadata cache.
                if ("titles" !in json || "rejected" !in json || "personal_rejected" !in json || "can_undo" !in json || "covers" !in json || "variant_titles" !in json) state.copy(revision = -1L) else state
            }.getOrNull()
        }
        val pending = prefs.getString("catalog_family_pending:$uid", null)?.let {
            runCatching { decodePendingFamilies(it) }.getOrNull()
        }.orEmpty()
        val feedback = prefs.getString("catalog_family_feedback:$uid", null)?.let {
            runCatching { decodePendingFamilies(it) }.getOrNull()
        }.orEmpty()
        return CatalogFamilyAccountState(uid, server, pending, pendingRejections = feedback)
    }

    private fun publishFamilies(state: CatalogFamilyAccountState, imported: Set<String>? = null) {
        if (account != state.account) return
        val editor = prefs.edit().putString("catalog_family_pending:${state.account}", encodePendingFamilies(state.pending))
            .putString("catalog_family_feedback:${state.account}", encodePendingFamilies(state.pendingRejections))
        state.server?.let { editor.putString("catalog_families:${state.account}", encodeCatalogFamilies(it)) }
        if (imported != null) editor.putString("legacy_family_owner", state.account)
            .putStringSet("legacy_family_imported", imported)
        check(editor.commit()) { "Не удалось сохранить варианты товаров" }
        _catalogFamilies.value = state
    }

    internal fun restoreCatalogFamilies(uid: String) = synchronized(familyLock) {
        if (account == uid && _catalogFamilies.value?.account != uid)
            _catalogFamilies.value = loadFamilyState(uid)
    }

    /** A normal user may confirm a group offline. Server exclusions still win
     * when the queue is submitted after the shared product rows have synced. */
    internal fun queueCatalogFamily(members: Set<String>): String? {
        val uid = account ?: return "Войдите в аккаунт"
        if (_directory.value.me?.let { it.id == uid && it.active } != true) return "Доступ к каталогу отключён"
        if (members.size !in 2..100) return "Выберите от 2 до 100 вариантов"
        synchronized(familyLock) {
            val state = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
            if (members.any(state.visible.excluded::contains)) return "В группе есть исключённые администратором товары"
            val expanded = com.mok.buylist.ui.expandedFamilySelection(state.visible.groups, members)
            if (expanded.size > 100) return "В группе не может быть больше 100 товаров"
            if (state.visible.rejected.any { expanded.containsAll(it) }) return "Это сочетание товаров было отклонено администратором"
            if (state.visible.groups.values.any { it.containsAll(expanded) }) return null
            if (state.pending.size >= 100 && members !in state.pending) return "Дождитесь синхронизации вариантов"
            try {
                publishFamilies(state.copy(pending = (state.pending + listOf(members)).distinct(), issue = null))
            } catch (_: Exception) { return "Не удалось сохранить варианты на устройстве" }
        }
        signal()
        return null
    }

    internal fun queuePersonalFamilyRejection(members: Set<String>): String? {
        val uid = account ?: return "Войдите в аккаунт"
        if (_directory.value.me?.let { it.id == uid && it.active } != true) return "Доступ к каталогу отключён"
        if (members.size !in 2..100) return "Выберите от 2 до 100 вариантов"
        synchronized(familyLock) {
            val state = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
            if (members in state.visible.personalRejected) return null
            if (state.pendingRejections.size >= 100) return "Дождитесь синхронизации предложений"
            try {
                publishFamilies(state.copy(pendingRejections = state.pendingRejections + listOf(members), issue = null))
            } catch (_: Exception) { return "Не удалось сохранить решение" }
        }
        signal()
        return null
    }

    /** Serialize with the existing refresh lock so an in-flight confirmation
     * cannot be removed from the queue while it is being committed remotely. */
    internal suspend fun undoLatestFamilyConfirmation(): String? = refreshMutex.withLock {
        val uid = account ?: return@withLock "Войдите в аккаунт"
        if (!authenticated(uid) || _directory.value.me?.let { it.id == uid && it.active } != true)
            return@withLock "Доступ к каталогу отключён"
        val state = synchronized(familyLock) {
            _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
        }
        if (state.pending.isNotEmpty()) {
            synchronized(familyLock) {
                val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
                publishFamilies(latest.copy(pending = latest.pending.dropLast(1), issue = null))
            }
            signal()
            return@withLock null
        }
        val reply = familyRpc(uid, "undo_confirm", emptySet())
        check(authenticated(uid))
        val accepted = reply["accepted"]?.jsonPrimitive?.booleanOrNull == true
        synchronized(familyLock) {
            val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
            publishFamilies(latest.copy(server = decodeCatalogFamilies(reply), issue = null))
        }
        signal()
        if (accepted) null else "Каталог уже изменился. Отмена недоступна."
    }

    internal suspend fun resetPersonalFamilyRejections(): String? = refreshMutex.withLock {
        val uid = account ?: return@withLock "Войдите в аккаунт"
        if (!authenticated(uid)) return@withLock "Войдите в аккаунт"
        val reply = familyRpc(uid, "restore_personal", emptySet())
        check(authenticated(uid))
        if (reply["accepted"]?.jsonPrimitive?.booleanOrNull != true) return@withLock "Не удалось восстановить предложения"
        synchronized(familyLock) {
            val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
            publishFamilies(latest.copy(server = decodeCatalogFamilies(reply), pendingRejections = emptyList(), issue = null))
        }
        signal()
        null
    }

    private suspend fun familyRpc(uid: String, action: String, members: Set<String>, family: String? = null): JsonObject =
        Json.parseToJsonElement(sessionRpc("mutate_catalog_family", buildJsonObject {
            put("action", action)
            put("product_keys", JsonArray(members.sorted().map(::JsonPrimitive)))
            if (family != null) put("family_key", family)
        }, expectedAccount = uid)).jsonObject

    private suspend fun syncCatalogFamilies(uid: String) {
        if (!authenticated(uid)) return
        val current = synchronized(familyLock) {
            _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
        }
        val known = catalogMemory?.takeIf { it.first == uid }?.second
        val knownRevision = known?.revision
        val owner = prefs.getString("legacy_family_owner", null) ?: prefs.getString("guest_owner", null)
        val legacy = com.mok.buylist.ui.ProductFamilyPreferences(context)
        val oldGroups = if (owner == null || owner == uid) legacy.read() else emptyMap()
        val oldExcluded = legacy.readExcluded()
        val imported = prefs.getStringSet("legacy_family_imported", emptySet()).orEmpty().toSet()
        val available = known?.snapshot()?.let { snapshot ->
            (snapshot.products.map { "lenta:${it.id}" } +
                snapshot.customProducts.filter { !it.deleted }.map { "custom:${it.id}" }).toSet()
        }.orEmpty()
        val planned = current.server?.let { planLegacyFamilyImport(oldGroups, available, oldExcluded, it, current.pending, imported) }
        val personalFresh = lastFamilyRead?.let { (owner, at) -> owner == uid && android.os.SystemClock.elapsedRealtime() - at < 60_000L } == true
        if (current.pending.isEmpty() && current.pendingRejections.isEmpty() && personalFresh &&
            knownRevision != null && current.server?.revision == knownRevision &&
            planned?.pending == current.pending && planned?.processed == imported) return
        try {
            var server = decodeCatalogFamilies(Json.parseToJsonElement(sessionRpc("read_catalog_families", expectedAccount = uid)).jsonObject)
            check(authenticated(uid))
            val sending = synchronized(familyLock) {
                val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
                val plan = planLegacyFamilyImport(oldGroups, available, oldExcluded, server, latest.pending, imported)
                val next = latest.copy(server = server, pending = plan.pending)
                publishFamilies(next, plan.processed.takeIf { it != imported })
                next.pending
            }
            var issue: String? = null
            val feedback = synchronized(familyLock) { _catalogFamilies.value?.takeIf { it.account == uid }?.pendingRejections.orEmpty() }
            for (members in feedback) {
                check(authenticated(uid))
                val reply = familyRpc(uid, "reject_personal", members)
                server = decodeCatalogFamilies(reply)
                if (reply["accepted"]?.jsonPrimitive?.booleanOrNull != true) issue = "Некоторые варианты больше недоступны"
                synchronized(familyLock) {
                    val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
                    publishFamilies(latest.copy(server = server, pendingRejections = latest.pendingRejections - listOf(members), issue = issue))
                }
            }
            for (members in sending) {
                check(authenticated(uid))
                val reply = familyRpc(uid, "confirm", members)
                server = decodeCatalogFamilies(reply)
                if (reply["accepted"]?.jsonPrimitive?.booleanOrNull != true) {
                    issue = if (reply["reason"]?.jsonPrimitive?.contentOrNull == "excluded")
                        "Группа не сохранена: товар исключён администратором"
                    else if (reply["reason"]?.jsonPrimitive?.contentOrNull == "rejected")
                        "Группа не сохранена: сочетание было отклонено"
                    else "Группа не сохранена: некоторые товары недоступны или превышен лимит"
                }
                synchronized(familyLock) {
                    val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
                    publishFamilies(latest.copy(server = server, pending = latest.pending - listOf(members), issue = issue))
                }
            }
            synchronized(familyLock) {
                val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
                publishFamilies(latest.copy(server = server, issue = issue))
                lastFamilyRead = uid to android.os.SystemClock.elapsedRealtime()
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // Deploying a newer APK before the additive server migration must not
            // interrupt the existing price and purchase synchronization protocol.
            synchronized(familyLock) {
                val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
                if (account == uid) _catalogFamilies.value = latest.copy(issue = "Группы товаров ожидают синхронизации")
            }
        }
    }

    internal suspend fun adminMutateFamily(action: String, members: Set<String> = emptySet(), family: String? = null) {
        val uid = requireCatalogAdmin()
        require(action in setOf("exclude", "ungroup", "restore", "reject", "detach", "rename", "move", "confirm_override", "set_cover", "clear_cover", "set_variant_title", "clear_variant_title"))
        refreshMutex.withLock {
            check(requireCatalogAdmin() == uid)
            val reply = familyRpc(uid, action, members, family)
            check(reply["accepted"]?.jsonPrimitive?.booleanOrNull == true)
            check(requireCatalogAdmin() == uid)
            synchronized(familyLock) {
                val latest = _catalogFamilies.value?.takeIf { it.account == uid } ?: loadFamilyState(uid)
                publishFamilies(latest.copy(server = decodeCatalogFamilies(reply), issue = null))
            }
            signal()
        }
    }
    private var catalogMemory: Pair<String, CatalogRemote>? = null
    // Access only under refreshMutex. Account changes reset the cursor.
    private var accountOutletCursor: Pair<String, Int>? = null
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private val caches = mutableMapOf<String, CloudWorkspace>()
    private val publishedNamespaces = mutableSetOf<String>()
    private val _directory = MutableStateFlow(CloudDirectory())
    val directory = _directory.asStateFlow()
    private val _workspace = MutableStateFlow<CloudWorkspace?>(null)
    val workspace = _workspace.asStateFlow()
    private val _signedIn = MutableStateFlow(false)
    val signedIn = _signedIn.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    val status = _status.asStateFlow()
    @Volatile private var account: String? = null
    private val _pendingCount = MutableStateFlow(0)
    val pendingCount = _pendingCount.asStateFlow()
    private val _refreshing = MutableStateFlow(false)
    val refreshing = _refreshing.asStateFlow()
    private val _syncingChanges = MutableStateFlow(false)
    val syncingChanges = _syncingChanges.asStateFlow()

    private fun markSyncChanges() {
        if (_refreshing.value) _syncingChanges.value = true
    }

    private fun reportFailure(stage: String, error: Throwable) {
        // Keep exception types and stack frames for diagnosis, but never log request URLs, tokens or data.
        val frames = generateSequence(error) { it.cause }.take(8).joinToString("\n") { cause ->
            cause.javaClass.name + "\n" + cause.stackTrace.take(16).joinToString("\n")
        }
        android.util.Log.e("BuyListCloud", "$stage: $frames")
        if (stage.startsWith("realtime")) return // REST remains usable without WebSocket.
        _status.value = if (generateSequence(error) { it.cause }.take(8).any { it is java.io.IOException })
            "Нет соединения" else "Не удалось загрузить облако"
    }

    private suspend fun publishWorkspace(value: CloudWorkspace?) {
        if (value != null) {
            // All callers hold the workspace mutex. Rehydrate before exposing
            // the list to Compose or the widget, even with no connection.
            reconcileLocalCatalogs(value.userId, value)
            if (_workspace.value !== value) value.repository.exportSnapshot()
            value.wasPublished = true
            publishedNamespaces.add(value.namespace)
        }
        withContext(Dispatchers.Main.immediate) { _workspace.value = value }
    }

    init {
        if (client != null) scope.launch {
            // A previously authenticated account may open its own persisted cache immediately.
            mutex.withLock {
                prefs.getString("last_account", null)?.let { id ->
                    account = id
                    lentaSettings.selectAccount(id)
                    restoreDirectory(id)
                    _signedIn.value = _directory.value.me != null
                    if (_signedIn.value) _status.value = "Офлайн"
                }
            }
            client.auth.sessionStatus.collect { state ->
                when (state) {
                    is SessionStatus.Authenticated -> {
                        val id = client.auth.currentUserOrNull()?.id ?: return@collect
                        mutex.withLock {
                            if (account != id) {
                                resetWorkspace()
                                account = id
                                lentaSettings.selectAccount(id)
                                _directory.value = CloudDirectory()
                                restoreDirectory(id)
                            }
                            prefs.edit().putString("last_account", id).apply()
                            _signedIn.value = true
                        }
                        signal()
                    }
                    is SessionStatus.NotAuthenticated -> mutex.withLock {
                        prefs.edit().remove("last_account").apply()
                        resetWorkspace(); account = null; lentaSettings.selectAccount(null); _signedIn.value = false; _directory.value = CloudDirectory(); _status.value = null
                        updateWidget()
                    }
                    is SessionStatus.RefreshFailure -> _status.value = "Офлайн"
                    else -> Unit
                }
            }
        }
        if (client != null) {
            scope.launch {
                signedIn.collectLatest { signed ->
                    if (!signed) return@collectLatest
                    while (currentCoroutineContext().isActive) {
                        try {
                            val channel = client.channel("buylist-changes")
                            try {
                            coroutineScope {
                                listOf("profiles", "groups", "group_members", "shopping_lists", "user_lenta_settings", "shared_catalog").forEach { tableName ->
                                    val changes = channel.postgresChangeFlow<PostgresAction>(schema = "public") { table = tableName }
                                    launch { changes.collect { signal() } }
                                }
                                channel.subscribe(blockUntilSubscribed = true)
                                signal()
                                awaitCancellation()
                            }
                            } finally {
                                withContext(NonCancellable) { runCatching { client.realtime.removeChannel(channel) } }
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { reportFailure("realtime", e); delay(5000) }
                        catch (e: LinkageError) { reportFailure("realtime linkage", e); delay(15000) }
                    }
                }
            }
            scope.launch {
                while (isActive) {
                    withTimeoutOrNull(15000) { signals.receive() }
                    if (signedIn.value) {
                        refresh()
                        // События остаются в conflated-канале, но не раскручивают
                        // непрерывный цикл собственных Realtime/Room уведомлений.
                        delay(if (_status.value == null) 750L else 5000L)
                    }
                }
            }
        }
    }

    val passkeys = CloudPasskeys(
        token = { api().auth.awaitInitialization(); api().auth.currentAccessTokenOrNull() },
        user = { api().auth.currentUserOrNull()?.id },
        acceptSession = { session ->
            api().auth.awaitInitialization()
            check(api().auth.currentUserOrNull() == null) { "Account already signed in" }
            api().auth.importSession(session, autoRefresh = true)
            signal()
        },
    )

    fun signal() { signals.trySend(Unit) }
    suspend fun signIn(email: String, password: String) {
        api().auth.signInWith(Email) { this.email = email.trim(); this.password = password }
        signal()
    }
    suspend fun signUp(name: String, email: String, password: String): Boolean {
        api().auth.signUpWith(Email, redirectUrl = EMAIL_REDIRECT) {
            this.email = email.trim(); this.password = password
            data = buildJsonObject { put("display_name", name.trim().take(50)) }
        }
        return api().auth.currentUserOrNull() != null
    }
    suspend fun confirmEmail(code: String): Boolean {
        val auth = api().auth
        auth.awaitInitialization()
        if (auth.currentUserOrNull() != null) return true
        auth.exchangeCodeForSession(code)
        signal()
        return auth.currentUserOrNull() != null
    }

    companion object {
        const val EMAIL_REDIRECT = "com.mok.buylist://auth-confirm"
        const val PERSONAL_LIST_NAME = "Личный список"
    }

    private suspend fun receiptApiCall(args: JsonObject): String = withContext(Dispatchers.IO) {
        val token = api().auth.currentAccessTokenOrNull()
            ?: throw com.mok.buylist.data.ReceiptApiException("Войдите в аккаунт для получения чеков")
        val connection = java.net.URL(BuildConfig.SUPABASE_URL + "/functions/v1/receipt-api").openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 45000
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("apikey", BuildConfig.SUPABASE_KEY)
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json")
            val payload = args.toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { it.write(payload) }
            val status = connection.responseCode
            if (status !in 200..299) throw com.mok.buylist.data.ReceiptApiException(when (status) {
                401 -> "Войдите в аккаунт для получения чеков"
                403 -> "Недостаточно прав"
                409 -> "Администратор ещё не настроил API проверки чека"
                429 -> "Лимит запросов исчерпан. Повторите позже"
                else -> "Сервис проверки чеков недоступен"
            })
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (output.size() + n > 2_000_000) throw com.mok.buylist.data.ReceiptApiException("Ответ слишком большой")
                    output.write(buffer, 0, n)
                }
                output.toString("UTF-8")
            }
        } finally { connection.disconnect() }
    }

    suspend fun receiptApiConfigured(): Boolean {
        if (!configured || api().auth.currentAccessTokenOrNull() == null) return false
        return Json.parseToJsonElement(receiptApiCall(buildJsonObject { put("action", "status") })).jsonObject.flag("configured")
    }

    suspend fun setReceiptApiToken(token: String?) {
        check(directory.value.me?.let { it.admin && it.active } == true)
        receiptApiCall(buildJsonObject {
            put("action", if (token == null) "remove" else "save")
            if (token != null) put("token", token.trim())
        })
    }

    suspend fun fetchSharedReceipt(qr: com.mok.buylist.data.FiscalQr): com.mok.buylist.data.ReceiptDocument =
        com.mok.buylist.data.parseReceiptApiResponse(receiptApiCall(buildJsonObject { put("action", "fetch"); put("qr", qr.raw) }), qr)

    /** Cache only the normalized seller-to-store mapping, not fiscal data. */
    suspend fun receiptStoreAlias(seller: String): String? {
        val key = com.mok.buylist.data.receiptNameKey(seller)
        val uid = account ?: return null
        if (key.isBlank() || key.length > 200) return null
        val cacheKey = "seller_alias:$uid:$key"
        if (!authenticated(uid)) return prefs.getString(cacheKey, null)
        return try {
            val row = api().from("store_aliases").select { filter { eq("alias_key", key) } }.rows().singleOrNull()
            if (!authenticated(uid)) return null
            val storeId = row?.takeUnless { it.flag("deleted") }?.string("store_id")
            prefs.edit().putString(cacheKey, storeId).apply()
            storeId
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (account == uid) prefs.getString(cacheKey, null) else null }
    }

    /** Explicit user-confirmed mapping. A normal user never overwrites an existing mapping. */
    suspend fun rememberReceiptStoreAlias(seller: String, storeId: String): String? {
        val key = com.mok.buylist.data.receiptNameKey(seller)
        val uid = account ?: return "Войдите в аккаунт"
        if (!authenticated(uid) || directory.value.me?.active != true) return "Нет подключения к аккаунту"
        if (key.isBlank() || key.length > 200 || runCatching { java.util.UUID.fromString(storeId) }.isFailure)
            return "Проверьте продавца и магазин"
        suspend fun existing() = api().from("store_aliases").select { filter { eq("alias_key", key) } }.rows().singleOrNull()
        fun result(row: JsonObject): String? {
            if (row.flag("deleted") || row.string("store_id") != storeId)
                return "Соответствие уже существует. Обратитесь к администратору."
            if (!authenticated(uid)) return "Аккаунт изменился"
            prefs.edit().putString("seller_alias:$uid:$key", storeId).apply()
            return null
        }
        return try {
            val row = existing()
            if (row != null) result(row)
            else {
                if (!authenticated(uid)) return "Аккаунт изменился"
                try {
                    api().from("store_aliases").insert(body = JsonArray(listOf(buildJsonObject {
                        put("alias_key", key); put("store_id", storeId)
                    })))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Another device may have inserted the same alias. Verify below. */ }
                if (!authenticated(uid)) return "Аккаунт изменился"
                val saved = existing()
                if (saved != null) result(saved) else "Не удалось сохранить соответствие. Повторите при подключении."
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { "Не удалось сохранить соответствие. Повторите при подключении." }
    }

    private fun requireCatalogAdmin(): String {
        val uid = requireNotNull(account) { "Войдите в аккаунт" }
        check(authenticated(uid) && directory.value.me?.let { it.id == uid && it.admin && it.active } == true) {
            "Требуются права администратора"
        }
        return uid
    }

    private fun JsonObject.storeAliasRow() = com.mok.buylist.data.StoreAliasEntry(
        string("alias_key").orEmpty(), string("store_id").orEmpty(), flag("deleted"), string("updated_at").orEmpty())

    /** Read the complete protected ledger; retain it across offline list switches and restarts. */
    private suspend fun readCatalogRedirects(uid: String): List<com.mok.buylist.sync.SyncTomb> =
        catalogRedirectReadMutex.withLock {
            check(authenticated(uid))
            val payload = sessionRpc("read_catalog_redirects", expectedAccount = uid)
            check(authenticated(uid))
            withContext(Dispatchers.IO) { catalogRedirectCache.replace(uid, payload) }
        }

    private suspend fun cachedCatalogProtection(uid: String): com.mok.buylist.sync.CatalogCardProtection =
        (catalogMemory?.takeIf { it.first == uid }?.second ?: loadCatalogBaseline(uid))
            ?.cardProtection ?: com.mok.buylist.sync.CatalogCardProtection()

    private suspend fun protectedCatalog(remote: CatalogRemote, uid: String): Snapshot =
        com.mok.buylist.data.withServerCatalogRedirects(remote.snapshot(), readCatalogRedirects(uid))

    suspend fun adminCatalogDirectory(): com.mok.buylist.data.CatalogAdminDirectory {
        val uid = requireCatalogAdmin()
        val remote = readCatalogRemote(uid)
        val snapshot = protectedCatalog(remote, uid)
        // The shared catalog deliberately omits address-specific offers and private purchases.
        // Read only the administrator's active, accessible workspace for display fallbacks.
        val local = mutex.withLock {
            _workspace.value?.takeIf { it.userId == uid && it.job.isActive &&
                directory.value.accessibleLists.any { list -> list.id == it.listId } }
                ?.repository?.exportSnapshot() ?: Snapshot()
        }
        val address = lentaSettings.read(uid)?.address.orEmpty()
        val app = context.applicationContext as com.mok.buylist.ShoppingApp
        val outlet = app.catalogSearchSettings.forAccount(uid).value.magnitStoreCode
        val magnitOffers = mutex.withLock {
            _workspace.value?.takeIf { it.userId == uid && it.job.isActive && directory.value.accessibleLists.any { list -> list.id == it.listId } }
                ?.repository?.outletPrices("magnit", outlet).orEmpty()
        }
        val aliases = api().from("store_aliases").select().rows().map { it.storeAliasRow() }
        check(requireCatalogAdmin() == uid) { "Аккаунт изменился" }
        val stores = (snapshot.stores.filterNot { it.id == com.mok.buylist.data.lentaStoreId() } +
            com.mok.buylist.data.ShoppingStore(com.mok.buylist.data.lentaStoreId(), "Лента", updatedAt = 0))
            .sortedBy { it.name.lowercase() }
        return com.mok.buylist.data.CatalogAdminDirectory(stores, aliases.sortedBy { it.key },
            com.mok.buylist.data.catalogDuplicateCandidates(snapshot),
            com.mok.buylist.data.catalogAdminProducts(snapshot, remote.cardProtection.fields, local, address, magnitOffers), remote.revision,
            com.mok.buylist.data.verifiedProductMerges(snapshot, remote.cardProtection.fields))
    }

    internal suspend fun adminSaveCatalogCard(expectedRevision: Long, productKey: String, patch: JsonObject) {
        val uid = requireCatalogAdmin()
        refreshMutex.withLock {
            check(requireCatalogAdmin() == uid) { "Аккаунт изменился" }
            val saved = sessionRpc("admin_save_catalog_card", buildJsonObject {
                put("expected_revision", expectedRevision)
                put("target_key", productKey)
                put("patch", patch)
            }, expectedAccount = uid).trim().toBooleanStrict()
            check(saved) { "Каталог изменился. Обновите список товаров." }
            check(requireCatalogAdmin() == uid)
            signal()
        }
    }

    suspend fun adminSaveStoreAlias(key: String, storeId: String, deleted: Boolean, expectedAt: String?) {
        val uid = requireCatalogAdmin()
        require(key == com.mok.buylist.data.receiptNameKey(key) && key.length in 1..200) { "Проверьте имя продавца" }
        val current = adminCatalogDirectory()
        check(requireCatalogAdmin() == uid)
        require(deleted || current.stores.any { it.id == storeId && !it.deleted }) { "Магазин не найден" }
        val body = buildJsonObject { put("store_id", storeId); put("deleted", deleted) }
        if (expectedAt == null) {
            require(!deleted)
            api().from("store_aliases").insert(body = JsonArray(listOf(buildJsonObject {
                put("alias_key", key); put("store_id", storeId)
            })))
        } else {
            val saved = api().from("store_aliases").update(body = body) {
                select(); filter { eq("alias_key", key); eq("updated_at", expectedAt) }
            }.rows()
            check(saved.size == 1) { "Соответствие изменилось. Обновите список." }
        }
        check(requireCatalogAdmin() == uid)
        prefs.edit().putString("seller_alias:$uid:$key", if (deleted) null else storeId).apply()
    }

    suspend fun adminMergeStores(sourceId: String, targetId: String, previewOnly: Boolean): com.mok.buylist.data.StoreMergePlan {
        val uid = requireCatalogAdmin()
        if (!previewOnly) {
            refresh()
            check(_status.value == null) { "Сначала синхронизируйте каталог" }
        }
        return refreshMutex.withLock {
            check(requireCatalogAdmin() == uid)
            val baseline = readCatalogRemote(uid)
            val revision = baseline.revision
            val raw = baseline.snapshot()
            val snapshot = protectedCatalog(baseline, uid)
            MutationClock.observe(snapshot)
            val plan = com.mok.buylist.data.planStoreMerge(snapshot, sourceId, targetId, MutationClock.next())
            if (!previewOnly && plan.conflictNames.isEmpty()) {
                val source = snapshot.stores.single { it.id == sourceId }
                check(requireCatalogAdmin() == uid)
                val saved = sessionRpc("merge_catalog_rows_v2", buildJsonObject {
                    put("expected_revision", revision)
                    put("changes", catalogProjectionDelta(raw, plan.snapshot))
                    put("wire_meta", catalogWireMetadataDelta(raw, plan.snapshot))
                    put("p_source_key", "store:$sourceId"); put("p_target_key", "store:$targetId")
                    put("p_source_alias", com.mok.buylist.data.receiptNameKey(source.name))
                }, expectedAccount = uid).trim().toBooleanStrict()
                check(saved) { "Каталог изменился. Повторите объединение." }
                check(requireCatalogAdmin() == uid)
                signal()
            }
            plan
        }
    }

    suspend fun adminMergeProducts(sourceKey: String, targetKey: String, previewOnly: Boolean,
        requireVerified: Boolean = false): com.mok.buylist.data.ProductMergePlan {
        val uid = requireCatalogAdmin()
        if (!previewOnly) {
            refresh()
            check(_status.value == null) { "Сначала синхронизируйте каталог" }
        }
        return refreshMutex.withLock {
            check(requireCatalogAdmin() == uid)
            val baseline = readCatalogRemote(uid)
            val revision = baseline.revision
            val raw = baseline.snapshot()
            val snapshot = com.mok.buylist.data.enforceCatalogRedirects(protectedCatalog(baseline, uid))
            MutationClock.observe(snapshot)
            if (requireVerified) check((sourceKey to targetKey) in
                com.mok.buylist.data.verifiedProductMerges(snapshot, baseline.cardProtection.fields)) {
                "Совпадение изменилось. Проверьте карточки вручную."
            }
            val plan = com.mok.buylist.data.planProductMerge(snapshot, sourceKey, targetKey, MutationClock.next())
            if (!previewOnly && plan.conflictNames.isEmpty()) {
                check(requireCatalogAdmin() == uid)
                val saved = sessionRpc("merge_catalog_rows_v2", buildJsonObject {
                    put("expected_revision", revision)
                    put("changes", catalogProjectionDelta(raw, plan.snapshot))
                    put("wire_meta", catalogWireMetadataDelta(raw, plan.snapshot))
                    put("p_source_key", sourceKey); put("p_target_key", targetKey)
                }, expectedAccount = uid).trim().toBooleanStrict()
                check(saved) { "Каталог изменился. Повторите объединение." }
                check(requireCatalogAdmin() == uid)
                signal()
            }
            plan
        }
    }

    /** Automatic and manual merges share the protected revision-checked RPC. */
    suspend fun adminMergeVerifiedProducts(): Pair<Int, Int> {
        val uid = requireCatalogAdmin()
        val pairs = adminCatalogDirectory().verifiedProductMerges
        var merged = 0
        var skipped = 0
        for ((source, target) in pairs) {
            check(requireCatalogAdmin() == uid)
            try {
                val plan = adminMergeProducts(source, target, previewOnly = false, requireVerified = true)
                if (plan.conflictNames.isEmpty()) merged++ else skipped++
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { skipped++ }
        }
        return merged to skipped
    }

    private val sessionHttp = OkHttpClient.Builder()
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** Один транспорт для RPC и переходного REST: токен фиксируется до
     * отправки, поэтому смена аккаунта не меняет владельца запроса.
     */
    private suspend fun sessionRequest(method: String, path: String, body: JsonObject?,
        expectedAccount: String): String = withContext(Dispatchers.IO) {
        check(authenticated(expectedAccount)) { "Аккаунт изменился" }
        val token = requireNotNull(api().auth.currentAccessTokenOrNull())
        check(tokenBelongsToAccount(token, expectedAccount) && authenticated(expectedAccount)) { "Аккаунт изменился" }
        val builder = Request.Builder()
            .url(BuildConfig.SUPABASE_URL.trimEnd('/') + path)
            .header("apikey", BuildConfig.SUPABASE_KEY)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()))
        ensureActive()
        check(authenticated(expectedAccount)) { "Аккаунт изменился" }
        sessionHttp.newCall(builder.build()).execute().use { response ->
            val result = response.body?.string().orEmpty()
            ensureActive()
            check(authenticated(expectedAccount)) { "Аккаунт изменился" }
            if (!response.isSuccessful) throw SessionRpcException(response.code, postgrestErrorCode(result))
            result
        }
    }

    private suspend fun sessionRpc(method: String, args: JsonObject = buildJsonObject {},
        expectedAccount: String): String =
        sessionRequest("POST", "/rest/v1/rpc/$method", args, expectedAccount)

    suspend fun signOutOtherSessions() {
        val uid = requireNotNull(api().auth.currentUserOrNull()?.id)
        sessionRpc("buylist_revoke_sessions", buildJsonObject { put("target", uid); put("keep_current", true) }, expectedAccount = uid).trim().toInt()
    }

    suspend fun revokePersonSessions(id: String) {
        val me = requireNotNull(directory.value.me)
        check(me.admin && me.active && me.id != id)
        sessionRpc("buylist_revoke_sessions", buildJsonObject { put("target", id); put("keep_current", false) }, expectedAccount = me.id).trim().toInt()
    }

    suspend fun signOut() {
        // Do not wait for connectivity to leave an account on this device.
        mutex.withLock {
            prefs.edit().remove("last_account").commit()
            account = null
            lentaSettings.selectAccount(null)
            resetWorkspace(); _signedIn.value = false; _directory.value = CloudDirectory(); _status.value = null
            _pendingCount.value = 0
        }
        try {
            withTimeoutOrNull(4_000L) {
                try {
                    api().auth.signOut(io.github.jan.supabase.auth.SignOutScope.LOCAL)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Offline sign-out must still remove local credentials.
                }
            }
        } finally {
            withContext(NonCancellable) {
                api().auth.clearSession()
                updateWidget()
            }
        }
    }
    private suspend fun resetWorkspace() {
        synchronized(familyLock) { _catalogFamilies.value = null }
        _catalogCardAuthority.value = null
        _expenseConfig.value = null
        _expenseSyncState.value = null
        publishWorkspace(null)
        caches.values.forEach { closeLater(it) }
        caches.clear()
    }

    private fun closeLater(cache: CloudWorkspace) {
        cache.job.cancel()
        scope.launch(Dispatchers.IO) {
            cache.job.join()
            delay(1500)
            cache.db.close()
        }
    }

    private fun rememberDirectory(uid: String, profiles: List<JsonObject>, groups: List<JsonObject>,
                                  lists: List<JsonObject>, members: List<JsonObject>) {
        val data = buildJsonObject {
            put("profiles", JsonArray(profiles)); put("groups", JsonArray(groups))
            put("lists", JsonArray(lists)); put("members", JsonArray(members))
        }
        val encoded = data.toString()
        if (prefs.getString("directory_$uid", null) != encoded)
            prefs.edit().putString("directory_$uid", encoded).apply()
    }

    private fun decodeDirectory(uid: String, profiles: List<JsonObject>, groups: List<JsonObject>,
                                lists: List<JsonObject>, members: List<JsonObject>): CloudDirectory {
        (profiles + groups + lists + members).mapNotNull { it["change_at"]?.jsonPrimitive?.longOrNull }.maxOrNull()?.let(MutationClock::observe)
        val people = profiles.map { it.person() }
        val me = people.firstOrNull { it.id == uid && it.active }
        val visibleGroups = groups.filterNot { it.flag("archived") }.map { it.group() }.sortedBy { it.name }
        val groupIds = visibleGroups.mapTo(HashSet()) { it.id }
        return CloudDirectory(me, people.sortedBy { it.name },
            visibleGroups,
            lists.filterNot { it.flag("archived") }.map { it.list() }
                .filter { it.group == null || it.group in groupIds }
                .sortedWith(compareByDescending<CloudList> { it.isPrimary }.thenBy { it.name }),
            members.filter { it.flag("active") }.map { CloudMember(it.string("group_id")!!, it.string("user_id")!!) })
    }

    /** The offline list and the account's primary personal list are one logical list.
     * A persisted mapping takes priority over names (which users can change).
     */
    private fun primaryPersonalList(uid: String, directory: CloudDirectory): CloudList? {
        val personal = directory.lists.filter { it.owner == uid && it.group == null }
        val bound = prefs.getString("guest_owner", null)
        val linked = if (bound == uid) prefs.getString("guest_list", null) else null
        return personal.firstOrNull { it.isPrimary }
            ?: personal.firstOrNull { it.id == linked }
            ?: personal.firstOrNull { it.name == PERSONAL_LIST_NAME }
    }

    private suspend fun restoreDirectory(uid: String) {
        val saved = prefs.getString("directory_$uid", null) ?: return
        try {
            val json = Json.parseToJsonElement(saved).jsonObject
            fun get(key: String) = json.getValue(key).jsonArray.map { it.jsonObject }
            val directory = withPending(uid, decodeDirectory(uid, get("profiles"),get("groups"),get("lists"),get("members")))
            val me = directory.me ?: return
            _directory.value = directory
            val id = prefs.getString("selected_$uid", null)
            val selected = directory.accessibleLists.firstOrNull { it.id == id }
                ?: primaryPersonalList(uid, directory) ?: directory.accessibleLists.firstOrNull()
            migrateGuest(me, directory)
            // Recover all existing replicas for this account, even after an
            // offline process restart. Never open another account's cache.
            for (list in directory.accessibleLists) {
                val namespace = "cloud-${me.id}-${list.id}"
                if (context.getDatabasePath("$namespace.db").exists()) {
                    try { open(me, list, cachedOnly = true) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { reportFailure("local catalog cache", e) }
                }
            }
            if (selected != null) {
                val next = open(me, selected, cachedOnly = true)
                publishWorkspace(next)
                prefs.edit().putString("selected_$uid", selected.id).apply()
                _status.value = "Офлайн"
                updateWidget()
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { _directory.value = CloudDirectory() }
    }

    private suspend fun rows(table: String): List<JsonObject> {
        try { return api().from(table).select().rows() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw IllegalStateException("Directory table: $table", e) }
    }
    private fun authenticated(uid: String): Boolean =
        account == uid && api().auth.currentUserOrNull()?.id == uid

    suspend fun refresh(): Unit = withContext(Dispatchers.Default) { refreshInBackground() }

    private suspend fun refreshInBackground(): Unit = refreshMutex.withLock {
        val uid = account ?: return@withLock
        if (!authenticated(uid)) { _status.value = "Офлайн"; return@withLock }
        _refreshing.value = true
        _syncingChanges.value = false
        try {
            // Отдельные HTTP-запросы ограничены по времени. Общая граница также
            // защищает от зависания серии запросов/локальной обработки.
            val finished = withTimeoutOrNull(120_000L) {
                refreshAccount(uid)
                true
            }
            if (finished != true && authenticated(uid))
                reportFailure("refresh timeout", java.io.IOException("Cloud refresh timed out"))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (authenticated(uid)) reportFailure("refresh", e) }
        catch (e: LinkageError) { if (authenticated(uid)) reportFailure("refresh linkage", e) }
        finally {
            _syncingChanges.value = false
            _refreshing.value = false
        }
    }

    private suspend fun refreshAccount(uid: String) {
        if (!BuildConfig.UI_CAPTURE) {
            val valid = sessionRpc("buylist_session_valid", expectedAccount = uid).trim().toBooleanStrict()
            if (!authenticated(uid)) return
            if (!valid) { signOut(); return }
        }
        val profiles = rows("profiles")
        if (!authenticated(uid)) return
        if (profiles.none { it.string("id") == uid && it.flag("active") }) {
            mutex.withLock {
                if (account != uid) return@withLock
                prefs.edit().remove("directory_$uid").remove("last_account").apply()
                resetWorkspace(); lentaSettings.selectAccount(null); _directory.value = CloudDirectory(); _status.value = "Доступ отключён"
            }
            updateWidget()
            return
        }
        // The queue is durable. A lost HTTP response is safe: created rows have client UUIDs.
        var pendingError: Exception? = null
        try { syncLentaAddress(uid) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { pendingError = e; reportFailure("lenta settings", e) }
        if (!authenticated(uid)) return
        try { flushPending(uid) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { pendingError = e; reportFailure("pending CRUD", e) }
        if (!authenticated(uid)) return
        val groups = rows("groups")
        val listRows = rows("shopping_lists")
        val members = rows("group_members")
        val currentCaches = mutex.withLock {
            if (!authenticated(uid)) return@withLock emptyList<CloudWorkspace>()
            val directory = withPending(uid, decodeDirectory(uid, profiles, groups, listRows, members))
            val me = requireNotNull(directory.me)
            rememberDirectory(uid, profiles, groups, listRows, members)
            if (_directory.value != directory) markSyncChanges()
            _directory.value = directory
            val preferred = prefs.getString("selected_$uid", null)
            val selected = directory.accessibleLists.firstOrNull { it.id == preferred }
                ?: directory.accessibleLists.firstOrNull { it.id == _workspace.value?.listId }
                ?: primaryPersonalList(uid, directory) ?: directory.accessibleLists.firstOrNull()
            if (selected != null) prefs.edit().putString("selected_$uid", selected.id).apply()
            val allowed = directory.accessibleLists.mapTo(HashSet()) { it.id }
            if (_workspace.value?.listId?.let { it !in allowed } == true) publishWorkspace(null)
            caches.values.filter { it.userId != uid || it.listId !in allowed }.forEach {
                closeLater(it); caches.remove(it.namespace)
            }
            // Merge the local personal list before exposing its cloud-backed cache.
            // This prevents showing an empty replacement list during the transition.
            migrateGuest(me, directory)
            // Open Room without any network wait. Incoming data will be merged afterwards.
            val nextWorkspace = selected?.let { open(me, it, cachedOnly = true) }
            // Reopen other existing per-list caches: an offline edit must not require
            // manually selecting that list again after a process restart.
            for (list in directory.accessibleLists) {
                val namespace = "cloud-${me.id}-${list.id}"
                if (namespace !in caches && context.getDatabasePath("$namespace.db").exists()) {
                    try { open(me, list, cachedOnly = true) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { reportFailure("local cache", e) }
                }
            }
            publishWorkspace(nextWorkspace)
            caches.values.toList()
        }
        updateWidget()
        val realLists = listRows.mapNotNull { it.string("id") }.toSet()
        var ok = pendingError == null
        for (cache in currentCaches) {
            if (!authenticated(uid)) return
            if (cache.listId !in realLists || !cache.job.isActive) continue
            try {
                val person = _directory.value.me ?: break
                if (cache.profile.profile.value?.name != person.name) cache.repository.saveProfile(person.name)
                sync(cache)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { reportFailure("sync", e); ok = false }
            catch (e: LinkageError) { reportFailure("sync linkage", e); ok = false }
        }
        if (authenticated(uid)) syncExpenseConfig(uid)
        if (authenticated(uid)) {
            try {
                val legacy = _directory.value.accessibleLists.map { it.id }.filter { it in realLists }
                syncSharedCatalog(uid, currentCaches, legacy)
                syncCatalogFamilies(uid)
                try { syncOutletPrices(uid, currentCaches) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { reportFailure("outlet prices", e) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { reportFailure("shared catalog", e); ok = false }
            catch (e: LinkageError) { reportFailure("shared catalog linkage", e); ok = false }
        }
        if (authenticated(uid) && ok) _status.value = null
    }

    /** A preference belongs to an account, not to an individual shopping list. */
    private suspend fun syncLentaAddress(uid: String) {
        if (!authenticated(uid)) return
        val row = api().from("user_lenta_settings").select { filter { eq("user_id", uid) } }.rows().singleOrNull()
        if (!authenticated(uid)) return
        val remote = row?.let { LentaAddressVersion(it.string("address").orEmpty(),
            it.getValue("change_at").jsonPrimitive.long, it.string("change_id").orEmpty()) }
        val previous = lentaSettings.read(uid)
        if (remote != null) {
            if (previous == null || remote > previous) markSyncChanges()
            lentaSettings.acceptRemote(uid, remote)
        }
        val local = lentaSettings.read(uid) ?: return
        if (remote != null && local <= remote) return
        if (!authenticated(uid)) return
        markSyncChanges()
        val body = stamped(buildJsonObject { put("address", local.address) }, local.at, local.id)
        if (remote == null) {
            // If another device inserts concurrently, the next refresh resolves the conflict.
            api().from("user_lenta_settings").insert(body=JsonArray(listOf(
                JsonObject(body + mapOf("user_id" to JsonPrimitive(uid))))))
        } else {
            api().from("user_lenta_settings").update(body=body) { filter { eq("user_id",uid) } }
        }
    }

    /** Preserve the original offline database. Never transfer it to a different account. */
    private suspend fun migrateGuest(me: CloudPerson, directory: CloudDirectory) {
        val app = context.applicationContext as com.mok.buylist.ShoppingApp
        val snapshot = app.localRepository.exportSnapshot()
        if (snapshot.items.isEmpty() && snapshot.archives.isEmpty() && snapshot.products.isEmpty() &&
            snapshot.customProducts.isEmpty() && snapshot.stores.isEmpty()) return
        val bound = prefs.getString("guest_owner", null)
        if (bound != null && bound != me.id) return
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(SyncCodec.encode(snapshot))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        if (hash == prefs.getString("guest_hash", null)) return
        val targetId = prefs.getString("guest_list", null)
        val target = if (targetId == null) primaryPersonalList(me.id, directory)
            else directory.lists.firstOrNull { it.id == targetId && it.owner == me.id && it.group == null }
        if (target == null) return
        check(prefs.edit().putString("guest_owner", me.id).putString("guest_list", target.id).commit())
        val cache = open(me, target, cachedOnly = true)
        cache.repository.applyRemote(snapshot)
        check(prefs.edit().putString("guest_hash", hash).commit())
    }

    private suspend fun open(me: CloudPerson, list: CloudList, cachedOnly: Boolean = false): CloudWorkspace {
        val namespace = "cloud-${me.id}-${list.id}"
        caches[namespace]?.let { return it }
        val db = AppDatabase.create(context, "$namespace.db")
        val job = SupervisorJob(scope.coroutineContext[Job])
        val cacheScope = CoroutineScope(scope.coroutineContext + job)
        val profile = UserProfile(context, "profile-$namespace").apply { adopt(me.id, me.name) }
        val catalog = LentaCatalog(context, db, cacheScope, lentaSettings, me.id)
        val repository = ShoppingRepository(context, db, profile, catalog, me.id)
        val value = CloudWorkspace(namespace, me.id, list.id, db, profile, repository, catalog, job)
        try {
            repository.listChangeOutbox(me.id, list.id).enable()
            val protection = cachedCatalogProtection(me.id)
            val redirects = catalogRedirectCache.read(me.id)
            accountCatalog.merge(me.id, listOf(repository.exportSharedCatalog()), protection, redirects)
            value.wasPublished = namespace in publishedNamespaces
            if (!value.wasPublished) {
                val history = accountCatalog.importOutletHistory(me.id, repository.exportOutletHistory())
                repository.compactOutletHistory(history, keepLatest = false)
            }
            // Cold replicas need not contain the full catalog. Publication
            // rehydrates the chosen list before any UI operation can use it.
            if (!cachedOnly) sync(value)
            repository.prepareReceipts()
            repository.exportSyncSnapshot() // Advance the clock before permitting any local edit.
            repository.saveProfile(me.name)
            caches[namespace] = value
            cacheScope.launch {
                db.invalidationTracker.createFlow("items","archived_lists","tombstones","users","lenta_products","product_barcodes","custom_products","stores","custom_product_barcodes","store_products","archive_receipts","receipt_links")
                    .debounce(400).collect {
                        // Room уведомляет и о собственных записях синхронизации.
                        // Ждём окончания обмена, затем сверяем с подтверждённым
                        // снимком, не отбрасывая правки пользователя во время него.
                        refreshMutex.withLock {
                            if (!authenticated(me.id) || !job.isActive) return@withLock
                            try {
                                if (value.syncObservation.shouldSignal(repository.exportSyncSnapshot())) signal()
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { signal() } // Повторная проверка не теряется.
                        }
                    }
            }
            return value
        } catch (e: Exception) {
            job.cancel()
            db.close()
            throw e
        }
    }

    suspend fun select(listId: String?) {
        mutex.withLock {
            val me = requireNotNull(_directory.value.me)
            val list = _directory.value.accessibleLists.single { it.id == listId }
            val next = open(me, list, cachedOnly = true)
            publishWorkspace(next)
            check(prefs.edit().putString("selected_${me.id}", list.id).commit())
        }
        signal()
        updateWidget()
    }
    private suspend fun updateWidget() {
        try { ShoppingWidget().updateAll(context) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }

    /**
     * Commit metadata to the account before compacting cold workspaces.
     * Only the selected workspace receives a complete materialization.
     * Previously displayed workspaces are left intact until a cold start.
     * Called with the workspace mutex held.
     */
    private suspend fun reconcileLocalCatalogs(uid: String, selected: CloudWorkspace) {
        check(selected.userId == uid && selected.job.isActive)
        val replicas = caches.values.filter { it.userId == uid && it.job.isActive }
        val protection = cachedCatalogProtection(uid)
        val redirects = catalogRedirectCache.read(uid)
        val catalog = accountCatalog.merge(uid, replicas.map { it.repository.exportSharedCatalog() }, protection, redirects)
        selected.repository.applyProtectedSharedCatalog(catalog, protection, serverRedirects = redirects)
        if (_workspace.value !== selected) {
            // Recover prices before publication, including offline observations
            // previously moved from a cold list into the account ledger.
            val address = lentaSettings.read(uid)?.address.orEmpty()
            val app = context.applicationContext as com.mok.buylist.ShoppingApp
            val magnitOutlet = app.catalogSearchSettings.forAccount(uid).value.magnitStoreCode
            val scopes = replicas.flatMap { it.repository.outletScopes(address, magnitOutlet) }.toSet()
            selected.repository.hydrateOutletPrices(accountCatalog.latestOutletPrices(uid, scopes), address)
        }
        for (cache in replicas) {
            if (cache !== selected && !cache.wasPublished)
                cache.repository.compactInactiveCatalog(catalog)
        }
    }

    /**
     * Compare-and-swap a separate global catalog. First import every authorized
     * legacy list once, including lists never opened on this device. Mark the
     * import only after a successful global write/read and local application.
     */
    private fun catalogCacheFile(uid: String): android.util.AtomicFile =
        android.util.AtomicFile(java.io.File(context.filesDir, "catalog-feed-${catalogPayloadDigest(uid)}.json"))

    private suspend fun loadCatalogBaseline(uid: String): CatalogRemote? = withContext(Dispatchers.IO) {
        try {
            val file = catalogCacheFile(uid)
            if (file.baseFile.length() > 35_000_000L) return@withContext null
            decodeCatalogBaseline(file.readFully().toString(Charsets.UTF_8))
        } catch (_: Exception) { null }
    }

    private suspend fun saveCatalogBaseline(uid: String, baseline: CatalogRemote) = withContext(Dispatchers.IO) {
        val file = catalogCacheFile(uid)
        var stream: java.io.FileOutputStream? = null
        try {
            val bytes = encodeCatalogBaseline(baseline).toByteArray(Charsets.UTF_8)
            stream = file.startWrite()
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (_: Exception) { stream?.let { file.failWrite(it) } }
    }

    private suspend fun readCatalogRemote(uid: String): CatalogRemote = catalogReadMutex.withLock {
        check(authenticated(uid))
        val cached = catalogMemory?.takeIf { it.first == uid }?.second ?: loadCatalogBaseline(uid)
        suspend fun requestRows(baseline: CatalogRemote?, manifest: JsonObject? = null): JsonObject =
            Json.parseToJsonElement(sessionRpc(
                if (manifest == null) "read_catalog_rows_v2" else "read_catalog_rows_v2_incremental",
                buildJsonObject {
                    put("since_revision", baseline?.revision ?: -1L)
                    put("since_digest", baseline?.digest.orEmpty())
                    if (manifest != null) put("known_rows", manifest)
                }, expectedAccount = uid
            )).jsonObject
        // A transport failure is reported once; invalid replies retry a full V2 read.
        val rows = requestRows(cached, cached?.manifest)
        val result = try { acceptCatalogRowsV2(cached, rows) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            check(authenticated(uid))
            acceptCatalogRowsV2(null, requestRows(null))
        }
        check(authenticated(uid))
        if (result != cached) saveCatalogBaseline(uid, result)
        catalogMemory = uid to result
        publishCardAuthority(uid, result)
        result
    }

    private suspend fun syncSharedCatalog(uid: String, replicas: List<CloudWorkspace>, legacyIds: List<String>) {
        val importKey = "shared_catalog_imported_$uid"
        val imported = prefs.getStringSet(importKey, emptySet()).orEmpty().toSet()
        val completed = mutableSetOf<String>()
        var legacy = Snapshot()
        for (id in legacyIds.distinct().filterNot { it in imported }) {
            check(authenticated(uid))
            val snapshot = readFullListForCatalogImport(uid, id) ?: continue
            legacy = SharedCatalog.merge(legacy, snapshot)
            completed += id
        }
        repeat(4) {
            check(authenticated(uid))
            val baseline = readCatalogRemote(uid)
            val revision = baseline.revision
            val rawRemote = baseline.snapshot()
            var serverRedirects = readCatalogRedirects(uid)
            var cardProtection = baseline.cardProtection
            fun protect(snapshot: Snapshot) = com.mok.buylist.data.withServerCatalogRedirects(snapshot, serverRedirects)
            val remote = SharedCatalog.merge(Snapshot(), protect(rawRemote))
            val sources = mutableListOf(remote, legacy)
            for (cache in replicas) {
                check(authenticated(uid))
                if (cache.userId == uid && cache.job.isActive)
                    sources += cache.repository.exportSharedCatalog()
            }
            // Persist the union before attempting network writes. Pending metadata
            // survives a process restart even if the originating list is closed.
            val envelope = accountCatalog.capture(uid, sources, cardProtection, serverRedirects)
            var merged = envelope.snapshot
            var confirmedRevision: Long? = revision.takeIf { merged == rawRemote }
            if (merged != rawRemote) {
                markSyncChanges()
                check(authenticated(uid))
                val response = Json.parseToJsonElement(sessionRpc("commit_catalog_rows_v2", buildJsonObject {
                    put("expected_revision", revision)
                    put("changes", catalogProjectionDelta(rawRemote, merged))
                    put("wire_meta", catalogWireMetadataDelta(rawRemote, merged))
                }, expectedAccount = uid)).jsonPrimitive.content
                when (response) {
                    "conflict" -> return@repeat
                    "projected" -> {
                        check(authenticated(uid))
                        val committed = readCatalogRemote(uid)
                        check(committed.revision > revision)
                        // Подтверждаем только отправленный снимок. При изменении
                        // сервером его состава очередь останется до следующей сверки.
                        if (committed.snapshot() == envelope.snapshot) confirmedRevision = committed.revision
                        // A concurrent administrator merge may have updated the protected ledger.
                        cardProtection = committed.cardProtection
                        serverRedirects = readCatalogRedirects(uid)
                        merged = accountCatalog.merge(uid, listOf(committed.snapshot()), cardProtection, serverRedirects)
                    }
                    else -> error("Unknown catalog commit response")
                }
            }
            for (cache in replicas) {
                check(authenticated(uid))
                if (cache.userId == uid && cache.job.isActive && cache === _workspace.value)
                    cache.repository.applyProtectedSharedCatalog(merged, cardProtection, ::markSyncChanges,
                        serverRedirects = serverRedirects)
            }
            check(authenticated(uid))
            confirmedRevision?.let { accountCatalog.acknowledge(uid, it, envelope.watermark) }
            check(authenticated(uid))
            if (completed.isNotEmpty())
                check(prefs.edit().putStringSet(importKey, imported + completed).commit())
            return
        }
        error("Concurrent shared catalog update")
    }

    /** V3 hides legacy payloads with RLS. Import old catalogs through the
     * same access-checked row RPC, including lists never opened on this device.
     */
    private suspend fun readFullListForCatalogImport(uid: String, listId: String): Snapshot? {
        check(authenticated(uid))
        val response = readFullListProtocol(listId, uid)
        check(authenticated(uid))
        return when (response.string("mode")) {
            "rows_full" -> decodeFullListManifest(response).snapshot()
            else -> error("Expected complete list response")
        }
    }

    private suspend fun readFullListProtocol(listId: String, uid: String): JsonObject =
        Json.parseToJsonElement(sessionRpc("read_list_rows_v3", buildJsonObject {
            put("p_list_id", listId); put("p_known_revision", -1L); put("p_known_digest", "")
        }, expectedAccount = uid)).jsonObject

    private fun decodeFullListManifest(reply: JsonObject): ListWireManifest =
        ListWireManifest.fromRows(decodeListWireChanges(reply.getValue("rows").jsonArray),
            requireNotNull(reply.string("digest")))

    /** Separate catalog price exchange; never include private fiscal receipts or addresses. */
    private suspend fun syncOutletPrices(uid: String, replicas: List<CloudWorkspace>) {
        val active = replicas.filter { it.userId == uid && it.job.isActive }
        if (active.isEmpty()) return
        val address = lentaSettings.read(uid)?.address.orEmpty()
        val app = context.applicationContext as com.mok.buylist.ShoppingApp
        val magnitOutlet = app.catalogSearchSettings.forAccount(uid).value.magnitStoreCode
        val scopes = active.flatMap { it.repository.outletScopes(address, magnitOutlet) }.distinct().take(20)
        val pages = active.map { cache ->
            val rows = cache.repository.pendingOutletPrices(offset = cache.outletPendingOffset)
            if (rows.isEmpty() && cache.outletPendingOffset != 0) {
                cache.outletPendingOffset = 0
                cache.repository.pendingOutletPrices()
            } else rows
        }
        // Persist pending evidence from every replica before any RPC.
        // On restart the account ledger replays the same observation keys.
        val imported = pages.flatten().distinctBy { it.observationKey() }
        val batch = accountCatalog.captureOutletPrices(uid, imported,
            accountOutletCursor?.takeIf { it.first == uid }?.second ?: 0)
        check(authenticated(uid))
        val pending = batch.pending
        val importedKeys = imported.mapTo(hashSetOf()) { it.observationKey() }
        val args = buildJsonObject {
            put("p_observations", JsonArray(pending.map { row -> buildJsonObject {
                put("provider", row.provider); put("outlet_id", row.outletId); put("product_key", row.productKey)
                put("observed_at_ms", row.observedAt); put("price_kopecks", row.priceKopecks)
                put("weighted", row.weighted); put("price_type", row.priceType)
            } }))
            put("p_scopes", JsonArray(scopes.map { (provider, id) -> buildJsonObject {
                put("provider", provider); put("outlet_id", id)
            } }))
        }
        check(authenticated(uid))
        val response = Json.parseToJsonElement(
            sessionRpc("sync_catalog_outlet_prices_v2", args, expectedAccount = uid)).jsonObject
        fun decode(rows: JsonArray): List<OutletPriceObservation> = rows.map { element ->
            val row = element.jsonObject
            OutletPriceObservation(
                row.getValue("provider").jsonPrimitive.content, row.getValue("outlet_id").jsonPrimitive.content,
                row.getValue("product_key").jsonPrimitive.content, row.getValue("observed_at_ms").jsonPrimitive.long,
                row.getValue("price_kopecks").jsonPrimitive.long, row.getValue("weighted").jsonPrimitive.boolean,
                row.getValue("price_type").jsonPrimitive.content, synced = true)
        }
        val latest = decode(response.getValue("latest").jsonArray)
        val acknowledgements = decode(response.getValue("accepted").jsonArray)
        val confirmed = confirmedOutletPrices(pending, acknowledgements + latest)
        check(authenticated(uid))
        // Persist authoritative rows before touching the list projections.
        // A crash after this point can be recovered without another upload.
        accountCatalog.confirmOutletPrices(uid, confirmed + latest)
        val accepted = (confirmed + batch.alreadyConfirmed + latest.filter { it.observationKey() in importedKeys })
            .distinctBy { it.observationKey() }
        val confirmedKeys = accepted.mapTo(hashSetOf()) { it.observationKey() }
        accountOutletCursor = uid to (batch.offset + pending.count { it.observationKey() !in confirmedKeys })
        check(authenticated(uid))
        if (lentaSettings.read(uid)?.address.orEmpty() != address || app.catalogSearchSettings.forAccount(uid).value.magnitStoreCode != magnitOutlet) return
        mutex.withLock {
            check(authenticated(uid))
            val selected = _workspace.value?.takeIf { it.userId == uid && it.job.isActive }
            for ((index, cache) in active.withIndex()) {
                if (!cache.job.isActive) continue
                cache.repository.acknowledgeExistingOutletPrices(accepted)
                // All imported rows are durable in the account queue. Advance past
                // unacknowledged rows to admit subsequent pages fairly.
                cache.outletPendingOffset += pages[index].count { it.observationKey() !in confirmedKeys }
            }
            if (selected != null) {
                // A list is only a latest-price projection. Never fan the
                // historical server response out to every list database.
                selected.repository.applyOutletPrices(emptyList(), latest, address)
                val history = accountCatalog.importOutletHistory(uid, selected.repository.exportOutletHistory())
                selected.repository.compactOutletHistory(history, keepLatest = true)
                // Compaction can remove pending rows that are already durable
                // in the account queue. Restart the local page, not the hub cursor.
                selected.outletPendingOffset = 0
            }
        }
        if (pending.size >= 200 && confirmed.isNotEmpty() && confirmed.size == pending.size) signal()
    }

    /** Read exclusively from the V3 row transport. */
    private suspend fun readListSnapshot(cache: CloudWorkspace): RemoteListSnapshot {
        check(authenticated(cache.userId) && cache.job.isActive)
        val observation = cache.syncObservation
        val known = observation.knownRemote()?.takeIf { it.rows != null }
        val reply = Json.parseToJsonElement(sessionRpc("read_list_rows_v3", buildJsonObject {
            put("p_list_id", cache.listId)
            put("p_known_revision", known?.revision ?: -1L)
            put("p_known_digest", known?.rows?.digest.orEmpty())
        }, expectedAccount = cache.userId)).jsonObject
        check(authenticated(cache.userId) && cache.job.isActive)
        try {
            val revision = reply.getValue("revision").jsonPrimitive.long
            observation.requireRevision(revision)
            return when (reply.string("mode")) {
                "rows_unchanged" -> {
                    val base = checkNotNull(known?.rows)
                    check(base.digest == reply.string("digest"))
                    observation.unchangedRemote(revision)
                }
                "rows_full", "rows_delta" -> {
                    val digest = requireNotNull(reply.string("digest"))
                    val manifest = if (reply.string("mode") == "rows_full") {
                        decodeFullListManifest(reply)
                    } else {
                        val base = checkNotNull(known?.rows)
                        check(known.revision == reply.getValue("base_revision").jsonPrimitive.long)
                        base.apply(decodeListWireChanges(reply.getValue("changes").jsonArray), digest)
                    }
                    observation.rememberRemote(revision, manifest.snapshot(), manifest)
                }
                else -> error("Unknown V3 list response")
            }
        } catch (failure: Exception) {
            observation.forgetRemote()
            throw failure
        }
    }

    private fun encodeListWireChanges(changes: List<ListWireChange>) = JsonArray(changes.map { change -> buildJsonObject {
        put("section", change.identity.section)
        put("row_key", change.identity.key)
        put("payload", change.payload?.let(::JsonPrimitive) ?: JsonNull)
    } })

    private fun decodeListWireChanges(rows: JsonArray): List<ListWireChange> = rows.map { element ->
        val row = element.jsonObject
        ListWireChange(ListWireKey(requireNotNull(row.string("section")), requireNotNull(row.string("row_key"))),
            row.string("payload"))
    }

    private suspend fun commitListRows(cache: CloudWorkspace, server: RemoteListSnapshot,
        next: ListWireManifest): Boolean {
        val base = checkNotNull(server.rows)
        val changes = base.changesTo(next)
        check(changes.isNotEmpty())
        check(authenticated(cache.userId) && cache.job.isActive)
        val reply = Json.parseToJsonElement(sessionRpc("commit_list_rows_v3", buildJsonObject {
            put("p_list_id", cache.listId)
            put("p_expected_revision", server.revision)
            put("p_base_digest", base.digest)
            put("p_next_digest", next.digest)
            put("p_changes", encodeListWireChanges(changes))
        }, expectedAccount = cache.userId)).jsonObject
        check(authenticated(cache.userId) && cache.job.isActive)
        return when (reply.string("status")) {
            "committed", "replayed" -> {
                check(reply.getValue("revision").jsonPrimitive.long == server.revision + 1 &&
                    reply.string("digest") == next.digest)
                true
            }
            "conflict" -> false
            else -> error("Unknown V3 list commit response")
        }
    }

    private suspend fun sync(cache: CloudWorkspace): Unit = withContext(Dispatchers.Default) {
        syncInBackground(cache)
    }

    private suspend fun syncInBackground(cache: CloudWorkspace) {
        val outbox = cache.repository.listChangeOutbox(cache.userId, cache.listId)
        repeat(4) {
            check(authenticated(cache.userId) && cache.job.isActive)
            val server = readListSnapshot(cache)
            val revision = server.revision
            val rawRemote = server.snapshot
            // Old server rows may still carry metadata. Persist it to the
            // account below, not back into every individual list database.
            val remote = SharedCatalog.listOnly(rawRemote)
            val local = SharedCatalog.withoutOutletPrices(cache.repository.exportSyncSnapshot())
            val merged = SyncMerge.merge(local, remote)
            if (merged != SyncMerge.merge(local, local)) {
                check(authenticated(cache.userId) && cache.job.isActive)
                markSyncChanges()
                cache.repository.applyRemote(remote, preserveLocalOutletPrices = true,
                    refreshProjection = cache.wasPublished)
            }
            // Applying remote changes is transactional, but local edits may have
            // arrived since the first export. Publish the latest durable snapshot.
            val envelope = outbox.capture { cache.repository.exportSyncSnapshot() }
            val catalogSources = SharedCatalog.only(envelope.snapshot) to SharedCatalog.only(rawRemote)
            if (cache.capturedCatalog != catalogSources) {
                check(authenticated(cache.userId) && cache.job.isActive)
                // A failed/cancelled hub write must leave the list outbox
                // unacknowledged. Both local and older remote metadata enter
                // the hub before a list-only commit can be confirmed.
                accountCatalog.capture(cache.userId, listOf(catalogSources.first, catalogSources.second),
                    cachedCatalogProtection(cache.userId), catalogRedirectCache.read(cache.userId))
                check(authenticated(cache.userId) && cache.job.isActive)
                cache.capturedCatalog = catalogSources
            }
            val outgoing = SyncMerge.merge(SharedCatalog.listOnly(envelope.snapshot), SharedCatalog.listOnly(remote))
            val baseRows = checkNotNull(server.rows)
            val nextRows = baseRows.withListData(outgoing)
            if (nextRows === baseRows) {
                check(authenticated(cache.userId) && cache.job.isActive)
                outbox.acknowledge(revision, envelope.watermark)
                // Local observation includes catalog metadata; it has been
                // transferred durably to the account queue, not to this list.
                cache.syncObservation.acknowledge(envelope.snapshot)
                return
            }
            markSyncChanges()
            val saved = commitListRows(cache, server, nextRows)
            if (saved) {
                // A failed request or a closed workspace leaves the outbox pending.
                // Only the exact exported watermark is acknowledged, not later edits.
                check(authenticated(cache.userId) && cache.job.isActive)
                cache.syncObservation.rememberRemote(revision + 1, nextRows.snapshot(), nextRows)
                outbox.acknowledge(revision + 1, envelope.watermark)
                cache.syncObservation.acknowledge(envelope.snapshot)
                return
            }
        }
        error("Concurrent update")
    }

    private fun stamped(values: JsonObject, at: Long, id: String) = JsonObject(values + mapOf(
        "change_at" to JsonPrimitive(at), "change_id" to JsonPrimitive(id)))

    private fun stampAt(op: JsonObject) = op["at"]?.jsonPrimitive?.longOrNull ?: 0L
    private fun stampId(op: JsonObject) = requireNotNull(op.string("op"))
    private fun newerOrEqual(row: JsonObject, at: Long, id: String): Boolean {
        val stamp = row["change_at"]?.jsonPrimitive?.longOrNull ?: 0L
        return stamp > at || (stamp == at && row.string("change_id").orEmpty() >= id)
    }
    private suspend fun update(table: String, id: String, values: JsonObject,
        at: Long = MutationClock.next(), opId: String = java.util.UUID.randomUUID().toString()): Boolean {
        val body = stamped(values, at, opId)
        val saved = api().from(table).update(body = body) { select(); filter { eq("id", id) } }.rows()
        if (saved.size == 1) return true
        val actual = api().from(table).select { filter { eq("id", id) } }.rows().singleOrNull()
        check(actual != null && newerOrEqual(actual, at, opId)) { "Access denied or missing row" }
        return false
    }

    // Metadata mutations are written locally first. Never persist a password in this queue.
    private fun pending(uid: String): List<JsonObject> =
        prefs.getString("pending_$uid", null)?.let { Json.parseToJsonElement(it).jsonArray.map { row -> row.jsonObject } }.orEmpty()

    private fun storePending(uid: String, rows: List<JsonObject>) {
        check(prefs.edit().putString("pending_$uid", JsonArray(rows).toString()).commit())
        _pendingCount.value = rows.size
    }

    // Save the acknowledged change to the cached directory in the same commit
    // that removes it from the queue. A crash or lost network after acknowledgement
    // must not make an already created list disappear from offline navigation.
    private fun acknowledge(uid: String, op: JsonObject, remaining: List<JsonObject>, applied: Boolean) {
        val editor = prefs.edit().putString("pending_$uid", JsonArray(remaining).toString())
        val saved = prefs.getString("directory_$uid", null)
        if (saved != null && applied) {
            val json = Json.parseToJsonElement(saved).jsonObject
            fun get(key: String) = json.getValue(key).jsonArray.map { it.jsonObject }
            val base = decodeDirectory(uid, get("profiles"), get("groups"), get("lists"), get("members"))
            if (base.me != null) {
                val dir = project(base, op)
                val value = buildJsonObject {
                    put("profiles", JsonArray(get("profiles")))
                    put("groups", JsonArray(dir.groups.map { g -> buildJsonObject {
                        put("id", g.id); put("name", g.name); put("owner_id", g.owner); put("archived", false)
                    } }))
                    put("lists", JsonArray(dir.lists.map { l -> buildJsonObject {
                        put("id", l.id); put("name", l.name)
                        put("owner_id", l.owner?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("group_id", l.group?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("revision", l.revision); put("archived", false); put("members_visibility", l.membersVisibility); put("is_primary", l.isPrimary)
                    } }))
                    put("members", JsonArray(dir.members.map { m -> buildJsonObject {
                        put("group_id", m.group); put("user_id", m.user); put("active", true)
                    } }))
                }
                editor.putString("directory_$uid", value.toString())
            }
        }
        check(editor.commit())
        if (account == uid) _pendingCount.value = remaining.size
    }

    private fun withPending(uid: String, initial: CloudDirectory): CloudDirectory {
        val changes = pending(uid)
        _pendingCount.value = changes.size
        return changes.fold(initial) { dir, op -> project(dir, op) }
    }

    private fun project(dir: CloudDirectory, op: JsonObject): CloudDirectory {
        val kind = op.string("kind")
        val id = requireNotNull(op.string("id"))
        val name = op.string("name").orEmpty()
        return when(kind) {
            "group_create" -> if (dir.groups.any { it.id == id }) dir else dir.copy(groups =
                (dir.groups + CloudGroup(id, name, requireNotNull(dir.me).id)).sortedBy { it.name })
            "group_rename" -> dir.copy(groups = dir.groups.map { if (it.id == id) it.copy(name = name) else it }.sortedBy { it.name })
            "group_remove" -> dir.copy(groups = dir.groups.filterNot { it.id == id }, lists = dir.lists.filterNot { it.group == id },
                members = dir.members.filterNot { it.group == id })
            "list_create" -> if (dir.lists.any { it.id == id }) dir else {
                val group = op.string("group")
                if (group != null && dir.groups.none { it.id == group && (dir.participates(it) || dir.manages(it)) }) dir
                else dir.copy(lists = (dir.lists + CloudList(id, name, if (group == null) dir.me?.id else null, group, 0, op.string("members_visibility") ?: "all_members")).sortedBy { it.name })
            }
            "list_rename" -> dir.copy(lists = dir.lists.map { if (it.id == id) it.copy(name = name, membersVisibility = op.string("members_visibility") ?: it.membersVisibility) else it }.sortedBy { it.name })
            "list_remove" -> dir.copy(lists = dir.lists.filterNot { it.id == id && !it.isPrimary })
            "member" -> {
                val user = requireNotNull(op.string("user"))
                val members = dir.members.filterNot { it.group == id && it.user == user }
                dir.copy(members = if (op.flag("active")) members + CloudMember(id,user) else members)
            }
            else -> error("Unknown pending operation")
        }
    }

    private suspend fun enqueue(kind: String, id: String, name: String? = null, group: String? = null,
                                user: String? = null, active: Boolean? = null, membersVisibility: String? = null) {
        mutex.withLock {
            val me = requireNotNull(directory.value.me)
            check(account == me.id)
            val op = buildJsonObject {
                put("op", java.util.UUID.randomUUID().toString())
                put("at", MutationClock.next())
                put("kind", kind); put("id", id)
                name?.let { put("name", it) }; group?.let { put("group", it) }
                user?.let { put("user", it) }; active?.let { put("active", it) }; membersVisibility?.let { put("members_visibility", it) }
            }
            val projected = project(directory.value, op)
            storePending(me.id, pending(me.id) + op)
            _directory.value = projected
            if (_workspace.value?.listId?.let { current -> projected.accessibleLists.none { it.id == current } } == true) {
                val selected = primaryPersonalList(me.id, projected) ?: projected.accessibleLists.firstOrNull()
                publishWorkspace(selected?.let { open(me, it, cachedOnly = true) })
                if (selected != null) prefs.edit().putString("selected_${me.id}", selected.id).apply()
            }
        }
        signal()
    }

    private suspend fun flushPending(uid: String) {
        while (authenticated(uid)) {
            val op = mutex.withLock { pending(uid).firstOrNull() } ?: return
            markSyncChanges()
            val id = requireNotNull(op.string("id"))
            val kind = requireNotNull(op.string("kind"))
            val table = if (kind.startsWith("group_")) "groups" else "shopping_lists"
            val at = stampAt(op)
            val opId = stampId(op)
            var applied = true
            check(authenticated(uid))
            when (kind) {
                "group_create", "list_create" -> {
                    if (api().from(table).select { filter { eq("id", id) } }.rows().isEmpty()) {
                        val values = buildJsonObject {
                            put("id", id); put("name", requireNotNull(op.string("name")))
                            if (kind == "list_create") {
                                val group = op.string("group")
                                if (group == null) put("owner_id",uid) else put("group_id",group)
                                op.string("members_visibility")?.let { put("members_visibility", it) }
                            }
                        }
                        check(authenticated(uid))
                        api().from(table).insert(body = JsonArray(listOf(stamped(values, at, opId))))
                    }
                }
                "group_rename", "list_rename" -> applied = update(table,id,buildJsonObject { put("name",requireNotNull(op.string("name"))); op.string("members_visibility")?.let { put("members_visibility", it) } }, at, opId)
                "group_remove", "list_remove" -> {
                    // An archived row may no longer be editable; recognize the completed operation on retry.
                    val row = api().from(table).select { filter { eq("id",id) } }.rows().singleOrNull()
                    if (kind == "list_remove" && row?.flag("is_primary") == true) applied = false
                    else if (row != null && !row.flag("archived")) applied = update(table,id,buildJsonObject { put("archived",true) }, at, opId)
                }
                "member" -> {
                    val user = requireNotNull(op.string("user"))
                    val values = buildJsonObject { put("group_id",id); put("user_id",user); put("active",op.flag("active")) }
                    val old = api().from("group_members").select { filter { eq("group_id",id); eq("user_id",user) } }.rows().singleOrNull()
                    if (old == null) api().from("group_members").insert(body = JsonArray(listOf(stamped(values,at,opId))))
                    else if (newerOrEqual(old, at, opId)) applied = false
                    else {
                        val saved = api().from("group_members").update(body = stamped(buildJsonObject { put("active",op.flag("active")) },at,opId)) {
                            select(); filter { eq("group_id",id); eq("user_id",user) }
                        }.rows()
                        if (saved.isEmpty()) {
                            val actual = api().from("group_members").select { filter { eq("group_id",id); eq("user_id",user) } }.rows().singleOrNull()
                            check(actual != null && newerOrEqual(actual,at,opId))
                            applied = false
                        }
                    }
                }
                else -> error("Unknown pending operation")
            }
            mutex.withLock {
                val rest = pending(uid).filterNot { it.string("op") == op.string("op") }
                acknowledge(uid, op, rest, applied)
            }
        }
    }

    suspend fun renameSelf(name: String) {
        val id = requireNotNull(directory.value.me).id
        update("profiles", id, buildJsonObject { put("display_name",name.trim().take(50)) })
        signal()
    }
    suspend fun updatePerson(id: String, name: String, admin: Boolean, active: Boolean) {
        update("profiles",id,buildJsonObject { put("display_name",name.trim().take(50)); put("role",if (admin) "admin" else "user"); put("active",active) })
        signal()
    }
    suspend fun createPerson(name: String, email: String, password: String): CreatedCloudPerson = withContext(Dispatchers.IO) {
        check(directory.value.me?.admin == true)
        val token = requireNotNull(api().auth.currentAccessTokenOrNull())
        val connection = java.net.URL(BuildConfig.SUPABASE_URL + "/functions/v1/manage-users").openConnection() as java.net.HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000; connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("apikey", BuildConfig.SUPABASE_KEY)
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json")
            val payload = buildJsonObject { put("name",name.trim()); put("email",email.trim()); put("password",password) }.toString()
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            check(connection.responseCode == 201)
            val response = connection.inputStream.bufferedReader().use { it.readText() }
            signal()
            val result = Json.parseToJsonElement(response).jsonObject
            CreatedCloudPerson(requireNotNull(result.string("id")), result.flag("confirmation_sent"))
        } finally { connection.disconnect() }
    }
    suspend fun saveGroup(id: String?, name: String) =
        enqueue(if (id == null) "group_create" else "group_rename", id ?: java.util.UUID.randomUUID().toString(), name.trim().take(100))
    suspend fun removeGroup(id: String) = enqueue("group_remove", id)

    /** Leaving revokes server access. Finish outstanding changes before relinquishing it. */
    suspend fun leaveGroup(id: String, successor: String? = null) {
        refreshMutex.withLock {
            val me = requireNotNull(directory.value.me)
            check(authenticated(me.id))
            val row = requireNotNull(directory.value.groups.firstOrNull { it.id == id })
            check(directory.value.participates(row))
            check((row.owner == me.id) == (successor != null))
            // Keep the original time of the user's decision, not the later upload time.
            val at = MutationClock.next()
            val opId = java.util.UUID.randomUUID().toString()
            flushPending(me.id)
            val groupCaches = mutex.withLock {
                check(authenticated(me.id))
                directory.value.lists.filter { it.group == id }.mapNotNull { list ->
                    val namespace = "cloud-${me.id}-${list.id}"
                    if (namespace in caches || context.getDatabasePath("$namespace.db").exists())
                        open(me, list, cachedOnly = true)
                    else null
                }
            }
            groupCaches.forEach { sync(it) }
            check(authenticated(me.id))
            if (successor != null) {
                val result = api().postgrest.rpc("transfer_and_leave", buildJsonObject {
                    put("p_group",id); put("p_successor",successor); put("p_at",at); put("p_op",opId)
                })
                check(Json.parseToJsonElement(result.data).jsonPrimitive.boolean)
            } else {
                val body = stamped(buildJsonObject { put("active",false) },at,opId)
                val saved = api().from("group_members").update(body=body) {
                    select(); filter { eq("group_id",id); eq("user_id",me.id) }
                }.rows()
                if (saved.isEmpty()) {
                    val actual = api().from("group_members").select {
                        filter { eq("group_id",id); eq("user_id",me.id) }
                    }.rows().singleOrNull()
                    check(actual != null && !actual.flag("active")) { "Membership changed; retry" }
                }
            }
            mutex.withLock {
                if (!authenticated(me.id)) return@withLock
                // Persist the revoked access before changing the UI, even if the next refresh fails.
                val saved = prefs.getString("directory_${me.id}",null)
                if (saved != null) {
                    val cached = Json.parseToJsonElement(saved).jsonObject
                    fun get(key: String) = cached.getValue(key).jsonArray.map { it.jsonObject }
                    val groups = get("groups").mapNotNull { g ->
                        if(g.string("id") != id) g
                        else if(!me.admin) null
                        else if(successor != null) JsonObject(g + mapOf("owner_id" to JsonPrimitive(successor)))
                        else g
                    }
                    val lists = get("lists").filterNot { it.string("group_id") == id }
                    val members = get("members").filterNot { it.string("group_id") == id && it.string("user_id") == me.id }
                    val next = JsonObject(cached + mapOf("groups" to JsonArray(groups), "lists" to JsonArray(lists), "members" to JsonArray(members)))
                    check(prefs.edit().putString("directory_${me.id}",next.toString()).commit())
                }
                val old = directory.value
                val next = old.copy(
                    groups = old.groups.mapNotNull { g -> if(g.id != id) g else if(!me.admin) null else if(successor != null) g.copy(owner=successor) else g },
                    lists = old.lists.filterNot { it.group == id },
                    members = old.members.filterNot { it.group == id && it.user == me.id })
                _directory.value = next
                val allowed = next.lists.mapTo(HashSet()) { it.id }
                if (_workspace.value?.listId?.let { it !in allowed } == true) {
                    publishWorkspace(null)
                    val selected = primaryPersonalList(me.id,next) ?: next.lists.firstOrNull()
                    check(prefs.edit().putString("selected_${me.id}",selected?.id).commit())
                    publishWorkspace(selected?.let { open(me,it,cachedOnly=true) })
                }
                caches.values.filter { it.userId==me.id && it.listId !in allowed }.toList().forEach {
                    closeLater(it); caches.remove(it.namespace)
                }
            }
        }
        updateWidget()
        signal()
    }
    /** Persist all membership edits from the user editor in one local queue commit. */
    suspend fun savePersonGroups(person: String, initial: Set<String>, selected: Set<String>) {
        mutex.withLock {
            val dir = directory.value
            val me = requireNotNull(dir.me)
            check(me.admin && account == me.id)
            val changed = (initial - selected) + (selected - initial)
            if (changed.isEmpty()) return@withLock
            val operations = changed.sorted().map { id ->
                val group = requireNotNull(dir.groups.firstOrNull { it.id == id })
                check(dir.manages(group) && group.owner != person)
                buildJsonObject {
                    put("op", java.util.UUID.randomUUID().toString())
                    put("at", MutationClock.next())
                    put("kind", "member"); put("id", id); put("user", person)
                    put("active", id in selected)
                }
            }
            val projected = operations.fold(dir) { state, op -> project(state, op) }
            storePending(me.id, pending(me.id) + operations)
            _directory.value = projected
            if (_workspace.value?.listId?.let { current -> projected.accessibleLists.none { it.id == current } } == true) {
                val next = projected.accessibleLists.firstOrNull { it.owner == me.id } ?: projected.accessibleLists.firstOrNull()
                publishWorkspace(next?.let { open(me, it, cachedOnly = true) })
            }
        }
        signal()
    }

    suspend fun member(group: String, person: String, active: Boolean) {
        val row = requireNotNull(directory.value.groups.firstOrNull { it.id == group })
        check(directory.value.manages(row) && row.owner != person)
        enqueue("member", group, user = person, active = active)
    }
    suspend fun saveList(id: String?, name: String, group: String?, membersVisibility: String? = null) {
        val current = directory.value
        val person = requireNotNull(current.me)
        check(person.active)
        if (id == null) {
            check(group == null || current.groups.any { it.id == group && (current.participates(it) || current.manages(it)) })
        } else {
            check(current.lists.any { it.id == id && current.manages(it) })
        }
        if (membersVisibility != null) {
            check(membersVisibility in setOf("all_members", "admin_only"))
            check(current.canEditMemberVisibility(group))
        }
        enqueue(if (id == null) "list_create" else "list_rename", id ?: java.util.UUID.randomUUID().toString(), name.trim().take(100), group, membersVisibility = membersVisibility)
    }
    suspend fun removeList(id: String) {
        val current = directory.value
        check(current.lists.any { it.id == id && current.canRemove(it) })
        enqueue("list_remove", id)
    }
}
