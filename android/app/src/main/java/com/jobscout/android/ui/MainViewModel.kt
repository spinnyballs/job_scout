package com.jobscout.android.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jobscout.android.data.ConfigRepository
import com.jobscout.android.data.JobDatabase
import com.jobscout.android.domain.ManualJobParser
import com.jobscout.android.domain.ScoringEngine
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
import com.jobscout.android.network.LlmProviderRegistry
import com.jobscout.android.network.SeekClient
import com.jobscout.android.network.SyncClient
import com.jobscout.android.pdf.WebViewPdfRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import java.util.concurrent.atomic.AtomicBoolean

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val configRepo = ConfigRepository(application)
    private val db = JobDatabase(application) { configRepo.loadDefaultQaEntries() }

    /**
     * All SQLite work runs here, never on the main thread. A single background thread keeps
     * writes in the order they were issued (e.g. a swipe followed by its undo) and stops
     * list refreshes from racing the writes that triggered them.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dbDispatcher = Dispatchers.IO.limitedParallelism(1)

    private suspend fun <T> onDb(block: JobDatabase.() -> T): T = withContext(dbDispatcher) { db.block() }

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

    private val _tailorQueue = MutableStateFlow<Set<Long>>(emptySet())
    val tailorQueue: StateFlow<Set<Long>> = _tailorQueue.asStateFlow()

    private val _activeTailorId = MutableStateFlow<Long?>(null)
    val activeTailorId: StateFlow<Long?> = _activeTailorId.asStateFlow()

    /** Step-by-step progress of the CV / cover letter job that is running now, if any. */
    private val _tailorProgress = MutableStateFlow<TailorProgress?>(null)
    val tailorProgress: StateFlow<TailorProgress?> = _tailorProgress.asStateFlow()

    private val _undoOffer = MutableStateFlow<UndoOffer?>(null)
    val undoOffer: StateFlow<UndoOffer?> = _undoOffer.asStateFlow()

    private val _pendingPastePrefill = MutableStateFlow<ManualPastePrefill?>(null)
    val pendingPastePrefill: StateFlow<ManualPastePrefill?> = _pendingPastePrefill.asStateFlow()

    private var pendingUndo: (() -> Unit)? = null

    private val pendingAngles = mutableMapOf<Long, String>()
    /** Jobs queued to rebuild PDFs from saved text (no AI call) rather than run the AI again. */
    private val rebuildOnly = mutableSetOf<Long>()
    private val tailorChannel = kotlinx.coroutines.channels.Channel<Long>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private var currentTailorWork: Job? = null
    private val scanLock = AtomicBoolean(false)

    init {
        observeJobsList()
        refreshQa()
        viewModelScope.launch {
            for (jobId in tailorChannel) {
                // Stopped while it was still waiting in line.
                if (jobId !in _tailorQueue.value) continue
                _activeTailorId.value = jobId
                val pdfsOnly = rebuildOnly.remove(jobId)
                val angle = pendingAngles.remove(jobId) ?: ""
                val work = launch {
                    if (pdfsOnly) performPdfRebuild(jobId) else performTailor(jobId, angle)
                }
                currentTailorWork = work
                work.join()
                currentTailorWork = null
                _tailorProgress.value = null
                _tailorQueue.value = _tailorQueue.value - jobId
                _activeTailorId.value = null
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

    fun runScan(maxAutoSalaryProbes: Int = 6) {
        if (!scanLock.compareAndSet(false, true)) return
        viewModelScope.launch {
            val cfg = _config.value
            val client = SeekClient(cfg.requestDelayMs)
            val enabledQueries = cfg.queries.filter { it.enabled }
            val errors = mutableListOf<String>()

            _scanProgress.value = ScanProgress(
                isRunning = true,
                stage = "searching",
                message = "Scanning ${enabledQueries.size} search profile(s)...",
                queriesTotal = enabledQueries.size
            )

            try {
                val batch = linkedMapOf<String, NormalizedJob>()
                var fetched = 0
                enabledQueries.forEachIndexed { idx, q ->
                    _scanProgress.value = _scanProgress.value.copy(
                        message = "[${idx + 1}/${enabledQueries.size}] ${q.name}..."
                    )
                    try {
                        val items = client.search(cfg.defaultBoard, q)
                        for (item in items) {
                            fetched++
                            val existing = batch[item.externalId]
                            if (existing != null) {
                                q.name.let { name ->
                                    if (name !in existing.matchedQueries) existing.matchedQueries.add(name)
                                }
                            } else {
                                batch[item.externalId] = item
                            }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        errors.add("${q.name}: ${e.message}")
                    }
                    _scanProgress.value = _scanProgress.value.copy(
                        queriesDone = idx + 1,
                        fetched = fetched,
                        errors = errors.toList()
                    )
                }

                _scanProgress.value = _scanProgress.value.copy(stage = "enriching")
                val itemsList = batch.values.toList()
                val probeCandidates = mutableListOf<Triple<Long, NormalizedJob, Int>>()
                var newCount = 0
                var detailsDone = 0

                itemsList.forEachIndexed { i, job ->
                    val existing = onDb { getExistingRaw(job.source, job.externalId) }
                    val preScore = ScoringEngine.scoreJob(job, cfg)
                    val needsDetail = cfg.fetchDetailsForAllNew &&
                        (existing == null || existing.descriptionText.isBlank())

                    if (needsDetail && preScore.blockedReason == null) {
                        _scanProgress.value = _scanProgress.value.copy(
                            message = "Fetching JD (${i + 1}/${itemsList.size}): ${job.title.take(32)}..."
                        )
                        runCatching { client.enrichDetail(cfg.defaultBoard, job) }
                            .onSuccess { detailsDone++ }
                            .onFailure { errors.add("JD ${job.externalId}: ${it.message}") }
                    } else if (existing != null && existing.descriptionText.isNotBlank()) {
                        job.descriptionHtml = existing.descriptionHtml
                        job.descriptionText = existing.descriptionText
                        job.isLinkOut = existing.isLinkOut
                        if (job.salaryEstMin == null) {
                            job.salaryEstMin = existing.salaryEstMin
                            job.salaryEstMax = existing.salaryEstMax
                        }
                    }

                    val finalScore = ScoringEngine.scoreJob(job, cfg)
                    val (rowId, isNew) = onDb { upsertJob(job, finalScore) }
                    if (isNew) newCount++

                    if (finalScore.blockedReason == null && job.salaryEstMin == null &&
                        finalScore.score >= cfg.probeSalaryAboveScore
                    ) {
                        probeCandidates.add(Triple(rowId, job, finalScore.score))
                    }

                    _scanProgress.value = _scanProgress.value.copy(
                        newJobs = newCount,
                        detailsDone = detailsDone,
                        errors = errors.toList()
                    )
                }

                if (probeCandidates.isNotEmpty() && maxAutoSalaryProbes > 0) {
                    _scanProgress.value = _scanProgress.value.copy(stage = "probing_salary")
                    val top = probeCandidates.sortedByDescending { it.third }.take(maxAutoSalaryProbes)
                    var salDone = 0
                    top.forEachIndexed { idx, (rowId, job, _) ->
                        _scanProgress.value = _scanProgress.value.copy(
                            message = "Probing salary (${idx + 1}/${top.size}): ${job.title.take(30)}..."
                        )
                        runCatching { client.probeSalary(cfg.defaultBoard, job) }
                            .onSuccess { (smin, smax) ->
                                if (smin != null) {
                                    job.salaryEstMin = smin
                                    job.salaryEstMax = smax
                                    val bd = ScoringEngine.scoreJob(job, cfg)
                                    onDb { updateSalary(rowId, smin, smax, bd) }
                                    salDone++
                                }
                            }
                        _scanProgress.value = _scanProgress.value.copy(salariesDone = salDone)
                    }
                }

                refreshJobs()
                _scanProgress.value = _scanProgress.value.copy(
                    isRunning = false,
                    stage = "done",
                    message = "Done: $newCount new jobs ($fetched scanned)"
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _scanProgress.value = _scanProgress.value.copy(
                    isRunning = false,
                    stage = "error",
                    message = "Scan failed: ${e.message}"
                )
            } finally {
                scanLock.set(false)
            }
        }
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
                val fit = TailorService.analyzeFit(provider, _profile.value, rec)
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
        if (extraAngle.isNotBlank()) pendingAngles[jobId] = extraAngle
        rebuildOnly.remove(jobId)
        _tailorQueue.value = _tailorQueue.value + jobId
        tailorChannel.trySend(jobId)
        _toastMessage.value = if (_activeTailorId.value == null) {
            "Tailoring started"
        } else {
            "Queued for AI tailoring"
        }
    }

    fun tailorAndRenderPdf(jobId: Long, extraAngle: String = "") {
        enqueueTailor(jobId, extraAngle)
    }

    /**
     * Stops a CV / cover letter job: the running one is cancelled, a queued one is taken out
     * of the line. Text the AI already returned has been saved and is kept.
     */
    fun stopTailor(jobId: Long) {
        if (jobId !in _tailorQueue.value) return
        if (_activeTailorId.value == jobId) {
            currentTailorWork?.cancel()
            _toastMessage.value = "Stopped"
        } else {
            _tailorQueue.value = _tailorQueue.value - jobId
            pendingAngles.remove(jobId)
            rebuildOnly.remove(jobId)
            _toastMessage.value = "Removed from the queue"
        }
    }

    private fun setTailorStep(rec: JobRecord, step: TailorStep, usesAi: Boolean) {
        val now = System.currentTimeMillis()
        val prev = _tailorProgress.value?.takeIf { it.jobId == rec.id }
        _tailorProgress.value = TailorProgress(
            jobId = rec.id,
            jobTitle = rec.title,
            company = rec.company,
            step = step,
            usesAi = usesAi,
            startedAtMs = prev?.startedAtMs ?: now,
            stepStartedAtMs = now
        )
    }

    private suspend fun renderPdfsForTailoredPayload(
        rec: JobRecord,
        payload: com.jobscout.android.model.TailoredApplicationPayload,
        modelUsed: String,
        onStep: (TailorStep) -> Unit = {}
    ) {
        val profile = _profile.value
        val folderName = "job_${rec.id}_${TailorService.slugify(rec.company)}_${TailorService.slugify(rec.title)}"
        val outDir = File(getApplication<Application>().filesDir, "artifacts/$folderName")
        withContext(Dispatchers.IO) { outDir.mkdirs() }

        val baseName = "${TailorService.slugify(profile.fullName)}_${TailorService.slugify(rec.company)}_${TailorService.slugify(rec.title)}"
        val cvFileName = "${baseName}_CV.pdf"
        val clFileName = "${baseName}_Cover_Letter.pdf"

        val cvHtml = TailorService.renderCvHtml(profile, payload)
        val clHtml = TailorService.renderCoverLetterHtml(profile, payload, rec.title, rec.company)

        val cvPdf = File(outDir, cvFileName)
        val clPdf = File(outDir, clFileName)

        onStep(TailorStep.BUILDING_CV)
        WebViewPdfRenderer.renderHtmlToPdf(getApplication(), cvHtml, cvPdf)
        onStep(TailorStep.BUILDING_COVER_LETTER)
        WebViewPdfRenderer.renderHtmlToPdf(getApplication(), clHtml, clPdf)

        onStep(TailorStep.SAVING)
        withContext(Dispatchers.IO) {
            WebViewPdfRenderer.copyToDownloads(getApplication(), cvPdf, cvFileName)
            WebViewPdfRenderer.copyToDownloads(getApplication(), clPdf, clFileName)
        }

        onDb {
            saveTailoredPackage(
                jobId = rec.id,
                payload = payload,
                modelUsed = modelUsed,
                cvPdfPath = cvPdf.absolutePath,
                clPdfPath = clPdf.absolutePath
            )
        }
    }

    private suspend fun performTailor(jobId: Long, extraAngle: String) {
        val rec = onDb { getJob(jobId) } ?: return
        var savedPayload = false
        setTailorStep(rec, TailorStep.WRITING, usesAi = true)
        try {
            val provider = LlmProviderRegistry.create(_config.value.llm, configRepo)
            val profile = _profile.value
            val qa = onDb { listQaEntries() }
            val payload = TailorService.generateTailoredPackage(provider, profile, rec, qa, extraAngle)
            val modelName = provider.currentModelName()

            // Phase 1: Immediately persist the tailored JSON in SQLite BEFORE rendering PDFs
            // so a WebView or background interruption never loses a billed LLM response.
            // NonCancellable: pressing Stop right as the AI answers must not drop paid text.
            withContext(NonCancellable) {
                onDb {
                    saveTailoredPackage(
                        jobId = jobId,
                        payload = payload,
                        modelUsed = modelName,
                        cvPdfPath = rec.cvPdfPath,
                        clPdfPath = rec.coverLetterPdfPath
                    )
                }
            }
            savedPayload = true
            refreshJobs()

            // Phase 2: Render A4 PDFs locally from the saved payload
            renderPdfsForTailoredPayload(rec, payload, modelName) { step ->
                setTailorStep(rec, step, usesAi = true)
            }
            refreshJobs()
            _toastMessage.value = "CV and cover letter ready (saved to Downloads/JobScout): ${rec.title}"
        } catch (e: Exception) {
            if (e is CancellationException) {
                refreshJobs()
                throw e
            }
            if (savedPayload) {
                refreshJobs()
                _toastMessage.value = "Tailored text saved, but the PDFs failed (${e.message}). Tap Build PDFs to retry; no AI call needed."
            } else {
                _toastMessage.value = "Tailoring failed (${rec.title.take(22)}): ${e.message}"
            }
        }
    }

    /** Queues a PDF rebuild from the saved tailored text. Shares the tailoring queue and progress. */
    fun renderPdfsFromSavedPackage(jobId: Long) {
        if (jobId in _tailorQueue.value) {
            _toastMessage.value = "Already working on this job"
            return
        }
        rebuildOnly.add(jobId)
        _tailorQueue.value = _tailorQueue.value + jobId
        tailorChannel.trySend(jobId)
    }

    private suspend fun performPdfRebuild(jobId: Long) {
        val rec = onDb { getJob(jobId) } ?: return
        val payload = rec.tailoredPackage
        if (payload == null) {
            _toastMessage.value = "No saved tailored text found for this job."
            return
        }
        setTailorStep(rec, TailorStep.BUILDING_CV, usesAi = false)
        try {
            renderPdfsForTailoredPayload(
                rec = rec,
                payload = payload,
                modelUsed = rec.tailoredModelUsed ?: "saved"
            ) { step -> setTailorStep(rec, step, usesAi = false) }
            refreshJobs()
            _toastMessage.value = "Built PDFs to Downloads/JobScout (no AI call used)"
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            _toastMessage.value = "PDF build failed: ${e.message}"
        }
    }

    fun resetTailoredToShortlisted(jobId: Long) {
        viewModelScope.launch {
            val rec = onDb { getJob(jobId) } ?: return@launch
            val folderName = "job_${rec.id}_${TailorService.slugify(rec.company)}_${TailorService.slugify(rec.title)}"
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
        if (apiKeyValue.isNotBlank()) {
            configRepo.setApiKey(keyEnv, apiKeyValue)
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
        configRepo.setApiKey(keyName, value)
        _toastMessage.value = if (value.isBlank()) "Cleared $keyName" else "Saved $keyName"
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

    fun syncWithDesktop(rawUrl: String, overwriteDesktopProfile: Boolean = true) {
        launchBusy {
            _busyMessage.value = "Syncing with Desktop & checking live job availability…"
            try {
                val normalized = SyncClient.normalizeBaseUrl(rawUrl)
                configRepo.setDesktopSyncUrl(normalized)
                _desktopSyncUrl.value = normalized

                val jobsToSync = onDb { listJobsForSync() }
                val res = SyncClient.syncWithDesktop(
                    rawUrl = normalized,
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

    fun pullProfileFromDesktop(rawUrl: String) {
        launchBusy {
            _busyMessage.value = "Pulling Profile & Pipeline from Desktop…"
            try {
                val normalized = SyncClient.normalizeBaseUrl(rawUrl)
                configRepo.setDesktopSyncUrl(normalized)
                _desktopSyncUrl.value = normalized

                val res = SyncClient.syncWithDesktop(
                    rawUrl = normalized,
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
    }
}
