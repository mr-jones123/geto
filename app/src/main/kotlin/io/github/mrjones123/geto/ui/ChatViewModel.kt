package io.github.mrjones123.geto.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.mrjones123.geto.agent.Agent
import io.github.mrjones123.geto.agent.AgentEvent
import io.github.mrjones123.geto.agent.DeleteFileTool
import io.github.mrjones123.geto.agent.ListFilesTool
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.PreviewTool
import io.github.mrjones123.geto.agent.ReadFileTool
import io.github.mrjones123.geto.agent.RunCommandTool
import io.github.mrjones123.geto.agent.SearchFilesTool
import io.github.mrjones123.geto.agent.ToolCall
import io.github.mrjones123.geto.agent.WriteFileTool
import io.github.mrjones123.geto.hub.Hf
import io.github.mrjones123.geto.hub.HfDownloader
import io.github.mrjones123.geto.hub.HfFile
import okhttp3.OkHttpClient
import io.github.mrjones123.geto.llm.DEVICE_CPU
import io.github.mrjones123.geto.llm.DEVICE_HYBRID
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.llm.deviceOptions
import io.github.mrjones123.geto.llm.findDraft
import io.github.mrjones123.geto.preview.Preview
import io.github.mrjones123.geto.project.DirectoryProject
import io.github.mrjones123.geto.project.Project
import io.github.mrjones123.geto.project.SafProject
import io.github.mrjones123.geto.shell.LocalShell
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

enum class ChatRole { USER, ASSISTANT, TOOL }

data class ChatMessage(val role: ChatRole, val text: String)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val streaming: String = "",
    val busy: Boolean = false,
    val pendingApproval: ToolCall? = null,
    val previewUrl: String? = null,
    val modelName: String? = null,
    val loadingModel: Boolean = false,
    val folderName: String? = null,
    val notice: String? = null,
    val hubOpen: Boolean = false,
    val hubRepo: String = "",
    val hubBusy: Boolean = false,
    val hubFiles: List<HfFile> = emptyList(),
    val hubError: String? = null,
    val hubProgress: HfProgress? = null,
    val device: String = DEVICE_CPU,
    val devices: List<String> = emptyList(),
    val draftName: String? = null,
    val perf: String? = null,
    val localModels: List<File> = emptyList(),
    val lookaheadEnabled: Boolean = false,
)

data class HfProgress(val path: String, val bytes: Long, val total: Long)

