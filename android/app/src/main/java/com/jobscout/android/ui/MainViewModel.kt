package com.jobscout.android.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.jobscout.android.data.AboutMeStore
import com.jobscout.android.data.ConfigRepository
import com.jobscout.android.data.DraftChatStore
import com.jobscout.android.domain.CvTemplate
import com.jobscout.android.domain.CostEstimator
import com.jobscout.android.domain.AboutMe
import com.jobscout.android.domain.DraftChatMessage
import com.jobscout.android.domain.DraftChatService
import com.jobscout.android.domain.NoteChoice
import com.jobscout.android.data.SecretStoreException
import com.jobscout.android.data.JobDatabase
import com.jobscout.android.data.JobStore
import com.jobscout.android.domain.ManualJobParser
import com.jobscout.android.domain.ScoringEngine
import com.jobscout.android.domain.GeneralCv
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
import com.jobscout.android.network.PairingQr
import com.jobscout.android.network.SeekClient
import com.jobscout.android.network.SyncClient
import com.jobscout.android.domain.TailorStep
import com.jobscout.android.work.ScanWorker
import com.jobscout.android.work.TailorWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val configRepo = ConfigRepository(application)
    private val workManager = WorkManager.getInstance(application)
    private val tailorRunner = TailorRunner(application)
    private val generalCv = GeneralCv(application)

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

    /** New jobs to triage, plus ones hidden by the filters (shown folded away). */
    private val _inboxJobs = MutableStateFlow<List<JobRecord>>(emptyList())
    val inboxJobs: StateFlow<List<JobRecord>> = _inboxJobs.asStateFlow()

    /** Every job you've acted on: shortlisted through to closed or skipped. */
    private val _pipelineJobs = MutableStateFlow<List<JobRecord>>(emptyList())
    val pipelineJobs: StateFlow<List<JobRecord>> = _pipelineJobs.asStateFlow()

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

    /** The long task behind [busyMessage]. Only one runs at a time, and the person can cancel it. */
    private var busyWork: Job? = null

    private fun launchBusy(block: suspend CoroutineScope.() -> Unit) {
        if (busyWork?.isActive == true) {
            val current = _busyMessage.value ?: "the current task"
            _toastMessage.value = "Still working on: $current"
            return
        }
        busyWork = viewModelScope.launch(block = block)
    }

    fun cancelBusyWork() {
        val work = busyWork?.takeIf { it.isActive } ?: return
        work.cancel()
        _busyMessage.value = null
        _toastMessage.value = "Cancelled"
    }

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

    /** Progress reported by the running [TailorWorker] request. */
    private val _workerTailorProgress = MutableStateFlow<TailorProgress?>(null)

    /** Progress of a PDF rebuild from saved text (no AI call), which runs in this view model. */
    private val _pdfRebuild = MutableStateFlow<TailorProgress?>(null)

    /** Step-by-step progress of the CV / cover letter work running now, if any. */
    val tailorProgress: StateFlow<TailorProgress?> =
        combine(_workerTailorProgress, _pdfRebuild) { worker, rebuild -> worker ?: rebuild }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _undoOffer = MutableStateFlow<UndoOffer?>(null)
    val undoOffer: StateFlow<UndoOffer?> = _undoOffer.asStateFlow()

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
                val running = pending.firstOrNull { it.state == WorkInfo.State.RUNNING }
                _activeTailorId.value = running?.let { TailorWorker.jobIdOf(it) }
                _workerTailorProgress.value = running?.let { info ->
                    val id = TailorWorker.jobIdOf(info) ?: return@let null
                    val p = TailorWorker.progressOf(info) ?: return@let null
                    val job = _selectedJob.value?.takeIf { it.id == id } ?: _jobs.value.firstOrNull { it.id == id }
                    TailorProgress(
                        jobId = id,
                        jobTitle = job?.title.orEmpty(),
                        company = job?.company.orEmpty(),
                        step = p.step,
                        usesAi = true,
                        startedAtMs = p.startedAtMs,
                        stepStartedAtMs = p.stageStartedAtMs
                    )
                }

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
                    val (inbox, pipeline, filtered) = onDb {
                        Triple(
                            listJobSummaries(search = search, statusFilter = INBOX_STATUSES),
                            listJobSummaries(search = search, statusFilter = PIPELINE_STATUSES, limit = 500),
                            if (filter != null) listJobSummaries(search = search, statusFilter = filter) else null
                        )
                    }
                    _inboxJobs.value = inbox
                    _pipelineJobs.value = pipeline
                    _jobs.value = filtered ?: (inbox + pipeline)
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

    /** Opens a job's page when only its id is known (e.g. from the progress strip). */
    fun selectJobById(id: Long) {
        selectJobLoad?.cancel()
        selectJobLoad = viewModelScope.launch {
            onDb { getJob(id) }?.let { _selectedJob.value = it }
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

    /** Opens a saved search's normal results page in the SEEK app or browser. */
    fun openSearchOnSeek(query: SearchQueryConfig) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(SeekClient.searchPageUrl(_config.value.defaultBoard, query)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { getApplication<Application>().startActivity(intent) }
            .onFailure { _toastMessage.value = "Could not open SEEK. Is a browser installed?" }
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
        launchBusy {
            _busyMessage.value = "Importing SEEK job…"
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
                if (e is CancellationException) throw e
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
        launchBusy {
            val rawJd = descriptionText.trim()
            if (rawJd.length < 20) {
                _toastMessage.value = "Please paste the job description text (at least a few lines)."
                return@launchBusy
            }
            _busyMessage.value = "Parsing & importing pasted JD…"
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
                if (e is CancellationException) throw e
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
        launchBusy {
            val rec = onDb { getJob(jobId) } ?: return@launchBusy
            if (rec.source == "manual") {
                _toastMessage.value = "Hidden salary probing is only available for SEEK-listed jobs."
                return@launchBusy
            }
            _busyMessage.value = "Estimating hidden SEEK salary…"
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
                if (e is CancellationException) throw e
                _toastMessage.value = "Salary probe failed: ${e.message}"
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun analyzeFit(jobId: Long) {
        launchBusy {
            val rec = onDb { getJob(jobId) } ?: return@launchBusy
            _busyMessage.value = "Running AI Fit Analysis…"
            try {
                val provider = LlmProviderRegistry.create(_config.value.llm, configRepo)
                val fit = TailorService.analyzeFit(provider, _profile.value, rec, _aboutMe.value)
                onDb { saveLlmFit(jobId, fit) }
                refreshJobs()
                _toastMessage.value = "Fit: ${fit.fitScore}/100 (${fit.verdict})"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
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

    /**
     * Stops a CV / cover letter job, whether it is running or still waiting in line.
     * Text the AI already returned has been saved and is kept.
     */
    fun stopTailor(jobId: Long) {
        if (_pdfRebuild.value?.jobId == jobId) {
            pdfRebuildWork?.cancel()
            _toastMessage.value = "Stopped"
            return
        }
        if (jobId !in _tailorQueue.value) return
        val wasRunning = _activeTailorId.value == jobId
        tailorJustQueued.update { it - jobId }
        _tailorQueue.value = _tailorQueue.value - jobId
        viewModelScope.launch {
            runCatching { TailorWorker.stop(getApplication(), jobId) }
                .onFailure { _toastMessage.value = "Could not stop tailoring: ${it.message}" }
        }
        _toastMessage.value = if (wasRunning) "Stopped. Any text the AI already sent is saved." else "Removed from the queue"
    }

    private var pdfRebuildWork: Job? = null

    /** Rebuilds the PDFs from saved text. Quick and needs no AI call, so it runs here, not in the worker. */
    fun renderPdfsFromSavedPackage(jobId: Long) {
        if (pdfRebuildWork?.isActive == true) {
            _toastMessage.value = "Already building PDFs"
            return
        }
        if (jobId in _tailorQueue.value) {
            _toastMessage.value = "Already working on this job"
            return
        }
        pdfRebuildWork = viewModelScope.launch {
            val rec = onDb { getJob(jobId) } ?: return@launch
            val payload = rec.tailoredPackage
            if (payload == null) {
                _toastMessage.value = "No saved tailored text found for this job."
                return@launch
            }
            val startedAt = System.currentTimeMillis()
            fun step(s: TailorStep) {
                _pdfRebuild.value = TailorProgress(
                    jobId = rec.id,
                    jobTitle = rec.title,
                    company = rec.company,
                    step = s,
                    usesAi = false,
                    startedAtMs = startedAt,
                    stepStartedAtMs = System.currentTimeMillis()
                )
            }
            step(TailorStep.BUILDING_CV)
            try {
                tailorRunner.renderPdfs(rec, payload, rec.tailoredModelUsed ?: "saved") { step(it) }
                refreshJobs()
                _toastMessage.value = "Built PDFs to Downloads/JobScout (no AI call used)"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _toastMessage.value = "PDF build failed: ${e.message}"
            } finally {
                _pdfRebuild.value = null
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

    /** Moves a job to another stage and offers Undo. Used by swipes, card buttons and the detail screen. */
    fun swipeStatusChange(job: JobRecord, newStatus: JobStatus) {
        if (job.status == newStatus) return
        val prev = job.status
        setStatusInBackground(job.id, newStatus)
        val shortTitle = if (job.title.length > 28) job.title.take(27).trimEnd() + "…" else job.title
        offerUndo("$shortTitle moved to ${newStatus.displayLabel()}") {
            setStatusInBackground(job.id, prev)
        }
    }

    fun changeStatus(job: JobRecord, newStatus: JobStatus) = swipeStatusChange(job, newStatus)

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

    /** Shows [label] with an Undo button; [undo] runs if the person taps it. */
    private fun offerUndo(label: String, undo: () -> Unit) {
        pendingUndo = undo
        _undoOffer.value = UndoOffer(label)
    }

    fun undoLastSwipe() {
        pendingUndo?.invoke()
        pendingUndo = null
        _undoOffer.value = null
    }

    /** Drops the undo for [offer] once its snackbar has gone, unless a newer one replaced it. */
    fun clearUndo(offer: UndoOffer? = null) {
        if (offer != null && _undoOffer.value !== offer) return
        pendingUndo = null
        _undoOffer.value = null
    }

    // ---- CV / cover letter chat --------------------------------------------------------

    private val draftChatStore = DraftChatStore(application)
    private val aboutMeStore = AboutMeStore(application)

    /** Notes about the person that every chat and AI draft reads. Only they can change them. */
    private val _aboutMe = MutableStateFlow(aboutMeStore.load())
    val aboutMe: StateFlow<String> = _aboutMe.asStateFlow()

    /** Chat history per job, loaded when the job's page opens. */
    private val _draftChats = MutableStateFlow<Map<Long, List<DraftChatMessage>>>(emptyMap())
    val draftChats: StateFlow<Map<Long, List<DraftChatMessage>>> = _draftChats.asStateFlow()

    /** Jobs waiting on an AI chat reply. */
    private val _draftChatSending = MutableStateFlow<Set<Long>>(emptySet())
    val draftChatSending: StateFlow<Set<Long>> = _draftChatSending.asStateFlow()

    fun saveAboutMe(text: String) {
        if (storeAboutMe(text)) _toastMessage.value = "About me saved"
    }

    private fun storeAboutMe(text: String): Boolean =
        runCatching { _aboutMe.value = aboutMeStore.save(text) }
            .onFailure { _toastMessage.value = "Couldn't save About me. Please try again." }
            .isSuccess

    /** Saves or turns down the note a chat reply offered for About me. */
    fun answerNoteSuggestion(jobId: Long, messageId: Long, save: Boolean) {
        val note = _draftChats.value[jobId]?.firstOrNull { it.id == messageId }
            ?.takeIf { it.noteChoice == NoteChoice.PENDING }?.noteSuggestion ?: return
        if (save && AboutMe.suggestionToShow(note, _aboutMe.value, emptyList()) != null) {
            val updated = AboutMe.add(_aboutMe.value, note)
            if (updated == _aboutMe.value) {
                _toastMessage.value = "About me is full. Shorten it in You > About me, then try again."
                return
            }
            if (!storeAboutMe(updated)) return
        }
        viewModelScope.launch {
            updateDraftChat(jobId) { list ->
                list.map {
                    if (it.id == messageId) it.copy(noteChoice = if (save) NoteChoice.SAVED else NoteChoice.DECLINED) else it
                }
            }
        }
    }

    fun loadDraftChat(jobId: Long) {
        if (jobId in _draftChats.value) return
        viewModelScope.launch {
            val messages = draftChatStore.load(jobId)
            _draftChats.update { if (jobId in it) it else it + (jobId to messages) }
        }
    }

    private suspend fun updateDraftChat(jobId: Long, change: (List<DraftChatMessage>) -> List<DraftChatMessage>) {
        val updated = change(_draftChats.value[jobId] ?: draftChatStore.load(jobId))
        _draftChats.update { it + (jobId to updated) }
        draftChatStore.save(jobId, updated)
    }

    /** A rough cost for the next chat message on this job, from the size of what will be sent. */
    fun draftChatCostHint(job: JobRecord): String {
        val model = runCatching { LlmProviderRegistry.create(_config.value.llm, configRepo).currentModelName() }
            .getOrDefault("")
        val prompt = DraftChatService.buildPrompt(
            _profile.value, job, job.tailoredPackage, _draftChats.value[job.id].orEmpty(), "", _aboutMe.value
        )
        val inTokens = CostEstimator.tokens(prompt.system.length + prompt.user.length + DraftChatService.schemaChars)
        // A reply that rewrites the cover letter is about 600 tokens; a plain answer far less.
        val cost = CostEstimator.format(CostEstimator.usd(model, inTokens, 600))
        return if (cost != null) "Each message costs $cost on $model" else "Each message sends about ${inTokens / 1000 + 1}k tokens to $model"
    }

    fun sendDraftChat(jobId: Long, text: String) {
        val message = text.trim()
        if (message.isEmpty() || jobId in _draftChatSending.value) return
        _draftChatSending.update { it + jobId }
        viewModelScope.launch {
            try {
                val history = _draftChats.value[jobId] ?: draftChatStore.load(jobId)
                updateDraftChat(jobId) { it + DraftChatMessage(id = System.currentTimeMillis(), fromUser = true, text = message) }
                val rec = onDb { getJob(jobId) } ?: return@launch
                val provider = LlmProviderRegistry.create(_config.value.llm, configRepo)
                val model = provider.currentModelName()
                val prompt = DraftChatService.buildPrompt(_profile.value, rec, rec.tailoredPackage, history, message, _aboutMe.value)
                val reply = try {
                    DraftChatService.send(provider, prompt)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    updateDraftChat(jobId) {
                        it + DraftChatMessage(
                            id = System.currentTimeMillis(),
                            fromUser = false,
                            text = "That didn't go through: ${e.message}",
                            failed = true
                        )
                    }
                    return@launch
                }
                val inTokens = CostEstimator.tokens(prompt.system.length + prompt.user.length + DraftChatService.schemaChars)
                val outTokens = CostEstimator.tokens(DraftChatService.replyChars(reply))

                // Apply any rewrite to the saved draft. The PDFs are cleared because they no
                // longer match; the page then offers Build PDFs (no AI call).
                val draft = rec.tailoredPackage
                var changed = emptyList<String>()
                if (draft != null) {
                    val (newDraft, names) = reply.applyTo(draft)
                    if (names.isNotEmpty()) {
                        withContext(NonCancellable) {
                            onDb {
                                saveTailoredPackage(
                                    jobId = jobId,
                                    payload = newDraft,
                                    modelUsed = rec.tailoredModelUsed ?: model,
                                    cvPdfPath = null,
                                    clPdfPath = null
                                )
                            }
                        }
                        changed = names
                        refreshJobs()
                    }
                }
                val declined = history.filter { it.noteChoice == NoteChoice.DECLINED }.mapNotNull { it.noteSuggestion }
                updateDraftChat(jobId) {
                    it + DraftChatMessage(
                        id = System.currentTimeMillis(),
                        fromUser = false,
                        noteSuggestion = AboutMe.suggestionToShow(reply.rememberNote, _aboutMe.value, declined),
                        text = reply.reply.ifBlank { if (changed.isEmpty()) "(no reply)" else "Done." },
                        changed = changed,
                        previousDraft = if (changed.isNotEmpty()) draft else null,
                        estCostUsd = CostEstimator.usd(model, inTokens, outTokens),
                        estTokens = inTokens + outTokens,
                        model = model
                    )
                }
            } finally {
                _draftChatSending.update { it - jobId }
            }
        }
    }

    /** Puts the draft back to how it was before [messageId]'s change. Only the latest change can be undone. */
    fun undoDraftChatChange(jobId: Long, messageId: Long) {
        viewModelScope.launch {
            val messages = _draftChats.value[jobId] ?: return@launch
            val latest = messages.lastOrNull { it.changed.isNotEmpty() && !it.undone } ?: return@launch
            if (latest.id != messageId) return@launch
            val previous = latest.previousDraft ?: return@launch
            val rec = onDb { getJob(jobId) } ?: return@launch
            onDb {
                saveTailoredPackage(
                    jobId = jobId,
                    payload = previous,
                    modelUsed = rec.tailoredModelUsed ?: "saved",
                    cvPdfPath = null,
                    clPdfPath = null
                )
            }
            refreshJobs()
            updateDraftChat(jobId) { list -> list.map { if (it.id == messageId) it.copy(undone = true) else it } }
            _toastMessage.value = "Change undone. Build PDFs again to update them."
        }
    }

    /**
     * Saves the CV section order the person chose on the job page. The PDFs no longer match,
     * so they are cleared and the page offers Build PDFs (no AI call).
     */
    fun setCvSectionOrder(jobId: Long, order: List<String>) {
        viewModelScope.launch {
            val rec = onDb { getJob(jobId) } ?: return@launch
            val draft = rec.tailoredPackage ?: return@launch
            val newOrder = CvTemplate.orderForPage(order)
            if (newOrder == CvTemplate.orderForPage(draft.sectionOrder)) return@launch
            onDb {
                saveTailoredPackage(
                    jobId = jobId,
                    payload = draft.copy(sectionOrder = newOrder),
                    modelUsed = rec.tailoredModelUsed ?: "saved",
                    cvPdfPath = null,
                    clPdfPath = null
                )
            }
            refreshJobs()
            _toastMessage.value = "CV sections saved. Build PDFs to update them."
        }
    }

    fun clearDraftChat(jobId: Long) {
        viewModelScope.launch {
            val before = _draftChats.value[jobId].orEmpty()
            if (before.isEmpty()) return@launch
            updateDraftChat(jobId) { emptyList() }
            offerUndo("Chat cleared") {
                viewModelScope.launch { updateDraftChat(jobId) { before } }
            }
        }
    }

    private val _generalCvBuilding = MutableStateFlow(false)
    val generalCvBuilding: StateFlow<Boolean> = _generalCvBuilding.asStateFlow()

    /** Opens the general CV, or offers it to other apps when [share] is set, building it first if needed. */
    fun openGeneralCv(share: Boolean) {
        if (_generalCvBuilding.value) return
        _generalCvBuilding.value = true
        viewModelScope.launch {
            try {
                val pdf = generalCv.upToDatePdf(_profile.value)
                if (share) sendPdf(pdf) else sharePdf(pdf.absolutePath)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _toastMessage.value = "General CV failed: ${e.message}"
            } finally {
                _generalCvBuilding.value = false
            }
        }
    }

    private fun sendPdf(file: File) {
        val ctx = getApplication<Application>()
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(Intent.createChooser(sendIntent, "Open or Save PDF").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
        runCatching { ctx.startActivity(intent) }.onFailure { sendPdf(file) }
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
        val removed = cur.queries.getOrNull(index) ?: return
        val updated = cur.queries.filterIndexed { i, _ -> i != index }
        _config.value = configRepo.saveConfig(cur.copy(queries = updated))
        offerUndo("Deleted search \"${removed.name}\"") {
            val now = _config.value
            val restored = now.queries.toMutableList().apply { add(index.coerceIn(0, size), removed) }
            _config.value = configRepo.saveConfig(now.copy(queries = restored))
        }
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
        rescoreInBackground(updated) { null }
        offerUndo("Unblocked $company") { addBlockedCompany(company) }
    }

    fun rescoreAllJobs() {
        rescoreInBackground(_config.value) { count -> "Re-scored $count job(s)" }
    }

    private var rescoreWork: Job? = null

    /**
     * Re-scores every job off the main thread. A newer call replaces an older one, so
     * block / unblock / undo in quick succession always ends on the latest config.
     */
    private fun rescoreInBackground(cfg: ScannerConfig, doneMessage: (Int) -> String?) {
        rescoreWork?.cancel()
        rescoreWork = viewModelScope.launch {
            try {
                val count = onDb { rescoreAll(cfg) }
                refreshJobs()
                doneMessage(count)?.let { _toastMessage.value = it }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _toastMessage.value = "Re-score failed: ${e.message}"
            }
        }
    }

    fun saveProfile(updated: CandidateProfile) {
        _profile.value = configRepo.saveProfile(updated)
        _toastMessage.value = "Profile saved"
    }

    /** Saves a profile with something removed from it, and offers Undo to put it back. */
    fun deleteFromProfile(updated: CandidateProfile, label: String) {
        val previous = _profile.value
        _profile.value = configRepo.saveProfile(updated)
        offerUndo(label) { _profile.value = configRepo.saveProfile(previous) }
    }

    fun auditProfileWithAi() {
        launchBusy {
            _busyMessage.value = "Checking profile with AI…"
            try {
                val provider = LlmProviderRegistry.create(_config.value.llm, configRepo)
                val recent = onDb { listJobs(limit = 15) }
                val suggestions = TailorService.auditProfile(provider, _profile.value, recent)
                _profileAudit.value = suggestions
                _toastMessage.value = "AI profile suggestions ready!"
            } catch (e: Exception) {
                if (e is CancellationException) throw e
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
            _busyMessage.value = "Pairing with Desktop…"
            val token = SyncClient.pairWithDesktop(normalizedUrl, code, phoneName())
            configRepo.setDesktopSyncToken(token)
            _desktopPaired.value = true
            _busyMessage.value = previousBusy
            return token
        }
        return configRepo.getDesktopSyncToken().ifBlank {
            throw DesktopNotPairedException(
                "Not paired yet. On your PC open You > Phone sync, choose Show QR code, and tap Scan QR code here."
            )
        }
    }

    /** How this phone is listed under Paired phones on the PC. */
    private fun phoneName(): String =
        listOf(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
            .filter { !it.isNullOrBlank() }
            .joinToString(" ")

    /**
     * Pair with the PC from the QR code on its Phone sync page: read the code and the PC's
     * addresses, pair with the first address that answers, and remember it for Sync now.
     */
    fun pairWithDesktopFromQr(scanned: String) {
        launchBusy {
            _busyMessage.value = "Linking with your PC…"
            try {
                val qr = PairingQr.parse(scanned)
                val (url, token) = SyncClient.pairWithFirstReachable(qr.urls, qr.code, phoneName())
                configRepo.setDesktopSyncUrl(url)
                _desktopSyncUrl.value = url
                configRepo.setDesktopSyncToken(token)
                _desktopPaired.value = true
                _lastSyncSummary.value = null
                _toastMessage.value = "Linked with your PC at ${url.removePrefix("http://")}. Tap Sync now to send your jobs."
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val err = "Linking failed: ${e.message}"
                _lastSyncSummary.value = err
                _toastMessage.value = err
            } finally {
                _busyMessage.value = null
            }
        }
    }

    /** A note from the QR scanner: it is downloading, could not open, or read nothing useful. */
    fun showSyncNotice(message: String) {
        _toastMessage.value = message
    }

    private fun forgetDesktopPairing() {
        configRepo.clearDesktopSyncToken()
        _desktopPaired.value = false
    }

    fun syncWithDesktop(rawUrl: String, pairingCode: String = "", overwriteDesktopProfile: Boolean = true) {
        launchBusy {
            _busyMessage.value = "Syncing with Desktop & checking live job availability…"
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
                if (e is CancellationException) throw e
                val err = "Wi-Fi Sync failed: ${e.message}"
                _lastSyncSummary.value = err
                _toastMessage.value = err
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun pullProfileFromDesktop(rawUrl: String, pairingCode: String = "") {
        launchBusy {
            _busyMessage.value = "Pulling Profile & Pipeline from Desktop…"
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
                if (e is CancellationException) throw e
                val err = "Pull failed: ${e.message}"
                _lastSyncSummary.value = err
                _toastMessage.value = err
            } finally {
                _busyMessage.value = null
            }
        }
    }

    fun deleteQaEntry(entry: QABankEntry) {
        val id = entry.id ?: return
        viewModelScope.launch {
            onDb { deleteQaEntry(id) }
            refreshQa()
            offerUndo("Deleted answer \"${entry.canonicalKey}\"") {
                viewModelScope.launch {
                    onDb { upsertQaEntry(entry.copy(id = null)) }
                    refreshQa()
                }
            }
        }
    }

    /** Stops a running scan. Jobs it already saved stay. */
    fun stopScan() {
        workManager.cancelUniqueWork(ScanWorker.UNIQUE_NAME)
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
        const val INBOX_STATUSES = "discovered,blocked"
        const val PIPELINE_STATUSES = "shortlisted,tailored,applied,interview,no_reply,rejected,skipped"

        /** Wait this long after the last keystroke before querying the jobs list. */
        const val SEARCH_DEBOUNCE_MS = 250L

        /** A finished scan's result banner is shown again on app open only within this window. */
        const val SCAN_RESULT_TTL_MS = 60 * 60 * 1000L
    }
}
