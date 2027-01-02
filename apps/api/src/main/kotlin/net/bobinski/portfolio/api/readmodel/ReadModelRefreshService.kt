package net.bobinski.portfolio.api.readmodel

import java.time.Clock
import net.bobinski.portfolio.api.monitoring.PortfolioMetrics
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.bobinski.portfolio.api.domain.model.AuditEventCategory
import net.bobinski.portfolio.api.domain.model.AuditEventOutcome
import net.bobinski.portfolio.api.domain.service.AuditLogService
import net.bobinski.portfolio.api.domain.service.PortfolioHistoryService
import net.bobinski.portfolio.api.domain.service.PortfolioReadModelCacheDescriptorService
import net.bobinski.portfolio.api.domain.service.PortfolioReturns
import net.bobinski.portfolio.api.domain.service.PortfolioReturnsService
import net.bobinski.portfolio.api.domain.service.ReadModelCacheService
import net.bobinski.portfolio.api.notification.PortfolioAlertService
import net.bobinski.portfolio.api.readmodel.config.ReadModelRefreshConfig
import net.bobinski.portfolio.api.route.PortfolioDailyHistoryResponse
import net.bobinski.portfolio.api.route.PortfolioReturnsResponse
import net.bobinski.portfolio.api.route.isPreferredForCache
import net.bobinski.portfolio.api.route.toResponse
import org.slf4j.LoggerFactory

