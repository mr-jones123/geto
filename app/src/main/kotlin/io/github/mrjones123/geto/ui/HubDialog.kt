package io.github.mrjones123.geto.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.mrjones123.geto.hub.HfFile
import io.github.mrjones123.geto.hub.HfRepo
import java.io.File

private val RECOMMENDED_REPOS = listOf(
    "Ouro 1.4B" to "BrandeisPatrick/Ouro-1.4B-GGUF",
    "Ouro 1.4B Thinking" to "BrandeisPatrick/Ouro-1.4B-Thinking-GGUF",
    "Ouro 2.6B" to "BrandeisPatrick/Ouro-2.6B-GGUF",
    "Nanbeige 4.3 3B" to "Nanbeige/Nanbeige4.3-3B-GGUF",
    "LFM3 1.7B" to "LiquidAI/LFM3-1.7B-GGUF",
    "LFM3 VL 2B" to "LiquidAI/LFM3-VL-2B-GGUF",
    "Qwen 3.5 4B" to "unsloth/Qwen3.5-4B-GGUF",
)

/** Lists local models, searches Hugging Face GGUF repos by keyword, and downloads GGUF files. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HubDialog(
    query: String,
    repo: String,
    repos: List<HfRepo>,
    files: List<HfFile>,
    localModels: List<File>,
    activeModelName: String?,
    busy: Boolean,
    error: String?,
    progress: HfProgress?,
    onSearch: (String) -> Unit,
    onSelectRepo: (String) -> Unit,
    onBackToSearch: () -> Unit,
    onDownload: (HfFile) -> Unit,
    onSelectLocal: (File) -> Unit,
    onCancelDownload: () -> Unit,
    onClose: () -> Unit,
    fullScreen: Boolean = true,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(if (fullScreen) 0.dp else 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = if (fullScreen) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.fillMaxWidth(0.88f).widthIn(max = 720.dp).heightIn(max = 760.dp)
                },
                shape = if (fullScreen) RoundedCornerShape(0.dp) else RoundedCornerShape(20.dp),
                border = if (fullScreen) null else BorderStroke(1.dp, Color(0xff383838)),
            ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Models & Hugging Face", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onClose) { Text("Close") }
                }

                if (localModels.isNotEmpty()) {
                    Text(
                        "Downloaded on phone",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (file in localModels) {
                            val active = file.name == activeModelName
                            Surface(
                                onClick = { if (progress == null) onSelectLocal(file) },
                                shape = RoundedCornerShape(50),
                                color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Text(
                                    text = "${file.name} (${size(file.length())})",
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    HorizontalDivider()
                }

                var text by remember(query, repo) { mutableStateOf(repo.ifBlank { query }) }
                Text(
                    "Quick presets",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((label, presetRepo) in RECOMMENDED_REPOS) {
                        Surface(
                            onClick = {
                                if (!busy) {
                                    text = presetRepo
                                    onSelectRepo(presetRepo)
                                }
                            },
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = label,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Search keywords (e.g. ouro, qwen) or owner/repo") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { if (!busy) onSearch(text) }),
                    )
                    Button(onClick = { onSearch(text) }, enabled = !busy) { Text("Search") }
                }
                if (busy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                progress?.let { p ->
                    val total = if (p.total > 0) p.total else 1L
                    LinearProgressIndicator(
                        progress = { (p.bytes.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${p.path.substringAfterLast('/')}  ${size(p.bytes)} / ${size(p.total)}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onCancelDownload) { Text("Cancel") }
                    }
                }

                if (repo.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (repos.isNotEmpty()) {
                            TextButton(onClick = onBackToSearch, enabled = !busy) {
                                Glyph(Mark.Back, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Results")
                            }
                        }
                        Text(
                            text = repo,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(files) { file ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = progress == null && !busy) { onDownload(file) }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = file.path.substringAfterLast('/'),
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = size(file.sizeBytes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(repos) { item ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !busy) {
                                        text = item.id
                                        onSelectRepo(item.id)
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                            ) {
                                Text(
                                    text = item.id,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${formatCount(item.downloads)} downloads · ${item.likes} likes",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
        }
    }
}

internal fun formatCount(n: Long): String = when {
    n >= 1_000_000L -> "%.1fM".format(n / 1_000_000.0)
    n >= 1_000L -> "%.1fk".format(n / 1_000.0)
    else -> n.toString()
}

internal fun size(bytes: Long): String = when {
    bytes <= 0L -> "?"
    bytes >= 1_000_000_000L -> "%.2f GB".format(bytes / 1_000_000_000.0)
    else -> "%d MB".format(bytes / 1_000_000)
}
