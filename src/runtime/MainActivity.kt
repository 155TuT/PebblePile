package com.pebblepile.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pebblepile.android.model.ItemStatus
import com.pebblepile.android.service.CoreApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private enum class Page { Home, Setup, Search, Settings, Memory, Rules, Data, Api, Connectors }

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

// A process starts a fresh session. Rotation within it restores the current destination.
private val processSession = UUID.randomUUID().toString()

internal class ExternalLaunchGuard {
    var returning = false
        private set

    fun launch(action: () -> Unit) {
        action()
        returning = true
    }

    fun resumed() { returning = false }
}

internal val LocalExternalLaunch = staticCompositionLocalOf { ExternalLaunchGuard() }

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
    }
    val density = LocalDensity.current
    val adjustedDensity = remember(density, settings.textScale) {
        Density(density.density, density.fontScale * settings.textScale.multiplier)
    }
    var shareTargetChosen by rememberSaveable(pendingShare?.operationId) { mutableStateOf(false) }
    var shareConversationId by rememberSaveable(pendingShare?.operationId) { mutableStateOf<String?>(null) }
    val external = remember { ExternalLaunchGuard() }
    val owner = LocalLifecycleOwner.current
    val lifecycle = owner.lifecycle
    val window = (owner as? ComponentActivity)?.window
    val view = LocalView.current
    val dark = when (settings.colorMode) {
        PebbleColorMode.SYSTEM -> isSystemInDarkTheme()
        PebbleColorMode.LIGHT -> false
        PebbleColorMode.DARK -> true
    }
    DisposableEffect(window, view, dark) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        val oldStatus = bars?.isAppearanceLightStatusBars
        val oldNavigation = bars?.isAppearanceLightNavigationBars
        @Suppress("DEPRECATION")
        val oldColors = window?.let { it.statusBarColor to it.navigationBarColor }
        if (android.os.Build.VERSION.SDK_INT < 35 && window != null) {
            val color = (if (dark) nightPalette else dayPalette).Sand.toArgb()
            @Suppress("DEPRECATION")
            window.statusBarColor = color
            @Suppress("DEPRECATION")
            window.navigationBarColor = color
        }
        bars?.isAppearanceLightStatusBars = !dark
        bars?.isAppearanceLightNavigationBars = !dark
        onDispose {
            if (android.os.Build.VERSION.SDK_INT < 35 && window != null && oldColors != null) {
                @Suppress("DEPRECATION")
                window.statusBarColor = oldColors.first
                @Suppress("DEPRECATION")
                window.navigationBarColor = oldColors.second
            }
            if (oldStatus != null) bars.isAppearanceLightStatusBars = oldStatus
            if (oldNavigation != null) bars.isAppearanceLightNavigationBars = oldNavigation
        }
    }
    var launch by rememberSaveable { mutableStateOf(0) }
    DisposableEffect(lifecycle) {
        var stopped = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> stopped = true
                Lifecycle.Event.ON_START -> {
                    if (stopped && !external.returning) launch++
                    stopped = false
                }
                Lifecycle.Event.ON_RESUME -> external.resumed()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    CompositionLocalProvider(LocalDensity provides adjustedDensity, LocalExternalLaunch provides external) {
        PebbleComponentTheme(dark = dark) {
            key(processSession, launch) {
                PebbleApp(
                    api = api,
                    homeTitle = homeTitle,
                    settings = settings,
                    onSettingsChange = { updated ->
                        settings = updated
                        store.save(updated)
                    },
                    pendingShare = pendingShare,
                    confirmShareTarget = { active ->
                        if (!shareTargetChosen) {
                            shareConversationId = active
                            shareTargetChosen = true
                        }
                        shareConversationId
                    },
                    onShareConsumed = onShareConsumed,
                )
            }
        }
    }
}