class ReadModelRefreshService(
    private val config: ReadModelRefreshConfig,
    private val readModelCacheService: ReadModelCacheService,
    private val descriptorService: PortfolioReadModelCacheDescriptorService,
    private val portfolioHistoryService: PortfolioHistoryService,
    private val portfolioReturnsService: PortfolioReturnsService,
    private val portfolioAlertService: PortfolioAlertService? = null,
    private val auditLogService: AuditLogService,
    private val clock: Clock,
    private val metrics: PortfolioMetrics = PortfolioMetrics()
) {
    private val logger = LoggerFactory.getLogger(ReadModelRefreshService::class.java)
    private val mutex = Mutex()

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var lastRunAt: Instant? = null

    @Volatile
    private var lastSuccessAt: Instant? = null

    @Volatile
    private var lastFailureAt: Instant? = null

    @Volatile
    private var lastFailureMessage: String? = null

    @Volatile
    private var lastTrigger: ReadModelRefreshTrigger? = null

    @Volatile
    private var lastDurationMs: Long? = null

    suspend fun status(): ReadModelRefreshStatus = ReadModelRefreshStatus(
        schedulerEnabled = config.enabled,
        intervalMinutes = config.intervalMinutes,
        runOnStart = config.runOnStart,
        running = running,
        lastRunAt = lastRunAt,
        lastSuccessAt = lastSuccessAt,
        lastFailureAt = lastFailureAt,
        lastFailureMessage = lastFailureMessage,
        lastTrigger = lastTrigger,
        lastDurationMs = lastDurationMs,
        modelNames = MODEL_NAMES
    )

    suspend fun runManualRefresh(): ReadModelRefreshRunResult = runRefresh(ReadModelRefreshTrigger.MANUAL)

    suspend fun runScheduledRefresh(): ReadModelRefreshRunResult = runRefresh(ReadModelRefreshTrigger.SCHEDULED)

    suspend fun runStartupRefresh(): ReadModelRefreshRunResult = runRefresh(ReadModelRefreshTrigger.STARTUP)

    private suspend fun runRefresh(trigger: ReadModelRefreshTrigger): ReadModelRefreshRunResult = mutex.withLock {
        val startedAt = Instant.now(clock)
        running = true
        lastRunAt = startedAt
        lastTrigger = trigger

        return try {
            val analyticsRefresh = refreshAnalyticsSnapshots()

            val alertDispatchResult = portfolioAlertService?.takeIf {
                analyticsRefresh.snapshotsPersisted
            }?.let { service ->
                runCatching {
                    service.dispatchNewAlerts(prefetchedReturns = analyticsRefresh.returns)
                }.onFailure { error ->
                    if (error is CancellationException) {
                        throw error
                    }
                    logger.warn("Portfolio alert dispatch failed after read-model refresh.", error)
                }.getOrNull()
            }

            val finishedAt = Instant.now(clock)
            val durationMs = finishedAt.toEpochMilli() - startedAt.toEpochMilli()
            metrics.refresh(trigger.name, if (analyticsRefresh.snapshotsPersisted) "success" else "degraded")
            lastSuccessAt = finishedAt
            lastFailureAt = null
            lastFailureMessage = null
            lastDurationMs = durationMs

            auditLogService.record(
                category = AuditEventCategory.SYSTEM,
                action = "READ_MODEL_REFRESH_COMPLETED",
                entityType = "READ_MODEL_REFRESH",
                message = "Refreshed portfolio history and returns.",
                metadata = mapOf(
                    "trigger" to trigger.name,
                    "modelNames" to MODEL_NAMES.joinToString(","),
                    "snapshotsPersisted" to analyticsRefresh.snapshotsPersisted.toString(),
                    "durationMs" to durationMs.toString(),
                    "activeAlertCount" to (alertDispatchResult?.activeAlertCount?.toString() ?: "unknown"),
                    "newAlertCount" to (alertDispatchResult?.newAlertCount?.toString() ?: "unknown")
                )
            )

            ReadModelRefreshRunResult(
                trigger = trigger,
                completedAt = finishedAt,
                durationMs = durationMs,
                refreshedModelCount = MODEL_NAMES.size,
                modelNames = MODEL_NAMES
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            metrics.refresh(trigger.name, "failure")
            val failedAt = Instant.now(clock)
            val durationMs = failedAt.toEpochMilli() - startedAt.toEpochMilli()
            lastFailureAt = failedAt
            lastFailureMessage = exception.message ?: "Read-model refresh failed."
            lastDurationMs = durationMs

            auditLogService.record(
                category = AuditEventCategory.SYSTEM,
                action = "READ_MODEL_REFRESH_FAILED",
                outcome = AuditEventOutcome.FAILURE,
                entityType = "READ_MODEL_REFRESH",
                message = "Read-model refresh failed.",
                metadata = mapOf(
                    "trigger" to trigger.name,
                    "durationMs" to durationMs.toString(),
                    "failureMessage" to (exception.message ?: "Read-model refresh failed.")
                )
            )
            throw exception
        } finally {
            running = false
        }
    }

    private suspend fun refreshAnalyticsSnapshots(): AnalyticsRefresh {
        val dailyHistory = portfolioHistoryService.dailyHistory(forceRefresh = true)

        // Compute the coherent pair before replacing either persistent snapshot. Besides
        // preventing a partial write when returns fail, this lets market-data providers
        // finish updating their canonical revisions before the descriptors are captured.
        val returns = portfolioReturnsService.returns(dailyHistory)
        val dailyHistoryDescriptor = descriptorService.dailyHistoryDescriptor()
        val returnsDescriptor = descriptorService.returnsDescriptor()

        if (!dailyHistory.isPreferredForCache()) {
            // A cold or canonically changed portfolio has no safe pair to fall back to. Keep
            // that bootstrap usable without persisting it or dispatching alerts from it; only
            // fail the refresh when a compatible last-good pair must be protected.
            val hasPreferredHistory = readModelCacheService.hasCompatibleAcceptableSnapshot(
                descriptor = dailyHistoryDescriptor,
                serializer = PortfolioDailyHistoryResponse.serializer(),
                isAcceptable = PortfolioDailyHistoryResponse::isPreferredForCache
            )
            val hasCompatibleReturns = readModelCacheService.hasCompatibleAcceptableSnapshot(
                descriptor = returnsDescriptor,
                serializer = PortfolioReturnsResponse.serializer(),
                isAcceptable = { true }
            )
            if (hasPreferredHistory && hasCompatibleReturns) {
                dailyHistory.requireSafeToPublish()
            }
            return AnalyticsRefresh(returns = returns, snapshotsPersisted = false)
        }

        readModelCacheService.forceRefresh(
            descriptor = dailyHistoryDescriptor,
            serializer = PortfolioDailyHistoryResponse.serializer()
        ) {
            dailyHistory.toResponse()
        }
        readModelCacheService.forceRefresh(
            descriptor = returnsDescriptor,
            serializer = PortfolioReturnsResponse.serializer()
        ) {
            returns.toResponse()
        }
        return AnalyticsRefresh(returns = returns, snapshotsPersisted = true)
    }

    companion object {
        private val MODEL_NAMES = listOf("DAILY_HISTORY", "RETURNS")
    }
}

private data class AnalyticsRefresh(
    val returns: PortfolioReturns,
    val snapshotsPersisted: Boolean
)

data class ReadModelRefreshStatus(
    val schedulerEnabled: Boolean,
    val intervalMinutes: Long,
    val runOnStart: Boolean,
    val running: Boolean,
    val lastRunAt: Instant?,
    val lastSuccessAt: Instant?,
    val lastFailureAt: Instant?,
    val lastFailureMessage: String?,
    val lastTrigger: ReadModelRefreshTrigger?,
    val lastDurationMs: Long?,
    val modelNames: List<String>
)

data class ReadModelRefreshRunResult(
    val trigger: ReadModelRefreshTrigger,
    val completedAt: Instant,
    val durationMs: Long,
    val refreshedModelCount: Int,
    val modelNames: List<String>
)

enum class ReadModelRefreshTrigger {
    MANUAL,
    SCHEDULED,
    STARTUP
}
