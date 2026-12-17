package com.jobscout.android.domain

import android.content.Context
import com.jobscout.android.data.JobDatabase
import com.jobscout.android.data.JobStore
import com.jobscout.android.model.NormalizedJob
import com.jobscout.android.model.ScanProgress
import com.jobscout.android.model.ScannerConfig
import com.jobscout.android.network.SeekBlockedException
import com.jobscout.android.network.SeekClient
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs a full SEEK scan: search every enabled query, fetch missing job descriptions,
 * score and save each job, then probe hidden salaries for the best matches.
 *
 * Runs inside [com.jobscout.android.work.ScanWorker] so it keeps going when the app is
 * in the background. [onProgress] is called after every step.
 */
class JobScanner(private val context: Context) {

    private suspend fun <T> onDb(block: JobDatabase.() -> T): T = JobStore.use(context, block)

    suspend fun run(
        cfg: ScannerConfig,
        maxAutoSalaryProbes: Int,
        onProgress: suspend (ScanProgress) -> Unit
    ): ScanProgress {
        val client = SeekClient(cfg.requestDelayMs)
        val enabledQueries = cfg.queries.filter { it.enabled }
        val errors = mutableListOf<String>()

        var progress = ScanProgress(
            isRunning = true,
            stage = "searching",
            message = "Scanning ${enabledQueries.size} search profile(s)...",
            queriesTotal = enabledQueries.size
        )
        suspend fun update(next: ScanProgress) {
            progress = next
            onProgress(next)
        }
        onProgress(progress)

        try {
            val batch = linkedMapOf<String, NormalizedJob>()
            var fetched = 0
            var queriesFailed = 0
            var blocked = false
            for ((idx, q) in enabledQueries.withIndex()) {
                update(progress.copy(message = "[${idx + 1}/${enabledQueries.size}] ${q.name}..."))
                try {
                    val items = client.search(cfg.defaultBoard, q)
                    for (item in items) {
                        fetched++
                        val existing = batch[item.externalId]
                        if (existing != null) {
                            if (q.name !in existing.matchedQueries) existing.matchedQueries.add(q.name)
                        } else {
                            batch[item.externalId] = item
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    queriesFailed++
                    blocked = e is SeekBlockedException
                    errors.add("${q.name}: ${e.message}")
                }
                update(
                    progress.copy(
                        queriesDone = idx + 1,
                        fetched = fetched,
                        errors = errors.toList()
                    )
                )
                // Once SEEK refuses, the other searches would only be refused too.
                if (blocked) break
            }
            val firstSearchError = errors.firstOrNull()

            update(progress.copy(stage = "enriching"))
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
                    update(
                        progress.copy(
                            message = "Fetching JD (${i + 1}/${itemsList.size}): ${job.title.take(32)}..."
                        )
                    )
                    try {
                        client.enrichDetail(cfg.defaultBoard, job)
                        detailsDone++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors.add("JD ${job.externalId}: ${e.message}")
                    }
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

                update(
                    progress.copy(
                        newJobs = newCount,
                        detailsDone = detailsDone,
                        errors = errors.toList()
                    )
                )
            }

            if (probeCandidates.isNotEmpty() && maxAutoSalaryProbes > 0) {
                update(progress.copy(stage = "probing_salary"))
                val top = probeCandidates.sortedByDescending { it.third }.take(maxAutoSalaryProbes)
                var salDone = 0
                top.forEachIndexed { idx, (rowId, job, _) ->
                    update(
                        progress.copy(
                            message = "Probing salary (${idx + 1}/${top.size}): ${job.title.take(30)}..."
                        )
                    )
                    try {
                        val (smin, smax) = client.probeSalary(cfg.defaultBoard, job)
                        if (smin != null) {
                            job.salaryEstMin = smin
                            job.salaryEstMax = smax
                            val bd = ScoringEngine.scoreJob(job, cfg)
                            onDb { updateSalary(rowId, smin, smax, bd) }
                            salDone++
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A failed probe just leaves the salary unknown, as before.
                    }
                    update(progress.copy(salariesDone = salDone))
                }
            }

            val outcome = scanOutcome(
                queriesTotal = enabledQueries.size,
                queriesFailed = queriesFailed,
                blocked = blocked,
                fetched = fetched,
                newJobs = newCount,
                firstError = firstSearchError
            )
            update(progress.copy(isRunning = false, stage = outcome.stage, message = outcome.message))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            update(
                progress.copy(
                    isRunning = false,
                    stage = "error",
                    message = "Scan failed: ${e.message}"
                )
            )
        }
        return progress
    }
}
