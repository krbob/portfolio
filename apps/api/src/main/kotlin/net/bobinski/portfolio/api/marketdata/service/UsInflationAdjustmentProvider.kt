package net.bobinski.portfolio.api.marketdata.service

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.bobinski.portfolio.api.marketdata.client.BlsCpiClient
import net.bobinski.portfolio.api.marketdata.config.MarketDataConfig

class UsInflationAdjustmentProvider(
    private val config: MarketDataConfig,
    private val client: BlsCpiClient,
    private val cache: MarketDataSnapshotCacheService,
    private val clock: Clock
) : InflationAdjustmentProvider {
    private val mutex = Mutex()

    override suspend fun cumulativeSince(from: YearMonth): InflationAdjustmentResult =
        cumulativeBetween(from, YearMonth.now(clock))

    override suspend fun cumulativeBetween(from: YearMonth, untilExclusive: YearMonth): InflationAdjustmentResult = mutex.withLock {
        val data = loadLevels(from)
        val startMonth = from.minusMonths(1)
        val start = data.points[startMonth]
            ?: return InflationAdjustmentResult.Failure(
                reason = data.issue ?: "US CPI is missing for $startMonth.",
                missingMonth = startMonth.takeIf { data.issue == null || data.points.containsKey(it) }
            )
        val last = data.points.filter { (month, value) -> month >= from && month < untilExclusive && value != null }
            .maxByOrNull { it.key }
            ?: return InflationAdjustmentResult.Failure(data.issue ?: "US CPI has not been published for this period yet.")
        // Missing observations inside the period do not prevent an exact endpoint ratio.
        // No monthly inflation is invented for gaps such as October 2025.
        InflationAdjustmentResult.Success(
            from, last.key.plusMonths(1), requireNotNull(last.value).divide(start, 12, RoundingMode.HALF_UP), data.stale
        )
    }

    override suspend fun monthlySeries(from: YearMonth, untilExclusive: YearMonth): InflationSeriesResult = mutex.withLock {
        val data = loadLevels(from)
        val last = data.points.filter { it.key < untilExclusive && it.value != null }.keys.maxOrNull()
            ?: return InflationSeriesResult.Failure(data.issue ?: "US CPI is unavailable.")
        val points = mutableListOf<MonthlyInflationPoint>()
        var month = from
        while (month <= last) {
            val previous = data.points[month.minusMonths(1)]
            val current = data.points[month]
            if (previous == null || current == null) {
                return InflationSeriesResult.Failure("US monthly CPI is missing at $month.")
            }
            points += MonthlyInflationPoint(month, current.divide(previous, 12, RoundingMode.HALF_UP))
            month = month.plusMonths(1)
        }
        if (points.isEmpty()) return InflationSeriesResult.Failure("US CPI has not been published for this period yet.")
        InflationSeriesResult.Success(from, month, points, data.stale)
    }

    @Suppress("TooGenericExceptionCaught") // Provider and decoding failures must preserve last-known-good data.
    private suspend fun loadLevels(from: YearMonth): Levels {
        if (!config.enabled) return Levels(issue = "Market data integration is disabled.")
        val currentMonth = YearMonth.now(clock)
        if (from >= currentMonth) return Levels(issue = "US CPI has not been published for this period yet.")
        val cached = cache.getCpiIndex(IDENTITY).orEmpty()
        val metadata = cache.listSnapshots().find { it.identity == IDENTITY }
        val failed = metadata?.status == MarketDataSnapshotStatus.FAILED
        if ((cached.isNotEmpty() || failed) && canReuse(metadata, from, failed)) return cachedLevels(cached, failed, metadata?.lastFailureReason)
        return try {
            val first = minOf(from.minusMonths(1), cached.keys.minOrNull() ?: from, currentMonth.minusMonths(3))
            val points = client.monthlyLevels(first, currentMonth)
            cache.putCpiIndex(IDENTITY, points)
            Levels(points)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            val reason = exception.message ?: "US CPI request failed."
            cache.recordCpiIndexFailure(IDENTITY, reason)
            cachedLevels(cached, true, reason)
        }
    }

    private fun canReuse(metadata: MarketDataSnapshotSummary?, from: YearMonth, failed: Boolean): Boolean {
        if (metadata == null) return false
        val delay = if (failed) RETRY_DELAY else CHECK_TTL
        if (!metadata.lastCheckedAt.plus(delay).isAfter(Instant.now(clock))) return false
        return failed || metadata.sourceFrom?.let { YearMonth.parse(it) <= from.minusMonths(1) } == true
    }

    private fun cachedLevels(points: Map<YearMonth, BigDecimal?>, stale: Boolean, reason: String?): Levels {
        if (stale && points.isNotEmpty()) cache.recordFallback("CPI_INDEX")
        return Levels(points, stale, reason)
    }

    private data class Levels(
        val points: Map<YearMonth, BigDecimal?> = emptyMap(),
        val stale: Boolean = false,
        val issue: String? = null
    )

    companion object {
        const val IDENTITY = "inflation.us.CUUR0000SA0"
        private val CHECK_TTL: Duration = Duration.ofDays(1)
        private val RETRY_DELAY: Duration = Duration.ofHours(6)
    }
}
