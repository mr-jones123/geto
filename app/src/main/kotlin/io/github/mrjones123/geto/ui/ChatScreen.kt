package io.github.mrjones123.geto.ui

import android.graphics.Color as AndroidColor
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.mrjones123.geto.agent.ToolCall
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Ink = Color(0xff090909)
private val Panel = Color(0xff191919)
private val Line = Color(0xff383838)
private val Muted = Color(0xffababab)
private val OrbitColors = darkColorScheme(
    primary = Color.White, onPrimary = Ink, primaryContainer = Line, onPrimaryContainer = Color.White,
    background = Ink, onBackground = Color.White, surface = Ink, onSurface = Color.White,
    surfaceVariant = Panel, onSurfaceVariant = Muted, surfaceTint = Ink, outline = Muted,
    error = Color.White, errorContainer = Panel, onErrorContainer = Color.White,
    secondaryContainer = Panel, onSecondaryContainer = Color.White,
)
private fun mono(size: Int) = TextStyle(fontFamily = FontFamily.Monospace, fontSize = size.sp, lineHeight = (size * 1.45).sp)
private val OrbitType = Typography(
    bodySmall = mono(12), bodyMedium = mono(14), bodyLarge = mono(15),
    labelSmall = mono(11), labelMedium = mono(12), labelLarge = mono(14),
    titleSmall = mono(14), titleMedium = mono(16), titleLarge = mono(18),
)
private enum class Sheet { Model, Session, Backend }
private fun deviceLabel(raw: String) = when (raw) {
    "HTP0" -> "Hexagon"
    "GPUOpenCL" -> "Adreno"
    else -> raw
}

private val ChatUiState.route: String
    get() = when {
        paused -> "Paused"
        mode == "Auto" -> "Auto · ${deviceLabel(device)}"
        else -> deviceLabel(device)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(active: Sheet, state: ChatUiState, viewModel: ChatViewModel,
                          show: (Sheet?) -> Unit, folder: () -> Unit, model: () -> Unit) {
    val locked = state.locked
    val route = state.route
    ModalBottomSheet(onDismissRequest = { show(null) }, containerColor = Panel,
        sheetMaxWidth = 560.dp,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 12.dp)) {
            Text(when (active) {
                Sheet.Model -> "Local model"
                Sheet.Backend -> "Backend"
                Sheet.Session -> "Session"
            }, style = mono(21))
            Spacer(Modifier.height(12.dp))
            if (locked) Text("Wait for the current task to finish before changing settings.", style = mono(12), color = Muted)
            when (active) {
                Sheet.Model -> {
                    state.modelName?.let { Text(it, style = mono(13), color = Muted) }
                    state.draftName?.let { Text("Draft: $it", style = mono(12), color = Muted) }
                    if (state.localModels.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Downloaded on phone", style = mono(12), color = Muted)
                        for (file in state.localModels) {
                            val label = if (file.name == state.modelName) "${file.name}  ✓" else file.name
                            Option(label, Mark.File, !locked) {
                                show(null)
                                viewModel.selectLocalModel(file)
                            }
                        }
                    }
                    Option("Choose GGUF file", Mark.File, !locked) {
                        show(null)
                        model()
                    }
                    Option("Hugging Face", Mark.Search, !locked) { show(null); viewModel.openHub() }
                }
                Sheet.Backend -> {
                    Text("Auto responds to heat and memory pressure between tasks.", style = mono(13), color = Muted)
                    for (name in listOf("Auto") + state.devices) {
                        val label = if (name == "Hybrid") "Hybrid (unstable)" else deviceLabel(name)
                        Option(if (name == state.mode) "$label  ✓" else label, Mark.Chip, !locked) {
                            show(null)
                            viewModel.selectDevice(name)
                        }
                    }
                }
                Sheet.Session -> {
                    Option("Model", Mark.File) { show(Sheet.Model) }
                    Option(state.folderName ?: "Select folder", Mark.Folder, !locked) { show(null); folder() }
                    Option(route, Mark.Chip) { show(Sheet.Backend) }
                    Option(
                        if (state.lookaheadEnabled) "Lookahead · w16s3  ✓" else "Lookahead · Off",
                        Mark.Chip,
                        !locked,
                    ) { viewModel.toggleLookahead() }
                    state.perf?.let { Text("Last generation\n$it", Modifier.padding(vertical = 16.dp), style = mono(12), color = Muted) }
                }
            }
        }
    }
}

