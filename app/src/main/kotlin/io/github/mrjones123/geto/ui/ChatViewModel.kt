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
import io.github.mrjones123.geto.agent.EditFileTool
import io.github.mrjones123.geto.agent.GitTool
import io.github.mrjones123.geto.agent.ListFilesTool
import io.github.mrjones123.geto.agent.ScaffoldWebTool
import io.github.mrjones123.geto.agent.Message
import io.github.mrjones123.geto.agent.PreviewTool
import io.github.mrjones123.geto.agent.Role
import io.github.mrjones123.geto.agent.ReadFileTool
import io.github.mrjones123.geto.agent.RunCommandTool
import io.github.mrjones123.geto.agent.SearchFilesTool
import io.github.mrjones123.geto.agent.ToolCall
import io.github.mrjones123.geto.agent.WriteFileTool
import io.github.mrjones123.geto.hub.Hf
import io.github.mrjones123.geto.hub.DownloadStatus
import io.github.mrjones123.geto.hub.HfDownloader
import io.github.mrjones123.geto.hub.ModelDownloadService
import io.github.mrjones123.geto.hub.HfFile
import io.github.mrjones123.geto.llm.AUTO
import io.github.mrjones123.geto.llm.DEVICE_CPU
import io.github.mrjones123.geto.llm.DevicePressure
import io.github.mrjones123.geto.agent.SpotlightCompactor
import io.github.mrjones123.geto.llm.NativeLlama
import io.github.mrjones123.geto.llm.NativeSpotlight
import io.github.mrjones123.geto.llm.PressureSource
import io.github.mrjones123.geto.llm.RouteDecision
import io.github.mrjones123.geto.llm.RoutedLlm
import io.github.mrjones123.geto.llm.autoRoute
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** Everything the one screen needs, wired by hand. */
class ChatViewModel @JvmOverloads constructor(
    application: Application,
    private val pressure: PressureSource = DevicePressure(application),
    /** How often Auto re-reads thermal and memory. */
    private val pressureIntervalMs: Long = 5_000L,
    backend: RoutedLlm? = null,
) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("geto", Context.MODE_PRIVATE)
    private val llm = backend ?: NativeLlama(application.applicationInfo.nativeLibraryDir)

    private val shell = LocalShell(
        nativeLibDir = application.applicationInfo.nativeLibraryDir,
        binDir = File(application.filesDir, "bin"),
    )
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val modelsDir = File(application.filesDir, "models")
    private val downloads = HfDownloader(http, modelsDir)
    private var spotlight: NativeSpotlight? = null
    private val store = ConversationStore(File(application.filesDir, "conversations.json"))
    private val threads = mutableListOf<ConversationThread>()
    private var activeThreadId: String? = null
    private val history = mutableListOf<Message>()
    private var project: Project? = null
    private var preview: Preview? = null
    private var approval: CompletableDeferred<Boolean>? = null
    private var previewJob: Job? = null
    private val loadLock = Mutex()
    private var loadToken = 0
    private var pressureJob: Job? = null
    private var draftFile: File? = null
    private var deferredModel: String? = null

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    init {
        val available = deviceOptions(registeredDevices())
        val saved = prefs.getString(KEY_MODE, null) ?: prefs.getString(KEY_DEVICE, null)
        val chosen = when {
            saved == AUTO -> AUTO
            saved != null && saved in available -> saved
            else -> AUTO
        }
        val lookahead = prefs.getBoolean(KEY_LOOKAHEAD, false)
        applyLookahead(lookahead)
        threads += store.loadAll()
        val initialThread = threads.firstOrNull()
        if (initialThread != null) {
            activeThreadId = initialThread.id
            history.clear()
            history += initialThread.history
        }
        _state.update {
            it.copy(
                mode = chosen,
                devices = available,
                localModels = listLocalModels(),
                lookaheadEnabled = lookahead,
                threads = threads.map { t -> t.summary() },
                activeThreadId = initialThread?.id,
                messages = initialThread?.messages.orEmpty(),
            )
        }
        if (chosen != AUTO) _state.update { it.copy(device = chosen) }
        val savedFolder = prefs.getString(KEY_FOLDER, null)?.let { s ->
            runCatching { Uri.parse(s) }.getOrNull()
        }
        if (savedFolder != null) openFolder(savedFolder)
        if (project == null) openDefaultProject()
        viewModelScope.launch {
            ModelDownloadService.status.collect { status ->
                when (status) {
                    DownloadStatus.Idle -> Unit
                    is DownloadStatus.Running -> {
                        _state.update {
                            it.copy(hubError = null, hubProgress = HfProgress(status.path, status.bytes, status.total))
                        }
                    }
                    is DownloadStatus.Done -> {
                        ModelDownloadService.clearTerminalStatus()
                        prefs.edit().putString(KEY_MODEL, status.file.absolutePath).apply()
                        _state.update {
                            it.copy(
                                hubOpen = false,
                                hubProgress = null,
                                hubFiles = emptyList(),
                                localModels = listLocalModels(),
                            )
                        }
                        loadModel(status.file.absolutePath)
                    }
                    is DownloadStatus.Failed -> {
                        ModelDownloadService.clearTerminalStatus()
                        _state.update { it.copy(hubProgress = null, hubError = status.message) }
                    }
                }
            }
        }
        val savedModel = prefs.getString(KEY_MODEL, null)
        if (savedModel != null && File(savedModel).isFile) loadModel(savedModel)
        pressureJob = viewModelScope.launch { monitorPressure() }
    }

    private fun listLocalModels(): List<File> =
        modelsDir.listFiles { f -> f.isFile && f.name.lowercase().endsWith(".gguf") }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()

    private fun applyLookahead(enabled: Boolean) {
        if (llm is NativeLlama) {
            llm.lookaheadRows = if (enabled) 16 else 0
            llm.greedy = enabled
            runCatching {
                NativeLlama.setEnv("GETO_LOOKAHEAD_MIN_SUFFIX", if (enabled) "3" else "")
            }
        }
    }

    fun toggleLookahead() {
        val state = _state.value
        if (isLocked(state)) return
        val next = !state.lookaheadEnabled
        prefs.edit().putBoolean(KEY_LOOKAHEAD, next).apply()
        applyLookahead(next)
        _state.update { it.copy(lookaheadEnabled = next) }
    }

    private fun registeredDevices(): List<String> = llm.devices().map { it.substringBefore(':') }

    private fun applyDevice(name: String, draft: Boolean) {
        llm.device = name.takeUnless { it == DEVICE_CPU }
        llm.gpuLayers = if (name == DEVICE_CPU) 0 else 99
        llm.draftPath = if (draft) draftFile?.absolutePath else null
    }

    /** Loads [path] on [device], with the draft when [draft]. One load runs at a time; [loadToken] keeps the state about the newest one. */
    private fun launchLoad(path: String, device: String, draft: Boolean) {
        applyDevice(device, draft)
        loadToken += 1
        val token = loadToken
        val draftName = if (draft) draftFile?.name else null
        _state.update {
            it.copy(loadingModel = true, notice = null, draftName = draftName, device = device, paused = false)
        }
        viewModelScope.launch {
            val result = runCatching { loadLock.withLock { llm.load(path) } }
            if (token != loadToken) return@launch
            result.onSuccess {
                _state.update {
                    it.copy(
                        loadingModel = false,
                        device = device,
                        draftName = draftName,
                        modelName = File(path).name,
                        localModels = listLocalModels(),
                    )
                }
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        loadingModel = false,
                        modelName = null,
                        draftName = null,
                        notice = "Could not load the model: ${e.message}",
                    )
                }
            }
        }
    }

    /** Cycles one step through Auto and every raw backend; an idle app applies the pick at once. */
    fun cycleDevice() {
        val state = _state.value
        if (state.devices.isEmpty()) return
        val choices = listOf(AUTO) + state.devices
        val from = if (state.mode == AUTO) AUTO else state.device
        val index = choices.indexOf(from).coerceAtLeast(0)
        selectDevice(choices[(index + 1) % choices.size])
    }

    fun selectDevice(name: String) {
        val state = _state.value
        if (name != AUTO && name !in state.devices) return
        if (isLocked(state) || state.paused) return
        prefs.edit().putString(KEY_MODE, name).putString(KEY_DEVICE, name).apply()
        _state.update { it.copy(mode = name) }
        reconcile(retry = true)
    }

    private fun isLocked(state: ChatUiState) =
        state.busy || state.loadingModel || state.pendingApproval != null || state.hubProgress != null

    private fun decision(state: ChatUiState): RouteDecision {
        if (state.mode != AUTO) return RouteDecision(state.mode, draftFile != null)
        return autoRoute(state.devices, pressure.read(), state.paused, draftFile != null, state.device)
    }

    private fun reconcile(retry: Boolean = false) {
        val state = _state.value
        if (isLocked(state)) return
        val next = decision(state)
        _state.update { it.copy(paused = next.paused, routeNote = next.note) }
        if (next.paused) return
        val changed = state.device != next.device || (state.draftName != null) != next.draft
        if (!llm.isLoaded) _state.update { it.copy(device = next.device) }
        val path = deferredModel ?: prefs.getString(KEY_MODEL, null) ?: return
        if (deferredModel == null && !(if (llm.isLoaded) changed else retry)) return
        deferredModel = null
        launchLoad(path, next.device, next.draft)
    }

    private suspend fun monitorPressure() {
        while (viewModelScope.isActive) {
            if (_state.value.mode == AUTO) reconcile()
            delay(pressureIntervalMs)
        }
    }

    fun pickModel(uri: Uri) {
        if (isLocked(_state.value)) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _state.update { it.copy(loadingModel = true, notice = null) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = displayName(app, uri)
                    require(name.lowercase().endsWith(".gguf")) {
                        "That is not a GGUF model file ($name). Pick a file ending in .gguf."
                    }
                    modelsDir.mkdirs()
                    val target = File(modelsDir, name)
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

    fun selectLocalModel(file: File) {
        if (isLocked(_state.value)) return
        if (!file.isFile) {
            _state.update { it.copy(localModels = listLocalModels(), notice = "Model file not found: ${file.name}") }
            return
        }
        prefs.edit().putString(KEY_MODEL, file.absolutePath).apply()
        _state.update { it.copy(hubOpen = false) }
        loadModel(file.absolutePath)
    }

    private fun loadModel(path: String) {
        draftFile = findDraft(path)
        deferredModel = path
        _state.update { it.copy(loadingModel = false, modelName = null) }
        reconcile()
    }

    fun openHub() {
        _state.update { it.copy(hubOpen = true, localModels = listLocalModels()) }
    }

    fun closeHub() {
        downloads.cancel()
        _state.update { it.copy(hubOpen = false, hubBusy = false, hubError = null, hubProgress = null) }
    }

    fun browseRepo(input: String) {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            _state.update { it.copy(hubError = "Enter keywords (e.g. ouro, qwen) or owner/repo.") }
            return
        }
        val repo = Hf.repoId(trimmed)
        if (repo != null) {
            openHfRepo(repo)
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    hubBusy = true,
                    hubError = null,
                    hubQuery = trimmed,
                    hubRepo = "",
                    hubFiles = emptyList(),
                    hubRepos = emptyList(),
                )
            }
            runCatching { withContext(Dispatchers.IO) { Hf.searchGguf(http, trimmed) } }
                .onSuccess { repos ->
                    _state.update {
                        it.copy(
                            hubBusy = false,
                            hubRepos = repos,
                            hubError = if (repos.isEmpty()) "No GGUF models found for \"$trimmed\"." else null,
                        )
                    }
                }
                .onFailure { e -> _state.update { it.copy(hubBusy = false, hubError = e.message) } }
        }
    }

    fun openHfRepo(repo: String) {
        val id = Hf.repoId(repo) ?: return
        viewModelScope.launch {
            _state.update {
                it.copy(hubBusy = true, hubError = null, hubRepo = id, hubFiles = emptyList())
            }
            runCatching { withContext(Dispatchers.IO) { Hf.listGguf(http, id) } }
                .onSuccess { files ->
                    _state.update {
                        it.copy(
                            hubBusy = false,
                            hubFiles = files,
                            hubError = if (files.isEmpty()) "No .gguf files found in $id." else null,
                        )
                    }
                }
                .onFailure { e -> _state.update { it.copy(hubBusy = false, hubError = e.message) } }
        }
    }

    fun backToHubSearch() {
        _state.update { it.copy(hubRepo = "", hubFiles = emptyList(), hubError = null) }
    }

    fun downloadHf(file: HfFile) {
        val repo = _state.value.hubRepo
        _state.update {
            it.copy(hubError = null, hubProgress = HfProgress(file.path, 0, file.sizeBytes))
        }
        ModelDownloadService.start(getApplication<Application>(), repo, file.path, file.sizeBytes)
    }

    fun cancelDownload() {
        downloads.cancel()
        ModelDownloadService.cancel(getApplication<Application>())
    }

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

    private fun openDefaultProject() {
        val dir = File(getApplication<Application>().filesDir, "projects/default").apply { mkdirs() }
        attachProject(DirectoryProject(dir), "default")
    }

    private fun openFolder(uri: Uri) {
        val opened = SafProject(getApplication(), uri)
        if (!opened.ready) {
            _state.update { it.copy(notice = "That folder is not available any more. Using default workspace.") }
            return
        }
        attachProject(opened, folderLabel(uri))
    }

    private fun attachProject(opened: Project, label: String) {
        project = opened
        preview?.close()
        val next = Preview(opened)
        preview = next
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            next.url.collect { url -> _state.update { it.copy(previewUrl = url) } }
        }
        _state.update { it.copy(folderName = label) }
    }

    /** Saves an assistant-generated HTML block into index.html and opens live Preview. */
    fun saveAndPreviewHtml(html: String) {
        val activeProject = project ?: run {
            openDefaultProject()
            project ?: return
        }
        val activePreview = preview ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                activeProject.write("index.html", html)
                activePreview.show("index.html")
            }.onFailure { e ->
                _state.update { it.copy(notice = "Could not preview HTML: ${e.message}") }
            }
        }
    }

    fun send(text: String) {
        val trimmed = text.trim()
        val snapshot = _state.value
        if (trimmed.isEmpty() || isLocked(snapshot)) return
        if (snapshot.paused) {
            _state.update { it.copy(notice = "Paused while the device is hot or low on memory. Try again in a moment.") }
            return
        }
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
            EditFileTool(activeProject),
            DeleteFileTool(activeProject),
            SearchFilesTool(activeProject),
            GitTool(activeProject),
            ScaffoldWebTool(activeProject),
            RunCommandTool(activeProject, shell),
            PreviewTool(activeProject, activePreview),
        )
        _state.update {
            it.copy(busy = true, notice = null, messages = it.messages + ChatMessage(ChatRole.USER, trimmed))
        }
        viewModelScope.launch {
            val activeCompactor = ensureSpotlightCompactor()
            val agent = Agent(
                llm = llm,
                tools = tools,
                onEvent = { event -> onEvent(event) },
                approve = { call -> askApproval(call) },
                compactor = activeCompactor,
                compactAtTokens = 3_000,
                compactBudgetTokens = 600,
            )
            val outcome = runCatching { agent.turn(history, trimmed) }
            val reply = outcome.getOrElse { e -> "Something went wrong: ${e.message}" }
            val rawReasoning = if (outcome.isSuccess) {
                history.lastOrNull { it.role == Role.ASSISTANT }?.reasoning.orEmpty()
            } else ""
            val parsed = ThinkingParser.parse(reply, explicitReasoning = rawReasoning, streaming = false)
            _state.update { s ->
                val appended = if (parsed.answer.isNotBlank() || parsed.thinking.isNotBlank()) {
                    s.messages + ChatMessage(
                        role = ChatRole.ASSISTANT,
                        text = parsed.answer,
                        thinking = parsed.thinking,
                    )
                } else {
                    s.messages
                }
                s.copy(
                    busy = false,
                    streaming = "",
                    messages = appended,
                    perf = llm.lastStats?.line(),
                )
            }
            persistActiveThread()
        }
    }

    fun newThread() {
        if (isLocked(_state.value)) return
        activeThreadId = null
        history.clear()
        _state.update {
            it.copy(
                activeThreadId = null,
                messages = emptyList(),
                streaming = "",
                perf = null,
                notice = null,
            )
        }
    }

    fun selectThread(id: String) {
        if (isLocked(_state.value)) return
        val target = threads.firstOrNull { it.id == id } ?: return
        activeThreadId = target.id
        history.clear()
        history += target.history
        _state.update {
            it.copy(
                activeThreadId = target.id,
                messages = target.messages,
                streaming = "",
                notice = null,
            )
        }
    }

    fun deleteThread(id: String) {
        if (isLocked(_state.value)) return
        val removed = threads.removeAll { it.id == id }
        if (!removed) return
        val wasActive = activeThreadId == id
        if (wasActive) {
            activeThreadId = null
            history.clear()
        }
        val summaries = threads.map { it.summary() }
        val snapshot = threads.toList()
        _state.update { s ->
            s.copy(
                threads = summaries,
                activeThreadId = if (wasActive) null else s.activeThreadId,
                messages = if (wasActive) emptyList() else s.messages,
                streaming = if (wasActive) "" else s.streaming,
            )
        }
        viewModelScope.launch(Dispatchers.IO) { runCatching { store.saveAll(snapshot) } }
    }

    fun deleteAllThreads() {
        if (isLocked(_state.value)) return
        threads.clear()
        activeThreadId = null
        history.clear()
        _state.update {
            it.copy(
                threads = emptyList(),
                activeThreadId = null,
                messages = emptyList(),
                streaming = "",
                perf = null,
            )
        }
        viewModelScope.launch(Dispatchers.IO) { runCatching { store.saveAll(emptyList()) } }
    }

    private fun persistActiveThread() {
        val uiMessages = _state.value.messages
        if (uiMessages.isEmpty()) return
        val now = System.currentTimeMillis()
        val existingIdx = activeThreadId?.let { id -> threads.indexOfFirst { it.id == id } } ?: -1
        val thread = if (existingIdx >= 0) {
            threads.removeAt(existingIdx).copy(
                updatedAt = now,
                messages = uiMessages,
                history = history.toList(),
            )
        } else {
            val firstPrompt = uiMessages.firstOrNull { it.role == ChatRole.USER }?.text.orEmpty()
            ConversationThread(
                title = ConversationStore.deriveTitle(firstPrompt),
                updatedAt = now,
                messages = uiMessages,
                history = history.toList(),
            )
        }
        threads.add(0, thread)
        activeThreadId = thread.id
        val summaries = threads.map { it.summary() }
        val snapshot = threads.toList()
        _state.update { it.copy(activeThreadId = thread.id, threads = summaries) }
        viewModelScope.launch(Dispatchers.IO) { runCatching { store.saveAll(snapshot) } }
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
        // Stopping a load keeps llama.cpp's state honest: drop it so the next route loads fresh.
        if (_state.value.loadingModel) {
            loadToken += 1
            viewModelScope.launch {
                loadLock.withLock { llm.unload() }
                _state.update { it.copy(loadingModel = false) }
            }
        }
    }

    fun closePreview() {
        preview?.hide()
    }

    fun dismissNotice() {
        _state.update { it.copy(notice = null) }
    }

    private suspend fun ensureSpotlightCompactor(): SpotlightCompactor? {
        val existing = spotlight
        if (existing != null && existing.isLoaded) return SpotlightCompactor(existing)
        val file = NativeSpotlight.findModel(modelsDir) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val s = NativeSpotlight()
                if (s.load(file.absolutePath)) {
                    spotlight = s
                    SpotlightCompactor(s)
                } else {
                    s.close()
                    null
                }
            }.getOrNull()
        }
    }

    override fun onCleared() {
        pressureJob?.cancel()
        spotlight?.close()
        llm.unload()
        preview?.close()
        super.onCleared()
    }

    companion object {
        private const val KEY_MODEL = "model"
        private const val KEY_FOLDER = "folder"
        private const val KEY_DEVICE = "device"
        private const val KEY_MODE = "mode"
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