@Composable
private fun PebbleApp(
    api: CoreApi,
    homeTitle: String,
    settings: PebbleSettings,
    pendingShare: PendingShare?,
    confirmShareTarget: (String?) -> String?,
    onSettingsChange: (PebbleSettings) -> Unit,
    onShareConsumed: (PendingShare) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    val welcomeStore = remember(context) { WelcomeSettingsStore(context) }
    var routes by rememberSaveable {
        mutableStateOf(if (pendingShare == null && !welcomeStore.read().guideFinished) arrayOf(Page.Home, Page.Setup) else arrayOf(Page.Home))
    }
    var memoryRecord by rememberSaveable { mutableStateOf<String?>(null) }
    var tagsRecord by rememberSaveable { mutableStateOf<String?>(null) }
    var dataRecord by rememberSaveable { mutableStateOf<String?>(null) }
    val backDispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val currentRoute = routes.last()
    val pages = rememberSaveableStateHolder()
    fun navigate(route: Page) {
        if (route == routes.last()) return
        // Reopening search or settings from a result returns to that existing page.
        val previous = routes.indexOfLast { it == route }
        routes = if (route != Page.Home && previous >= 0) routes.copyOfRange(0, previous + 1)
            else routes + route
    }
    fun openPanel(panel: NotebookPanel, record: String? = null) {
        val page = when (panel) {
            NotebookPanel.Memory -> { memoryRecord = record; Page.Memory }
            NotebookPanel.Tags -> { tagsRecord = record; Page.Rules }
            NotebookPanel.Data -> { dataRecord = record; Page.Data }
        }
        pages.removeState(page.name)
        navigate(page)
    }
    fun returnToPrevious() {
        if (routes.size <= 1) return
        if (currentRoute == Page.Setup) welcomeStore.dismissGuide()
        pages.removeState(routes.last().name)
        routes = routes.copyOfRange(0, routes.lastIndex)
    }
    val drafts = remember(context) { CaptureDraftStore(context) }
    var conversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var focusRecordId by rememberSaveable { mutableStateOf<String?>(null) }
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

    fun openConversation(id: String?, focus: String? = null) {
        conversationId = id
        focusRecordId = focus
        drawerOpen = false
        navigate(Page.Home)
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
        val coverHome = drawerOpen && currentRoute == Page.Home && pendingShare == null
        BackHandler(enabled = !coverHome && pendingShare == null && (routes.size > 1 || conversationId != null)) {
            if (routes.size > 1) returnToPrevious() else openConversation(null)
        }
        Column(Modifier.fillMaxSize().then(if (coverHome) Modifier.clearAndSetSemantics {} else Modifier)) {
            if (currentRoute != Page.Setup) PebbleTopBar(
                title = when (currentRoute) {
                    Page.Home -> ""
                    Page.Setup -> "使用设置"
                    Page.Search -> "搜索"
                    Page.Api -> "API 接入"
                    Page.Connectors -> "连接器"
                    Page.Settings -> "设置"
                    Page.Memory -> "记忆与偏好"
                    Page.Rules -> "标签核对"
                    Page.Data -> "本地数据"
                },
                modifier = Modifier.padding(horizontal = PebbleVisuals.pageMargin),
                leading = {
                    if (currentRoute == Page.Home) {
                        PebbleIconButton(PebbleGlyph.Library, "打开对话侧栏", { drawerOpen = true }, tint = PebbleVisuals.Moss)
                    } else {
                        PebbleIconButton(PebbleGlyph.Back, "返回", {
                            if (backDispatcher != null) backDispatcher.onBackPressed() else returnToPrevious()
                        })
                    }
                },
                trailing = {
                    if (currentRoute == Page.Home && !drawerOpen) {
                        PebbleIconButton(PebbleGlyph.Settings, "设置", {
                            navigate(Page.Settings)
                        })
                    }
                },
            )

            pages.SaveableStateProvider(currentRoute.name) {
                when (currentRoute) {
                    Page.Home -> {
                        val origin = conversationId
                        key(origin) {
                            val draft = rememberCaptureDraft(drafts, origin)
                            HomeEntryScreen(
                                api = api, conversationId = origin, focusRecordId = focusRecordId,
                                onFocusHandled = { focusRecordId = null },
                                onConversationEmpty = {
                                    // The drawer owns its pending delete. Keep it open as Room removes its last turn.
                                    if (origin != null && drawerOpen) drafts.save(CaptureDraft(), origin)
                                    if (origin != null && !drawerOpen) drafts.recoverConversation(origin)
                                    conversationId = null
                                    focusRecordId = null
                                },
                                draft = draft,
                                onDraftChange = { next -> drafts.saveText(next, origin) },
                                onOpenRecord = { id -> openConversation(origin, id) },
                                onMessage = ::showToast,
                                onManage = ::openPanel,
                                onSaved = { thread, record ->
                                    openConversation(thread, record)
                                },
                            )
                        }
                    }
                    Page.Search -> {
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
                            onOpen = ::openConversation,
                            onOpenConversation = { openConversation(it) },
                        )
                    }
                    Page.Setup -> SetupGuideScreen(onFinish = ::returnToPrevious)
                    Page.Settings -> {
                        SettingsHomeScreen(
                            settings = settings,
                            onSettingsChange = onSettingsChange,
                            onOpenMemory = { openPanel(NotebookPanel.Memory) },
                            onOpenRules = { openPanel(NotebookPanel.Tags) },
                            onOpenData = { openPanel(NotebookPanel.Data) },
                            onOpenApi = { navigate(Page.Api) },
                            onOpenConnectors = { navigate(Page.Connectors) },
                            onOpenSetup = { navigate(Page.Setup) },
                        )
                    }
                    Page.Api -> { ModelApiSettingsScreen() }
                    Page.Connectors -> { ConnectorSettingsScreen(api) }
                    Page.Memory -> {
                        MemorySettingsScreen(api, ::openConversation, memoryRecord, onOpenTags = { openPanel(NotebookPanel.Tags, it) })
                    }
                    Page.Rules -> {
                        TagRulesScreen(api, ::openConversation, tagsRecord)
                    }
                    Page.Data -> {
                        DataManagementScreen(api, dataRecord, ::openConversation, ::showToast)
                    }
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
                RecordDrawer(api, homeTitle, conversationId, { drawerOpen = false },
                    onOpen = { openConversation(it) }, onNew = {
                        routes = arrayOf(Page.Home)
                        openConversation(null)
                    },
                    onSearch = { navigate(Page.Search) },
                    onDeleted = { removed ->
                        drafts.save(CaptureDraft(), removed)
                        if (conversationId == removed) { conversationId = null; focusRecordId = null }
                    })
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
                val target = confirmShareTarget(conversationId)
                scope.launch(Dispatchers.Main.immediate) {
                    shareFailure = null
                    val receipt = try {
                        withContext(Dispatchers.IO) {
                            api.recordTurn(pendingShare.text, "android_share", pendingShare.operationId, target)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        shareFailure = failure.message ?: "保存失败，请重试"
                        return@launch
                    } finally {
                        shareSaving = false
                    }
                    if (receipt.success && receipt.conversationId != null && receipt.recordId != null) {
                        onShareConsumed(pendingShare)
                        showToast("记录已保存")
                        openConversation(receipt.conversationId, receipt.recordId)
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