private val ChatUiState.locked: Boolean
    get() = busy || loadingModel || hubProgress != null

@Composable
fun ChatScreen(viewModel: ChatViewModel = viewModel()) {
    val state by viewModel.state.collectAsState()
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    var text by rememberSaveable { mutableStateOf("") }
    var confirmClearAll by rememberSaveable { mutableStateOf(false) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::pickFolder)
    }
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::pickModel)
    }
    val locked = state.locked
    val route = state.route
    fun submit(prompt: String) {
        text = prompt
        focus.clearFocus()
        when {
            locked || state.paused -> return
            state.modelName == null -> sheet = Sheet.Model
            state.folderName == null -> pickFolder.launch(null)
            else -> {
                viewModel.send(prompt)
                text = ""
            }
        }
    }
    MaterialTheme(colorScheme = OrbitColors, typography = OrbitType) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val layout = computeScreenLayout(maxWidth.value.toInt(), maxHeight.value.toInt())
            val mainContent: @Composable () -> Unit = {
                ChatMainPane(
                    state = state,
                    layout = layout,
                    text = text,
                    onTextChange = { text = it },
                    locked = locked,
                    route = route,
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    onOpenSheet = { sheet = it },
                    onNewThread = viewModel::newThread,
                    onDismissNotice = viewModel::dismissNotice,
                    onSubmit = ::submit,
                    onStop = viewModel::stop,
                    onPickFolder = { pickFolder.launch(null) },
                    onSavePreviewHtml = viewModel::saveAndPreviewHtml,
                )
            }
            if (layout.permanentDrawer) {
                PermanentNavigationDrawer(
                    drawerContent = {
                        PermanentDrawerSheet(
                            drawerContainerColor = Panel,
                            drawerContentColor = Color.White,
                            modifier = Modifier.width(292.dp),
                        ) {
                            Row(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(1f)) {
                                    ThreadsDrawerBody(
                                        threads = state.threads,
                                        activeThreadId = state.activeThreadId,
                                        locked = locked,
                                        onNewChat = viewModel::newThread,
                                        onSelect = viewModel::selectThread,
                                        onDelete = viewModel::deleteThread,
                                        onRequestClearAll = { confirmClearAll = true },
                                    )
                                }
                                VerticalDivider(color = Line)
                            }
                        }
                    },
                    content = mainContent,
                )
            } else {
                ModalNavigationDrawer(
                    drawerState = drawerState,
                    drawerContent = {
                        ModalDrawerSheet(
                            drawerContainerColor = Panel,
                            drawerContentColor = Color.White,
                            modifier = Modifier.widthIn(max = 310.dp),
                        ) {
                            ThreadsDrawerBody(
                                threads = state.threads,
                                activeThreadId = state.activeThreadId,
                                locked = locked,
                                onNewChat = {
                                    viewModel.newThread()
                                    scope.launch { drawerState.close() }
                                },
                                onSelect = { id ->
                                    viewModel.selectThread(id)
                                    scope.launch { drawerState.close() }
                                },
                                onDelete = viewModel::deleteThread,
                                onRequestClearAll = { confirmClearAll = true },
                            )
                        }
                    },
                    content = mainContent,
                )
            }
            sheet?.let { active ->
                SettingsSheet(active, state, viewModel, { sheet = it },
                    { pickFolder.launch(null) }, { pickModel.launch(arrayOf("*/*")) })
            }
            state.pendingApproval?.let { ApprovalCard(it, viewModel::resolveApproval) }
            state.previewUrl?.let { PreviewDialog(it, viewModel::closePreview) }
            if (confirmClearAll) {
                AlertDialog(
                    onDismissRequest = { confirmClearAll = false },
                    containerColor = Panel,
                    title = { Text("Delete all threads?", style = mono(18)) },
                    text = { Text("This permanently deletes all saved conversations on this device.", style = mono(13), color = Muted) },
                    dismissButton = { TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") } },
                    confirmButton = {
                        Button(onClick = {
                            confirmClearAll = false
                            viewModel.deleteAllThreads()
                            scope.launch { drawerState.close() }
                        }) { Text("Delete all") }
                    },
                )
            }
            if (state.hubOpen) HubDialog(
                query = state.hubQuery,
                repo = state.hubRepo,
                repos = state.hubRepos,
                files = state.hubFiles,
                localModels = state.localModels,
                activeModelName = state.modelName,
                busy = state.hubBusy,
                error = state.hubError,
                progress = state.hubProgress,
                onSearch = viewModel::browseRepo,
                onSelectRepo = viewModel::openHfRepo,
                onBackToSearch = viewModel::backToHubSearch,
                onDownload = viewModel::downloadHf,
                onSelectLocal = viewModel::selectLocalModel,
                onCancelDownload = viewModel::cancelDownload,
                onClose = viewModel::closeHub,
                fullScreen = layout.dialogFullScreen,
            )
        }
    }
}

