package net.bobinski.portfolio.api.marketdata.service

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Clock
import net.bobinski.portfolio.api.monitoring.PortfolioMetrics
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import net.bobinski.portfolio.api.domain.service.OperationalStateService
import net.bobinski.portfolio.api.marketdata.client.StockAnalystDataProvenance
import net.bobinski.portfolio.api.marketdata.model.HistoricalPricePoint

class MarketDataSnapshotCacheService(
    private val operationalStateService: OperationalStateService,
    private val clock: Clock = Clock.systemUTC(),
    private val metrics: PortfolioMetrics = PortfolioMetrics()
) {
    fun recordFallback(type: String) = metrics.fallback(type)

    suspend fun getSeriesSnapshotSummary(identity: String): MarketDataSnapshotSummary? {
        val stored = getStoredSeries(identity)
        val metadata = getStoredMetadata(snapshotType = SnapshotPreferenceType.SERIES, identity = identity)
        if (stored == null && metadata == null) {
            return null
        }

        val sourceFrom = metadata?.sourceFrom ?: stored?.points?.minByOrNull(StoredPricePoint::date)?.date
        val sourceTo = metadata?.sourceTo ?: stored?.points?.maxByOrNull(StoredPricePoint::date)?.date
        val sourceAsOf = metadata?.sourceAsOf ?: stored?.points?.maxByOrNull(StoredPricePoint::date)?.date
        val pointCount = metadata?.pointCount ?: stored?.points?.size
        val lastCheckedAt = metadata?.lastCheckedAt?.let(Instant::parse) ?: Instant.EPOCH

        return MarketDataSnapshotSummary(
            snapshotType = SnapshotPreferenceType.SERIES.summaryType,
            identity = identity,
            cachedAt = lastCheckedAt,
            sourceFrom = sourceFrom,
            sourceTo = sourceTo,
            sourceAsOf = sourceAsOf,
            pointCount = pointCount,
            provenance = metadata?.provenance,
            status = metadata?.status?.let(MarketDataSnapshotStatus::valueOf) ?: MarketDataSnapshotStatus.FRESH,
            lastCheckedAt = lastCheckedAt,
            lastSuccessfulCheckAt = metadata?.lastSuccessfulCheckAt?.let(Instant::parse),
            canonicalUpdatedAt = metadata?.canonicalUpdatedAt?.let(Instant::parse),
            failureCount = metadata?.failureCount ?: 0,
            lastFailureAt = metadata?.lastFailureAt?.let(Instant::parse),
            lastFailureReason = metadata?.lastFailureReason
        )
    }

    suspend fun listSnapshots(): List<MarketDataSnapshotSummary> {
        val payloads = operationalStateService.listByPrefix(MarketDataSnapshotPreferences.PAYLOAD_KEY_PREFIX)
            .mapNotNull { preference ->
                val key = preference.key.removePrefix(MarketDataSnapshotPreferences.PAYLOAD_KEY_PREFIX)
                val type = key.substringBefore('.', missingDelimiterValue = "")
                when (type) {
                    SnapshotPreferenceType.QUOTE.preferenceType ->
                        operationalStateService.decodeOrNull(preference, StoredQuoteSnapshot.serializer())
                            ?.toPayloadSummary(preference.updatedAt)
                    SnapshotPreferenceType.SERIES.preferenceType ->
                        operationalStateService.decodeOrNull(preference, StoredSeriesSnapshot.serializer())
                            ?.toPayloadSummary(preference.updatedAt)
                    SnapshotPreferenceType.INFLATION_MONTHLY.preferenceType ->
                        operationalStateService.decodeOrNull(preference, StoredMonthlyInflationSnapshot.serializer())
                            ?.toPayloadSummary(preference.updatedAt)
                    SnapshotPreferenceType.CPI_INDEX.preferenceType ->
                        operationalStateService.decodeOrNull(preference, StoredCpiIndexSnapshot.serializer())
                            ?.toPayloadSummary(preference.updatedAt)
                    SnapshotPreferenceType.INFLATION_WINDOW.preferenceType ->
                        operationalStateService.decodeOrNull(preference, StoredInflationWindow.serializer())
                            ?.toPayloadSummary(preference.updatedAt)
                    else -> null
                }
            }
            .associateBy(PayloadSnapshotSummary::key)

        val metadata = operationalStateService.listByPrefix(MarketDataSnapshotPreferences.METADATA_KEY_PREFIX)
            .mapNotNull { preference ->
                operationalStateService.decodeOrNull(preference, MarketDataSnapshotMetadata.serializer())
            }
            .associateBy { stored ->
                SnapshotIdentity(
                    snapshotType = SnapshotPreferenceType.valueOf(stored.snapshotType),
                    identity = stored.identity
                )
            }

        return (payloads.keys + metadata.keys)
            .map { key ->
                val payload = payloads[key]
                val meta = metadata[key]
                val lastCheckedAt = meta?.lastCheckedAt?.let(Instant::parse) ?: payload?.storedAt ?: Instant.EPOCH
                MarketDataSnapshotSummary(
                    snapshotType = key.snapshotType.summaryType,
                    identity = meta?.identity ?: payload?.identity ?: "",
                    cachedAt = lastCheckedAt,
                    sourceFrom = meta?.sourceFrom ?: payload?.sourceFrom,
                    sourceTo = meta?.sourceTo ?: payload?.sourceTo,
                    sourceAsOf = meta?.sourceAsOf ?: payload?.sourceAsOf,
                    pointCount = meta?.pointCount ?: payload?.pointCount,
                    provenance = meta?.provenance,
                    status = meta?.status?.let(MarketDataSnapshotStatus::valueOf) ?: MarketDataSnapshotStatus.FRESH,
                    lastCheckedAt = lastCheckedAt,
                    lastSuccessfulCheckAt = meta?.lastSuccessfulCheckAt?.let(Instant::parse) ?: payload?.storedAt,
                    canonicalUpdatedAt = meta?.canonicalUpdatedAt?.let(Instant::parse) ?: payload?.storedAt,
                    failureCount = meta?.failureCount ?: 0,
                    lastFailureAt = meta?.lastFailureAt?.let(Instant::parse),
                    lastFailureReason = meta?.lastFailureReason
                )
            }
            .sortedWith(
                compareByDescending<MarketDataSnapshotSummary> { it.lastCheckedAt }
                    .thenBy(MarketDataSnapshotSummary::snapshotType)
                    .thenBy(MarketDataSnapshotSummary::identity)
            )
    }

    suspend fun putQuote(
        identity: String,
        valuation: InstrumentValuation,
        provenance: StockAnalystDataProvenance? = null
    ) {
        val stored = StoredQuoteSnapshot(
            identity = identity,
            valuedAt = valuation.valuedAt.toString(),
            pricePerUnitPln = valuation.pricePerUnitPln.toPlainString(),
            pricePerUnitNative = valuation.pricePerUnitNative?.toPlainString(),
            currentRatePercent = valuation.currentRatePercent?.toPlainString(),
            previousClosePln = valuation.previousClosePln?.toPlainString()
        )
        val existing = getStoredQuote(identity)

        operationalStateService.put(
            key = preferenceKey(SnapshotPreferenceType.QUOTE.preferenceType, identity),
            serializer = StoredQuoteSnapshot.serializer(),
            value = stored
        )
        updateSuccessMetadata(
            snapshotType = SnapshotPreferenceType.QUOTE,
            identity = identity,
            canonicalChanged = existing != stored,
            sourceFrom = stored.valuedAt,
            sourceTo = stored.valuedAt,
            sourceAsOf = stored.valuedAt,
            pointCount = 1,
            provenance = provenance?.toMetadata()
        )
    }

    suspend fun recordQuoteFailure(identity: String, reason: String?) {
        val stored = getStoredQuote(identity)
        updateFailureMetadata(
            snapshotType = SnapshotPreferenceType.QUOTE,
            identity = identity,
            sourceFrom = stored?.valuedAt,
            sourceTo = stored?.valuedAt,
            sourceAsOf = stored?.valuedAt,
            pointCount = stored?.let { 1 },
            reason = reason
        )
    }

    suspend fun getQuote(identity: String): InstrumentValuation? {
        val stored = getStoredQuote(identity) ?: return null

        return InstrumentValuation(
            pricePerUnitPln = stored.pricePerUnitPln.toBigDecimal(),
            pricePerUnitNative = stored.pricePerUnitNative?.toBigDecimal(),
            valuedAt = LocalDate.parse(stored.valuedAt),
            currentRatePercent = stored.currentRatePercent?.toBigDecimal(),
            previousClosePln = stored.previousClosePln?.toBigDecimal()
        )
    }

    suspend fun putSeries(
        identity: String,
        prices: List<HistoricalPricePoint>,
        provenance: StockAnalystDataProvenance? = null
    ) {
        if (prices.isEmpty()) {
            return
        }

        putSeriesSnapshot(
            identity = identity,
            prices = prices,
            coveredRange = null,
            provenance = provenance
        )
    }

    suspend fun putSeries(
        identity: String,
        from: LocalDate,
        to: LocalDate,
        prices: List<HistoricalPricePoint>,
        provenance: StockAnalystDataProvenance? = null
    ) {
        require(!to.isBefore(from)) { "Series coverage end must not be before its start." }
        putSeriesSnapshot(
            identity = identity,
            prices = prices,
            coveredRange = MarketDataCoverageRange(from = from, to = to),
            provenance = provenance
        )
    }

    private suspend fun putSeriesSnapshot(
        identity: String,
        prices: List<HistoricalPricePoint>,
        coveredRange: MarketDataCoverageRange?,
        provenance: StockAnalystDataProvenance?
    ) = seriesMutationMutex(identity).withLock {
        val existing = getStoredSeries(identity)
        val existingPoints = existing?.points.orEmpty()
        val authoritativeRange = coveredRange?.takeIf { provenance.allowsAuthoritativeReplacement() }
        // A successful ranged response is authoritative for the requested interval. In
        // particular, an omitted trading-day point may be an upstream correction and
        // must not be resurrected from the previous snapshot. Partial or stale upstream
        // payloads may add/update observations, but cannot delete last-known-good data.
        val pointsToMerge = authoritativeRange?.let { range ->
            existingPoints.filterNot { point -> point.isWithin(range) }
        } ?: existingPoints
        val incomingPrices = coveredRange?.let { range ->
            prices.filter { point -> point.isWithin(range) }
        } ?: prices
        val mergedPoints = mergeSeriesPoints(
            existing = pointsToMerge,
            incoming = incomingPrices.map { point ->
                StoredPricePoint(
                    date = point.date.toString(),
                    closePricePln = point.closePricePln.toPlainString()
                )
            }
        )
        val stored = StoredSeriesSnapshot(
            identity = identity,
            points = mergedPoints,
            coverageRanges = mergeStoredCoverageRanges(
                existing = existing?.coverageRanges.orEmpty(),
                incoming = listOfNotNull(coveredRange?.recordedCoverage(provenance)?.toStored())
            )
        )

        operationalStateService.put(
            key = preferenceKey(SnapshotPreferenceType.SERIES.preferenceType, identity),
            serializer = StoredSeriesSnapshot.serializer(),
            value = stored
        )
        updateSuccessMetadata(
            snapshotType = SnapshotPreferenceType.SERIES,
            identity = identity,
            canonicalChanged = existing != stored,
            sourceFrom = mergedPoints.minByOrNull(StoredPricePoint::date)?.date,
            sourceTo = mergedPoints.maxByOrNull(StoredPricePoint::date)?.date,
            sourceAsOf = mergedPoints.maxByOrNull(StoredPricePoint::date)?.date,
            pointCount = mergedPoints.size,
            provenance = provenance?.toMetadata()
        )
    }

    suspend fun recordSeriesFailure(identity: String, reason: String?) = seriesMutationMutex(identity).withLock {
        val stored = getStoredSeries(identity)
        updateFailureMetadata(
            snapshotType = SnapshotPreferenceType.SERIES,
            identity = identity,
            sourceFrom = stored?.points?.minByOrNull(StoredPricePoint::date)?.date,
            sourceTo = stored?.points?.maxByOrNull(StoredPricePoint::date)?.date,
            sourceAsOf = stored?.points?.maxByOrNull(StoredPricePoint::date)?.date,
            pointCount = stored?.points?.size,
            reason = reason
        )
    }

    suspend fun getSeries(
        identity: String,
        from: LocalDate,
        to: LocalDate
    ): List<HistoricalPricePoint>? {
        val lookup = lookupSeries(identity = identity, from = from, to = to)
        return lookup.prices.takeIf { lookup.coverage == MarketDataSnapshotCoverage.FULL }
    }

    internal suspend fun lookupSeries(
        identity: String,
        from: LocalDate,
        to: LocalDate
    ): MarketDataSeriesSnapshotLookup {
        require(!to.isBefore(from)) { "Series lookup end must not be before its start." }
        val requestedRange = MarketDataCoverageRange(from = from, to = to)
        val stored = getStoredSeries(identity) ?: return MarketDataSeriesSnapshotLookup(
            requestedRange = requestedRange,
            coverage = MarketDataSnapshotCoverage.MISS,
            prices = emptyList(),
            coveredRanges = emptyList(),
            missingRanges = listOf(requestedRange),
            legacyPointOnly = false
        )
        val points = stored.points
            .map { point ->
                HistoricalPricePoint(
                    date = LocalDate.parse(point.date),
                    closePricePln = point.closePricePln.toBigDecimal()
                )
            }
            .filter { point -> !point.date.isBefore(from) && !point.date.isAfter(to) }
            .sortedBy(HistoricalPricePoint::date)
        val coveredRanges = normalizeCoverageRanges(
            stored.coverageRanges.mapNotNull(StoredCoverageRange::toDomainOrNull)
        ).mapNotNull { range -> range.intersection(requestedRange) }
        val missingRanges = missingCoverageRanges(requested = requestedRange, covered = coveredRanges)
        val coverage = when {
            missingRanges.isEmpty() -> MarketDataSnapshotCoverage.FULL
            coveredRanges.isNotEmpty() || points.isNotEmpty() -> MarketDataSnapshotCoverage.PARTIAL
            else -> MarketDataSnapshotCoverage.MISS
        }

        return MarketDataSeriesSnapshotLookup(
            requestedRange = requestedRange,
            coverage = coverage,
            prices = points,
            coveredRanges = coveredRanges,
            missingRanges = missingRanges,
            legacyPointOnly = stored.coverageRanges.isEmpty() && stored.points.isNotEmpty()
        )
    }

    suspend fun getCpiIndex(identity: String): Map<YearMonth, BigDecimal?>? =
        operationalStateService.getOrNull(
            key = preferenceKey(SnapshotPreferenceType.CPI_INDEX.preferenceType, identity),
            serializer = StoredCpiIndexSnapshot.serializer()
        )?.points?.let { points ->
            runCatching {
                points.mapKeys { YearMonth.parse(it.key) }.mapValues { (_, value) ->
                    value?.toBigDecimal()?.also { require(it.signum() > 0) }
                }
            }.getOrNull()
        }

    suspend fun putCpiIndex(identity: String, points: Map<YearMonth, BigDecimal?>) {
        require(points.values.any { it != null })
        val existing = getCpiIndex(identity)
        operationalStateService.put(
            key = preferenceKey(SnapshotPreferenceType.CPI_INDEX.preferenceType, identity),
            serializer = StoredCpiIndexSnapshot.serializer(),
            value = StoredCpiIndexSnapshot(identity, points.toSortedMap().mapKeys { it.key.toString() }
                .mapValues { it.value?.toPlainString() })
        )
        updateSuccessMetadata(
            snapshotType = SnapshotPreferenceType.CPI_INDEX,
            identity = identity,
            canonicalChanged = existing != points,
            sourceFrom = points.keys.minOrNull()?.toString(),
            sourceTo = points.keys.maxOrNull()?.toString(),
            sourceAsOf = points.filterValues { it != null }.keys.maxOrNull()?.toString(),
            pointCount = points.values.count { it != null }
        )
    }

    suspend fun recordCpiIndexFailure(identity: String, reason: String?) {
        val points = getCpiIndex(identity).orEmpty()
        updateFailureMetadata(
            snapshotType = SnapshotPreferenceType.CPI_INDEX,
            identity = identity,
            sourceFrom = points.keys.minOrNull()?.toString(),
            sourceTo = points.keys.maxOrNull()?.toString(),
            sourceAsOf = points.filterValues { it != null }.keys.maxOrNull()?.toString(),
            pointCount = points.values.count { it != null },
            reason = reason
        )
    }

    suspend fun putMonthlyInflation(points: List<MonthlyInflationPoint>) {
        if (points.isEmpty()) {
            return
        }

        val identity = "inflation.monthly"
        val mergedPoints = mergeMonthlyInflationPoints(
            existing = getStoredMonthlyInflation(identity)?.points.orEmpty(),
            incoming = points.map { point ->
                StoredMonthlyInflationPoint(
                    month = point.month.toString(),
                    multiplier = point.multiplier.toPlainString()
                )
            }
        )
        val stored = StoredMonthlyInflationSnapshot(
            identity = identity,
            points = mergedPoints
        )
        val existing = getStoredMonthlyInflation(identity)

        operationalStateService.put(
            key = preferenceKey(SnapshotPreferenceType.INFLATION_MONTHLY.preferenceType, identity),
            serializer = StoredMonthlyInflationSnapshot.serializer(),
            value = stored
        )
        updateSuccessMetadata(
            snapshotType = SnapshotPreferenceType.INFLATION_MONTHLY,
            identity = identity,
            canonicalChanged = existing != stored,
            sourceFrom = mergedPoints.minByOrNull(StoredMonthlyInflationPoint::month)?.month,
            sourceTo = mergedPoints.maxByOrNull(StoredMonthlyInflationPoint::month)?.month,
            sourceAsOf = mergedPoints.maxByOrNull(StoredMonthlyInflationPoint::month)?.month,
            pointCount = mergedPoints.size
        )
    }

    suspend fun recordMonthlyInflationFailure(reason: String?) {
        val identity = "inflation.monthly"
        val stored = getStoredMonthlyInflation(identity)
        updateFailureMetadata(
            snapshotType = SnapshotPreferenceType.INFLATION_MONTHLY,
            identity = identity,
            sourceFrom = stored?.points?.minByOrNull(StoredMonthlyInflationPoint::month)?.month,
            sourceTo = stored?.points?.maxByOrNull(StoredMonthlyInflationPoint::month)?.month,
            sourceAsOf = stored?.points?.maxByOrNull(StoredMonthlyInflationPoint::month)?.month,
            pointCount = stored?.points?.size,
            reason = reason
        )
    }

    suspend fun getMonthlyInflation(
        from: YearMonth,
        untilExclusive: YearMonth
    ): InflationSeriesResult.Success? {
        val stored = getStoredMonthlyInflation("inflation.monthly") ?: return null
        val points = stored.points
            .map { point ->
                MonthlyInflationPoint(
                    month = YearMonth.parse(point.month),
                    multiplier = point.multiplier.toBigDecimal()
                )
            }
            .filter { point -> point.month >= from && point.month < untilExclusive }
            .sortedBy(MonthlyInflationPoint::month)

        if (points.isEmpty()) {
            return null
        }

        var coveredUntil = from
        val contiguous = mutableListOf<MonthlyInflationPoint>()
        for (point in points) {
            if (point.month != coveredUntil) {
                break
            }
            contiguous += point
            coveredUntil = coveredUntil.plusMonths(1)
        }

        if (contiguous.isEmpty()) {
            return null
        }

        return InflationSeriesResult.Success(
            from = contiguous.first().month,
            until = contiguous.last().month.plusMonths(1),
            points = contiguous,
            fromCache = true
        )
    }

    suspend fun putCumulativeInflation(result: InflationAdjustmentResult.Success) {
        val identity = result.from.toString()
        val stored = StoredInflationWindow(
            from = result.from.toString(),
            until = result.until.toString(),
            multiplier = result.multiplier.toPlainString()
        )
        val existing = getStoredInflationWindow(identity)

        operationalStateService.put(
            key = preferenceKey(SnapshotPreferenceType.INFLATION_WINDOW.preferenceType, identity),
            serializer = StoredInflationWindow.serializer(),
            value = stored
        )
        updateSuccessMetadata(
            snapshotType = SnapshotPreferenceType.INFLATION_WINDOW,
            identity = identity,
            canonicalChanged = existing != stored,
            sourceFrom = stored.from,
            sourceTo = sourceToMonth(from = stored.from, untilExclusive = stored.until),
            sourceAsOf = stored.until,
            pointCount = null
        )
    }

    suspend fun recordCumulativeInflationFailure(from: YearMonth, reason: String?) {
        val identity = from.toString()
        val stored = getStoredInflationWindow(identity)
        updateFailureMetadata(
            snapshotType = SnapshotPreferenceType.INFLATION_WINDOW,
            identity = identity,
            sourceFrom = stored?.from,
            sourceTo = stored?.let { sourceToMonth(from = it.from, untilExclusive = it.until) },
            sourceAsOf = stored?.until,
            pointCount = null,
            reason = reason
        )
    }

    suspend fun getCumulativeInflation(from: YearMonth): InflationAdjustmentResult.Success? {
        val direct = getStoredInflationWindow(from.toString())
        if (direct != null) {
            return InflationAdjustmentResult.Success(
                from = YearMonth.parse(direct.from),
                until = YearMonth.parse(direct.until),
                multiplier = direct.multiplier.toBigDecimal(),
                fromCache = true
            )
        }

        val monthly = getMonthlyInflation(from = from, untilExclusive = YearMonth.now().plusMonths(1)) ?: return null
        val multiplier = monthly.points.fold(BigDecimal.ONE) { total, point ->
            total.multiply(point.multiplier)
        }.stripTrailingZeros()

        return InflationAdjustmentResult.Success(
            from = from,
            until = monthly.until,
            multiplier = multiplier,
            fromCache = true
        )
    }

    private suspend fun getStoredQuote(identity: String): StoredQuoteSnapshot? =
        operationalStateService.getOrNull(
            key = preferenceKey(SnapshotPreferenceType.QUOTE.preferenceType, identity),
            serializer = StoredQuoteSnapshot.serializer()
        )

    private suspend fun getStoredSeries(identity: String): StoredSeriesSnapshot? =
        operationalStateService.getOrNull(
            key = preferenceKey(SnapshotPreferenceType.SERIES.preferenceType, identity),
            serializer = StoredSeriesSnapshot.serializer()
        )

    private suspend fun getStoredMonthlyInflation(identity: String): StoredMonthlyInflationSnapshot? =
        operationalStateService.getOrNull(
            key = preferenceKey(SnapshotPreferenceType.INFLATION_MONTHLY.preferenceType, identity),
            serializer = StoredMonthlyInflationSnapshot.serializer()
        )

    private suspend fun getStoredInflationWindow(identity: String): StoredInflationWindow? =
        operationalStateService.getOrNull(
            key = preferenceKey(SnapshotPreferenceType.INFLATION_WINDOW.preferenceType, identity),
            serializer = StoredInflationWindow.serializer()
        )

    private suspend fun getStoredMetadata(
        snapshotType: SnapshotPreferenceType,
        identity: String
    ): MarketDataSnapshotMetadata? = operationalStateService.getOrNull(
        key = metadataPreferenceKey(snapshotType.preferenceType, identity),
        serializer = MarketDataSnapshotMetadata.serializer()
    )

    private suspend fun updateSuccessMetadata(
        snapshotType: SnapshotPreferenceType,
        identity: String,
        canonicalChanged: Boolean,
        sourceFrom: String?,
        sourceTo: String?,
        sourceAsOf: String?,
        pointCount: Int?,
        provenance: MarketDataProvenanceMetadata? = null
    ) {
        metrics.snapshotCheck(snapshotType.summaryType, true)
        val now = Instant.now(clock)
        val previous = getStoredMetadata(snapshotType = snapshotType, identity = identity)
        val canonicalUpdatedAt = when {
            canonicalChanged -> now
            previous?.canonicalUpdatedAt != null -> Instant.parse(previous.canonicalUpdatedAt)
            else -> now
        }
        val metadata = MarketDataSnapshotMetadata(
            snapshotType = snapshotType.name,
            identity = identity,
            status = MarketDataSnapshotStatus.FRESH.name,
            lastCheckedAt = now.toString(),
            lastSuccessfulCheckAt = now.toString(),
            canonicalUpdatedAt = canonicalUpdatedAt.toString(),
            sourceFrom = sourceFrom,
            sourceTo = sourceTo,
            sourceAsOf = sourceAsOf,
            pointCount = pointCount,
            provenance = provenance ?: previous?.provenance,
            failureCount = 0,
            lastFailureAt = null,
            lastFailureReason = null
        )
        operationalStateService.put(
            key = metadataPreferenceKey(snapshotType.preferenceType, identity),
            serializer = MarketDataSnapshotMetadata.serializer(),
            value = metadata
        )
    }

    private suspend fun updateFailureMetadata(
        snapshotType: SnapshotPreferenceType,
        identity: String,
        sourceFrom: String?,
        sourceTo: String?,
        sourceAsOf: String?,
        pointCount: Int?,
        reason: String?
    ) {
        metrics.snapshotCheck(snapshotType.summaryType, false)
        val now = Instant.now(clock)
        val previous = getStoredMetadata(snapshotType = snapshotType, identity = identity)
        val metadata = MarketDataSnapshotMetadata(
            snapshotType = snapshotType.name,
            identity = identity,
            status = MarketDataSnapshotStatus.FAILED.name,
            lastCheckedAt = now.toString(),
            lastSuccessfulCheckAt = previous?.lastSuccessfulCheckAt,
            canonicalUpdatedAt = previous?.canonicalUpdatedAt,
            sourceFrom = sourceFrom ?: previous?.sourceFrom,
            sourceTo = sourceTo ?: previous?.sourceTo,
            sourceAsOf = sourceAsOf ?: previous?.sourceAsOf,
            pointCount = pointCount ?: previous?.pointCount,
            provenance = previous?.provenance,
            failureCount = (previous?.failureCount ?: 0) + 1,
            lastFailureAt = now.toString(),
            lastFailureReason = reason?.takeIf { it.isNotBlank() } ?: previous?.lastFailureReason
        )
        operationalStateService.put(
            key = metadataPreferenceKey(snapshotType.preferenceType, identity),
            serializer = MarketDataSnapshotMetadata.serializer(),
            value = metadata
        )
    }

    private fun mergeSeriesPoints(
        existing: List<StoredPricePoint>,
        incoming: List<StoredPricePoint>
    ): List<StoredPricePoint> = (existing + incoming)
        .associateBy(StoredPricePoint::date)
        .toSortedMap()
        .values
        .toList()

    private fun StoredPricePoint.isWithin(range: MarketDataCoverageRange): Boolean {
        val pointDate = LocalDate.parse(date)
        return !pointDate.isBefore(range.from) && !pointDate.isAfter(range.to)
    }

    private fun HistoricalPricePoint.isWithin(range: MarketDataCoverageRange): Boolean =
        !date.isBefore(range.from) && !date.isAfter(range.to)

    private fun MarketDataCoverageRange.recordedCoverage(
        provenance: StockAnalystDataProvenance?
    ): MarketDataCoverageRange? {
        if (provenance.allowsAuthoritativeReplacement()) {
            return this
        }
        val sourceFrom = provenance?.coverageFrom ?: return null
        val sourceTo = provenance.coverageTo ?: return null
        return intersection(MarketDataCoverageRange(from = sourceFrom, to = sourceTo))
    }

    private fun StockAnalystDataProvenance?.allowsAuthoritativeReplacement(): Boolean =
        this == null || status.equals("FRESH", ignoreCase = true)

    private fun mergeStoredCoverageRanges(
        existing: List<StoredCoverageRange>,
        incoming: List<StoredCoverageRange>
    ): List<StoredCoverageRange> = normalizeCoverageRanges(
        (existing + incoming).mapNotNull(StoredCoverageRange::toDomainOrNull)
    ).map(MarketDataCoverageRange::toStored)

    private fun mergeMonthlyInflationPoints(
        existing: List<StoredMonthlyInflationPoint>,
        incoming: List<StoredMonthlyInflationPoint>
    ): List<StoredMonthlyInflationPoint> = (existing + incoming)
        .associateBy(StoredMonthlyInflationPoint::month)
        .toSortedMap()
        .values
        .toList()

    private fun preferenceKey(type: String, identity: String): String =
        "${MarketDataSnapshotPreferences.PAYLOAD_KEY_PREFIX}$type.${identity.sha256Hex()}"

    private fun metadataPreferenceKey(type: String, identity: String): String =
        "${MarketDataSnapshotPreferences.METADATA_KEY_PREFIX}$type.${identity.sha256Hex()}"

    private fun seriesMutationMutex(identity: String): Mutex =
        seriesMutationMutexes[Math.floorMod(identity.hashCode(), seriesMutationMutexes.size)]

    private fun String.sha256Hex(): String =
        MessageDigest.getInstance("SHA-256")
            .digest(toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte) }

    private companion object {
        const val SERIES_MUTATION_MUTEX_COUNT = 64
        val seriesMutationMutexes = List(SERIES_MUTATION_MUTEX_COUNT) { Mutex() }
    }
}