/** Everything the one screen needs, wired by hand. */
class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("geto", Context.MODE_PRIVATE)
    private val llm = NativeLlama(application.applicationInfo.nativeLibraryDir)
    private val shell = LocalShell(application.applicationInfo.nativeLibraryDir, File(application.filesDir, "bin"))
    private val modelsDir = File(application.filesDir, "models")
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val downloads = HfDownloader(http, modelsDir)
    private val history = mutableListOf<Message>()
    private var project: Project? = null
    private var preview: Preview? = null
    private var approval: CompletableDeferred<Boolean>? = null
    private var previewJob: Job? = null

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    init {
        val available = deviceOptions(llm.devices().map { it.substringBefore(':') })
        val wanted = prefs.getString(KEY_DEVICE, null) ?: DEVICE_CPU
        val chosen = if (wanted in available) wanted else DEVICE_CPU
        applyDevice(chosen)
        val savedLookahead = prefs.getBoolean(KEY_LOOKAHEAD, false)
        applyLookahead(savedLookahead)
        _state.update { it.copy(device = chosen, devices = available, localModels = listLocalModels(), lookaheadEnabled = savedLookahead) }
        val savedFolder = prefs.getString(KEY_FOLDER, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (savedFolder != null) {
            openFolder(savedFolder)
        }
        if (project == null) {
            openDefaultWorkspace()
        }
        val savedModel = prefs.getString(KEY_MODEL, null)
        if (savedModel != null && File(savedModel).isFile) loadModel(savedModel)
    }

    private fun listLocalModels(): List<File> =
        modelsDir.listFiles()?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) }?.sortedBy { it.name }.orEmpty()

    private fun openDefaultWorkspace() {
        val dir = File(getApplication<Application>().filesDir, "projects/default").apply { mkdirs() }
        val opened = DirectoryProject(dir)
        project = opened
        preview?.close()
        val next = Preview(opened)
        preview = next
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            next.url.collect { url -> _state.update { it.copy(previewUrl = url) } }
        }
        _state.update { it.copy(folderName = "default") }
    }

    private fun applyLookahead(enabled: Boolean) {
        if (enabled) {
            NativeLlama.setEnv("GETO_LOOKAHEAD_MIN_SUFFIX", "3")
            llm.greedy = true
            llm.lookaheadRows = 16
            llm.lookaheadMode = "replay"
        } else {
            llm.greedy = false
            llm.lookaheadRows = 0
        }
    }

    fun toggleLookahead() {
        val next = !_state.value.lookaheadEnabled
        prefs.edit().putBoolean(KEY_LOOKAHEAD, next).apply()
        applyLookahead(next)
        _state.update { it.copy(lookaheadEnabled = next) }
    }

    fun selectLocalModel(file: File) {
        if (!file.isFile) return
        prefs.edit().putString(KEY_MODEL, file.absolutePath).apply()
        _state.update { it.copy(hubOpen = false) }
        loadModel(file.absolutePath)
    }

    fun saveAndPreviewHtml(html: String) {
        val activeProject = project ?: return
        val activePreview = preview ?: return
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    activeProject.write("index.html", html)
                }
                activePreview.show("index.html")
            }.onFailure { e ->
                _state.update { it.copy(notice = "Could not preview HTML: ${e.message}") }
            }
        }
    }

    /** Sets the backend before the next load: CPU for no offload, anything else for all layers. */
    private fun applyDevice(name: String) {
        llm.device = when (name) {
            DEVICE_CPU -> null
            DEVICE_HYBRID -> DEVICE_HYBRID
            else -> name
        }
        llm.gpuLayers = if (name == DEVICE_CPU) 0 else 99
    }

    /** Cycles through the registered devices and reloads the model on the new one. */
    fun cycleDevice() {
        val state = _state.value
        if (state.devices.isEmpty()) return
        val index = state.devices.indexOf(state.device)
        val next = state.devices[(index + 1) % state.devices.size]
        prefs.edit().putString(KEY_DEVICE, next).apply()
        applyDevice(next)
        _state.update { it.copy(device = next) }
        val path = prefs.getString(KEY_MODEL, null)
        if (llm.isLoaded && path != null && File(path).isFile) loadModel(path)
    }

    fun pickModel(uri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            _state.update { it.copy(loadingModel = true, notice = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = displayName(app, uri)
                    require(name.lowercase().endsWith(".gguf")) {
                        "That is not a GGUF model file ($name). Pick a file ending in .gguf."
                    }
                    val dir = File(app.filesDir, "models").apply { mkdirs() }
                    val target = File(dir, name)
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("Could not read the model file.")
                    target.absolutePath
                }
            }
            result.onSuccess { path ->
                prefs.edit().putString(KEY_MODEL, path).apply()
                loadModel(path)
            }.onFailure { e ->
                _state.update { it.copy(loadingModel = false, notice = "Could not copy the model: ${e.message}") }
            }
        }
    }

    private fun loadModel(path: String) {
        val draft = findDraft(path)
        llm.draftPath = draft?.absolutePath
        // An attached draft follows the target device, hybrid included.
        applyDevice(_state.value.device)
        viewModelScope.launch {
            _state.update { it.copy(loadingModel = true, notice = null, draftName = draft?.name) }
            runCatching { llm.load(path) }
                .onSuccess {
                    _state.update { it.copy(loadingModel = false, modelName = File(path).name, localModels = listLocalModels()) }
                }
                .onFailure { e ->
                    _state.update {
                        it.copy(loadingModel = false, modelName = null, notice = "Could not load the model: ${e.message}")
                    }
                }
        }
    }

    fun openHub() {
        _state.update { it.copy(hubOpen = true, localModels = listLocalModels()) }
    }

    fun closeHub() {
        downloads.cancel()
        _state.update { it.copy(hubOpen = false, hubBusy = false, hubError = null, hubProgress = null) }
    }

    fun browseRepo(input: String) {
        val repo = Hf.repoId(input)
            ?: return _state.update {
                it.copy(hubError = "Use owner/name, like Qwen/Qwen2.5-1.5B-Instruct-GGUF.")
            }
        viewModelScope.launch {
            _state.update {
                it.copy(hubBusy = true, hubError = null, hubRepo = repo, hubFiles = emptyList())
            }
            runCatching { withContext(Dispatchers.IO) { Hf.listGguf(http, repo) } }
                .onSuccess { files -> _state.update { it.copy(hubBusy = false, hubFiles = files) } }
                .onFailure { e -> _state.update { it.copy(hubBusy = false, hubError = e.message) } }
        }
    }

    fun downloadHf(file: HfFile) {
        val repo = _state.value.hubRepo
        viewModelScope.launch {
            _state.update {
                it.copy(hubError = null, hubProgress = HfProgress(file.path, 0, file.sizeBytes))
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    downloads.download(repo, file.path) { bytes, total ->
                        _state.update { it.copy(hubProgress = HfProgress(file.path, bytes, total)) }
                    }
                }
            }.onSuccess { target ->
                prefs.edit().putString(KEY_MODEL, target.absolutePath).apply()
                _state.update { it.copy(hubOpen = false, hubProgress = null, hubFiles = emptyList()) }
                loadModel(target.absolutePath)
            }.onFailure { e ->
                _state.update { it.copy(hubProgress = null, hubError = e.message ?: "Download failed.") }
            }
        }
    }

    fun cancelDownload() = downloads.cancel()

    fun pickFolder(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        prefs.edit().putString(KEY_FOLDER, uri.toString()).apply()
        openFolder(uri)
    }

    private fun openFolder(uri: Uri) {
        val opened = SafProject(getApplication(), uri)
        if (!opened.ready) {
            _state.update { it.copy(notice = "That folder is not available any more. Pick it again.") }
            return
        }
        project = opened
        preview?.close()
        val next = Preview(opened)
        preview = next
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            next.url.collect { url -> _state.update { it.copy(previewUrl = url) } }
        }
        _state.update { it.copy(folderName = folderLabel(uri)) }
    }

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || _state.value.busy) return
        val activeProject = project
        if (activeProject == null) {
            _state.update { it.copy(notice = "Pick a project folder first.") }
            return
        }
        if (!llm.isLoaded) {
            _state.update { it.copy(notice = "Pick a model file first.") }
            return
        }
        val activePreview = preview ?: return
        val tools = listOf(
            ListFilesTool(activeProject),
            ReadFileTool(activeProject),
            WriteFileTool(activeProject),
            DeleteFileTool(activeProject),
            SearchFilesTool(activeProject),
            RunCommandTool(activeProject, shell),
            PreviewTool(activeProject, activePreview),
        )
        _state.update {
            it.copy(busy = true, notice = null, messages = it.messages + ChatMessage(ChatRole.USER, trimmed))
        }
        viewModelScope.launch {
            val agent = Agent(
                llm = llm,
                tools = tools,
                onEvent = { event -> onEvent(event) },
                approve = { call -> askApproval(call) },
            )
            val reply = runCatching { agent.turn(history, trimmed) }
                .getOrElse { e -> "Something went wrong: ${e.message}" }
            _state.update { s ->
                s.copy(
                    busy = false,
                    streaming = "",
                    messages = if (reply.isNotBlank()) s.messages + ChatMessage(ChatRole.ASSISTANT, reply) else s.messages,
                    perf = llm.lastStats?.line(),
                )
            }
        }
    }

    private fun onEvent(event: AgentEvent) {
        when (event) {
            is AgentEvent.Token -> _state.update { it.copy(streaming = it.streaming + event.text) }
            is AgentEvent.ToolCalled -> _state.update { s ->
                s.copy(
                    streaming = "",
                    messages = s.messages + ChatMessage(ChatRole.TOOL, "${event.call.name} ${event.call.args.toString().take(400)}"),
                )
            }
            is AgentEvent.ToolRan -> _state.update { s ->
                s.copy(messages = s.messages + ChatMessage(ChatRole.TOOL, "  " + short(event.result.text)))
            }
            is AgentEvent.Declined -> Unit
        }
    }

    private fun short(text: String): String {
        val first = text.lineSequence().firstOrNull().orEmpty()
        return if (first.length > 300) first.take(300) + "..." else first
    }

    private suspend fun askApproval(call: ToolCall): Boolean {
        val answer = CompletableDeferred<Boolean>()
        approval = answer
        _state.update { it.copy(pendingApproval = call) }
        return try {
            answer.await()
        } finally {
            approval = null
            _state.update { it.copy(pendingApproval = null) }
        }
    }

    fun resolveApproval(allowed: Boolean) {
        approval?.complete(allowed)
    }

    fun stop() {
        llm.cancel()
        approval?.complete(false)
    }

    fun closePreview() {
        preview?.hide()
    }

    fun dismissNotice() {
        _state.update { it.copy(notice = null) }
    }

    override fun onCleared() {
        llm.unload()
        preview?.close()
        super.onCleared()
    }

    companion object {
        private const val KEY_MODEL = "model"
        private const val KEY_FOLDER = "folder"
        private const val KEY_DEVICE = "device"
        private const val KEY_LOOKAHEAD = "lookahead"

        private fun displayName(context: Context, uri: Uri): String {
            val queried = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull()
            return (queried ?: uri.lastPathSegment ?: "model.gguf").substringAfterLast('/')
        }

        private fun folderLabel(uri: Uri): String {
            val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
            return id.substringAfterLast('/').substringAfterLast(':').ifEmpty { id.ifEmpty { "folder" } }
        }
    }
}
