package io.github.mrjones123.geto.ui

import io.github.mrjones123.geto.agent.ToolCall
import io.github.mrjones123.geto.hub.HfFile
import io.github.mrjones123.geto.hub.HfRepo
import io.github.mrjones123.geto.llm.AUTO
import io.github.mrjones123.geto.llm.DEVICE_CPU
import java.io.File

enum class ChatRole { USER, ASSISTANT, TOOL }

data class ChatMessage(
    val role: ChatRole,
    val text: String,
    val thinking: String = "",
)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val streaming: String = "",
    val busy: Boolean = false,
    val threads: List<ThreadSummary> = emptyList(),
    val activeThreadId: String? = null,
    val pendingApproval: ToolCall? = null,
    val previewUrl: String? = null,
    val modelName: String? = null,
    val loadingModel: Boolean = false,
    val folderName: String? = null,
    val notice: String? = null,
    val hubOpen: Boolean = false,
    val hubQuery: String = "",
    val hubRepo: String = "",
    val hubRepos: List<HfRepo> = emptyList(),
    val hubBusy: Boolean = false,
    val hubFiles: List<HfFile> = emptyList(),
    val hubError: String? = null,
    val hubProgress: HfProgress? = null,
    /** The persisted selection: [AUTO] or one of the raw backend names in [devices]. */
    val mode: String = AUTO,
    /** The backend the loaded model actually runs on: a raw backend name, never [AUTO]. */
    val device: String = DEVICE_CPU,
    /** The raw backend choices; [AUTO] is not one of them. */
    val devices: List<String> = emptyList(),
    val draftName: String? = null,
    val perf: String? = null,
    /** Auto paused starting turns while the device is too hot or too low on memory. */
    val paused: Boolean = false,
    /** What Auto did for the last route, for the screen. */
    val routeNote: String? = null,
    val localModels: List<File> = emptyList(),
    val lookaheadEnabled: Boolean = false,
)

data class HfProgress(val path: String, val bytes: Long, val total: Long)