data class MarketDataSnapshotSummary(
    val snapshotType: String,
    val identity: String,
    val cachedAt: Instant,
    val sourceFrom: String?,
    val sourceTo: String?,
    val sourceAsOf: String?,
    val pointCount: Int?,
    val provenance: MarketDataProvenanceMetadata?,
    val status: MarketDataSnapshotStatus,
    val lastCheckedAt: Instant,
    val lastSuccessfulCheckAt: Instant?,
    val canonicalUpdatedAt: Instant?,
    val failureCount: Int,
    val lastFailureAt: Instant?,
    val lastFailureReason: String?
)

private fun StockAnalystDataProvenance.toMetadata() = MarketDataProvenanceMetadata(
    source = source,
    retrievedAt = retrievedAt.toString(),
    marketTimestamp = marketTimestamp?.toString(),
    marketDate = marketDate?.toString(),
    currency = currency,
    unitScale = unitScale,
    adjustment = adjustment,
    coverageFrom = coverageFrom?.toString(),
    coverageTo = coverageTo?.toString(),
    status = status,
    priceStatus = priceStatus,
    analyticsStatus = analyticsStatus,
    analyticsLimitations = analyticsLimitations
)

enum class MarketDataSnapshotStatus {
    FRESH,
    DELAYED,
    STALE,
    FAILED
}

