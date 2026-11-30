package com.mok.buylist.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mok.buylist.R
import com.mok.buylist.ShoppingApp
import com.mok.buylist.ui.theme.LocalPalette
import kotlinx.coroutines.launch

@Composable
internal fun CloudShoppingRoot() {
    val app = LocalContext.current.applicationContext as ShoppingApp
    val p = LocalPalette.current
    val cloud = app.cloud
    val directory by cloud.directory.collectAsStateWithLifecycle()
    val current = cloud.workspace.collectAsStateWithLifecycle().value
    val signedIn by cloud.signedIn.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val prefs = remember { app.getSharedPreferences("onboarding", android.content.Context.MODE_PRIVATE) }
    var welcome by rememberSaveable { mutableStateOf(!prefs.getBoolean("seen",false) && app.localProfile.profile.value == null) }
    fun finishWelcome() { prefs.edit().putBoolean("seen",true).apply(); welcome = false }
    LaunchedEffect(signedIn) { if (signedIn) finishWelcome() }
    var selector by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var destination by rememberSaveable { mutableStateOf("LIST") }
    // Navigation belongs to the signed-in account, not to the active Room database.
    val profilePage = rememberSaveable(signedIn) { mutableStateOf("profile") }

    val selectedList = directory.lists.firstOrNull { it.id == current?.listId }
    val listName = selectedList?.name ?: com.mok.buylist.cloud.SupabaseCloud.PERSONAL_LIST_NAME
    val groupName = directory.groups.firstOrNull { it.id == selectedList?.group }?.name
    val listContext = listOfNotNull(groupName, listName).joinToString(" · ")
    val picker: @Composable () -> Unit = {
        if (directory.me != null && directory.accessibleLists.size > 1) {
            FreshCutToolbarAction(R.drawable.ic_list_switch, "Переключить список", {
                error=false;selector=true
            }, enabled=!busy)
        }
    }

    key(current?.namespace) {
        val owner = remember { object : ViewModelStoreOwner { override val viewModelStore=ViewModelStore() } }
        DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
        val factory = remember(current) {
            object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                    ShoppingViewModel(app,current) as T
            }
        }
        val model: ShoppingViewModel = viewModel(viewModelStoreOwner=owner,factory=factory)
        ShoppingScreen(model, initialDestination=destination, onDestinationChange={ destination=it },
            listName=listName, groupName=groupName, listContext=listContext, listPicker=picker, profilePage=profilePage)
    }
    if (welcome && !signedIn) AppSheet(onDismissRequest={finishWelcome()},containerColor=p.sheet,
        title={SheetHeader("Список покупок")},text={SupabasePanel(authOnly=true)},
        confirmButton={FreshCutSecondaryButton("Продолжить без входа",{finishWelcome()})})
    if (selector) AppSheet(onDismissRequest={if(!busy)selector=false},containerColor=p.sheet,title={SheetHeader("Списки покупок")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            fun choose(id:String) {
                if(busy)return
                busy=true;error=false
                scope.launch {
                    try { cloud.select(id);selector=false }
                    catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:Exception){error=true}
                    finally{busy=false}
                }
            }
            val personal = directory.accessibleLists.filter { it.group == null }
            if(personal.isNotEmpty()) FreshCutSectionTitle("Личные списки")
            personal.forEach { row -> FreshCutListRow(R.drawable.ic_list_check,row.name,
                selected=current?.listId==row.id,showChevron=false,onClick={choose(row.id)}) }
            directory.groups.filter{directory.participates(it)}.forEach { group ->
                val lists=directory.accessibleLists.filter{it.group==group.id}
                if(lists.isNotEmpty()) {
                    FreshCutSectionTitle(group.name)
                    lists.forEach { row -> FreshCutListRow(R.drawable.ic_list_check,row.name,
                        selected=current?.listId==row.id,showChevron=false,onClick={choose(row.id)}) }
                }
            }
            if(error)Text("Не удалось открыть список",color=p.error,fontSize=13.sp)
        }
    },confirmButton={})
}
