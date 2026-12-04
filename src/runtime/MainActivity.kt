package com.pebblepile.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private const val HOME_ROUTE = "home"
private const val SEARCH_ROUTE = "search"
private const val API_ROUTE = "settings/api"
private const val CONNECTORS_ROUTE = "settings/connectors"
private const val DETAIL_ROUTE = "detail/{recordId}"
private const val SETTINGS_ROUTE = "settings"
private const val MEMORY_ROUTE = "settings/memory"
private const val RULES_ROUTE = "settings/rules"
private const val DATA_ROUTE = "settings/data"

internal data class PendingShare(val text: String, val operationId: String)
private data class UiToast(val message: String, val state: PebbleFeedbackState)

internal val StringSetSaver = Saver<Set<String>, ArrayList<String>>(
    save = { ArrayList(it) },
    restore = { it.toSet() },
)

class MainActivity : ComponentActivity() {
    private var pendingShare by mutableStateOf<PendingShare?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            acceptShare(intent)
        } else {
            val text = savedInstanceState.getString("shareText")
            val id = savedInstanceState.getString("shareOperationId")
            if (text != null && id != null) pendingShare = PendingShare(text, id)
        }
        setContent {
            PebbleClientContent(pendingShare = pendingShare, onShareConsumed = { consumed ->
                if (pendingShare == consumed) pendingShare = null
            })
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptShare(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingShare?.let {
            outState.putString("shareText", it.text)
            outState.putString("shareOperationId", it.operationId)
        }
    }

    private fun acceptShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            if (!text.isNullOrBlank()) pendingShare = PendingShare(text, UUID.randomUUID().toString())
        }
    }
}