internal enum class MarketDataSnapshotCoverage {
    FULL,
    PARTIAL,
    MISS
}

internal data class MarketDataCoverageRange(
    val from: LocalDate,
    val to: LocalDate
)

internal data class MarketDataSeriesSnapshotLookup(
    val requestedRange: MarketDataCoverageRange,
    val coverage: MarketDataSnapshotCoverage,
    val prices: List<HistoricalPricePoint>,
    val coveredRanges: List<MarketDataCoverageRange>,
    val missingRanges: List<MarketDataCoverageRange>,
    val legacyPointOnly: Boolean
) {
    /**
     * A complete prefix is safe for stale fallback: portfolio history can carry its last
     * known value forward, while still rejecting caches with a missing beginning or an
     * internal hole. Legacy snapshots predate explicit coverage metadata, so their
     * observed first and last points are treated as the prefix boundary during rollout.
     */
    fun coversFullRangeOrCompletePrefix(maxMissingTailDays: Long? = null): Boolean {
        if (coverage == MarketDataSnapshotCoverage.FULL) {
            return true
        }
        if (coverage != MarketDataSnapshotCoverage.PARTIAL || prices.isEmpty()) {
            return false
        }

        if (legacyPointOnly) {
            return prices.first().date == requestedRange.from &&
                tailIsWithinLimit(prefixTo = prices.last().date, maxMissingTailDays = maxMissingTailDays)
        }

        if (coveredRanges.size != 1 || missingRanges.size != 1) {
            return false
        }
        val covered = coveredRanges.single()
        val missing = missingRanges.single()
        return covered.from == requestedRange.from &&
            missing.from == covered.to.plusDays(1) &&
            missing.to == requestedRange.to &&
            tailIsWithinLimit(prefixTo = covered.to, maxMissingTailDays = maxMissingTailDays)
    }

    private fun tailIsWithinLimit(prefixTo: LocalDate, maxMissingTailDays: Long?): Boolean =
        !prefixTo.isAfter(requestedRange.to) &&
            (maxMissingTailDays == null || requestedRange.to.toEpochDay() - prefixTo.toEpochDay() <= maxMissingTailDays)
}