@Composable
private fun ChatMainPane(
    state: ChatUiState,
    layout: ScreenLayout,
    text: String,
    onTextChange: (String) -> Unit,
    locked: Boolean,
    route: String,
    onOpenDrawer: () -> Unit,
    onOpenSheet: (Sheet) -> Unit,
    onNewThread: () -> Unit,
    onDismissNotice: () -> Unit,
    onSubmit: (String) -> Unit,
    onStop: () -> Unit,
    onPickFolder: () -> Unit,
    onSavePreviewHtml: (String) -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = if (layout.permanentDrawer) 14.dp else 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!layout.permanentDrawer) {
                    IconButton(onClick = onOpenDrawer) {
                        Glyph(Mark.Menu, Modifier.size(21.dp).semantics { contentDescription = "Conversations" })
                    }
                }
                TextButton(onClick = { onOpenSheet(Sheet.Model) }, modifier = Modifier.weight(1f, fill = false)) {
                    val label = when {
                        state.loadingModel -> "Loading model…"
                        else -> state.modelName?.removeSuffix(".gguf") ?: "Pick a model"
                    }
                    Text(label, Modifier.weight(1f, false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(6.dp))
                    Glyph(Mark.Down, Modifier.size(16.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onNewThread,
                        enabled = !locked && state.messages.isNotEmpty(),
                    ) {
                        Glyph(
                            Mark.Plus,
                            Modifier.size(20.dp).semantics { contentDescription = "New chat" },
                            color = if (!locked && state.messages.isNotEmpty()) Color.White else Muted,
                        )
                    }
                    IconButton(onClick = { onOpenSheet(Sheet.Session) }) {
                        Glyph(Mark.Settings, Modifier.size(21.dp).semantics { contentDescription = "Session settings" })
                    }
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .widthIn(max = layout.contentMaxWidthDp.dp),
            ) {
                state.notice?.let { NoticeCard(it, onDismissNotice) }
                state.routeNote?.let { Text(it, Modifier.padding(horizontal = 18.dp), style = mono(12), color = Muted) }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (state.messages.isEmpty() && state.streaming.isEmpty()) {
                        Home(onSubmit, twoPane = layout.twoPaneHome)
                    } else {
                        Conversation(state, onSavePreviewHtml = onSavePreviewHtml)
                    }
                }
                Composer(text, onTextChange, state.busy, !locked && !state.paused, { onSubmit(text) }, onStop)
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onPickFolder, enabled = !locked, modifier = Modifier.weight(1f)) {
                        Glyph(Mark.Folder, Modifier.size(16.dp), Muted)
                        Spacer(Modifier.width(8.dp))
                        Text(state.folderName ?: "Pick folder", Modifier.weight(1f), style = mono(12), color = Muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { onOpenSheet(Sheet.Backend) }) {
                        Glyph(Mark.Chip, Modifier.size(17.dp), Muted)
                        Text("  $route", style = mono(12), color = Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ThreadsDrawerBody(
    threads: List<ThreadSummary>,
    activeThreadId: String?,
    locked: Boolean,
    onNewChat: () -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onRequestClearAll: () -> Unit,
) {
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Threads", style = mono(18))
                Surface(
                    onClick = onNewChat,
                    enabled = !locked,
                    shape = RoundedCornerShape(10.dp),
                    color = Ink,
                    border = BorderStroke(1.dp, Line),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Glyph(Mark.Plus, Modifier.size(14.dp), if (locked) Muted else Color.White)
                        Text("New", style = mono(12), color = if (locked) Muted else Color.White)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = Line)
            if (threads.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("No saved conversations yet.", style = mono(12), color = Muted)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(threads, key = { it.id }) { thread ->
                        val active = thread.id == activeThreadId
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) Line else Color.Transparent,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !locked) { onSelect(thread.id) }
                                    .padding(start = 10.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = thread.title,
                                        style = mono(13),
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${thread.messageCount} msgs · ${formatTimestamp(thread.updatedAt)}",
                                        style = mono(11),
                                        color = Muted,
                                        maxLines = 1,
                                    )
                                }
                                IconButton(
                                    onClick = { onDelete(thread.id) },
                                    enabled = !locked,
                                ) {
                                    Glyph(
                                        Mark.Trash,
                                        Modifier.size(16.dp).semantics { contentDescription = "Delete thread" },
                                        color = Muted,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (threads.size > 1) {
                HorizontalDivider(color = Line)
                TextButton(
                    onClick = onRequestClearAll,
                    enabled = !locked,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Delete all threads", style = mono(12), color = Muted)
                }
            }
        }
}

private fun formatTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}

@Composable
private fun Home(submit: (String) -> Unit, twoPane: Boolean = false) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (twoPane) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                OrbitArt(Modifier.weight(0.45f).heightIn(min = 200.dp, max = 360.dp).fillMaxHeight(0.75f))
                Column(
                    Modifier.weight(0.55f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center,
                ) {
                    HomePrompts(submit)
                }
            }
        } else {
            val artworkHeight = (maxHeight - 305.dp).coerceIn(140.dp, 360.dp)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                OrbitArt(Modifier.fillMaxWidth().height(artworkHeight))
                Column(Modifier.fillMaxWidth().widthIn(max = 620.dp).padding(horizontal = 22.dp, vertical = 18.dp)) {
                    HomePrompts(submit)
                }
            }
        }
    }
}

