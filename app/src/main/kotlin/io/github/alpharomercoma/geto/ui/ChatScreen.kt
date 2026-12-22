package io.github.alpharomercoma.geto.ui

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.alpharomercoma.geto.agent.ToolCall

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
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { pickModel.launch(arrayOf("*/*")) }) {
                    Text(
                        state.modelName?.let { "Model: $it" }
                            ?: if (state.loadingModel) "Loading model..." else "Pick a model",
                    )
                }
                TextButton(onClick = { pickFolder.launch(null) }) {
                    Text(state.folderName?.let { "Folder: $it" } ?: "Pick a folder")
                }
            }
            state.notice?.let { notice ->
                Text(notice, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.messages) { message -> MessageRow(message) }
                if (state.streaming.isNotBlank()) {
                    item { MessageRow(ChatMessage(ChatRole.ASSISTANT, state.streaming)) }
                }
            }
            state.pendingApproval?.let { call ->
                ApprovalCard(call, onAnswer = viewModel::resolveApproval)
            }
            var text by remember { mutableStateOf("") }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                TextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    enabled = !state.busy,
                    placeholder = { Text("Ask for a website") },
                )
                if (state.busy) {
                    Button(onClick = viewModel::stop) { Text("Stop") }
                } else {
                    Button(
                        onClick = {
                            viewModel.send(text)
                            text = ""
                        },
                        enabled = text.isNotBlank(),
                    ) { Text("Send") }
                }
            }
        }
    }
    state.previewUrl?.let { url ->
        PreviewDialog(url, onClose = viewModel::closePreview)
    }
}

@Composable
private fun MessageRow(message: ChatMessage) {
    val color = when (message.role) {
        ChatRole.USER -> MaterialTheme.colorScheme.surfaceContainerHigh
        ChatRole.ASSISTANT -> MaterialTheme.colorScheme.surfaceContainer
        ChatRole.TOOL -> MaterialTheme.colorScheme.surface
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(color)
            .padding(10.dp),
    ) {
        if (message.role == ChatRole.TOOL) {
            Text(
                text = message.text,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = if (message.role == ChatRole.USER) FontFamily.Default else FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun ApprovalCard(call: ToolCall, onAnswer: (Boolean) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Run ${call.name}?", style = MaterialTheme.typography.titleSmall)
        Text(
            text = call.args.toString(),
            modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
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

@Composable
private fun PreviewDialog(url: String, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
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