private data class SnapshotIdentity(
    val snapshotType: SnapshotPreferenceType,
    val identity: String
)

private enum class SnapshotPreferenceType(val preferenceType: String, val summaryType: String) {
    QUOTE("quote", "QUOTE"),
    SERIES("series", "PRICE_SERIES"),
    INFLATION_MONTHLY("inflation-monthly", "INFLATION_MONTHLY"),
    CPI_INDEX("cpi-index", "CPI_INDEX"),
    INFLATION_WINDOW("inflation-window", "INFLATION_WINDOW")
}

private data class PayloadSnapshotSummary(
    val key: SnapshotIdentity,
    val identity: String,
    val storedAt: Instant,
    val sourceFrom: String?,
    val sourceTo: String?,
    val sourceAsOf: String?,
    val pointCount: Int?
)

private fun StoredQuoteSnapshot.toPayloadSummary(storedAt: Instant): PayloadSnapshotSummary =
    PayloadSnapshotSummary(
        key = SnapshotIdentity(SnapshotPreferenceType.QUOTE, identity),
        identity = identity,
        storedAt = storedAt,
        sourceFrom = valuedAt,
        sourceTo = valuedAt,
        sourceAsOf = valuedAt,
        pointCount = 1
    )

private fun StoredSeriesSnapshot.toPayloadSummary(storedAt: Instant): PayloadSnapshotSummary =
    PayloadSnapshotSummary(
        key = SnapshotIdentity(SnapshotPreferenceType.SERIES, identity),
        identity = identity,
        storedAt = storedAt,
        sourceFrom = points.minByOrNull(StoredPricePoint::date)?.date,
        sourceTo = points.maxByOrNull(StoredPricePoint::date)?.date,
        sourceAsOf = points.maxByOrNull(StoredPricePoint::date)?.date,
        pointCount = points.size
    )

