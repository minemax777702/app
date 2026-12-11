package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mok.buylist.R
import com.mok.buylist.ShoppingApp
import com.mok.buylist.cloud.*
import com.mok.buylist.ui.theme.LocalPalette
import com.mok.buylist.ui.theme.UiTextStyles
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SupabasePanel(
    authOnly: Boolean = false,
    adminOnly: Boolean = false,
    fixedLogout: Boolean = false,
    adminSection: Int = -1,
    onAdminSection: (Int) -> Unit = {},
) {
    val p = LocalPalette.current
    val app = LocalContext.current.applicationContext as ShoppingApp
    val cloud = app.cloud
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    val directory by cloud.directory.collectAsStateWithLifecycle()
    val expenseConfig by cloud.expenseConfig.collectAsStateWithLifecycle()
    val signedIn by cloud.signedIn.collectAsStateWithLifecycle()
    val workspace by cloud.workspace.collectAsStateWithLifecycle()
    val status by cloud.status.collectAsStateWithLifecycle()
    val refreshing by cloud.refreshing.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun notify(text: String) { activity?.notifyAccount(text) }
    fun notifyPending(text: String) { notify(text) }
    var registration by remember { mutableStateOf(false) }
    var passkeyStage by remember { mutableStateOf(PasskeyStage.IDLE) }
    var passkeySheet by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var authNotice by remember { mutableStateOf<String?>(null) }
    var authFailed by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var adminQuery by remember(adminSection) { mutableStateOf("") }
    var adminLimit by remember(adminSection, adminQuery) { mutableIntStateOf(20) }
    var editingList by remember { mutableStateOf<CloudList?>(null) }
    var listSheet by remember { mutableStateOf(false) }
    var editingGroup by remember { mutableStateOf<CloudGroup?>(null) }
    var groupSheet by remember { mutableStateOf(false) }
    var person by remember { mutableStateOf<CloudPerson?>(null) }
    var revokePerson by remember { mutableStateOf<CloudPerson?>(null) }
    var editName by remember { mutableStateOf(false) }
    var createUser by remember { mutableStateOf(false) }
    var createUserGroup by remember { mutableStateOf<String?>(null) }
    var addingMembers by remember { mutableStateOf(false) }
    var leavingGroup by remember { mutableStateOf<CloudGroup?>(null) }
    var newListGroup by remember { mutableStateOf<String?>(null) }
    fun closeListEditor() {
        val parentId = newListGroup
        listSheet = false
        newListGroup = null
        editingList = null
        if (parentId != null) {
            editingGroup = directory.groups.firstOrNull { it.id == parentId }
            groupSheet = editingGroup != null
            addingMembers = false
        }
    }
    var deletion by remember { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    var discardEditor by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify("Не удалось выполнить операцию") }
            finally { busy = false }
        }
    }
    if (adminOnly && (!signedIn || directory.me?.admin != true || directory.me?.active != true)) return
    if (!cloud.configured) {
        Text("Облачное хранилище недоступно", color = p.textSecondary, style = UiTextStyles.body)
        return
    }
    if (!signedIn) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FreshCutTabs(listOf("Вход","Регистрация"), if (registration) 1 else 0, {
                if (!busy && passkeyStage == PasskeyStage.IDLE) { registration = it == 1; authNotice = null }
            })
            if (registration) SheetTextField(name,{ name=it.take(50); authNotice=null },"Имя")
            SheetTextField(email,{ email=it.take(254); authNotice=null },"Электронная почта",keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email))
            SheetTextField(password,{ password=it.take(128); authNotice=null },"Пароль",keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                visualTransformation=PasswordVisualTransformation())
            authNotice?.let { message ->
                Text(message, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (authFailed) p.error else p.text, style = UiTextStyles.body)
            }
            val registering = registration
            FreshCutSecondaryButton(if (busy) "Подключение…" else if (registration) "Зарегистрироваться" else "Войти", {
                perform {
                    authNotice = null
                    authFailed = false
                    try {
                        if (registering) {
                            if (!cloud.signUp(name,email,password)) {
                                registration = false
                                authNotice = "Подтвердите почту по ссылке в письме, затем войдите."
                            }
                        } else cloud.signIn(email,password)
                        password = ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        authFailed = true
                        authNotice = if (registering) "Не удалось зарегистрироваться. Проверьте данные и подключение." else "Не удалось войти. Проверьте почту, пароль и подключение."
                    }
                }
            },enabled=!busy && passkeyStage==PasskeyStage.IDLE && email.contains('@') && password.length>=6 && (!registration || name.isNotBlank()))
            if(!registration && activity!=null) PasskeyAction(passkeyStage, false, enabled=!busy) {
                if(passkeyStage!=PasskeyStage.IDLE)return@PasskeyAction
                passkeyStage=PasskeyStage.PREPARING
                scope.launch {
                    try { cloud.passkeys.signIn(activity){passkeyStage=it}; password="";notify("Вход по ключу доступа выполнен") }
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){passkeyError(e).takeIf{it.isNotBlank()}?.let{authFailed=true;authNotice=it}}
                    finally{passkeyStage=PasskeyStage.IDLE}
                }
            }
        }
        return
    }
    if (authOnly) return
    val me = directory.me
    if (me == null) {
        if (status == null) {
            FreshCutLoading("Загружаем профиль…", compact = true)
            FreshCutSecondaryButton(if (busy) "Подключение…" else "Повторить", { perform { cloud.refresh() } }, enabled = !busy)
        } else if (status == "Доступ отключён") {
            Text("Доступ к аккаунту отключён. Обратитесь к администратору.", color = p.error, style = UiTextStyles.body)
        } else FreshCutStatusCard(
            status.orEmpty(), "Не удалось получить профиль. Проверьте подключение или повторите позже.",
            if (busy) "Подключение…" else "Повторить", { perform { cloud.refresh() } },
            warning = true, enabled = !busy,
        )
        FreshCutSecondaryButton("Выйти",{ perform { cloud.signOut() } },enabled=!busy)
        return
    }
    if (adminOnly && adminSection !in 0..4) {
        AdminDashboard(directory.people.size, directory.groups.size, directory.lists.size, onAdminSection)
        return
    }
    Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if (!adminOnly) FreshCutListRow(R.drawable.ic_user_round, me.name,
            onClick={ if(!busy) editName=true }, showChevron=false,
            trailing=if(activity!=null) {{
                FreshCutToolbarAction(R.drawable.ic_shield,"Безопасность",
                    {passkeySheet=true},enabled=!busy)
            }} else null)
        if (!adminOnly && status != null) FreshCutSecondaryButton("Повторить подключение", { perform { cloud.refresh() } }, enabled = !busy && !refreshing)
        val selectedTab = if (adminOnly) adminSection else tab.coerceIn(0, 1)
        if (!adminOnly) FreshCutTabs(listOf("Списки", "Группы"), selectedTab, { tab = it })
        when {
            adminOnly && selectedTab == 4 -> AdminCatalogPanel(cloud)
            adminOnly && selectedTab == 3 -> McpDiagnosticPanel()
            adminOnly && selectedTab == 2 -> {
                val rows = directory.lists.filter { list ->
                    val owner = directory.people.firstOrNull { it.id == list.owner }?.name.orEmpty()
                    val group = directory.groups.firstOrNull { it.id == list.group }?.name.orEmpty()
                    listOf(list.name, owner, group).any { it.contains(adminQuery.trim(),ignoreCase=true) }
                }.sortedBy { it.name.lowercase() }
                AdminSectionHeader("", "Поиск списков", "Создать список", adminQuery, { adminQuery = it.take(100) }, !busy) {
                    editingList = null; newListGroup = null; listSheet = true
                }
                FreshCutEntityList(rows.take(adminLimit)) { row ->
                    val owner = directory.people.firstOrNull { it.id == row.owner }?.name
                    val group = directory.groups.firstOrNull { it.id == row.group }?.name
                    FreshCutListRow(R.drawable.ic_list_check,row.name,
                        if(row.group!=null) "Группа · ${group.orEmpty()}" else "Личный · ${owner.orEmpty()}",
                        onClick={editingList=row;newListGroup=null;listSheet=true}, grouped = true)
                }
                if(rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_list_check, "Списки не найдены", fillAvailable = false, compact = true)
                if(rows.size>adminLimit) FreshCutSecondaryButton("Показать ещё · ${rows.size-adminLimit}",{adminLimit+=20})
            }
            !adminOnly && selectedTab == 0 -> {
                directory.accessibleLists.filter{it.group==null}.forEach { row ->
                    FreshCutListRow(R.drawable.ic_list_check,row.name,
                        selected=workspace?.listId==row.id,
                        onClick={ editingList=row;newListGroup=null;listSheet=true })
                }
                FreshCutCreateAction("Создать список",{ editingList=null;newListGroup=null;listSheet=true },enabled=!busy)
            }
            selectedTab == 1 -> {
                val rows = directory.groups.filter { (adminOnly || directory.participates(it)) &&
                    (!adminOnly || it.name.contains(adminQuery.trim(),ignoreCase=true)) }
                if (adminOnly) AdminSectionHeader("", "Поиск групп", "Создать группу", adminQuery, { adminQuery = it.take(100) }, !busy) {
                    editingGroup = null; addingMembers = false; groupSheet = true
                }
                val groupRow: @Composable (CloudGroup) -> Unit = { group ->
                    val memberCount = directory.visibleMembers(group).size
                    FreshCutListRow(R.drawable.ic_group,group.name,"Списков: ${directory.lists.count{it.group==group.id}} · Участников: $memberCount",
                        onClick={ editingGroup=group;addingMembers=false;groupSheet=true }, grouped = adminOnly)
                }
                if (adminOnly) FreshCutEntityList(rows.take(adminLimit), groupRow)
                else rows.forEach { groupRow(it) }
                if(adminOnly && rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_group, "Группы не найдены", fillAvailable = false, compact = true)
                if(adminOnly && rows.size>adminLimit) FreshCutSecondaryButton("Показать ещё · ${rows.size-adminLimit}",{adminLimit+=20})
                if(!adminOnly) FreshCutCreateAction("Создать группу",{editingGroup=null;addingMembers=false;groupSheet=true},enabled=!busy)
            }
            else -> {
                val rows=directory.people.filter { it.name.contains(adminQuery.trim(),ignoreCase=true) }
                AdminSectionHeader("", "Поиск пользователей", "Создать пользователя", adminQuery, { adminQuery = it.take(100) }, !busy) {
                    createUserGroup = null; createUser = true
                }
                FreshCutEntityList(rows.take(adminLimit)) { row ->
                    AdminUserRow(row, onClick = { person = row })
                }
                if(rows.isEmpty()) FreshCutEmptyState(R.drawable.ic_user_round, "Пользователи не найдены", fillAvailable = false, compact = true)
                if(rows.size>adminLimit) FreshCutSecondaryButton("Показать ещё · ${rows.size-adminLimit}",{adminLimit+=20})
            }
        }
        if (!adminOnly && !fixedLogout) FreshCutSecondaryButton("Выйти",{perform{
            cloud.signOut()
            if(activity!=null) try { cloud.passkeys.clearCredentialState(activity) }
            catch(e:CancellationException){throw e} catch(_:Exception){}
        }},enabled=!busy)
    }

    if(passkeySheet && !adminOnly && activity!=null) PasskeySettingsSheet(cloud.passkeys,activity,{passkeySheet=false},::notify,cloud::signOutOtherSessions)

    if(editName) {
        var title by remember { mutableStateOf(me.name) }
        AppSheet(onDismissRequest={editName=false},hasUnsavedChanges=title.trim()!=me.name,required=busy,containerColor=p.sheet,title={SheetHeader("Профиль")},text={
            SheetTextField(title,{title=it.take(50)},"Имя")
        },confirmButton={SheetSaveAction(onSave={ perform{cloud.renameSelf(title);notify("Имя профиля изменено");editName=false} },valid=title.isNotBlank() && title.trim()!=me.name,busy=busy)})
    }
    if(listSheet) {
        val row=editingList
        var title by remember(row){mutableStateOf(row?.name.orEmpty())}
        var group by remember(row,newListGroup){mutableStateOf(row?.group ?: newListGroup)}
        var membersVisibility by remember(row?.id, group) { mutableStateOf(row?.membersVisibility ?: "all_members") }
        val canEditVisibility = directory.canEditMemberVisibility(group)
        val visibilityChanged = canEditVisibility && membersVisibility != (row?.membersVisibility ?: "all_members")
        val listChanged = title.trim()!=row?.name.orEmpty() || group!=(row?.group ?: newListGroup) || visibilityChanged
        var protocol by remember(row?.id) { mutableStateOf<com.mok.buylist.cloud.ListProtocolPreview?>(null) }
        AppSheet(onDismissRequest={if(!busy) closeListEditor()},hasUnsavedChanges=listChanged,containerColor=p.sheet,title={SheetHeader(if(row==null)"Новый список" else "Список")},text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                SheetTextField(title,{title=it.take(100)},"Название")
                if(row==null && newListGroup==null){
                    val choices=directory.groups.filter{directory.participates(it) || (adminOnly && directory.manages(it))}
                    FilterSelect("Группа",choices.firstOrNull{it.id==group}?.name ?: "Личный",listOf("Личный")+choices.map{it.name}) { index -> group=choices.getOrNull(index-1)?.id }
                }
                if(group!=null && canEditVisibility) {
                    FilterSelect("Видимость участников",
                        if(membersVisibility=="admin_only") "Только администратор" else "Все пользователи",
                        listOf("Только администратор","Все пользователи")) { index ->
                        if(!busy) membersVisibility=if(index==0) "admin_only" else "all_members"
                    }
                }
                if (adminOnly && me.admin && row != null && directory.canOpen(row)) {
                    FreshCutSectionTitle("Протокол синхронизации")
                    val checked = protocol
                    if (checked == null) {
                        FreshCutSecondaryButton("Проверить совместимость V3",
                            { perform { protocol = cloud.previewListProtocol(row.id) } }, enabled = !busy && !listChanged)
                    } else {
                        Text(if (checked.active) "V3 · Изменённые записи" else "V2 · Полный снимок",
                            color = p.text, style = UiTextStyles.body)
                        Text("Ревизия ${checked.revision} · ${checked.items} товаров · ${checked.archives} архивов · ${checked.receipts} чеков",
                            color = p.textSecondary, style = UiTextStyles.body)
                        Text(if (checked.active) "Возврат к V2 сохранит текущие записи."
                            else "Старые версии приложения не смогут открыть этот список. Обновите все устройства перед переключением.",
                            color = p.textSecondary, style = UiTextStyles.body)
                        FreshCutSecondaryButton(if (checked.active) "Вернуть V2" else "Включить V3",
                            { perform { cloud.switchListProtocol(checked); protocol = null; notify("Протокол списка изменён") } },
                            enabled = !busy && !listChanged)
                        FreshCutSecondaryButton("Повторить проверку",
                            { perform { protocol = cloud.previewListProtocol(row.id) } }, enabled = !busy && !listChanged)
                    }
                }
                val listGroup=directory.groups.firstOrNull { it.id==group }
                if(row!=null && listGroup!=null) {
                    val visibleMembers=directory.visibleMembers(listGroup,row.copy(membersVisibility=membersVisibility))
                    FreshCutSectionTitle("Участники")
                    visibleMembers.forEach { user ->
                        FreshCutListRow(R.drawable.ic_user_round,user.name,
                            (if(user.id==listGroup.owner) "Владелец" else if(user.admin) "Администратор" else "Участник") +
                                (if(user.id==me.id) " · Вы" else ""),showChevron=false)
                    }
                }
            }
        },required=busy,confirmButton={
            SheetEditorActions(
                onSave = { perform { cloud.saveList(row?.id,title,group,if(visibilityChanged) membersVisibility else null);notifyPending((if(row==null) "Список создан" else "Список изменён")+" · "+title.trim());closeListEditor() } },
                saveEnabled = !busy && title.isNotBlank() && (row==null || listChanged),
                onDelete = row?.takeIf(directory::canRemove)?.let { item -> { deletion = "Удалить список?" to suspend { cloud.removeList(item.id);notifyPending("Список удалён · ${item.name}");closeListEditor() } } },
                deleteEnabled = !busy && !listChanged,
                saveLabel = if (row == null) "Создать" else "Сохранить",
            )
        })
    }
    if(groupSheet) {
        val original = editingGroup
        val row = original?.let { current -> directory.groups.firstOrNull { it.id == current.id } }
        var title by remember(original?.id){mutableStateOf(original?.name.orEmpty())}
        var query by remember(original?.id, addingMembers){mutableStateOf("")}
        var chosen by remember(original?.id, addingMembers){mutableStateOf(emptySet<String>())}
        var discardName by remember(original?.id) { mutableStateOf(false) }
        var pendingRemoval by remember(original?.id) { mutableStateOf<CloudPerson?>(null) }
        var memberLimit by remember(original?.id, addingMembers, query) { mutableIntStateOf(5) }
        val manage = original == null || (row != null && directory.manages(row))
        val members = if(row == null) emptyList() else directory.visibleMembers(row)
        val memberIds = members.mapTo(HashSet()) { it.id }
        val available = directory.people.filter { it.active && it.id !in memberIds }
        val visible = available.filter { it.name.contains(query.trim(), ignoreCase = true) }.sortedBy { it.name }
        val nameChanged = manage && row != null && title.trim() != row.name
        val actionsEnabled = !busy && !nameChanged
        // Each internal step has its own sheet lifetime. A dismiss may return to
        // another step rather than remove the group editor from composition.
        key(pendingRemoval?.id, discardName, addingMembers) {
            AppSheet(onDismissRequest={
                if(!busy) {
                    when {
                        pendingRemoval != null -> pendingRemoval = null
                        discardName -> discardName = false
                        addingMembers -> { chosen = emptySet(); addingMembers = false }
                        nameChanged || (original == null && title.isNotBlank()) -> discardName = true
                        else -> groupSheet = false
                    }
                }
            },required=busy,hasUnsavedChanges=addingMembers && chosen.isNotEmpty(),containerColor=p.sheet,title={
                SheetHeader(when {
                    pendingRemoval != null -> "Исключить участника?"
                    discardName -> "Отменить изменения?"
                    addingMembers -> "Добавить участников"
                    original == null -> "Новая группа"
                    else -> "Группа"
                })
            },text={
                Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                    if (pendingRemoval != null) {
                        Text(pendingRemoval?.name.orEmpty(), color = p.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text("Участник потеряет доступ к общим спискам этой группы.", color = p.textSecondary, style = UiTextStyles.body)
                        FreshCutSecondaryButton("Отмена", { pendingRemoval = null }, enabled = !busy)
                    } else if (discardName) {
                        Text("Название не будет сохранено.", color = p.textSecondary, style = UiTextStyles.body)
                        FreshCutSecondaryButton("Продолжить редактирование", { discardName = false }, enabled = !busy)
                    } else if(addingMembers && row != null && manage) {
                        if(available.isNotEmpty()) {
                            ProductSearch(query, { query = it.take(100) }, hint = "Поиск пользователя")
                            visible.take(memberLimit).forEach { user ->
                                FreshCutListRow(R.drawable.ic_user_round,user.name,
                                    selected=user.id in chosen,showChevron=false,onClick={
                                        chosen=if(user.id in chosen) chosen-user.id else chosen+user.id
                                    })
                            }
                            if (visible.size > memberLimit) FreshCutSecondaryButton("Показать ещё", { memberLimit += 10 }, enabled = !busy)
                            if(query.isNotBlank() && visible.isEmpty()) FreshCutEmptyState(
                                R.drawable.ic_user_round, stringResource(R.string.empty_user_search_description),
                                fillAvailable = false, compact = true)
                        } else if(!me.admin) FreshCutEmptyState(
                            R.drawable.ic_user_round, stringResource(R.string.empty_users_description),
                            fillAvailable = false, compact = true)
                        if(me.admin) FreshCutListRow(R.drawable.ic_user_plus,"Создать пользователя",
                            showChevron=false,onClick={
                                createUserGroup=row.id;groupSheet=false;createUser=true
                            })
                    } else if(original != null && row == null) {
                        Text("Группа недоступна",color=p.textSecondary,style = UiTextStyles.body)
                    } else {
                        if(manage) SheetTextField(title,{title=it.take(100)},"Название", readOnly = busy)
                        else Text(row?.name.orEmpty(),color=p.text,fontSize=20.sp,fontWeight=FontWeight.SemiBold)
                        if (nameChanged) Text("Сохраните название перед другими действиями.", color = p.textSecondary, style = UiTextStyles.bodySmall)
                        if(row!=null) {
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                FreshCutSectionTitle("Участники · ${members.size}",Modifier.weight(1f))
                                if(manage) FreshCutToolbarAction(R.drawable.ic_user_plus,"Добавить участников",
                                    {addingMembers=true},primary=true,enabled=actionsEnabled)
                            }
                            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                members.forEach { user ->
                                    val owner=user.id==row.owner
                                    FreshCutListRow(R.drawable.ic_user_round,user.name,
                                        (if(owner) "Владелец" else if(!user.active) "Доступ отключён" else if(user.admin) "Администратор" else "Участник") + (if(user.id==me.id) " · Вы" else ""),
                                        showChevron=false,
                                        trailing=if(user.id==me.id && !adminOnly && directory.participates(row)) {{
                                            FreshCutToolbarAction(R.drawable.ic_log_out,"Выйти из группы",{
                                                groupSheet=false;leavingGroup=row
                                            },enabled=actionsEnabled)
                                        }} else if(manage && !owner && user.id!=me.id) {{ FreshCutToolbarAction(R.drawable.ic_close,
                                            "Исключить из группы",{pendingRemoval=user},enabled=actionsEnabled) }} else null)
                                }
                            }
                            if((adminOnly && manage) || directory.participates(row)) {
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                    FreshCutSectionTitle("Списки",Modifier.weight(1f))
                                    FreshCutToolbarAction(R.drawable.ic_plus,"Создать список",{
                                        groupSheet=false;editingList=null;newListGroup=row.id;listSheet=true
                                    },enabled=actionsEnabled && (directory.participates(row) || (adminOnly && manage)))
                                }
                                directory.lists.filter{it.group==row.id}.forEach{item ->
                                    FreshCutListRow(R.drawable.ic_list_check,item.name,selected=workspace?.listId==item.id,
                                        onClick=if(actionsEnabled && directory.manages(item)) {{groupSheet=false;editingList=item;newListGroup=row.id;listSheet=true}} else null)
                                }
                            }
                        }
                    }

                }
            },confirmButton={
                val removal = pendingRemoval
                if (removal != null) {
                    SheetActionButton(onClick = {
                        if (row != null && manage && removal.id != row.owner && removal.id in memberIds) perform {
                            cloud.member(row.id, removal.id, false)
                            notifyPending("Участник исключён · ${removal.name} · ${row.name}")
                            pendingRemoval = null
                        }
                    }, destructive = true, enabled = !busy && row != null && manage && removal.id != row.owner && removal.id in memberIds) {
                        Text("Исключить")
                    }
                } else if (discardName) {
                    SheetActionButton(onClick = { discardName = false; groupSheet = false }, enabled = !busy, destructive = true) {
                        Text("Не сохранять")
                    }
                } else if(addingMembers && row!=null && manage && available.isNotEmpty()) {
                    SheetActionButton(onClick={perform{
                        val selected=chosen.intersect(available.mapTo(HashSet()){it.id})
                        selected.forEach { cloud.member(row.id,it,true) }
                        if(selected.isNotEmpty()) notifyPending("Участники добавлены · ${row.name} · ${selected.size}")
                        addingMembers=false
                    }},enabled=!busy && chosen.isNotEmpty()){Text("Добавить · ${chosen.size}")}
                } else if(!addingMembers && manage) {
                    SheetEditorActions(
                        onSave = { perform { cloud.saveGroup(row?.id,title);notifyPending((if(row==null) "Группа создана" else "Группа изменена")+" · "+title.trim());groupSheet=false } },
                        saveEnabled = !busy && title.isNotBlank() && (original==null || nameChanged),
                        onDelete = row?.let { item -> { deletion = "Удалить группу?" to suspend { cloud.removeGroup(item.id);notifyPending("Группа удалена · ${item.name}");groupSheet=false } } },
                        deleteEnabled = actionsEnabled,
                        saveLabel = if(original==null) "Создать" else "Сохранить",
                    )
                }
            })
        }
    }
    leavingGroup?.let { row ->
        val owner = row.owner == me.id
        val candidates = directory.people.filter { it.id != me.id && it.active &&
            directory.members.any { member -> member.group == row.id && member.user == it.id } }
        var successor by remember(row.id) { mutableStateOf<String?>(null) }
        AppSheet(onDismissRequest={if(!busy){leavingGroup=null;editingGroup=row;groupSheet=true}},containerColor=p.sheet,
            title={SheetHeader("Выйти из группы?")},text={
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(row.name,color=p.text,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                    if(owner) {
                        Text(if(candidates.isEmpty()) "Вы единственный владелец. Добавьте участника для передачи владения или удалите группу."
                            else "Выберите нового владельца. Общие списки останутся у участников.",color=p.textSecondary,style = UiTextStyles.body)
                        candidates.forEach { user ->
                            FreshCutListRow(R.drawable.ic_user_round,user.name,selected=successor==user.id,showChevron=false,
                                onClick={successor=user.id})
                        }
                    } else Text("Общие списки больше не будут доступны. Ваши личные покупки сохранятся.",color=p.textSecondary,style = UiTextStyles.body)
                    Text("Перед выходом синхронизируем изменения. Требуется интернет.",color=p.textSecondary,style = UiTextStyles.caption)
                }
            },confirmButton={
                if(!owner || candidates.isNotEmpty()) SheetActionButton(onClick={perform{
                    cloud.leaveGroup(row.id,if(owner)successor else null)
                    leavingGroup=null;notify("Выход из группы · ${row.name}")
                }},enabled=!busy && (!owner || successor!=null),destructive=true){
                    Text(if(busy)"Синхронизация…" else if(owner)"Передать и выйти" else "Выйти")
                }
            })
    }
    if(adminOnly && me.admin) person?.let{row->
        val self = me.id == row.id
        val categories = expenseConfig?.forPerson(me)?.categories.orEmpty()
        val initialTracking = categories.associate { c -> c.id to (c.users.firstOrNull { it.userId == row.id }?.enabled == true) }
        var trackingOverrides by remember(row.id) { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
        val trackingChanges = trackingOverrides.filter { (id, enabled) -> id in initialTracking && initialTracking[id] != enabled }
        val trackingChanged = trackingChanges.isNotEmpty()
        var personName by remember(row){mutableStateOf(row.name)}
        var admin by remember(row){mutableStateOf(row.admin)}
        var active by remember(row){mutableStateOf(row.active)}
        var groupQuery by remember(row.id){mutableStateOf("")}
        var groupLimit by remember(row.id, groupQuery) { mutableIntStateOf(5) }
        val initialGroups = remember(row.id) {
            directory.members.filter { it.user == row.id }.map { it.group }.toSet()
        }
        var chosenGroups by remember(row.id) { mutableStateOf(initialGroups) }
        val profileChanged = personName.trim()!=row.name || (!self && (admin!=row.admin || active!=row.active))
        val groupsChanged = chosenGroups != initialGroups
        val personChanged = profileChanged || groupsChanged || trackingChanged
        AppSheet(onDismissRequest={person=null},hasUnsavedChanges=personChanged,required=busy,containerColor=p.sheet,title={SheetHeader(row.name)},text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap),
                    verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f)) {
                        SheetTextField(personName, { personName = it.take(50) }, "Имя", readOnly = busy)
                    }
                    Box(Modifier.heightIn(min = UiMetrics.fieldHeight), contentAlignment = Alignment.Center) {
                        FreshCutToolbarAction(R.drawable.ic_log_out, if (self) "Завершить другие сеансы" else "Завершить все сеансы",
                            { revokePerson = row }, enabled = !busy && !personChanged)
                    }
                }
                val roleField: @Composable () -> Unit = {
                    FilterSelect("Роль", if (admin) "Администратор" else "Пользователь",
                        if (self) listOf("Администратор") else listOf("Пользователь", "Администратор")) { if (!busy && !self) admin = it == 1 }
                }
                val accessField: @Composable () -> Unit = {
                    AppSwitchField("Доступ", if (active) "Разрешён" else "Запрещён", active,
                        { if (!self) active = it }, enabled = !busy && !self, description = "Доступ к приложению")
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth >= 336.dp && LocalDensity.current.fontScale <= 1.15f) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                            Box(Modifier.weight(1f)) { roleField() }
                            Box(Modifier.weight(1f)) { accessField() }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(UiMetrics.gap)) {
                            roleField()
                            accessField()
                        }
                    }
                }
                FreshCutSectionTitle("Дополнительные функции")
                if (categories.isNotEmpty()) categories.forEach { category ->
                    val enabled = trackingOverrides[category.id] ?: initialTracking[category.id] ?: false
                    AppSwitchField(category.name, if (enabled) "Включён" else "Выключен",
                        enabled, { trackingOverrides = trackingOverrides + (category.id to it) },
                        enabled = !busy && category.active, description = "Учёт расходов: ${category.name}")
                } else Text("Настройки расходов пока недоступны", color = p.textSecondary, style = UiTextStyles.bodySmall)
                if(row.active) {
                    FreshCutSectionTitle("Группы")
                    ProductSearch(groupQuery, { groupQuery = it.take(100) }, hint = "Найти группу")
                    val availableGroups = directory.groups.filter { group ->
                        directory.manages(group) && group.name.contains(groupQuery.trim(), ignoreCase = true)
                    }.sortedWith(compareByDescending<CloudGroup> { it.owner == row.id || it.id in initialGroups }
                        .thenBy { it.name.lowercase() }.thenBy { it.id })
                    if (availableGroups.isEmpty()) {
                        FreshCutEmptyState(R.drawable.ic_group,
                            if (groupQuery.isBlank()) "Нет доступных групп" else "Группы не найдены",
                            fillAvailable = false, compact = true)
                    }
                    availableGroups.take(groupLimit).forEach { g ->
                        val owner=g.owner==row.id
                        val included=owner || g.id in chosenGroups
                        FreshCutListRow(R.drawable.ic_group,g.name,selected=included,showChevron=false,
                            onClick=if(owner || busy)null else {{ chosenGroups = if(included) chosenGroups - g.id else chosenGroups + g.id }})
                    }
                    if (availableGroups.size > groupLimit) FreshCutSecondaryButton(
                        "Показать ещё · ${availableGroups.size - groupLimit}", { groupLimit += 10 }, enabled = !busy)
                }
            }
        },confirmButton={SheetSaveAction(onSave={perform{if (profileChanged) { if (self) cloud.renameSelf(personName) else cloud.updatePerson(row.id,personName,admin,active) }; trackingChanges.forEach { (category, enabled) -> cloud.setExpenseAccess(category, row.id, enabled) }; if (groupsChanged) cloud.savePersonGroups(row.id, initialGroups, chosenGroups);notify((if(!active && row.active) "Доступ отключён" else if(active && !row.active) "Доступ восстановлен" else "Пользователь изменён")+" · "+personName.trim());person=null}},valid=personChanged && personName.isNotBlank(),busy=busy)})
    }
    revokePerson?.let { target ->
        AppSheet(onDismissRequest={if(!busy) revokePerson=null},required=busy,containerColor=p.sheet,
            title={SheetHeader(if (target.id == me.id) "Завершить другие сеансы?" else "Завершить все сеансы?")},
            text={Text(if (target.id == me.id) "Текущий сеанс останется активным." else "${target.name} должен будет снова войти на всех устройствах.",color=p.textSecondary)},
            confirmButton={SheetActionButton(destructive=true,enabled=!busy,onClick={perform{
                if (target.id == me.id) cloud.signOutOtherSessions() else cloud.revokePersonSessions(target.id)
                revokePerson=null
                notify("Сеансы завершены · ${target.name}")
            }}){Text("Завершить сеансы")}})
    }
    discardEditor?.let { discard ->
        SheetDiscardConfirmation(onContinue = { discardEditor = null }, onDiscard = { discardEditor = null; discard() })
    }
    deletion?.let{(title,action)->
        AppSheet(onDismissRequest={deletion=null},containerColor=p.sheet,title={SheetHeader(title)},text={
            Text(if (title == "Удалить группу?") "Группа и все её списки будут удалены из общего доступа. Покупки на телефоне сохранятся." else "Покупки на телефоне сохранятся",color=p.textSecondary,style = UiTextStyles.body)
        },confirmButton={SheetActionButton(onClick={deletion=null;perform(action)},destructive=true,enabled=!busy){Text("Удалить")}})
    }
    if(me.admin && createUser) {
        var newName by remember { mutableStateOf("") }
        var newEmail by remember { mutableStateOf("") }
        var newPassword by remember { mutableStateOf("") }
        AppSheet(onDismissRequest={if(!busy){createUser=false;if(createUserGroup!=null){groupSheet=true;addingMembers=true};createUserGroup=null}},required=busy,containerColor=p.sheet,title={SheetHeader("Новый пользователь")},text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                SheetTextField(newName,{newName=it.take(50)},"Имя")
                SheetTextField(newEmail,{newEmail=it.take(254)},"Электронная почта",keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Email))
                SheetTextField(newPassword,{newPassword=it.take(128)},"Пароль",keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),visualTransformation=PasswordVisualTransformation())
            }
        },confirmButton={SheetActionButton(onClick={perform{
            val created=cloud.createPerson(newName,newEmail,newPassword)
            newPassword="";createUser=false
            val targetGroup=createUserGroup
            createUserGroup=null
            if(targetGroup!=null) {
                cloud.member(targetGroup,created.id,true)
                addingMembers=false
                groupSheet=true
            }
            notify("Пользователь создан · ${newName.trim()}" + (if(created.confirmationSent) "" else " · Письмо подтверждения не отправлено"))
            cloud.refresh()
        }},enabled=!busy && newName.isNotBlank() && newEmail.contains('@') && newPassword.length>=8){Text(if(busy)"Создание…" else "Создать")}})
    }
}