@Composable
private fun HomePrompts(submit: (String) -> Unit) {
    Text("geto_", style = mono(52).copy(letterSpacing = (-3).sp))
    Text("What should we work on?", color = Muted, style = mono(14))
    Spacer(Modifier.height(18.dp))
    Option("Summarize this project", Mark.File) { submit("Summarize this project.") }
    Option("Find open TODOs", Mark.Search) { submit("Find open TODOs in this project.") }
    Option("Run unit tests", Mark.Terminal) { submit("Run the unit tests and report any failures.") }
}

@Composable
private fun Option(label: String, mark: Mark, enabled: Boolean = true, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(enabled = enabled, onClick = action),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Glyph(mark, Modifier.size(20.dp))
        Text(label, Modifier.weight(1f), style = mono(14), color = if (enabled) Color.White else Muted)
        Glyph(Mark.Diagonal, Modifier.size(16.dp), Muted)
    }
    HorizontalDivider(color = Line)
}

@Composable
private fun Conversation(state: ChatUiState, onSavePreviewHtml: (String) -> Unit) {
    val list = rememberLazyListState()
    val streaming = state.streaming.isNotBlank()
    LaunchedEffect(state.messages.size, streaming) {
        list.scrollToItem(if (streaming) state.messages.size else state.messages.lastIndex.coerceAtLeast(0))
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        items(state.messages) { MessageRow(it, isStreaming = false, onSavePreviewHtml = onSavePreviewHtml) }
        if (streaming) {
            item {
                MessageRow(
                    message = ChatMessage(ChatRole.ASSISTANT, state.streaming),
                    isStreaming = true,
                    onSavePreviewHtml = onSavePreviewHtml,
                )
            }
        } else if (state.busy) {
            item { Text("Working…", style = mono(12), color = Muted) }
        }
    }
}