private fun StoredMonthlyInflationSnapshot.toPayloadSummary(storedAt: Instant): PayloadSnapshotSummary =
    PayloadSnapshotSummary(
        key = SnapshotIdentity(SnapshotPreferenceType.INFLATION_MONTHLY, identity),
        identity = identity,
        storedAt = storedAt,
        sourceFrom = points.minByOrNull(StoredMonthlyInflationPoint::month)?.month,
        sourceTo = points.maxByOrNull(StoredMonthlyInflationPoint::month)?.month,
        sourceAsOf = points.maxByOrNull(StoredMonthlyInflationPoint::month)?.month,
        pointCount = points.size
    )

private fun StoredInflationWindow.toPayloadSummary(storedAt: Instant): PayloadSnapshotSummary =
    PayloadSnapshotSummary(
        key = SnapshotIdentity(SnapshotPreferenceType.INFLATION_WINDOW, from),
        identity = from,
        storedAt = storedAt,
        sourceFrom = from,
        sourceTo = sourceToMonth(from = from, untilExclusive = until),
        sourceAsOf = until,
        pointCount = null
    )

private fun sourceToMonth(from: String, untilExclusive: String): String =
    runCatching {
        val start = YearMonth.parse(from)
        val endExclusive = YearMonth.parse(untilExclusive)
        if (endExclusive > start) {
            endExclusive.minusMonths(1).toString()
        } else {
            start.toString()
        }
    }.getOrDefault(untilExclusive)