@Composable
internal fun PebbleClientContent(
    homeTitle: String = "叠石",
    pendingShare: PendingShare? = null,
    onShareConsumed: (PendingShare) -> Unit = {},
) {
    val application = LocalContext.current.applicationContext as PebblePileApplication
    val api = application.coreApi
    val store = remember(application) { PebbleSettingsStore(application) }
    var settings by remember(store) { mutableStateOf(store.load()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        settings = store.load()
        api.setAutoOrganize(settings.autoOrganize)
    }
    val density = LocalDensity.current
    val adjustedDensity = remember(density, settings.textScale) {
        Density(density.density, density.fontScale * settings.textScale.multiplier)
    }
    CompositionLocalProvider(LocalDensity provides adjustedDensity) {
        PebbleComponentTheme {
            PebbleApp(
                api = api,
                homeTitle = homeTitle,
                settings = settings,
                onSettingsChange = { updated ->
                    settings = updated
                    store.save(updated)
                    api.setAutoOrganize(updated.autoOrganize)
                },
                pendingShare = pendingShare,
                onShareConsumed = onShareConsumed,
            )
        }
    }
}

@Composable
private fun PebbleApp(
    api: CoreApi,
    homeTitle: String,
    settings: PebbleSettings,
    pendingShare: PendingShare?,
    onSettingsChange: (PebbleSettings) -> Unit,
    onShareConsumed: (PendingShare) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: HOME_ROUTE
    val context = LocalContext.current.applicationContext
    val drafts = remember(context) { CaptureDraftStore(context) }
    var draft by remember(drafts) { mutableStateOf(drafts.load()) }
    fun updateDraft(next: CaptureDraft) {
        draft = next
        drafts.save(next)
    }
    var toast by remember { mutableStateOf<UiToast?>(null) }
    var shareSaving by remember(pendingShare?.operationId) { mutableStateOf(false) }
    var shareFailure by remember(pendingShare?.operationId) { mutableStateOf<String?>(null) }

    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    val drawerState = rememberSaveableStateHolder()
    var libraryQuery by rememberSaveable { mutableStateOf("") }
    var libraryTags by rememberSaveable(stateSaver = StringSetSaver) { mutableStateOf(emptySet()) }
    var libraryPerson by rememberSaveable { mutableStateOf<String?>(null) }
    var libraryStatus by rememberSaveable { mutableStateOf<ItemStatus?>(null) }

    fun showToast(message: String, state: PebbleFeedbackState = PebbleFeedbackState.SAVED) {
        toast = UiToast(message, state)
    }

    fun openRecord(recordId: String) {
        navController.navigate("detail/$recordId") { launchSingleTop = true }
    }

    LaunchedEffect(toast) {
        if (toast != null) {
            delay(3_600)
            toast = null
        }
    }

    Box(
        Modifier.fillMaxSize().background(PebbleVisuals.Sand)
            .safeDrawingPadding().imePadding()
    ) {
        val coverHome = drawerOpen && currentRoute == HOME_ROUTE && pendingShare == null
        Column(Modifier.fillMaxSize().then(if (coverHome) Modifier.clearAndSetSemantics {} else Modifier)) {
            PebbleTopBar(
                title = when (currentRoute) {
                    HOME_ROUTE -> ""
                    SEARCH_ROUTE -> "搜索"
                    API_ROUTE -> "API 接入"
                    CONNECTORS_ROUTE -> "连接器"
                    SETTINGS_ROUTE -> "设置"
                    MEMORY_ROUTE -> "记忆与偏好"
                    RULES_ROUTE -> "标签与规则"
                    DATA_ROUTE -> "本地数据"
                    else -> "记录详情"
                },
                modifier = Modifier.padding(horizontal = PebbleVisuals.pageMargin),
                leading = {
                    if (currentRoute == HOME_ROUTE) {
                        PebbleIconButton(PebbleGlyph.Library, "打开记录侧栏", { drawerOpen = true }, tint = PebbleVisuals.Moss)
                    } else {
                        PebbleIconButton(PebbleGlyph.Back, "返回", { navController.popBackStack() })
                    }
                },
                trailing = {
                    if (currentRoute == HOME_ROUTE && !drawerOpen) {
                        PebbleIconButton(PebbleGlyph.Search, "搜索记录", {
                            navController.navigate(SEARCH_ROUTE) { launchSingleTop = true }
                        })
                    }
                },
            )

            NavHost(
                navController = navController,
                startDestination = HOME_ROUTE,
                modifier = Modifier.fillMaxSize(),
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
                popEnterTransition = { EnterTransition.None },
                popExitTransition = { ExitTransition.None },
            ) {
                composable(HOME_ROUTE) {
                    HomeEntryScreen(
                        api = api,
                        draft = draft,
                        onDraftChange = ::updateDraft,
                        onOpenRecord = ::openRecord,
                        onMessage = ::showToast,
                        onSaved = { updateDraft(CaptureDraft()) },
                        inferenceAssistEnabled = settings.inferenceAssist,
                    )
                }
                composable(SEARCH_ROUTE) {
                    RecordSearchScreen(
                        api = api,
                        query = libraryQuery,
                        onQueryChange = { libraryQuery = it },
                        selectedTags = libraryTags,
                        onSelectedTagsChange = { libraryTags = it },
                        selectedPerson = libraryPerson,
                        onSelectedPersonChange = { libraryPerson = it },
                        selectedStatus = libraryStatus,
                        onSelectedStatusChange = { libraryStatus = it },
                        onOpen = ::openRecord,
                    )
                }
                composable(
                    route = DETAIL_ROUTE,
                    arguments = listOf(navArgument("recordId") { type = NavType.StringType })
                ) { entry ->
                    RecordDetailScreen(
                        api = api,
                        recordId = entry.arguments?.getString("recordId").orEmpty(),
                        inferenceAssistEnabled = settings.inferenceAssist,
                        onMessage = ::showToast,
                        onDeleted = {
                            navController.popBackStack()
                        },
                    )
                }
                composable(SETTINGS_ROUTE) {
                    SettingsHomeScreen(
                        settings = settings,
                        onSettingsChange = onSettingsChange,
                        onOpenMemory = { navController.navigate(MEMORY_ROUTE) },
                        onOpenRules = { navController.navigate(RULES_ROUTE) },
                        onOpenData = { navController.navigate(DATA_ROUTE) },
                        onOpenApi = { navController.navigate(API_ROUTE) },
                        onOpenConnectors = { navController.navigate(CONNECTORS_ROUTE) },
                    )
                }
                composable(API_ROUTE) { ModelApiSettingsScreen() }
                composable(CONNECTORS_ROUTE) { ConnectorSettingsScreen(api) }
                composable(MEMORY_ROUTE) {
                    MemorySettingsScreen(api, ::openRecord)
                }
                composable(RULES_ROUTE) {
                    TagRulesScreen(api)
                }
                composable(DATA_ROUTE) {
                    DataManagementScreen(api)
                }
            }
        }

        toast?.takeUnless { coverHome }?.let {
            PebbleToast(
                it.message,
                it.state.icon,
                Modifier.align(Alignment.BottomCenter).padding(24.dp),
                tone = it.state.ink,
            )
        }
        if (coverHome) {
            drawerState.SaveableStateProvider("record_drawer") {
                RecordDrawer(api, homeTitle, { drawerOpen = false }, ::openRecord,
                    onSearch = { navController.navigate(SEARCH_ROUTE) },
                    onSettings = { navController.navigate(SETTINGS_ROUTE) })
            }
        }
    }

    if (pendingShare != null) {
        PebbleDialog(
            title = "保存分享内容",
            onDismiss = { if (!shareSaving) onShareConsumed(pendingShare) },
            confirmLabel = if (shareSaving) "保存中…" else "确认保存",
            confirmEnabled = !shareSaving,
            onConfirm = {
                if (shareSaving) return@PebbleDialog
                shareSaving = true
                scope.launch(Dispatchers.Main.immediate) {
                    shareFailure = null
                    val receipt = try {
                        withContext(Dispatchers.IO) {
                            api.recordExperience(pendingShare.text, "android_share", pendingShare.operationId)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        shareFailure = failure.message ?: "保存失败，请重试"
                        return@launch
                    } finally {
                        shareSaving = false
                    }
                    if (receipt.success && receipt.recordId != null) {
                        onShareConsumed(pendingShare)
                        showToast("记录已保存")
                        openRecord(receipt.recordId)
                        scope.launch { api.requestNoteReply(receipt.recordId)?.let { showToast(it, PebbleFeedbackState.FAILED) } }
                    } else {
                        shareFailure = receipt.message
                    }
                }
            },
        ) {
            PebbleText("以下文字将作为一条新记录保存：", color = PebbleVisuals.Muted)
            PebbleQuote(pendingShare.text, source = "来自其他应用")
            shareFailure?.let { PebbleFeedback(PebbleFeedbackState.FAILED, detail = it) }
        }
    }
}