@Composable
private fun NoticeCard(notice: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = notice,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

@Composable
private fun ThinkingAccordion(thinking: String, isThinking: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val label = when {
        isThinking -> "Thinking…"
        expanded -> "Hide thinking"
        else -> "Thought · Tap to view"
    }
    Surface(
        onClick = { expanded = !expanded },
        shape = RoundedCornerShape(10.dp),
        color = Panel,
        border = BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = mono(12), color = Muted)
                Text(if (expanded) "▲" else "▼", style = mono(10), color = Muted)
            }
            if (expanded && thinking.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                HorizontalDivider(color = Line)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = thinking,
                    style = mono(12),
                    color = Muted,
                )
            }
        }
    }
}

@Composable
private fun MessageRow(
    message: ChatMessage,
    isStreaming: Boolean,
    onSavePreviewHtml: (String) -> Unit,
) {
    when (message.role) {
        ChatRole.USER -> Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Surface(
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                Text(
                    text = message.text,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        ChatRole.ASSISTANT -> {
            val parsed = remember(message.text, message.thinking, isStreaming) {
                ThinkingParser.parse(message.text, explicitReasoning = message.thinking, streaming = isStreaming)
            }
            val answer = parsed.answer
            val htmlSnippet = remember(answer) { RichContent.extractFirstHtml(answer) }
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (parsed.thinking.isNotBlank() || parsed.isThinking) {
                    ThinkingAccordion(parsed.thinking, parsed.isThinking)
                }
                if (answer.isNotBlank()) {
                    if (RichContent.hasRichContent(answer)) {
                        RichMessageView(answer)
                    } else {
                        MarkdownView(answer)
                    }
                }
                if (htmlSnippet != null) {
                    Surface(
                        onClick = { onSavePreviewHtml(htmlSnippet) },
                        shape = RoundedCornerShape(10.dp),
                        color = Panel,
                        border = BorderStroke(1.dp, Line),
                    ) {
                        Text(
                            text = "Save & Preview HTML",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            style = mono(12),
                            color = Color.White,
                        )
                    }
                }
            }
        }
        ChatRole.TOOL -> Text(
            text = message.text,
            modifier = Modifier.fillMaxWidth().padding(start = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RichMessageView(text: String) {
    val html = remember(text) { RichContent.renderHtml(text) }
    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(AndroidColor.TRANSPARENT)
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.loadsImagesAutomatically = false
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
                tag = html
            }
        },
        update = { web ->
            if (web.tag != html) {
                web.loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
                web.tag = html
            }
        },
    )
}

@Composable
private fun ApprovalCard(call: ToolCall, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) }, containerColor = Panel,
        title = { Text("Shell · Allow once?", style = mono(18)) },
        text = {
            Text(call.args["command"] ?: call.args.toString(),
                Modifier.verticalScroll(rememberScrollState()), style = mono(14))
        },
        dismissButton = { TextButton(onClick = { onAnswer(false) }) { Text("Deny") } },
        confirmButton = { Button(onClick = { onAnswer(true) }) { Text("Allow once") } },
    )
}

@Composable
private fun Composer(text: String, change: (String) -> Unit, busy: Boolean, ready: Boolean,
                     send: () -> Unit, stop: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(Panel, shape)
        .border(1.dp, Line, shape).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(text, change, Modifier.weight(1f), textStyle = mono(16).copy(color = Color.White),
            maxLines = 4, cursorBrush = SolidColor(Color.White), decorationBox = { field ->
                Box {
                    if (text.isEmpty()) Text("Ask Geto…", color = Muted, style = mono(15))
                    field()
                }
            })
        if (busy) TextButton(onClick = stop) { Text("Stop") }
        else Surface(onClick = send, enabled = ready && text.isNotBlank(), color = Color.White,
            modifier = Modifier.size(48.dp).semantics { contentDescription = "Send" }, shape = RoundedCornerShape(11.dp)) {
            Box(contentAlignment = Alignment.Center) { Glyph(Mark.Send, Modifier.size(22.dp), Ink) }
        }
    }
}

@Composable
private fun PreviewDialog(url: String, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Preview", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = WebViewClient()
                        }
                    },
                    update = { web ->
                        if (web.url != url) web.loadUrl(url)
                    },
                )
            }
        }
    }
}