@Serializable
internal data class StoredQuoteSnapshot(
    val identity: String,
    val valuedAt: String,
    val pricePerUnitPln: String,
    val pricePerUnitNative: String? = null,
    val currentRatePercent: String? = null,
    val previousClosePln: String? = null
)

@Serializable
internal data class StoredSeriesSnapshot(
    val identity: String,
    val points: List<StoredPricePoint>,
    val coverageRanges: List<StoredCoverageRange> = emptyList()
)

@Serializable
internal data class StoredCoverageRange(
    val from: String,
    val to: String
)

@Serializable
internal data class StoredPricePoint(
    val date: String,
    val closePricePln: String
)

@Serializable
internal data class StoredMonthlyInflationSnapshot(
    val identity: String,
    val points: List<StoredMonthlyInflationPoint>
)

@Serializable
internal data class StoredMonthlyInflationPoint(
    val month: String,
    val multiplier: String
)

@Serializable
internal data class StoredInflationWindow(
    val from: String,
    val until: String,
    val multiplier: String
)

private fun StoredCoverageRange.toDomainOrNull(): MarketDataCoverageRange? = runCatching {
    MarketDataCoverageRange(from = LocalDate.parse(from), to = LocalDate.parse(to))
}.getOrNull()?.takeIf { range -> !range.to.isBefore(range.from) }

