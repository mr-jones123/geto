package io.github.mrjones123.geto.ui

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.mrjones123.geto.agent.ToolCall

private val GetoColors = lightColorScheme(
    primary = Color(0xFF2F5D50),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E8E0),
    onPrimaryContainer = Color(0xFF0E2A22),
    secondary = Color(0xFF5C5A55),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDEAE3),
    onSecondaryContainer = Color(0xFF1C1B19),
    background = Color(0xFFFAF8F4),
    onBackground = Color(0xFF1C1B19),
    surface = Color(0xFFFAF8F4),
    onSurface = Color(0xFF1C1B19),
    surfaceVariant = Color(0xFFEDEAE3),
    onSurfaceVariant = Color(0xFF5C5A55),
    outline = Color(0xFFB8B4AC),
    error = Color(0xFFB3261E),
    onError = Color.White,
)

/** The one screen: what was said, what the model is doing, and the composer. */
@Composable
fun ChatScreen(viewModel: ChatViewModel = viewModel()) {
    val state by viewModel.state.collectAsState()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::pickFolder)
    }
    val pickModel = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::pickModel)
    }
    MaterialTheme(colorScheme = GetoColors) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                Header(
                    modelName = state.modelName,
                    loadingModel = state.loadingModel,
                    folderName = state.folderName,
                    onPickModel = { pickModel.launch(arrayOf("*/*")) },
                    onPickFolder = { pickFolder.launch(null) },
                    onOpenHub = viewModel::openHub,
                    device = state.device,
                    draftName = state.draftName,
                    lookaheadEnabled = state.lookaheadEnabled,
                    onCycleDevice = viewModel::cycleDevice,
                    onToggleLookahead = viewModel::toggleLookahead,
                )
                state.perf?.let { perf ->
                    Text(
                        text = perf,
                        modifier = Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.notice?.let { notice ->
                    NoticeCard(notice, onDismiss = viewModel::dismissNotice)
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (state.messages.isEmpty() && state.streaming.isBlank()) {
                        EmptyState(hasModel = state.modelName != null, hasFolder = state.folderName != null)
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(vertical = 8.dp),
                        ) {
                            items(state.messages) { message ->
                                MessageRow(message, onSavePreviewHtml = viewModel::saveAndPreviewHtml)
                            }
                            if (state.streaming.isNotBlank()) {
                                item { MessageRow(ChatMessage(ChatRole.ASSISTANT, state.streaming)) }
                            }
                        }
                    }
                }
                state.pendingApproval?.let { call ->
                    ApprovalCard(call, onAnswer = viewModel::resolveApproval)
                }
                Composer(busy = state.busy, onSend = viewModel::send, onStop = viewModel::stop)
            }
        }
    }
    state.previewUrl?.let { url ->
        PreviewDialog(url, onClose = viewModel::closePreview)
    }
    if (state.hubOpen) {
        HubDialog(
            repo = state.hubRepo,
            files = state.hubFiles,
            localModels = state.localModels,
            activeModelName = state.modelName,
            busy = state.hubBusy,
            error = state.hubError,
            progress = state.hubProgress,
            onBrowse = viewModel::browseRepo,
            onDownload = viewModel::downloadHf,
            onSelectLocal = viewModel::selectLocalModel,
            onCancelDownload = viewModel::cancelDownload,
            onClose = viewModel::closeHub,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(
    modelName: String?,
    loadingModel: Boolean,
    folderName: String?,
    onPickModel: () -> Unit,
    onPickFolder: () -> Unit,
    onOpenHub: () -> Unit,
    device: String,
    draftName: String?,
    lookaheadEnabled: Boolean,
    onCycleDevice: () -> Unit,
    onToggleLookahead: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Geto",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Chip(
                label = when {
                    loadingModel -> "Loading model..."
                    modelName != null -> modelName
                    else -> "Pick a model"
                },
                active = modelName != null,
                onClick = onPickModel,
            )
            Chip(
                label = folderName?.let { "Folder: $it" } ?: "Pick a folder",
                active = folderName != null,
                onClick = onPickFolder,
            )
            Chip(label = "Hugging Face", active = false, onClick = onOpenHub)
            Chip(
                label = if (draftName != null) "$device + DFlash2" else "Device: $device",
                active = draftName != null || device != "CPU",
                onClick = onCycleDevice,
            )
            Chip(
                label = if (lookaheadEnabled) "Lookahead: w16s3" else "Lookahead: Off",
                active = lookaheadEnabled,
                onClick = onToggleLookahead,
            )
        }
    }
}

@Composable
private fun Chip(label: String, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (active) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EmptyState(hasModel: Boolean, hasFolder: Boolean) {
    val hint = when {
        !hasModel && !hasFolder -> "Pick a model and a folder, then ask for a page."
        !hasModel -> "Pick a GGUF model file to begin."
        !hasFolder -> "Pick a folder where the page will live."
        else -> "Ask for a page. The model writes files in your folder and previews them here."
    }
    Box(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = hint,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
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
private fun MessageRow(message: ChatMessage, onSavePreviewHtml: ((String) -> Unit)? = null) {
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
            val htmlSnippet = remember(message.text) {
                if (onSavePreviewHtml != null) RichContent.extractFirstHtml(message.text) else null
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                if (RichContent.hasRichContent(message.text)) {
                    RichMessageView(message.text)
                } else {
                    Text(
                        text = message.text,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                if (htmlSnippet != null && onSavePreviewHtml != null) {
                    Row(modifier = Modifier.padding(top = 4.dp)) {
                        FilledTonalButton(onClick = { onSavePreviewHtml(htmlSnippet) }) {
                            Text("Save & Preview HTML")
                        }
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
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        },
        update = { web ->
            if (web.tag != html) {
                web.tag = html
                web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        },
    )
}

@Composable
private fun ApprovalCard(call: ToolCall, onAnswer: (Boolean) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Run ${call.name}?", style = MaterialTheme.typography.titleSmall)
            Text(
                text = call.args.toString(),
                modifier = Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(onClick = { onAnswer(false) }) { Text("Decline") }
                Button(onClick = { onAnswer(true) }) { Text("Run") }
            }
        }
    }
}

@Composable
private fun Composer(busy: Boolean, onSend: (String) -> Unit, onStop: () -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.weight(1f),
            enabled = !busy,
            placeholder = { Text("Ask Geto to do something") },
            shape = RoundedCornerShape(24.dp),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
            maxLines = 4,
        )
        if (busy) {
            FilledTonalButton(onClick = onStop, shape = RoundedCornerShape(24.dp)) { Text("Stop") }
        } else {
            Button(
                onClick = {
                    onSend(text)
                    text = ""
                },
                enabled = text.isNotBlank(),
                shape = RoundedCornerShape(24.dp),
            ) { Text("Send") }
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
