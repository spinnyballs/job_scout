package com.jobscout.android.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.jobscout.android.data.ConfigRepository
import com.jobscout.android.data.SecretStoreException
import com.jobscout.android.data.JobDatabase
import com.jobscout.android.data.JobStore
import com.jobscout.android.domain.ManualJobParser
import com.jobscout.android.domain.ScoringEngine
import com.jobscout.android.domain.TailorRunner
import com.jobscout.android.domain.TailorService
import com.jobscout.android.model.CandidateProfile
import com.jobscout.android.model.CustomProviderPreset
import com.jobscout.android.model.ExtractedJDMetadata
import com.jobscout.android.model.JobRecord
import com.jobscout.android.model.JobStatus
import com.jobscout.android.model.LLMProviderConfig
import com.jobscout.android.model.ManualPastePrefill
import com.jobscout.android.model.NormalizedJob
import com.jobscout.android.model.ProfileAuditSuggestions
import com.jobscout.android.model.QABankEntry
import com.jobscout.android.model.ScanProgress
import com.jobscout.android.model.ScoreBreakdown
import com.jobscout.android.model.ScannerConfig
import com.jobscout.android.model.SearchQueryConfig
import com.jobscout.android.network.DesktopNotPairedException
import com.jobscout.android.network.LlmProviderRegistry
import com.jobscout.android.network.SeekClient
import com.jobscout.android.network.SyncClient
import com.jobscout.android.work.ScanWorker
import com.jobscout.android.work.TailorWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val configRepo = ConfigRepository(application)
    private val workManager = WorkManager.getInstance(application)
    private val tailorRunner = TailorRunner(application)

    /**
     * All SQLite work runs on [JobStore]'s single background thread, never on the main
     * thread. It keeps writes in the order they were issued (e.g. a swipe followed by its
     * undo) and is shared with the background scan and tailoring workers.
     */
    private suspend fun <T> onDb(block: JobDatabase.() -> T): T = JobStore.use(getApplication(), block)

    /** Bumped by [refreshJobs] to re-run the jobs list query with the current search/filter. */
    private val jobsRefreshTick = MutableStateFlow(0L)
    private var selectJobLoad: Job? = null

    private val _jobs = MutableStateFlow<List<JobRecord>>(emptyList())
    val jobs: StateFlow<List<JobRecord>> = _jobs.asStateFlow()

    private val _selectedJob = MutableStateFlow<JobRecord?>(null)
    val selectedJob: StateFlow<JobRecord?> = _selectedJob.asStateFlow()

    private val _scanProgress = MutableStateFlow(ScanProgress())
    val scanProgress: StateFlow<ScanProgress> = _scanProgress.asStateFlow()

    private val _config = MutableStateFlow(configRepo.loadConfig())
    val config: StateFlow<ScannerConfig> = _config.asStateFlow()

    private val _profile = MutableStateFlow(configRepo.loadProfile())
    val profile: StateFlow<CandidateProfile> = _profile.asStateFlow()

    private val _qaEntries = MutableStateFlow<List<QABankEntry>>(emptyList())
    val qaEntries: StateFlow<List<QABankEntry>> = _qaEntries.asStateFlow()

    private val _searchText = MutableStateFlow("")
    val searchText: StateFlow<String> = _searchText.asStateFlow()

    private val _statusFilter = MutableStateFlow<String?>(null)
    val statusFilter: StateFlow<String?> = _statusFilter.asStateFlow()

    private val _busyMessage = MutableStateFlow<String?>(null)
    val busyMessage: StateFlow<String?> = _busyMessage.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _profileAudit = MutableStateFlow<ProfileAuditSuggestions?>(null)
    val profileAudit: StateFlow<ProfileAuditSuggestions?> = _profileAudit.asStateFlow()

    private val _desktopSyncUrl = MutableStateFlow(configRepo.getDesktopSyncUrl())
    val desktopSyncUrl: StateFlow<String> = _desktopSyncUrl.asStateFlow()

    private val _lastSyncSummary = MutableStateFlow<String?>(null)
    val lastSyncSummary: StateFlow<String?> = _lastSyncSummary.asStateFlow()

    private val _desktopPaired = MutableStateFlow(configRepo.getDesktopSyncToken().isNotBlank())
    val desktopPaired: StateFlow<Boolean> = _desktopPaired.asStateFlow()

    private val _tailorQueue = MutableStateFlow<Set<Long>>(emptySet())
    val tailorQueue: StateFlow<Set<Long>> = _tailorQueue.asStateFlow()

    private val _activeTailorId = MutableStateFlow<Long?>(null)
    val activeTailorId: StateFlow<Long?> = _activeTailorId.asStateFlow()

    private val _undoLabel = MutableStateFlow<String?>(null)
    val undoLabel: StateFlow<String?> = _undoLabel.asStateFlow()

    private val _pendingPastePrefill = MutableStateFlow<ManualPastePrefill?>(null)
    val pendingPastePrefill: StateFlow<ManualPastePrefill?> = _pendingPastePrefill.asStateFlow()

    private var pendingUndo: (() -> Unit)? = null

    /** Jobs sent to WorkManager whose request hasn't shown up in its queue yet. */
    private val tailorJustQueued = MutableStateFlow<Set<Long>>(emptySet())

    init {
        observeJobsList()
        refreshQa()
        configRepo.takeSecretStorageWarning()?.let { _toastMessage.value = it }
        observeScanWork()
        observeTailorWork()
    }

    /**
     * Scans run in [ScanWorker] so they survive the app going to the background. This
     * mirrors the worker's progress into [scanProgress] and reloads the list when it ends.
     */
    private fun observeScanWork() {
        val startedAt = System.currentTimeMillis()
        viewModelScope.launch {
            var lastFinishedId: java.util.UUID? = null
            workManager.getWorkInfosForUniqueWorkFlow(ScanWorker.UNIQUE_NAME).collect { infos ->
                val info = infos.firstOrNull { !it.state.isFinished } ?: infos.lastOrNull()
                if (info == null) {
                    _scanProgress.value = ScanProgress()
                    return@collect
                }
                val finishedAt = ScanWorker.finishedAt(info)
                // Don't bring back the banner for a scan that ended long before the app opened.
                _scanProgress.value = if (finishedAt != null && finishedAt < startedAt - SCAN_RESULT_TTL_MS) {
                    ScanProgress()
                } else {
                    ScanWorker.scanProgressOf(info)
                }
                if (info.state.isFinished && info.id != lastFinishedId) {
                    lastFinishedId = info.id
                    refreshJobs()
                }
            }
        }
    }

    /**
     * Tailoring runs in [TailorWorker], one job at a time. This keeps [tailorQueue] and
     * [activeTailorId] in step with WorkManager, reloads jobs as text and PDFs are saved,
     * and shows each result once.
     */
    private fun observeTailorWork() {
        viewModelScope.launch {
            // Requests that had already finished before the app opened are not toasted again.
            var seenFinished: MutableSet<java.util.UUID>? = null
            var lastSignature: Set<String> = emptySet()
            combine(workManager.getWorkInfosByTagFlow(TailorWorker.TAG), tailorJustQueued) { infos, justQueued ->
                infos to justQueued
            }.collect { (infos, justQueued) ->
                val pending = infos.filter { !it.state.isFinished }
                val pendingIds = pending.mapNotNull { TailorWorker.jobIdOf(it) }.toSet()
                val queuedNow = justQueued - pendingIds
                if (queuedNow != justQueued) tailorJustQueued.value = queuedNow
                _tailorQueue.value = pendingIds + queuedNow
                _activeTailorId.value = pending.firstOrNull { it.state == WorkInfo.State.RUNNING }
                    ?.let { TailorWorker.jobIdOf(it) }

                val seen = seenFinished
                if (seen == null) {
                    seenFinished = infos.filter { it.state.isFinished }.mapTo(mutableSetOf()) { it.id }
                } else {
                    infos.filter { it.state.isFinished && seen.add(it.id) }.forEach { info ->
                        TailorWorker.messageOf(info)?.let { _toastMessage.value = it }
                    }
                }

                // Reload when the tailored text is saved and again when the PDFs are done.
                val signature = infos.mapTo(mutableSetOf()) { "${it.id}:${it.state}:${TailorWorker.stageOf(it)}" }
                if (signature != lastSignature) {
                    lastSignature = signature
                    refreshJobs()
                }
            }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun setSearchText(text: String) {
        // The list query re-runs from observeJobsList() once typing pauses.
        _searchText.value = text
    }

    fun setStatusFilter(status: String?) {
        _statusFilter.value = status
    }

    /**
     * Re-runs the jobs list query whenever the search text (debounced), the status filter
     * or [jobsRefreshTick] changes. Only the newest query's result is published.
     */
    @OptIn(FlowPreview::class)
    private fun observeJobsList() {
        viewModelScope.launch {
            combine(
                _searchText.debounce { if (it.isBlank()) 0L else SEARCH_DEBOUNCE_MS },
                _statusFilter,
                jobsRefreshTick
            ) { search, filter, _ -> search to filter }
                .collectLatest { (search, filter) ->
                    _jobs.value = onDb { listJobSummaries(search = search, statusFilter = filter) }
                }
        }
    }

    fun refreshJobs() {
        jobsRefreshTick.update { it + 1 }
        val selId = _selectedJob.value?.id ?: return
        viewModelScope.launch {
            val fresh = onDb { getJob(selId) }
            // Skip if the user closed or switched jobs while this was loading.
            if (_selectedJob.value?.id == selId) _selectedJob.value = fresh
        }
    }

    fun selectJob(job: JobRecord?) {
        selectJobLoad?.cancel()
        if (job == null) {
            _selectedJob.value = null
            return
        }
        // List rows are partial records, so load the full job before opening the detail screen.
        selectJobLoad = viewModelScope.launch {
            _selectedJob.value = onDb { getJob(job.id) } ?: job
        }
    }

    /** Sets the job shown on the detail screen, cancelling any slower pending [selectJob] load. */
    private fun showJob(job: JobRecord) {
        selectJobLoad?.cancel()
        _selectedJob.value = job
    }

    fun refreshQa() {
        viewModelScope.launch {
            _qaEntries.value = onDb { listQaEntries() }
        }
    }

    /** Starts a scan in the background; does nothing if one is already running. */
    fun runScan(maxAutoSalaryProbes: Int = 6) {
        if (_scanProgress.value.isRunning) return
        ScanWorker.enqueue(getApplication(), maxAutoSalaryProbes)
    }

    fun requestPasteJdPrefill(url: String = "", jdText: String = "") {
        _pendingPastePrefill.value = ManualPastePrefill(url = url, jdText = jdText)
    }

    fun clearPasteJdPrefill() {
        _pendingPastePrefill.value = null
    }

    fun importJobUrl(
        rawUrl: String,
        probeSalary: Boolean = true,
        andTailor: Boolean = false,
        extraAngle: String = "",
        onImported: ((JobRecord) -> Unit)? = null
    ) {
        viewModelScope.launch {
            _busyMessage.value = "Importing SEEK job..."
            try {
                val cfg = _config.value
                val (boardId, extId) = SeekClient.parseSeekUrlOrId(rawUrl, cfg.defaultBoard)
                val client = SeekClient(cfg.requestDelayMs)
                val prefix = SeekClient.BOARDS[boardId]?.jobUrlPrefix ?: "https://nz.seek.com/job"
                val stub = NormalizedJob(
                    source = boardId,
                    externalId = extId,
                    url = "$prefix/$extId",
                    title = "",
                    company = "",
                    matchedQueries = mutableListOf("Manual Link")
                )
                val enriched = client.enrichDetail(boardId, stub)
                if (probeSalary && enriched.salaryEstMin == null) {
                    runCatching { client.probeSalary(boardId, enriched) }.onSuccess { (smin, smax) ->
                        enriched.salaryEstMin = smin
                        enriched.salaryEstMax = smax
                    }
                }
                val breakdown = ScoringEngine.scoreJob(enriched, cfg)
                val saved = saveImportedJob(enriched, breakdown)
                refreshJobs()
                if (saved != null) {
                    showJob(saved)
                    onImported?.invoke(saved)
                    if (andTailor && saved.status != JobStatus.BLOCKED) {
                        enqueueTailor(saved.id, extraAngle)
                    }
                }
                _toastMessage.value = if (andTailor && saved?.status != JobStatus.BLOCKED) {
                    "Imported & queued tailoring: ${enriched.title}"
                } else {
                    "Imported: ${enriched.title}"
                }
            } catch (e: Exception) {
                _toastMessage.value = "Import failed: ${e.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun importPastedJob(
        descriptionText: String,
        title: String = "",
        company: String = "",
        location: String = "",
        workType: String = "",
        salaryLabel: String = "",
        url: String = "",
        screeningQuestionsRaw: String = "",
        useAiExtract: Boolean = true,
        andTailor: Boolean = false,
        extraAngle: String = "",
        onImported: ((JobRecord) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val rawJd = descriptionText.trim()
            if (rawJd.length < 20) {
                _toastMessage.value = "Please paste the job description text (at least a few lines)."
                return@launch
            }
            _busyMessage.value = "Parsing & importing pasted JD..."
            try {
                val cfg = _config.value
                val formatted = ManualJobParser.formatPastedJd(rawJd)
                val heur = ManualJobParser.heuristicExtractJd(formatted.descriptionText)

                val titleVal = title.trim()
                val companyVal = company.trim()
                val locVal = location.trim()
                val wtVal = workType.trim()
                val salVal = salaryLabel.trim()
                val userQuestions = screeningQuestionsRaw.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }

                val needsAi = titleVal.isBlank() || companyVal.isBlank() || locVal.isBlank() || salVal.isBlank()
                val aiMeta: ExtractedJDMetadata? = if (useAiExtract && needsAi) {
                    runCatching {
                        val provider = LlmProviderRegistry.create(cfg.llm, configRepo)
                        TailorService.extractJdMetadata(provider, formatted.descriptionText, url)
                    }.getOrNull()
                } else {
                    null
                }

                val finalTitle = titleVal
                    .ifBlank { aiMeta?.title?.trim().orEmpty() }
                    .ifBlank { heur.title }
                    .ifBlank { "Untitled Role" }
                val finalCompany = companyVal
                    .ifBlank { aiMeta?.company?.trim().orEmpty() }
                    .ifBlank { heur.company }
                    .ifBlank { "Unknown Company" }
                val finalLocation = locVal
                    .ifBlank { aiMeta?.location?.trim().orEmpty() }
                    .ifBlank { heur.location }
                val finalWorkType = wtVal
                    .ifBlank { aiMeta?.workType?.trim().orEmpty() }
                    .ifBlank { heur.workType }
                val finalWorkArr = aiMeta?.workArrangement?.trim().orEmpty()
                    .ifBlank { heur.workArrangement }

                val salSource = salVal
                    .ifBlank { aiMeta?.salaryLabel?.trim().orEmpty() }
                    .ifBlank { heur.salaryLabel }
                val parsedSal = ManualJobParser.parseSalaryText(salSource)
                val finalSalLabel = salVal
                    .ifBlank { aiMeta?.salaryLabel?.trim().orEmpty() }
                    .ifBlank { parsedSal.label }
                    .ifBlank { heur.salaryLabel }
                val salMin = parsedSal.min ?: aiMeta?.salaryEstMin ?: heur.salaryEstMin
                val salMax = parsedSal.max ?: aiMeta?.salaryEstMax ?: heur.salaryEstMax

                val finalBullets = formatted.bulletPoints.ifEmpty {
                    aiMeta?.bulletPoints?.take(5).orEmpty()
                }
                val finalQuestions = userQuestions.ifEmpty {
                    aiMeta?.screeningQuestions.orEmpty()
                }

                val cleanUrl = ManualJobParser.normalizeUrl(url)
                val domain = ManualJobParser.extractUrlDomain(cleanUrl)
                val externalId = ManualJobParser.computePasteExternalId(
                    cleanUrl = cleanUrl,
                    title = finalTitle,
                    company = finalCompany,
                    cleanText = formatted.descriptionText
                )

                val matchedQueries = mutableListOf("Manual JD")
                if (domain.isNotBlank()) matchedQueries.add(domain)

                val existing = onDb { getExistingRaw("manual", externalId) }
                val nowIso = Instant.now().toString()
                val norm = if (existing != null) {
                    recordToNormalized(existing).copy(
                        url = cleanUrl.ifBlank { existing.url },
                        title = finalTitle,
                        company = finalCompany,
                        location = finalLocation,
                        workType = finalWorkType,
                        workArrangement = finalWorkArr,
                        teaser = formatted.teaser,
                        bulletPoints = finalBullets,
                        descriptionHtml = formatted.descriptionHtml,
                        descriptionText = formatted.descriptionText,
                        salaryLabel = finalSalLabel,
                        salaryEstMin = salMin,
                        salaryEstMax = salMax,
                        isLinkOut = true,
                        screeningQuestions = finalQuestions
                    ).apply {
                        for (mq in matchedQueries) {
                            if (mq !in this.matchedQueries) this.matchedQueries.add(mq)
                        }
                    }
                } else {
                    NormalizedJob(
                        source = "manual",
                        externalId = externalId,
                        url = cleanUrl,
                        title = finalTitle,
                        company = finalCompany,
                        location = finalLocation,
                        workType = finalWorkType,
                        workArrangement = finalWorkArr,
                        teaser = formatted.teaser,
                        bulletPoints = finalBullets,
                        descriptionHtml = formatted.descriptionHtml,
                        descriptionText = formatted.descriptionText,
                        salaryLabel = finalSalLabel,
                        salaryEstMin = salMin,
                        salaryEstMax = salMax,
                        postedAt = nowIso,
                        isLinkOut = true,
                        screeningQuestions = finalQuestions,
                        matchedQueries = matchedQueries
                    )
                }

                val breakdown = ScoringEngine.scoreJob(norm, cfg)
                val saved = saveImportedJob(norm, breakdown)
                refreshJobs()
                if (saved != null) {
                    showJob(saved)
                    onImported?.invoke(saved)
                    if (andTailor && saved.status != JobStatus.BLOCKED) {
                        enqueueTailor(saved.id, extraAngle)
                    }
                }
                _toastMessage.value = when {
                    saved?.status == JobStatus.BLOCKED -> "Saved & blocked (blocklist match): ${saved.title}"
                    andTailor -> "Imported & queued tailoring: $finalTitle"
                    else -> "Imported: $finalTitle · $finalCompany (Score ${breakdown.score})"
                }
            } catch (e: Exception) {
                _toastMessage.value = "Paste import failed: ${e.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    /** Saves an imported job and moves it to Shortlisted unless it was blocked. */
    private suspend fun saveImportedJob(job: NormalizedJob, breakdown: ScoreBreakdown): JobRecord? =
        onDb {
            val (rowId, _) = upsertJob(job, breakdown)
            val saved = getJob(rowId)
            if (saved != null && saved.blockedReason == null && saved.status == JobStatus.DISCOVERED) {
                this.updateStatus(rowId, JobStatus.SHORTLISTED) // JobDatabase receiver
                getJob(rowId)
            } else {
                saved
            }
        }

    fun probeSalary(jobId: Long) {
        viewModelScope.launch {
            val rec = onDb { getJob(jobId) } ?: return@launch
            if (rec.source == "manual") {
                _toastMessage.value = "Hidden salary probing is only available for SEEK-listed jobs."
                return@launch
            }
            _busyMessage.value = "Estimating hidden SEEK salary..."
            try {
                val cfg = _config.value
                val client = SeekClient(cfg.requestDelayMs)
                val norm = recordToNormalized(rec)
                val (smin, smax) = client.probeSalary(rec.source, norm)
                norm.salaryEstMin = smin
                norm.salaryEstMax = smax
                val bd = ScoringEngine.scoreJob(norm, cfg)
                onDb { updateSalary(jobId, smin, smax, bd) }
                refreshJobs()
                _toastMessage.value = if (smin != null) {
                    "Estimated: $${smin / 1000}k – $${(smax ?: smin) / 1000}k"
                } else {
                    "Could not isolate hidden salary band."
                }
            } catch (e: Exception) {
                _toastMessage.value = "Salary probe failed: ${e.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun analyzeFit(jobId: Long) {
        viewModelScope.launch {
            val rec = onDb { getJob(jobId) } ?: return@launch
            _busyMessage.value = "Running AI Fit Analysis..."
            try {
                val provider = LlmProviderRegistry.create(_config.value.llm, configRepo)
                val fit = TailorService.analyzeFit(provider, _profile.value, rec)
                onDb { saveLlmFit(jobId, fit) }
                refreshJobs()
                _toastMessage.value = "Fit: ${fit.fitScore}/100 (${fit.verdict})"
            } catch (e: Exception) {
                _toastMessage.value = "Fit analysis failed: ${e.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun enqueueTailor(jobId: Long, extraAngle: String = "") {
        if (jobId in _tailorQueue.value) {
            _toastMessage.value = "Already queued for AI tailoring"
            return
        }
        tailorJustQueued.update { it + jobId }
        _tailorQueue.value = _tailorQueue.value + jobId
        _toastMessage.value = "Queued for AI tailoring"
        // The title is only for the notification, so use what is already in memory.
        val title = (_selectedJob.value?.takeIf { it.id == jobId } ?: _jobs.value.firstOrNull { it.id == jobId })
            ?.title.orEmpty()
        TailorWorker.enqueue(getApplication(), jobId, title, extraAngle)
    }

    fun tailorAndRenderPdf(jobId: Long, extraAngle: String = "") {
        enqueueTailor(jobId, extraAngle)
    }

    fun renderPdfsFromSavedPackage(jobId: Long) {
        viewModelScope.launch {
            val rec = onDb { getJob(jobId) } ?: return@launch
            val payload = rec.tailoredPackage
            if (payload == null) {
                _toastMessage.value = "No saved tailored text found for this job."
                return@launch
            }
            _busyMessage.value = "Building A4 CV & Cover Letter PDFs from saved text..."
            try {
                tailorRunner.renderPdfs(
                    rec = rec,
                    payload = payload,
                    modelUsed = rec.tailoredModelUsed ?: "saved"
                )
                refreshJobs()
                _toastMessage.value = "Built PDFs to Downloads/JobScout (no AI call used)"
            } catch (e: Exception) {
                _toastMessage.value = "PDF render failed: ${e.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun resetTailoredToShortlisted(jobId: Long) {
        viewModelScope.launch {
            val rec = onDb { getJob(jobId) } ?: return@launch
            val folderName = TailorRunner.artifactFolderName(rec)
            withContext(Dispatchers.IO) {
                listOfNotNull(rec.cvPdfPath, rec.coverLetterPdfPath).forEach { path ->
                    runCatching { File(path).delete() }
                }
                runCatching { File(getApplication<Application>().filesDir, "artifacts/$folderName").deleteRecursively() }
            }
            onDb { clearTailoredPackage(jobId) }
            refreshJobs()
            _toastMessage.value = "Moved back to Shortlisted & cleared PDFs"
        }
    }

    fun swipeStatusChange(job: JobRecord, newStatus: JobStatus) {
        val prev = job.status
        setStatusInBackground(job.id, newStatus)
        pendingUndo = { setStatusInBackground(job.id, prev) }
        val shortTitle = if (job.title.length > 28) job.title.take(27).trimEnd() + "…" else job.title
        _undoLabel.value = "$shortTitle moved to ${newStatus.displayLabel()}"
    }

    /**
     * Writes a status change off the main thread. Writes share one DB thread, so a swipe
     * and its undo always land in the order they were made.
     */
    private fun setStatusInBackground(jobId: Long, status: JobStatus) {
        viewModelScope.launch {
            // `this.` is the JobDatabase receiver, not this view model's own updateStatus().
            onDb { this.updateStatus(jobId, status) }
            refreshJobs()
        }
    }

    fun undoLastSwipe() {
        pendingUndo?.invoke()
        pendingUndo = null
        _undoLabel.value = null
    }

    fun clearUndo() {
        pendingUndo = null
        _undoLabel.value = null
    }

    fun sharePdf(path: String) {
        val ctx = getApplication<Application>()
        val file = File(path)
        if (!file.exists()) {
            _toastMessage.value = "PDF file not found."
            return
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { ctx.startActivity(intent) }.onFailure {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(Intent.createChooser(sendIntent, "Open or Save PDF").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun updateStatus(jobId: Long, status: JobStatus) {
        setStatusInBackground(jobId, status)
    }

    fun updateLlmConfig(newLlm: LLMProviderConfig) {
        val updated = configRepo.saveConfig(_config.value.copy(llm = newLlm))
        _config.value = updated
        _toastMessage.value = "AI settings saved"
    }

    fun addCustomProviderPreset(label: String, baseUrl: String, model: String, apiKeyName: String, apiKeyValue: String) {
        val cleanId = "custom_${label.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')}"
        val keyEnv = apiKeyName.trim().ifBlank { "${cleanId.uppercase()}_API_KEY" }
        if (apiKeyValue.isNotBlank() && !storeApiKey(keyEnv, apiKeyValue)) {
            return
        }
        val preset = CustomProviderPreset(
            id = cleanId,
            label = label.trim(),
            baseUrl = baseUrl.trim(),
            model = model.trim(),
            apiKeyName = keyEnv
        )
        val cur = _config.value.llm
        val updatedList = cur.customPresets.filterNot { it.id == cleanId } + preset
        updateLlmConfig(cur.copy(activeProvider = cleanId, customPresets = updatedList))
    }

    fun saveApiKey(keyName: String, value: String) {
        if (storeApiKey(keyName, value)) {
            _toastMessage.value = if (value.isBlank()) "Cleared $keyName" else "Saved $keyName"
        }
    }

    /** Returns false (and tells the user) if the key couldn't be stored encrypted. */
    private fun storeApiKey(keyName: String, value: String): Boolean =
        try {
            configRepo.setApiKey(keyName, value)
            true
        } catch (e: SecretStoreException) {
            _toastMessage.value = "Saving $keyName failed: ${e.message}. The key was not stored."
            false
        }

    fun toggleQueryEnabled(index: Int) {
        val cur = _config.value
        val updatedQueries = cur.queries.mapIndexed { i, q ->
            if (i == index) q.copy(enabled = !q.enabled) else q
        }
        _config.value = configRepo.saveConfig(cur.copy(queries = updatedQueries))
    }

    fun addSearchQuery(q: SearchQueryConfig) {
        val cur = _config.value
        _config.value = configRepo.saveConfig(cur.copy(queries = cur.queries + q))
        _toastMessage.value = "Added query: ${q.name}"
    }

    fun updateSearchQuery(index: Int, q: SearchQueryConfig) {
        val cur = _config.value
        val updated = cur.queries.mapIndexed { i, old -> if (i == index) q else old }
        _config.value = configRepo.saveConfig(cur.copy(queries = updated))
        _toastMessage.value = "Updated query: ${q.name}"
    }

    fun deleteSearchQuery(index: Int) {
        val cur = _config.value
        val updated = cur.queries.filterIndexed { i, _ -> i != index }
        _config.value = configRepo.saveConfig(cur.copy(queries = updated))
        _toastMessage.value = "Deleted search query"
    }

    fun addBlockedCompany(company: String) {
        val cleaned = company.trim()
        if (cleaned.isEmpty()) return
        val cur = _config.value
        if (cur.blockedCompanies.any { it.equals(cleaned, ignoreCase = true) }) return
        val updated = configRepo.saveConfig(cur.copy(blockedCompanies = cur.blockedCompanies + cleaned))
        _config.value = updated
        rescoreInBackground(updated) { "Blocked '$cleaned' and re-scored jobs" }
    }

    fun removeBlockedCompany(company: String) {
        val cur = _config.value
        val updated = configRepo.saveConfig(
            cur.copy(blockedCompanies = cur.blockedCompanies.filterNot { it == company })
        )
        _config.value = updated
        rescoreInBackground(updated) { "Removed '$company' from blocklist" }
    }

    fun rescoreAllJobs() {
        rescoreInBackground(_config.value) { count -> "Re-scored $count job(s)" }
    }

    private fun rescoreInBackground(cfg: ScannerConfig, doneMessage: (Int) -> String) {
        viewModelScope.launch {
            _busyMessage.value = "Re-scoring jobs..."
            try {
                val count = onDb { rescoreAll(cfg) }
                refreshJobs()
                _toastMessage.value = doneMessage(count)
            } catch (e: Exception) {
                _toastMessage.value = "Re-score failed: ${e.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun saveProfile(updated: CandidateProfile) {
        _profile.value = configRepo.saveProfile(updated)
        _toastMessage.value = "Profile saved"
    }

    fun auditProfileWithAi() {
        viewModelScope.launch {
            _busyMessage.value = "Checking profile with AI..."
            try {
                val provider = LlmProviderRegistry.create(_config.value.llm, configRepo)
                val recent = onDb { listJobs(limit = 15) }
                val suggestions = TailorService.auditProfile(provider, _profile.value, recent)
                _profileAudit.value = suggestions
                _toastMessage.value = "AI profile suggestions ready!"
            } catch (e: Exception) {
                _toastMessage.value = "Profile check failed: ${e.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    /**
     * Returns the token to send to Desktop. If the user typed a pairing code, swap it for a
     * fresh token first (this also re-pairs a phone whose old pairing was removed on Desktop).
     */
    private suspend fun desktopTokenFor(normalizedUrl: String, pairingCode: String): String {
        val code = pairingCode.filter { it.isDigit() }
        if (code.isNotEmpty()) {
            val previousBusy = _busyMessage.value
            _busyMessage.value = "Pairing with Desktop..."
            val deviceName = listOf(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
                .filter { !it.isNullOrBlank() }
                .joinToString(" ")
            val token = SyncClient.pairWithDesktop(normalizedUrl, code, deviceName)
            configRepo.setDesktopSyncToken(token)
            _desktopPaired.value = true
            _busyMessage.value = previousBusy
            return token
        }
        return configRepo.getDesktopSyncToken().ifBlank {
            throw DesktopNotPairedException(
                "Not paired yet. On Desktop open Phone Sync, choose Pair a phone, and enter the code here."
            )
        }
    }

    private fun forgetDesktopPairing() {
        configRepo.clearDesktopSyncToken()
        _desktopPaired.value = false
    }

    fun syncWithDesktop(rawUrl: String, pairingCode: String = "", overwriteDesktopProfile: Boolean = true) {
        viewModelScope.launch {
            _busyMessage.value = "Syncing with Desktop & checking live job availability..."
            try {
                val normalized = SyncClient.normalizeBaseUrl(rawUrl)
                configRepo.setDesktopSyncUrl(normalized)
                _desktopSyncUrl.value = normalized
                val token = desktopTokenFor(normalized, pairingCode)

                val jobsToSync = onDb { listJobsForSync() }
                val res = SyncClient.syncWithDesktop(
                    rawUrl = normalized,
                    token = token,
                    profile = _profile.value,
                    overwriteProfile = overwriteDesktopProfile,
                    jobs = jobsToSync
                )
                val mergeSummary = onDb {
                    mergeDesktopSyncPayload(
                        desktopJobs = res.desktopJobs,
                        statusUpdates = res.statusUpdates,
                        expiredRemovedKeys = res.expiredRemovedKeys
                    )
                }
                refreshJobs()

                val msg = buildString {
                    append("Synced ${res.upserted} job(s) to Desktop")
                    if (mergeSummary.insertedFromDesktop > 0) {
                        append(", pulled ${mergeSummary.insertedFromDesktop} from Desktop")
                    }
                    if (mergeSummary.statusUpdatedOnPhone > 0) {
                        append(", ${mergeSummary.statusUpdatedOnPhone} status(es) updated")
                    }
                    if (res.expiredMarkedOnDesktop > 0 || mergeSummary.expiredFlaggedOnPhone > 0) {
                        val flagged = maxOf(res.expiredMarkedOnDesktop, mergeSummary.expiredFlaggedOnPhone)
                        append(", $flagged expired flagged")
                    }
                    if (res.expiredRemovedOnDesktop > 0 || mergeSummary.expiredRemovedOnPhone > 0) {
                        val deleted = maxOf(res.expiredRemovedOnDesktop, mergeSummary.expiredRemovedOnPhone)
                        append(", $deleted expired pruned")
                    }
                    if (overwriteDesktopProfile) append(", Profile synced")
                }
                _lastSyncSummary.value = msg
                _toastMessage.value = msg
            } catch (e: DesktopNotPairedException) {
                forgetDesktopPairing()
                val err = "Wi-Fi Sync failed: ${e.message}"
                _lastSyncSummary.value = err
                _toastMessage.value = err
            } catch (e: Exception) {
                val err = "Wi-Fi Sync failed: ${e.message}"
                _lastSyncSummary.value = err
                _toastMessage.value = err
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun pullProfileFromDesktop(rawUrl: String, pairingCode: String = "") {
        viewModelScope.launch {
            _busyMessage.value = "Pulling Profile & Pipeline from Desktop..."
            try {
                val normalized = SyncClient.normalizeBaseUrl(rawUrl)
                configRepo.setDesktopSyncUrl(normalized)
                _desktopSyncUrl.value = normalized
                val token = desktopTokenFor(normalized, pairingCode)

                val res = SyncClient.syncWithDesktop(
                    rawUrl = normalized,
                    token = token,
                    profile = null,
                    overwriteProfile = false,
                    jobs = emptyList()
                )
                val mergeSummary = onDb {
                    mergeDesktopSyncPayload(
                        desktopJobs = res.desktopJobs,
                        statusUpdates = res.statusUpdates,
                        expiredRemovedKeys = res.expiredRemovedKeys
                    )
                }
                refreshJobs()
                if (res.serverProfile != null) {
                    _profile.value = configRepo.saveProfile(res.serverProfile)
                }
                val msg = buildString {
                    append("Pulled Desktop profile")
                    if (mergeSummary.insertedFromDesktop > 0) append(" & ${mergeSummary.insertedFromDesktop} desktop job(s)")
                    if (mergeSummary.statusUpdatedOnPhone > 0) append(" (${mergeSummary.statusUpdatedOnPhone} status updated)")
                }
                _lastSyncSummary.value = msg
                _toastMessage.value = msg
            } catch (e: DesktopNotPairedException) {
                forgetDesktopPairing()
                val err = "Pull failed: ${e.message}"
                _lastSyncSummary.value = err
                _toastMessage.value = err
            } catch (e: Exception) {
                val err = "Pull failed: ${e.message}"
                _lastSyncSummary.value = err
                _toastMessage.value = err
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun saveQaEntry(entry: QABankEntry) {
        viewModelScope.launch {
            onDb { upsertQaEntry(entry) }
            refreshQa()
            _toastMessage.value = "Q&A entry saved"
        }
    }

    private fun recordToNormalized(r: JobRecord) = NormalizedJob(
        source = r.source,
        externalId = r.externalId,
        url = r.url,
        title = r.title,
        company = r.company,
        advertiserId = r.advertiserId,
        isAgency = r.isAgency,
        location = r.location,
        workType = r.workType,
        workArrangement = r.workArrangement,
        classifications = r.classifications,
        teaser = r.teaser,
        bulletPoints = r.bulletPoints,
        descriptionHtml = r.descriptionHtml,
        descriptionText = r.descriptionText,
        salaryLabel = r.salaryLabel,
        salaryEstMin = r.salaryEstMin,
        salaryEstMax = r.salaryEstMax,
        postedAt = r.postedAt,
        expiresAt = r.expiresAt,
        isLinkOut = r.isLinkOut,
        isExpired = r.isExpired,
        screeningQuestions = r.screeningQuestions,
        matchedQueries = r.matchedQueries.toMutableList()
    )

    private companion object {
        /** Wait this long after the last keystroke before querying the jobs list. */
        const val SEARCH_DEBOUNCE_MS = 250L

        /** A finished scan's result banner is shown again on app open only within this window. */
        const val SCAN_RESULT_TTL_MS = 60 * 60 * 1000L
    }
}