private fun MarketDataCoverageRange.toStored(): StoredCoverageRange = StoredCoverageRange(
    from = from.toString(),
    to = to.toString()
)

private fun MarketDataCoverageRange.intersection(other: MarketDataCoverageRange): MarketDataCoverageRange? {
    val intersectionFrom = maxOf(from, other.from)
    val intersectionTo = minOf(to, other.to)
    return MarketDataCoverageRange(from = intersectionFrom, to = intersectionTo)
        .takeIf { range -> !range.to.isBefore(range.from) }
}

private fun normalizeCoverageRanges(ranges: List<MarketDataCoverageRange>): List<MarketDataCoverageRange> {
    val sorted = ranges
        .filter { range -> !range.to.isBefore(range.from) }
        .sortedWith(compareBy(MarketDataCoverageRange::from).thenBy(MarketDataCoverageRange::to))
    if (sorted.isEmpty()) {
        return emptyList()
    }

    val normalized = mutableListOf<MarketDataCoverageRange>()
    var current = sorted.first()
    for (next in sorted.drop(1)) {
        if (next.from.toEpochDay() <= current.to.toEpochDay() + 1L) {
            current = MarketDataCoverageRange(from = current.from, to = maxOf(current.to, next.to))
        } else {
            normalized += current
            current = next
        }
    }
    normalized += current
    return normalized
}

private fun missingCoverageRanges(
    requested: MarketDataCoverageRange,
    covered: List<MarketDataCoverageRange>
): List<MarketDataCoverageRange> {
    val requestedToEpochDay = requested.to.toEpochDay()
    var cursor = requested.from.toEpochDay()
    val missing = mutableListOf<MarketDataCoverageRange>()

    for (range in normalizeCoverageRanges(covered)) {
        val coveredFrom = range.from.toEpochDay()
        val coveredTo = range.to.toEpochDay()
        if (coveredFrom > cursor) {
            missing += MarketDataCoverageRange(
                from = LocalDate.ofEpochDay(cursor),
                to = LocalDate.ofEpochDay(minOf(coveredFrom - 1L, requestedToEpochDay))
            )
        }
        cursor = maxOf(cursor, coveredTo + 1L)
        if (cursor > requestedToEpochDay) {
            break
        }
    }

    if (cursor <= requestedToEpochDay) {
        missing += MarketDataCoverageRange(
            from = LocalDate.ofEpochDay(cursor),
            to = requested.to
        )
    }
    return missing
}

@Serializable
private data class StoredCpiIndexSnapshot(val identity: String, val points: Map<String, String?>)

private fun StoredCpiIndexSnapshot.toPayloadSummary(storedAt: Instant): PayloadSnapshotSummary = PayloadSnapshotSummary(
    key = SnapshotIdentity(SnapshotPreferenceType.CPI_INDEX, identity),
    identity = identity,
    storedAt = storedAt,
    sourceFrom = points.keys.minOrNull(),
    sourceTo = points.keys.maxOrNull(),
    sourceAsOf = points.filterValues { it != null }.keys.maxOrNull(),
    pointCount = points.values.count { it != null }
)
