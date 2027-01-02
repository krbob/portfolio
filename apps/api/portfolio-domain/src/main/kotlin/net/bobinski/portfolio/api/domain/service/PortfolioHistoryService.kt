package net.bobinski.portfolio.api.domain.service

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.pow
import net.bobinski.portfolio.api.domain.model.Account
import net.bobinski.portfolio.api.domain.model.AssetClass
import net.bobinski.portfolio.api.domain.model.Instrument
import net.bobinski.portfolio.api.domain.model.InstrumentKind
import net.bobinski.portfolio.api.domain.model.PortfolioTargetPhase
import net.bobinski.portfolio.api.domain.model.Transaction
import net.bobinski.portfolio.api.domain.model.TransactionType
import net.bobinski.portfolio.api.domain.model.toLotTerms
import net.bobinski.portfolio.api.domain.repository.AccountRepository
import net.bobinski.portfolio.api.domain.repository.InstrumentRepository
import net.bobinski.portfolio.api.domain.repository.PortfolioTargetRepository
import net.bobinski.portfolio.api.domain.repository.TransactionRepository
import net.bobinski.portfolio.api.marketdata.model.HistoricalPricePoint
import net.bobinski.portfolio.api.marketdata.service.EdoLotValuationProvider
import net.bobinski.portfolio.api.marketdata.service.HistoricalInstrumentValuationProvider
import net.bobinski.portfolio.api.marketdata.service.HistoricalInstrumentValuationResult
import net.bobinski.portfolio.api.marketdata.service.InflationAdjustmentProvider
import net.bobinski.portfolio.api.marketdata.service.InflationSeriesResult
import net.bobinski.portfolio.api.marketdata.service.ReferenceSeriesProvider
import net.bobinski.portfolio.api.marketdata.service.ReferenceSeriesResult
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.util.TreeMap
import java.util.UUID

class PortfolioHistoryService(
    private val accountRepository: AccountRepository,
    private val instrumentRepository: InstrumentRepository,
    private val portfolioTargetRepository: PortfolioTargetRepository,
    private val transactionRepository: TransactionRepository,
    private val historicalInstrumentValuationProvider: HistoricalInstrumentValuationProvider,
    private val edoLotValuationProvider: EdoLotValuationProvider,
    private val referenceSeriesProvider: ReferenceSeriesProvider,
    private val inflationAdjustmentProvider: InflationAdjustmentProvider,
    private val transactionFxConversionService: TransactionFxConversionService,
    private val benchmarkSettingsService: PortfolioBenchmarkSettingsService,
    private val clock: Clock,
    private val marketDataStaleAfterDays: Long = 3,
    private val cacheDescriptorService: PortfolioReadModelCacheDescriptorService? = null,
    private val computationCoordinator: ReadModelComputationCoordinator? = null
) {
    private val freshnessPolicy = MarketDataFreshnessPolicy(
        clock = clock,
        staleAfterTradingDays = marketDataStaleAfterDays
    )
    private val inflationSupport = PortfolioInflationSupport(inflationAdjustmentProvider)

    suspend fun dailyHistory(
        forceRefresh: Boolean = false,
        scope: PortfolioPerformanceScope = PortfolioPerformanceScope.ALL
    ): PortfolioDailyHistory {
        val coordinator = computationCoordinator ?: return computeDailyHistory(scope)
        val descriptor = cacheDescriptorService?.dailyHistoryDescriptor(scope)
            ?: return computeDailyHistory(scope)
        val key = descriptor.computationKey("domain:daily-history")
        return if (forceRefresh) {
            coordinator.refresh(key) { computeDailyHistory(scope) }
        } else {
            coordinator.getOrCompute(key) { computeDailyHistory(scope) }
        }
    }

    private suspend fun computeDailyHistory(scope: PortfolioPerformanceScope): PortfolioDailyHistory {
        val accounts = accountRepository.list()
        val allInstruments = instrumentRepository.list()
        val instruments = allInstruments.filter { scope.assetClass == null || it.assetClass == scope.assetClass }
        val scopeInstrumentIds = instruments.map { it.id }.toSet()
        val until = LocalDate.now(clock)
        val transactions = scope.transactions(transactionRepository.listThrough(until), scopeInstrumentIds)
            .sortedWith(TransactionLedger.order)

        if (transactions.isEmpty()) {
            return PortfolioDailyHistory(
                from = until,
                until = until,
                valuationState = ValuationState.MARK_TO_MARKET,
                instrumentHistoryIssueCount = 0,
                referenceSeriesIssueCount = 0,
                benchmarkSeriesIssueCount = 0,
                benchmarkStatuses = emptyList(),
                missingFxTransactions = 0,
                unsupportedCorrectionTransactions = 0,
                points = emptyList(),
                scope = scope
            )
        }

        val firstTransactionDate = transactions.minOf(Transaction::tradeDate)
        // A zero opening close lets inception charts include the first purchase's costs.
        val from = if (scope == PortfolioPerformanceScope.ALL) firstTransactionDate else firstTransactionDate.minusDays(1)
        val historyLoads = loadInstrumentHistories(
            instruments = instruments,
            transactions = transactions,
            from = from,
            until = until
        )
        val referenceLoads = loadReferenceSeries(from = from, until = until)
        val benchmarkLoads = loadBenchmarkSeries(from = from, until = until)
        val accountsById = accounts.associateBy(Account::id)
        val instrumentsById = instruments.associateBy(Instrument::id)
        val transactionsByDate = transactions.groupBy(Transaction::tradeDate)
        val fxLookups = transactionFxConversionService.loadLookups(transactions)
        val holdings = linkedMapOf<HoldingKey, MutableHolding>()

        var cashBalancePln = BigDecimal.ZERO
        var netContributionsPln = BigDecimal.ZERO
        var netContributionsUsd = BigDecimal.ZERO
        var netContributionsAu = BigDecimal.ZERO
        var missingFxTransactions = 0
        var unsupportedCorrectionTransactions = 0
        var completeDailyEdoPrices = true
        val points = mutableListOf<PortfolioDailyHistoryPoint>()

        var date = from
        while (!date.isAfter(until)) {
            transactionsByDate[date].orEmpty().forEach { transaction ->
                val converted = fxLookups.convertedAmountsOrNull(transaction)
                if (converted == null) {
                    missingFxTransactions += 1
                }

                if (scope != PortfolioPerformanceScope.ALL && converted != null) {
                    val flow = scope.flowInto(transaction.type, converted)
                    netContributionsPln = netContributionsPln.add(flow, MONEY_CONTEXT)
                    netContributionsUsd = netContributionsUsd.addReferenceUnits(flow, referenceLoads.usdPln, date)
                    netContributionsAu = netContributionsAu.addReferenceUnits(flow, referenceLoads.goldPln, date)
                }

                when (transaction.type) {
                    TransactionType.BUY -> {
                        val instrument = instrumentsById[transaction.instrumentId] ?: return@forEach
                        val account = accountsById[transaction.accountId] ?: return@forEach
                        val holding = holdings.getOrPut(HoldingKey(account.id, instrument.id)) {
                            MutableHolding(account = account, instrument = instrument)
                        }
                        val buyQuantity = transaction.quantity ?: BigDecimal.ZERO
                        val buyCostBasis = converted?.let { amounts ->
                            amounts.grossPln
                                .add(amounts.feePln, MONEY_CONTEXT)
                                .add(amounts.taxPln, MONEY_CONTEXT)
                        }
                        if (instrument.kind == InstrumentKind.BOND_EDO) {
                            holding.addEdoLot(
                                purchaseDate = transaction.tradeDate,
                                quantity = buyQuantity,
                                costBasisPln = buyCostBasis ?: BigDecimal.ZERO
                            )
                        } else {
                            holding.quantity = holding.quantity.add(buyQuantity, MONEY_CONTEXT)
                            if (buyCostBasis != null) {
                                holding.costBasisPln = holding.costBasisPln.add(buyCostBasis, MONEY_CONTEXT)
                            }
                        }
                        holding.transactionCount += 1

                        converted?.let { amounts ->
                            cashBalancePln = cashBalancePln
                                .subtract(amounts.grossPln, MONEY_CONTEXT)
                                .subtract(amounts.feePln, MONEY_CONTEXT)
                                .subtract(amounts.taxPln, MONEY_CONTEXT)
                        }
                    }

                    TransactionType.SELL -> {
                        val instrument = instrumentsById[transaction.instrumentId] ?: return@forEach
                        val account = accountsById[transaction.accountId] ?: return@forEach
                        val holding = holdings.getOrPut(HoldingKey(account.id, instrument.id)) {
                            MutableHolding(account = account, instrument = instrument)
                        }
                        val sellQuantity = transaction.quantity ?: BigDecimal.ZERO
                        val quantityBefore = holding.quantity
                        val costBasisBefore = holding.costBasisPln

                        if (quantityBefore.signum() > 0 && sellQuantity.signum() > 0) {
                            val reducedCostBasis = if (sellQuantity >= quantityBefore) {
                                costBasisBefore
                            } else {
                                costBasisBefore
                                    .divide(quantityBefore, 12, RoundingMode.HALF_UP)
                                    .multiply(sellQuantity, MONEY_CONTEXT)
                            }
                            holding.quantity = quantityBefore.subtract(sellQuantity, MONEY_CONTEXT).max(BigDecimal.ZERO)
                            holding.costBasisPln = costBasisBefore
                                .subtract(reducedCostBasis, MONEY_CONTEXT)
                                .max(BigDecimal.ZERO)
                        }
                        holding.transactionCount += 1

                        converted?.let { amounts ->
                            cashBalancePln = cashBalancePln
                                .add(amounts.grossPln, MONEY_CONTEXT)
                                .subtract(amounts.feePln, MONEY_CONTEXT)
                                .subtract(amounts.taxPln, MONEY_CONTEXT)
                        }
                    }

                    TransactionType.REDEEM -> {
                        val instrument = instrumentsById[transaction.instrumentId] ?: return@forEach
                        val account = accountsById[transaction.accountId] ?: return@forEach
                        val holding = holdings.getOrPut(HoldingKey(account.id, instrument.id)) {
                            MutableHolding(account = account, instrument = instrument)
                        }
                        val redeemedQuantity = transaction.quantity ?: BigDecimal.ZERO

                        if (holding.quantity.signum() > 0 && redeemedQuantity.signum() > 0) {
                            holding.reduceEdoLotsFifo(redeemedQuantity)
                        }
                        holding.transactionCount += 1

                        converted?.let { amounts ->
                            cashBalancePln = cashBalancePln
                                .add(amounts.grossPln, MONEY_CONTEXT)
                                .subtract(amounts.feePln, MONEY_CONTEXT)
                                .subtract(amounts.taxPln, MONEY_CONTEXT)
                        }
                    }

                    TransactionType.DEPOSIT -> {
                        converted?.let { amounts ->
                            cashBalancePln = cashBalancePln.add(amounts.grossPln, MONEY_CONTEXT)
                            netContributionsPln = netContributionsPln.add(amounts.grossPln, MONEY_CONTEXT)
                            netContributionsUsd = netContributionsUsd.addReferenceUnits(
                                amountPln = amounts.grossPln,
                                lookup = referenceLoads.usdPln,
                                date = transaction.tradeDate
                            )
                            netContributionsAu = netContributionsAu.addReferenceUnits(
                                amountPln = amounts.grossPln,
                                lookup = referenceLoads.goldPln,
                                date = transaction.tradeDate
                            )
                        }
                    }

                    TransactionType.WITHDRAWAL -> {
                        converted?.let { amounts ->
                            cashBalancePln = cashBalancePln.subtract(amounts.grossPln, MONEY_CONTEXT)
                            netContributionsPln = netContributionsPln.subtract(amounts.grossPln, MONEY_CONTEXT)
                            netContributionsUsd = netContributionsUsd.subtractReferenceUnits(
                                amountPln = amounts.grossPln,
                                lookup = referenceLoads.usdPln,
                                date = transaction.tradeDate
                            )
                            netContributionsAu = netContributionsAu.subtractReferenceUnits(
                                amountPln = amounts.grossPln,
                                lookup = referenceLoads.goldPln,
                                date = transaction.tradeDate
                            )
                        }
                    }

                    TransactionType.FEE,
                    TransactionType.TAX -> {
                        converted?.let { amounts ->
                            cashBalancePln = cashBalancePln.subtract(amounts.grossPln, MONEY_CONTEXT)
                        }
                    }

                    TransactionType.INTEREST -> {
                        converted?.let { amounts ->
                            cashBalancePln = cashBalancePln.add(amounts.grossPln, MONEY_CONTEXT)
                        }
                    }

                    TransactionType.CORRECTION -> {
                        unsupportedCorrectionTransactions += 1
                    }
                }
            }

            val activeHoldings = holdings.values.filter { it.quantity.signum() > 0 }
            // Sparse long-term history can carry prices forward. The one-day result
            // requires an actual EDO observation on both dates for every open lot.
            if (scope == PortfolioPerformanceScope.ALL && date >= until.minusDays(1)) {
                completeDailyEdoPrices = completeDailyEdoPrices && activeHoldings.all { holding ->
                    holding.edoLots.all { lot ->
                        historyLoads.priceLookup(EdoLotKey(holding.instrument.id, lot.purchaseDate)).containsKey(date)
                    }
                }
            }
            val valuedHoldingCount = activeHoldings.count { holding -> holding.isValuedOn(date, historyLoads) }

            val equityCurrentValuePln = activeHoldings
                .filter { it.instrument.assetClass == AssetClass.EQUITIES }
                .sumOf { holding -> holding.currentValueOn(date, historyLoads).money() }
            val bondCurrentValuePln = activeHoldings
                .filter { it.instrument.assetClass == AssetClass.BONDS }
                .sumOf { holding -> holding.currentValueOn(date, historyLoads).money() }
            val investedBookValuePln = activeHoldings.sumOf { it.costBasisPln.money() }
            val investedCurrentValuePln = activeHoldings.sumOf { it.currentValueOn(date, historyLoads).money() }
            val cashCurrentValuePln = if (scope == PortfolioPerformanceScope.ALL) cashBalancePln.money() else BigDecimal.ZERO
            val totalBookValuePln = investedBookValuePln.add(cashCurrentValuePln, MONEY_CONTEXT).money()
            val totalCurrentValuePln = investedCurrentValuePln.add(cashCurrentValuePln, MONEY_CONTEXT).money()

            points += PortfolioDailyHistoryPoint(
                date = date,
                totalBookValuePln = totalBookValuePln,
                totalCurrentValuePln = totalCurrentValuePln,
                netContributionsPln = netContributionsPln.money(),
                cashBalancePln = cashCurrentValuePln,
                totalCurrentValueUsd = if (scope != PortfolioPerformanceScope.ALL && totalCurrentValuePln.signum() == 0) BigDecimal.ZERO else totalCurrentValuePln.divideBy(referenceLoads.usdPln, date),
                netContributionsUsd = netContributionsUsd.referenceUnits(),
                cashBalanceUsd = cashCurrentValuePln.divideBy(referenceLoads.usdPln, date),
                totalCurrentValueAu = if (scope != PortfolioPerformanceScope.ALL && totalCurrentValuePln.signum() == 0) BigDecimal.ZERO else totalCurrentValuePln.divideBy(referenceLoads.goldPln, date),
                netContributionsAu = netContributionsAu.referenceUnits(),
                cashBalanceAu = cashCurrentValuePln.divideBy(referenceLoads.goldPln, date),
                equityCurrentValuePln = equityCurrentValuePln.money(),
                bondCurrentValuePln = bondCurrentValuePln.money(),
                cashCurrentValuePln = cashCurrentValuePln,
                equityAllocationPct = totalCurrentValuePln.ratioOf(equityCurrentValuePln),
                bondAllocationPct = totalCurrentValuePln.ratioOf(bondCurrentValuePln),
                cashAllocationPct = totalCurrentValuePln.ratioOf(cashCurrentValuePln),
                portfolioPerformanceIndex = null,
                activeHoldingCount = activeHoldings.size,
                valuedHoldingCount = valuedHoldingCount
            )

            date = date.plusDays(1)
        }

        val enrichedPoints = attachBenchmarkIndices(
            points = points,
            benchmarkLoads = benchmarkLoads,
            usdPln = referenceLoads.usdPln,
            scope = scope
        )

        val missingScopedValuations = scope != PortfolioPerformanceScope.ALL &&
            points.any { it.valuedHoldingCount < it.activeHoldingCount }
        val history = PortfolioDailyHistory(
            from = from,
            until = until,
            valuationState = if (missingFxTransactions > 0 || missingScopedValuations) {
                ValuationState.PARTIALLY_VALUED
            } else {
                historyLoads.valuationState
            },
            instrumentHistoryIssueCount = historyLoads.issueCount,
            referenceSeriesIssueCount = referenceLoads.issueCount,
            benchmarkSeriesIssueCount = benchmarkLoads.issueCount,
            benchmarkStatuses = benchmarkLoads.statuses,
            missingFxTransactions = missingFxTransactions,
            unsupportedCorrectionTransactions = unsupportedCorrectionTransactions,
            points = enrichedPoints,
            completeDailyEdoPrices = completeDailyEdoPrices,
            scopeInstrumentIds = scopeInstrumentIds,
            scope = scope
        )
        return if (scope == PortfolioPerformanceScope.ALL || history.hasCompleteScopedReturnInputs()) history else {
            history.copy(points = history.points.map { it.copy(portfolioPerformanceIndex = null, portfolioPerformanceIndexUsd = null) })
        }
    }

    private suspend fun loadInstrumentHistories(
        instruments: List<Instrument>,
        transactions: List<Transaction>,
        from: LocalDate,
        until: LocalDate
    ): HistoricalLoads = coroutineScope {
        val usedInstrumentIds = transactions.mapNotNull(Transaction::instrumentId).toSet()
        val usedInstruments = instruments.filter { it.id in usedInstrumentIds }
        val usedInstrumentsById = usedInstruments.associateBy(Instrument::id)
        val nonEdoInstruments = usedInstruments.filter { it.kind != InstrumentKind.BOND_EDO }
        val edoInstruments = usedInstruments.filter { it.kind == InstrumentKind.BOND_EDO }
        val edoLotsByInstrument = transactions
            .asSequence()
            .filter { it.type == TransactionType.BUY }
            .filter { it.instrumentId in edoInstruments.map(Instrument::id).toSet() }
            .mapNotNull { transaction ->
                transaction.instrumentId?.let { instrumentId ->
                    instrumentId to transaction.tradeDate
                }
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, dates) -> dates.distinct().sorted() }

        val instrumentResults = nonEdoInstruments
            .map { instrument ->
                async { instrument.id to historicalInstrumentValuationProvider.dailyPriceSeries(instrument, from, until) }
            }
            .awaitAll()
            .toMap()
        val edoLotResults = edoInstruments
            .flatMap { instrument ->
                val terms = instrument.edoTerms ?: return@flatMap emptyList()
                edoLotsByInstrument[instrument.id].orEmpty().map { purchaseDate ->
                    async {
                        EdoLotKey(instrument.id, purchaseDate) to edoLotValuationProvider.dailyPriceSeries(
                            lotTerms = terms.toLotTerms(purchaseDate),
                            from = from,
                            to = until
                        )
                    }
                }
            }
            .awaitAll()
            .toMap()

        val instrumentLookups = instrumentResults.mapValues { (_, result) ->
            when (result) {
                is HistoricalInstrumentValuationResult.Success -> result.prices.toLookup()
                is HistoricalInstrumentValuationResult.Failure -> TreeMap()
            }
        }
        val edoLotLookups = edoLotResults.mapValues { (_, result) ->
            when (result) {
                is HistoricalInstrumentValuationResult.Success -> result.prices.toLookup()
                is HistoricalInstrumentValuationResult.Failure -> TreeMap()
            }
        }
        val successfulInstrumentIds = buildSet {
            instrumentResults.forEach { (instrumentId, result) ->
                if (result is HistoricalInstrumentValuationResult.Success) {
                    add(instrumentId)
                }
            }
            edoInstruments.forEach { instrument ->
                val lotDates = edoLotsByInstrument[instrument.id].orEmpty()
                if (lotDates.isNotEmpty() && lotDates.all { purchaseDate ->
                        edoLotResults[EdoLotKey(instrument.id, purchaseDate)] is HistoricalInstrumentValuationResult.Success
                    }
                ) {
                    add(instrument.id)
                }
            }
        }
        val staleInstrumentIds = buildSet {
            instrumentResults.forEach { (instrumentId, result) ->
                if (instrumentId !in successfulInstrumentIds || result !is HistoricalInstrumentValuationResult.Success) {
                    return@forEach
                }
                val lookup = instrumentLookups[instrumentId] ?: return@forEach
                val symbolHint = usedInstrumentsById[instrumentId]?.symbol
                if (result.fromCache || lookup.lastEntry()?.key?.let {
                        freshnessPolicy.isDailySeriesStale(
                            valuedAt = it,
                            asOf = until,
                            symbolHint = symbolHint
                        )
                    } == true
                ) {
                    add(instrumentId)
                }
            }
            edoInstruments.forEach { instrument ->
                val lotDates = edoLotsByInstrument[instrument.id].orEmpty()
                if (instrument.id !in successfulInstrumentIds) {
                    return@forEach
                }
                if (lotDates.any { purchaseDate ->
                        val result = edoLotResults[EdoLotKey(instrument.id, purchaseDate)] as? HistoricalInstrumentValuationResult.Success
                        result?.fromCache == true ||
                            edoLotLookups[EdoLotKey(instrument.id, purchaseDate)]?.lastEntry()?.key?.let {
                                freshnessPolicy.isDailySeriesStale(
                                    valuedAt = it,
                                    asOf = until,
                                    symbolHint = instrument.symbol
                                )
                            } == true
                    }
                ) {
                    add(instrument.id)
                }
            }
        }
        val issueCount = usedInstrumentIds.subtract(successfulInstrumentIds).size + staleInstrumentIds.size
        val successCount = successfulInstrumentIds.size
        val valuationState = when {
            usedInstrumentIds.isEmpty() -> ValuationState.MARK_TO_MARKET
            successCount == 0 -> ValuationState.BOOK_ONLY
            successCount != usedInstrumentIds.size -> ValuationState.PARTIALLY_VALUED
            staleInstrumentIds.isNotEmpty() -> ValuationState.STALE
            else -> ValuationState.MARK_TO_MARKET
        }

        HistoricalLoads(
            lookups = instrumentLookups,
            edoLotLookups = edoLotLookups,
            issueCount = issueCount,
            valuationState = valuationState
        )
    }

    private suspend fun loadReferenceSeries(
        from: LocalDate,
        until: LocalDate
    ): ReferenceLoads = coroutineScope {
        val usdDeferred = async { referenceSeriesProvider.usdPln(from = from, to = until) }
        val goldDeferred = async { referenceSeriesProvider.goldPln(from = from, to = until) }

        val usd = usdDeferred.await()
        val gold = goldDeferred.await()

        ReferenceLoads(
            usdPln = when (usd) {
                is ReferenceSeriesResult.Success -> usd.prices.associateTo(TreeMap()) { it.date to it.closePricePln }
                is ReferenceSeriesResult.Failure -> TreeMap()
            },
            goldPln = when (gold) {
                is ReferenceSeriesResult.Success -> gold.prices.toLookup()
                is ReferenceSeriesResult.Failure -> TreeMap()
            },
            issueCount = listOf(usd, gold).count { result ->
                result is ReferenceSeriesResult.Failure || (result is ReferenceSeriesResult.Success && result.fromCache)
            }
        )
    }

    private suspend fun loadBenchmarkSeries(
        from: LocalDate,
        until: LocalDate
    ): BenchmarkLoads = coroutineScope {
        val bondDeferred = async { referenceSeriesProvider.bondBenchmarkPln(from = from, to = until) }
        val targetPhasesDeferred = async { portfolioTargetRepository.listPhases() }
        val inflationDeferred = async { loadInflationBenchmark(from = from, until = until) }
        val settingsDeferred = async { benchmarkSettingsService.settings() }
        val equityDeferred = async {
            val settings = settingsDeferred.await()
            loadEquityBenchmarkSchedule(
                schedule = settings.equityBenchmarkSchedule,
                from = from,
                until = until,
                label = settings.options.find { option -> option.key == BenchmarkKey.VWRA.name }?.label
                    ?: BenchmarkKey.VWRA.name
            )
        }

        val equity = equityDeferred.await()
        val bond = bondDeferred.await()
        val targetPhases = targetPhasesDeferred.await()
        val inflation = inflationDeferred.await()
        val settings = settingsDeferred.await()
        val benchmarkStatuses = mutableListOf<BenchmarkSeriesHealth>()
        fun labelFor(key: BenchmarkKey): String =
            settings.options.find { option -> option.key == key.name }?.label ?: key.name
        val equityLookup = equity.lookup
        val equityHealth = equity.health
        val bondLookup = when (bond) {
            is ReferenceSeriesResult.Success -> buildNormalizedIndexLookup(
                from = from,
                until = until,
                prices = bond.prices.toLookup()
            )

            is ReferenceSeriesResult.Failure -> TreeMap()
        }
        val bondHealth = referenceBenchmarkHealth(
            key = BenchmarkKey.VAGF.name,
            label = labelFor(BenchmarkKey.VAGF),
            result = bond,
            lookup = bondLookup,
            unavailableIssue = "Bond benchmark series is unavailable.",
            staleIssue = "Bond benchmark series was served from cache."
        )
        val targetMixLookup = buildTargetMixIndexLookup(
            from = from,
            until = until,
            targetPhases = targetPhases,
            equity = TargetMixBenchmarkComponent(
                lookup = equityLookup,
                status = equityHealth.status,
                issue = equityHealth.issue
            ),
            bonds = TargetMixBenchmarkComponent(
                lookup = bondLookup,
                status = bondHealth.status,
                issue = bondHealth.issue
            )
        )

        val indices = mutableMapOf<String, TreeMap<LocalDate, BigDecimal>>()
        if (settings.isEnabled(BenchmarkKey.VWRA)) {
            indices[BenchmarkKey.VWRA.name] = equityLookup
            benchmarkStatuses += equityHealth
        }
        if (settings.isEnabled(BenchmarkKey.INFLATION)) {
            indices[BenchmarkKey.INFLATION.name] = inflation.lookup
            inflation.health?.let(benchmarkStatuses::add)
        }
        if (settings.isEnabled(BenchmarkKey.TARGET_MIX)) {
            indices[BenchmarkKey.TARGET_MIX.name] = targetMixLookup.lookup
            targetMixLookup.health?.let(benchmarkStatuses::add)
        }

        val additionalBenchmarks = settings.activeReferenceBenchmarks()
        val additionalResults = additionalBenchmarks.map { ref ->
            async {
                ref to if (ref.key == BenchmarkKey.VAGF.name) {
                    bond
                } else {
                    referenceSeriesProvider.benchmarkPln(symbol = ref.symbol, from = from, to = until)
                }
            }
        }.awaitAll()

        additionalResults.forEach { (definition, result) ->
            val normalizedLookup = when (result) {
                is ReferenceSeriesResult.Success -> buildNormalizedIndexLookup(
                    from = from,
                    until = until,
                    prices = result.prices.toLookup()
                )

                is ReferenceSeriesResult.Failure -> TreeMap()
            }
            indices[definition.key] = normalizedLookup
            benchmarkStatuses += referenceBenchmarkHealth(
                key = definition.key,
                label = definition.label,
                result = result,
                lookup = normalizedLookup,
                unavailableIssue = "${definition.label} is unavailable.",
                staleIssue = "${definition.label} was served from cache."
            )
        }

        BenchmarkLoads(
            indices = indices,
            issueCount = benchmarkStatuses.count { status -> status.status != BenchmarkSeriesStatus.HEALTHY },
            statuses = benchmarkStatuses
        )
    }

    private suspend fun loadEquityBenchmarkSchedule(
        schedule: List<EquityBenchmarkPhase>,
        from: LocalDate,
        until: LocalDate,
        label: String
    ): ScheduledBenchmarkLoad = coroutineScope {
        val relevantPhases = relevantEquityBenchmarkPhases(schedule = schedule, from = from, until = until)
        val phaseWindows = equityBenchmarkPhaseWindows(
            phases = relevantPhases,
            from = from,
            until = until
        )
        val phaseResults = phaseWindows
            .map { window ->
                async {
                    ScheduledBenchmarkPhaseResult(
                        window = window,
                        result = referenceSeriesProvider.benchmarkPln(
                            symbol = window.phase.symbol,
                            from = window.from,
                            to = window.until
                        )
                    )
                }
            }
            .awaitAll()
        val failedPhase = phaseResults.firstOrNull { load -> load.result is ReferenceSeriesResult.Failure }
        if (failedPhase != null) {
            val failure = failedPhase.result as ReferenceSeriesResult.Failure
            val failureContext = "Equity benchmark ${failedPhase.window.phase.symbol} is unavailable for " +
                "${failedPhase.window.from}..${failedPhase.window.until}."
            return@coroutineScope unavailableScheduledBenchmark(
                label = label,
                issue = failure.reason
                    .takeIf(String::isNotBlank)
                    ?.let { reason -> "$failureContext $reason" }
                    ?: failureContext
            )
        }

        val phaseLoads = phaseResults.map { phaseResult ->
            val result = phaseResult.result as ReferenceSeriesResult.Success
            ScheduledBenchmarkPhaseLoad(
                window = phaseResult.window,
                prices = result.prices.toLookup(),
                fromCache = result.fromCache
            )
        }
        equityBenchmarkCoverageIssue(
            from = from,
            until = until,
            phaseLoads = phaseLoads
        )?.let { issue ->
            return@coroutineScope unavailableScheduledBenchmark(label = label, issue = issue)
        }
        val lookup = buildChainLinkedIndexLookup(
            from = from,
            until = until,
            phaseLoads = phaseLoads
        ) ?: return@coroutineScope unavailableScheduledBenchmark(
            label = label,
            issue = "Equity benchmark schedule contains an unusable price inside the selected period."
        )
        val stale = phaseLoads.any(ScheduledBenchmarkPhaseLoad::fromCache)
        ScheduledBenchmarkLoad(
            lookup = lookup,
            health = BenchmarkSeriesHealth(
                key = BenchmarkKey.VWRA.name,
                label = label,
                status = if (stale) BenchmarkSeriesStatus.STALE else BenchmarkSeriesStatus.HEALTHY,
                issue = if (stale) "Equity benchmark schedule includes a series served from cache." else null
            )
        )
    }

    private fun relevantEquityBenchmarkPhases(
        schedule: List<EquityBenchmarkPhase>,
        from: LocalDate,
        until: LocalDate
    ): List<EquityBenchmarkPhase> {
        val activeAtStartIndex = schedule.indexOfLast { phase ->
            phase.effectiveFrom == null || !phase.effectiveFrom.isAfter(from)
        }.coerceAtLeast(0)
        return schedule
            .drop(activeAtStartIndex)
            .takeWhile { phase -> phase.effectiveFrom == null || !phase.effectiveFrom.isAfter(until) }
    }

    private fun equityBenchmarkPhaseWindows(
        phases: List<EquityBenchmarkPhase>,
        from: LocalDate,
        until: LocalDate
    ): List<ScheduledBenchmarkPhaseWindow> = phases.mapIndexed { index, phase ->
        val requestFrom = if (index == 0) {
            from
        } else {
            maxOf(from, requireNotNull(phase.effectiveFrom).minusDays(EQUITY_BENCHMARK_OVERLAP_DAYS))
        }
        val requestUntil = phases
            .getOrNull(index + 1)
            ?.effectiveFrom
            ?.minusDays(1)
            ?.let { phaseEnd -> minOf(phaseEnd, until) }
            ?: until
        ScheduledBenchmarkPhaseWindow(
            phase = phase,
            from = requestFrom,
            until = requestUntil
        )
    }

    private fun buildChainLinkedIndexLookup(
        from: LocalDate,
        until: LocalDate,
        phaseLoads: List<ScheduledBenchmarkPhaseLoad>
    ): TreeMap<LocalDate, BigDecimal>? {
        val initialPhase = phaseLoads.firstOrNull() ?: return null
        var date = findChainStart(
            from = from,
            until = until,
            nextPhaseDate = phaseLoads.getOrNull(1)?.window?.phase?.effectiveFrom,
            prices = initialPhase.prices
        ) ?: return null

        val lookup = TreeMap<LocalDate, BigDecimal>()
        var indexLevel = BASE_INDEX
        lookup[date] = indexLevel.index()
        var previousDate = date
        date = date.plusDays(1)

        while (!date.isAfter(until)) {
            val activePhase = phaseLoads.last { phaseLoad ->
                phaseLoad.window.phase.effectiveFrom == null ||
                    !phaseLoad.window.phase.effectiveFrom.isAfter(date)
            }
            val previousPrice = activePhase.prices.lookupOn(previousDate) ?: return null
            val currentPrice = activePhase.prices.lookupOn(date) ?: return null
            if (previousPrice.signum() <= 0 || currentPrice.signum() <= 0) {
                return null
            }
            indexLevel = indexLevel.multiply(currentPrice.divide(previousPrice, MONEY_CONTEXT), MONEY_CONTEXT)
            lookup[date] = indexLevel.index()
            previousDate = date
            date = date.plusDays(1)
        }
        return lookup
    }

    private fun equityBenchmarkCoverageIssue(
        from: LocalDate,
        until: LocalDate,
        phaseLoads: List<ScheduledBenchmarkPhaseLoad>
    ): String? {
        val initialPhase = phaseLoads.firstOrNull()
            ?: return "Equity benchmark schedule has no phase for the selected period."
        val start = findChainStart(
            from = from,
            until = until,
            nextPhaseDate = phaseLoads.getOrNull(1)?.window?.phase?.effectiveFrom,
            prices = initialPhase.prices
        )
        if (start == null) {
            return "Equity benchmark ${initialPhase.window.phase.symbol} has no usable price before " +
                "its phase ends on ${initialPhase.window.until}."
        }

        phaseLoads.drop(1).forEach { phaseLoad ->
            val phase = phaseLoad.window.phase
            val switchDate = requireNotNull(phase.effectiveFrom)
            val previousDate = switchDate.minusDays(1)
            val previousPrice = phaseLoad.prices.lookupOn(previousDate)
            if (!previousPrice.isUsableBenchmarkPrice()) {
                return "Equity benchmark ${phase.symbol} is missing usable overlap for the switch on $switchDate " +
                    "(a price on or before $previousDate is required)."
            }
            val observationDeadline = minOf(
                phaseLoad.window.until,
                switchDate.plusDays(EQUITY_BENCHMARK_OBSERVATION_DAYS)
            )
            val firstPhaseObservation = phaseLoad.prices.ceilingEntry(switchDate)
                ?.takeIf { observation -> !observation.key.isAfter(observationDeadline) }
            if (!firstPhaseObservation?.value.isUsableBenchmarkPrice()) {
                return "Equity benchmark ${phase.symbol} has no usable price on or after its switch on $switchDate " +
                    "through $observationDeadline."
            }
        }
        return null
    }

    private fun findChainStart(
        from: LocalDate,
        until: LocalDate,
        nextPhaseDate: LocalDate?,
        prices: TreeMap<LocalDate, BigDecimal>
    ): LocalDate? {
        val lastCandidate = nextPhaseDate
            ?.minusDays(1)
            ?.let { dayBeforeNextPhase -> minOf(dayBeforeNextPhase, until) }
            ?: until
        var candidate = from
        while (!candidate.isAfter(lastCandidate)) {
            val price = prices.lookupOn(candidate)
            if (price != null && price.signum() > 0) {
                return candidate
            }
            candidate = candidate.plusDays(1)
        }
        return null
    }

    private fun unavailableScheduledBenchmark(label: String, issue: String): ScheduledBenchmarkLoad =
        ScheduledBenchmarkLoad(
            lookup = TreeMap(),
            health = BenchmarkSeriesHealth(
                key = BenchmarkKey.VWRA.name,
                label = label,
                status = BenchmarkSeriesStatus.UNAVAILABLE,
                issue = issue
            )
        )

    private suspend fun loadInflationBenchmark(
        from: LocalDate,
        until: LocalDate
    ): InflationBenchmarkLoad {
        val firstMonth = YearMonth.from(from)
        val requestedUntil = inflationSupport.latestCompletePortfolioMonthExclusive(until)
        if (!firstMonth.isBefore(requestedUntil)) {
            return InflationBenchmarkLoad(
                lookup = buildFlatIndexLookup(from = from, until = until),
                health = BenchmarkSeriesHealth(
                    key = BenchmarkKey.INFLATION.name,
                    label = "Inflation benchmark",
                    status = BenchmarkSeriesStatus.HEALTHY
                )
            )
        }
        val series = inflationSupport.loadMonthlySeriesWithFallback(firstMonth, requestedUntil)
            ?: return InflationBenchmarkLoad(
                lookup = TreeMap(),
                health = BenchmarkSeriesHealth(
                    key = BenchmarkKey.INFLATION.name,
                    label = "Inflation benchmark",
                    status = BenchmarkSeriesStatus.UNAVAILABLE,
                    issue = "Inflation benchmark series is unavailable."
                )
            )
        if (series.points.isEmpty()) {
            return InflationBenchmarkLoad(
                lookup = buildFlatIndexLookup(from = from, until = until),
                health = BenchmarkSeriesHealth(
                    key = BenchmarkKey.INFLATION.name,
                    label = "Inflation benchmark",
                    status = BenchmarkSeriesStatus.HEALTHY
                )
            )
        }
        val monthlyMultipliers = linkedMapOf<YearMonth, BigDecimal>()
        series.points.forEach { point ->
            monthlyMultipliers[point.month] = point.multiplier
        }

        return InflationBenchmarkLoad(
            lookup = buildInflationIndexLookup(
                from = from,
                until = until,
                monthlyMultipliers = monthlyMultipliers,
                availableUntil = series.until
            ),
            health = BenchmarkSeriesHealth(
                key = BenchmarkKey.INFLATION.name,
                label = "Inflation benchmark",
                status = if (series.fromCache) BenchmarkSeriesStatus.STALE else BenchmarkSeriesStatus.HEALTHY,
                issue = if (series.fromCache) "Inflation benchmark series was served from cache." else null
            )
        )
    }

    private fun attachBenchmarkIndices(
        points: List<PortfolioDailyHistoryPoint>,
        benchmarkLoads: BenchmarkLoads,
        usdPln: TreeMap<LocalDate, BigDecimal>,
        scope: PortfolioPerformanceScope
    ): List<PortfolioDailyHistoryPoint> {
        val portfolioPerformanceLookup = buildPortfolioPerformanceIndex(points, scope = scope)
        // End-of-day external flows use the same FX rate as the valuation. The linked
        // USD factor is therefore the PLN factor multiplied by start FX / end FX.
        val usdPerformance = if (scope == PortfolioPerformanceScope.ALL) {
            convertIndexToUsd(portfolioPerformanceLookup, usdPln)
        } else {
            buildPortfolioPerformanceIndex(points, scope = scope, usd = true)
        }
        val usdBenchmarks = benchmarkLoads.indices.filterKeys { it != BenchmarkKey.INFLATION.name }
            .mapValues { (_, index) -> convertIndexToUsd(index, usdPln) }

        return points.map { point ->
            val dateIndices = benchmarkLoads.indices.mapNotNull { (key, lookup) ->
                lookup.lookupOn(point.date)?.let { key to it }
            }.toMap()
            point.copy(
                portfolioPerformanceIndex = portfolioPerformanceLookup.lookupOn(point.date),
                portfolioPerformanceIndexUsd = usdPerformance[point.date],
                benchmarkIndicesUsd = usdBenchmarks.mapNotNull { (key, index) ->
                    index[point.date]?.let { key to it }
                }.toMap(),
                benchmarkIndices = dateIndices
            )
        }
    }

    private fun convertIndexToUsd(
        index: TreeMap<LocalDate, BigDecimal>,
        usdPln: TreeMap<LocalDate, BigDecimal>
    ): TreeMap<LocalDate, BigDecimal> {
        if (index.isEmpty()) return TreeMap()
        val startRate = usdPln.floorEntry(index.firstKey())?.value?.takeIf { it.signum() > 0 } ?: return TreeMap()
        val converted = TreeMap<LocalDate, BigDecimal>()
        for ((date, value) in index) {
            val rate = usdPln.floorEntry(date)?.value?.takeIf { it.signum() > 0 } ?: return TreeMap()
            converted[date] = value.multiply(startRate).divide(rate, 8, RoundingMode.HALF_UP).stripTrailingZeros()
        }
        return converted
    }

    private fun buildPortfolioPerformanceIndex(
        points: List<PortfolioDailyHistoryPoint>,
        scope: PortfolioPerformanceScope,
        usd: Boolean = false
    ): TreeMap<LocalDate, BigDecimal> {
        if (usd && points.any { it.totalCurrentValueUsd == null || it.netContributionsUsd == null }) return TreeMap()
        return TimeWeightedReturnCalculator.buildIndex(
            points.mapIndexed { index, point ->
                val previous = points.getOrNull(index - 1)
                TimeWeightedReturnCalculator.Point(
                    date = point.date,
                    value = if (usd) requireNotNull(point.totalCurrentValueUsd) else point.totalCurrentValuePln,
                    externalFlowIntoPortfolio = if (usd) {
                        requireNotNull(point.netContributionsUsd).subtract(previous?.netContributionsUsd ?: BigDecimal.ZERO)
                    } else {
                        point.netContributionsPln.subtract(previous?.netContributionsPln ?: BigDecimal.ZERO)
                    }
                )
            },
            fundedStarts = scope != PortfolioPerformanceScope.ALL
        )
    }

    private fun buildNormalizedIndexLookup(
        from: LocalDate,
        until: LocalDate,
        prices: TreeMap<LocalDate, BigDecimal>
    ): TreeMap<LocalDate, BigDecimal> {
        val basePrice = prices.floorEntry(from)?.value ?: prices.ceilingEntry(from)?.value ?: return TreeMap()
        val lookup = TreeMap<LocalDate, BigDecimal>()

        var date = from
        while (!date.isAfter(until)) {
            prices.floorEntry(date)?.value?.let { price ->
                lookup[date] = price
                    .divide(basePrice, 12, RoundingMode.HALF_UP)
                    .multiply(BigDecimal(100), MONEY_CONTEXT)
                    .index()
            }
            date = date.plusDays(1)
        }

        return lookup
    }

    private fun buildInflationIndexLookup(
        from: LocalDate,
        until: LocalDate,
        monthlyMultipliers: Map<YearMonth, BigDecimal>,
        availableUntil: YearMonth
    ): TreeMap<LocalDate, BigDecimal> {
        val lookup = TreeMap<LocalDate, BigDecimal>()
        var index = BASE_INDEX
        lookup[from] = index

        var date = from.plusDays(1)
        while (!date.isAfter(until)) {
            val month = YearMonth.from(date)
            if (month.isBefore(availableUntil)) {
                val monthlyMultiplier = monthlyMultipliers[month]
                if (monthlyMultiplier != null && monthlyMultiplier.signum() > 0) {
                    val dailyFactor = monthlyMultiplier.toDouble().pow(1.0 / month.lengthOfMonth().toDouble())
                    index = BigDecimal.valueOf(index.toDouble() * dailyFactor).index()
                }
            }
            lookup[date] = index
            date = date.plusDays(1)
        }

        return lookup
    }

    private fun buildTargetMixIndexLookup(
        from: LocalDate,
        until: LocalDate,
        targetPhases: List<PortfolioTargetPhase>,
        equity: TargetMixBenchmarkComponent,
        bonds: TargetMixBenchmarkComponent
    ): TargetMixBenchmarkLoad {
        if (targetPhases.isEmpty()) {
            return TargetMixBenchmarkLoad(lookup = TreeMap(), health = null)
        }

        val sortedPhases = targetPhases.sortedBy(PortfolioTargetPhase::effectiveFrom)
        val componentUsage = targetMixComponentUsage(
            phases = sortedPhases,
            from = from,
            until = until
        )
        if (componentUsage.usesEquity && equity.status == BenchmarkSeriesStatus.UNAVAILABLE) {
            return unavailableTargetMix(equity.issue ?: "Target-mix equity benchmark is unavailable.")
        }
        if (componentUsage.usesBonds && bonds.status == BenchmarkSeriesStatus.UNAVAILABLE) {
            return unavailableTargetMix(bonds.issue ?: "Target-mix bond benchmark is unavailable.")
        }
        val firstEffectiveDate = findTargetMixStart(
            from = from,
            until = until,
            phases = sortedPhases,
            equityBenchmark = equity.lookup,
            bondBenchmark = bonds.lookup
        ) ?: return unavailableTargetMix("Target-mix benchmark does not cover the selected period.")

        val lookup = TreeMap<LocalDate, BigDecimal>()
        var index = BASE_INDEX
        lookup[firstEffectiveDate] = index
        var previousDate = firstEffectiveDate
        var date = firstEffectiveDate.plusDays(1)

        while (!date.isAfter(until)) {
            val weights = targetMixWeightsOn(date, sortedPhases)
                ?: return unavailableTargetMix("Target-mix benchmark has no allocation for part of the selected period.")
            val mixFactor = targetMixDailyFactor(
                previousDate = previousDate,
                currentDate = date,
                weights = weights,
                equityBenchmark = equity.lookup,
                bondBenchmark = bonds.lookup
            ) ?: return unavailableTargetMix("Target-mix benchmark is missing component data inside the selected period.")
            index = BigDecimal.valueOf(index.toDouble() * mixFactor).index()
            lookup[date] = index

            previousDate = date
            date = date.plusDays(1)
        }

        val status = targetMixStatus(sortedPhases, firstEffectiveDate, until, equity.status, bonds.status)
        return TargetMixBenchmarkLoad(
            lookup = lookup,
            health = BenchmarkSeriesHealth(
                key = BenchmarkKey.TARGET_MIX.name,
                label = "Configured target mix",
                status = status,
                issue = when (status) {
                    BenchmarkSeriesStatus.STALE -> "Target-mix benchmark depends on cached component series."
                    else -> null
                }
            )
        )
    }

    private fun findTargetMixStart(
        from: LocalDate,
        until: LocalDate,
        phases: List<PortfolioTargetPhase>,
        equityBenchmark: TreeMap<LocalDate, BigDecimal>,
        bondBenchmark: TreeMap<LocalDate, BigDecimal>
    ): LocalDate? {
        var candidate = from
        while (!candidate.isAfter(until)) {
            val weights = targetMixWeightsOn(candidate, phases)
            val equityCovered = weights == null || weights.equity == 0.0 || equityBenchmark.lookupOn(candidate) != null
            val bondsCovered = weights == null || weights.bonds == 0.0 || bondBenchmark.lookupOn(candidate) != null
            if (weights != null && equityCovered && bondsCovered) {
                return candidate
            }
            candidate = candidate.plusDays(1)
        }
        return null
    }

    private fun targetMixWeightsOn(
        date: LocalDate,
        phases: List<PortfolioTargetPhase>
    ): TargetMixWeights? = phases
        .lastOrNull { phase -> !phase.effectiveFrom.isAfter(date) }
        ?.targets
        ?.associate { target -> target.assetClass to target.targetWeight.toDouble() }
        ?.let { weights ->
            TargetMixWeights(
                equity = weights[AssetClass.EQUITIES] ?: 0.0,
                bonds = weights[AssetClass.BONDS] ?: 0.0,
                cash = weights[AssetClass.CASH] ?: 0.0
            )
        }

    private fun targetMixDailyFactor(
        previousDate: LocalDate,
        currentDate: LocalDate,
        weights: TargetMixWeights,
        equityBenchmark: TreeMap<LocalDate, BigDecimal>,
        bondBenchmark: TreeMap<LocalDate, BigDecimal>
    ): Double? {
        val equityFactor = dailyIndexFactor(equityBenchmark, previousDate, currentDate, weights.equity) ?: return null
        val bondFactor = dailyIndexFactor(bondBenchmark, previousDate, currentDate, weights.bonds) ?: return null
        return 1.0 +
            weights.equity * (equityFactor - 1.0) +
            weights.bonds * (bondFactor - 1.0) +
            weights.cash * 0.0
    }

    private fun targetMixStatus(
        phases: List<PortfolioTargetPhase>,
        from: LocalDate,
        until: LocalDate,
        equityStatus: BenchmarkSeriesStatus,
        bondStatus: BenchmarkSeriesStatus
    ): BenchmarkSeriesStatus {
        val activeAtStart = phases.lastOrNull { phase -> !phase.effectiveFrom.isAfter(from) }
        val changesInsidePeriod = phases.filter { phase -> phase.effectiveFrom > from && !phase.effectiveFrom.isAfter(until) }
        val targets = listOfNotNull(activeAtStart).plus(changesInsidePeriod).flatMap(PortfolioTargetPhase::targets)
        val usesEquity = targets.any { target ->
            target.assetClass == AssetClass.EQUITIES && target.targetWeight.signum() > 0
        }
        val usesBonds = targets.any { target ->
            target.assetClass == AssetClass.BONDS && target.targetWeight.signum() > 0
        }
        val equityIsStale = usesEquity && equityStatus == BenchmarkSeriesStatus.STALE
        val bondsAreStale = usesBonds && bondStatus == BenchmarkSeriesStatus.STALE
        return if (equityIsStale || bondsAreStale) {
            BenchmarkSeriesStatus.STALE
        } else {
            BenchmarkSeriesStatus.HEALTHY
        }
    }

    private fun targetMixComponentUsage(
        phases: List<PortfolioTargetPhase>,
        from: LocalDate,
        until: LocalDate
    ): TargetMixComponentUsage {
        val activeAtStart = phases.lastOrNull { phase -> !phase.effectiveFrom.isAfter(from) }
        val changesInsidePeriod = phases.filter { phase -> phase.effectiveFrom > from && !phase.effectiveFrom.isAfter(until) }
        val targets = listOfNotNull(activeAtStart).plus(changesInsidePeriod).flatMap(PortfolioTargetPhase::targets)
        return TargetMixComponentUsage(
            usesEquity = targets.any { target ->
                target.assetClass == AssetClass.EQUITIES && target.targetWeight.signum() > 0
            },
            usesBonds = targets.any { target ->
                target.assetClass == AssetClass.BONDS && target.targetWeight.signum() > 0
            }
        )
    }

    private fun unavailableTargetMix(issue: String): TargetMixBenchmarkLoad = TargetMixBenchmarkLoad(
        lookup = TreeMap(),
        health = BenchmarkSeriesHealth(
            key = BenchmarkKey.TARGET_MIX.name,
            label = "Configured target mix",
            status = BenchmarkSeriesStatus.UNAVAILABLE,
            issue = issue
        )
    )

    private data class TargetMixWeights(
        val equity: Double,
        val bonds: Double,
        val cash: Double
    )

    private data class TargetMixComponentUsage(
        val usesEquity: Boolean,
        val usesBonds: Boolean
    )

    private data class TargetMixBenchmarkComponent(
        val lookup: TreeMap<LocalDate, BigDecimal>,
        val status: BenchmarkSeriesStatus,
        val issue: String?
    )

    private fun referenceBenchmarkHealth(
        key: String,
        label: String,
        result: ReferenceSeriesResult,
        lookup: TreeMap<LocalDate, BigDecimal>,
        unavailableIssue: String,
        staleIssue: String
    ): BenchmarkSeriesHealth = when (result) {
        is ReferenceSeriesResult.Success -> {
            if (lookup.isEmpty()) {
                BenchmarkSeriesHealth(
                    key = key,
                    label = label,
                    status = BenchmarkSeriesStatus.UNAVAILABLE,
                    issue = unavailableIssue
                )
            } else {
                BenchmarkSeriesHealth(
                    key = key,
                    label = label,
                    status = if (result.fromCache) BenchmarkSeriesStatus.STALE else BenchmarkSeriesStatus.HEALTHY,
                    issue = if (result.fromCache) staleIssue else null
                )
            }
        }

        is ReferenceSeriesResult.Failure -> BenchmarkSeriesHealth(
            key = key,
            label = label,
            status = BenchmarkSeriesStatus.UNAVAILABLE,
            issue = result.reason.ifBlank { unavailableIssue }
        )
    }

    private fun dailyIndexFactor(
        lookup: TreeMap<LocalDate, BigDecimal>,
        previousDate: LocalDate,
        currentDate: LocalDate,
        weight: Double
    ): Double? {
        if (weight == 0.0) {
            return 1.0
        }

        val previousValue = lookup.lookupOn(previousDate) ?: return null
        val currentValue = lookup.lookupOn(currentDate) ?: return null
        if (previousValue.signum() == 0) {
            return null
        }

        return currentValue.divide(previousValue, 12, RoundingMode.HALF_UP).toDouble()
    }

    private fun buildFlatIndexLookup(
        from: LocalDate,
        until: LocalDate
    ): TreeMap<LocalDate, BigDecimal> {
        val lookup = TreeMap<LocalDate, BigDecimal>()
        var date = from
        while (!date.isAfter(until)) {
            lookup[date] = BASE_INDEX
            date = date.plusDays(1)
        }
        return lookup
    }

    private fun List<HistoricalPricePoint>.toLookup(): TreeMap<LocalDate, BigDecimal> =
        associateTo(TreeMap()) { it.date to it.closePricePln.money() }

    private fun HistoricalLoads.priceLookup(instrumentId: UUID): TreeMap<LocalDate, BigDecimal> =
        lookups[instrumentId] ?: TreeMap()

    private fun HistoricalLoads.priceLookup(lotKey: EdoLotKey): TreeMap<LocalDate, BigDecimal> =
        edoLotLookups[lotKey] ?: TreeMap()

    private fun TreeMap<LocalDate, BigDecimal>.lookupOn(date: LocalDate): BigDecimal? =
        floorEntry(date)?.value

    private fun BigDecimal?.isUsableBenchmarkPrice(): Boolean = this != null && signum() > 0

    private fun MutableHolding.isValuedOn(date: LocalDate, historyLoads: HistoricalLoads): Boolean =
        if (instrument.kind == InstrumentKind.BOND_EDO) {
            edoLots
                .filter { it.quantity.signum() > 0 }
                .all { lot -> historyLoads.priceLookup(EdoLotKey(instrument.id, lot.purchaseDate)).floorEntry(date)?.value != null }
        } else {
            historyLoads.priceLookup(instrument.id).floorEntry(date)?.value != null
        }

    private fun MutableHolding.currentValueOn(date: LocalDate, historyLoads: HistoricalLoads): BigDecimal {
        if (instrument.kind == InstrumentKind.BOND_EDO) {
            return edoLots
                .filter { it.quantity.signum() > 0 }
                .fold(BigDecimal.ZERO) { total, lot ->
                    val price = historyLoads.priceLookup(EdoLotKey(instrument.id, lot.purchaseDate)).floorEntry(date)?.value
                    val lotValue = if (price != null) {
                        price.multiply(lot.quantity, MONEY_CONTEXT)
                    } else {
                        lot.costBasisPln
                    }
                    total.add(lotValue, MONEY_CONTEXT)
                }
                .money()
        }
        val price = historyLoads.priceLookup(instrument.id).floorEntry(date)?.value
        return if (price != null) {
            price.multiply(quantity, MONEY_CONTEXT).money()
        } else {
            costBasisPln.money()
        }
    }

    private fun MutableHolding.addEdoLot(
        purchaseDate: LocalDate,
        quantity: BigDecimal,
        costBasisPln: BigDecimal
    ) {
        if (quantity.signum() <= 0) {
            return
        }
        edoLots += EdoHoldingLot(
            purchaseDate = purchaseDate,
            quantity = quantity,
            costBasisPln = costBasisPln
        )
        syncFromEdoLots()
    }

    private fun MutableHolding.reduceEdoLotsFifo(quantityToReduce: BigDecimal) {
        if (quantityToReduce.signum() <= 0) {
            return
        }
        var remaining = quantityToReduce
        val iterator = edoLots.iterator()
        while (iterator.hasNext() && remaining.signum() > 0) {
            val lot = iterator.next()
            if (lot.quantity.signum() <= 0) {
                iterator.remove()
                continue
            }
            val consumed = remaining.min(lot.quantity)
            val reducedCostBasis = if (consumed >= lot.quantity) {
                lot.costBasisPln
            } else {
                lot.costBasisPln
                    .divide(lot.quantity, 12, RoundingMode.HALF_UP)
                    .multiply(consumed, MONEY_CONTEXT)
            }
            lot.quantity = lot.quantity.subtract(consumed, MONEY_CONTEXT).max(BigDecimal.ZERO)
            lot.costBasisPln = lot.costBasisPln.subtract(reducedCostBasis, MONEY_CONTEXT).max(BigDecimal.ZERO)
            if (lot.quantity.signum() == 0) {
                iterator.remove()
            }
            remaining = remaining.subtract(consumed, MONEY_CONTEXT).max(BigDecimal.ZERO)
        }
        syncFromEdoLots()
    }

    private fun MutableHolding.syncFromEdoLots() {
        quantity = edoLots.fold(BigDecimal.ZERO) { total, lot -> total.add(lot.quantity, MONEY_CONTEXT) }
        costBasisPln = edoLots.fold(BigDecimal.ZERO) { total, lot -> total.add(lot.costBasisPln, MONEY_CONTEXT) }
    }

    private fun BigDecimal.money(): BigDecimal = setScale(2, RoundingMode.HALF_UP)

    private fun BigDecimal.index(): BigDecimal = setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()

    private fun BigDecimal.divideBy(
        lookup: TreeMap<LocalDate, BigDecimal>,
        date: LocalDate
    ): BigDecimal? {
        val divisor = lookup.referencePriceOn(date)
        if (divisor == null || divisor.signum() == 0) {
            return null
        }
        return divide(divisor, 8, RoundingMode.HALF_UP).scaledReferenceUnits()
    }

    private fun BigDecimal.addReferenceUnits(
        amountPln: BigDecimal,
        lookup: TreeMap<LocalDate, BigDecimal>,
        date: LocalDate
    ): BigDecimal {
        val units = amountPln.divideBy(lookup, date) ?: return this
        return add(units, MONEY_CONTEXT)
    }

    private fun BigDecimal.subtractReferenceUnits(
        amountPln: BigDecimal,
        lookup: TreeMap<LocalDate, BigDecimal>,
        date: LocalDate
    ): BigDecimal {
        val units = amountPln.divideBy(lookup, date) ?: return this
        return subtract(units, MONEY_CONTEXT)
    }

    private fun BigDecimal.referenceUnits(): BigDecimal =
        scaledReferenceUnits()

    private fun BigDecimal.scaledReferenceUnits(): BigDecimal {
        val normalized = setScale(8, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (normalized.scale() < 0) {
            normalized.setScale(0)
        } else {
            normalized
        }
    }

    private fun TreeMap<LocalDate, BigDecimal>.referencePriceOn(date: LocalDate): BigDecimal? =
        floorEntry(date)?.value ?: ceilingEntry(date)?.value

    private fun BigDecimal.ratioOf(part: BigDecimal): BigDecimal =
        if (signum() <= 0 || part.signum() <= 0) {
            BigDecimal.ZERO.money()
        } else {
            part.divide(this, 6, RoundingMode.HALF_UP)
                .multiply(BigDecimal(100), MONEY_CONTEXT)
                .money()
        }

    private data class HoldingKey(
        val accountId: UUID,
        val instrumentId: UUID
    )

    private data class MutableHolding(
        val account: Account,
        val instrument: Instrument,
        var quantity: BigDecimal = BigDecimal.ZERO,
        var costBasisPln: BigDecimal = BigDecimal.ZERO,
        val edoLots: MutableList<EdoHoldingLot> = mutableListOf(),
        var transactionCount: Int = 0
    )

    private data class HistoricalLoads(
        val lookups: Map<UUID, TreeMap<LocalDate, BigDecimal>>,
        val edoLotLookups: Map<EdoLotKey, TreeMap<LocalDate, BigDecimal>>,
        val issueCount: Int,
        val valuationState: ValuationState
    )

    private data class EdoHoldingLot(
        val purchaseDate: LocalDate,
        var quantity: BigDecimal,
        var costBasisPln: BigDecimal
    )

    private data class EdoLotKey(
        val instrumentId: UUID,
        val purchaseDate: LocalDate
    )

    private data class ReferenceLoads(
        val usdPln: TreeMap<LocalDate, BigDecimal>,
        val goldPln: TreeMap<LocalDate, BigDecimal>,
        val issueCount: Int
    )

    private data class BenchmarkLoads(
        val indices: Map<String, TreeMap<LocalDate, BigDecimal>>,
        val issueCount: Int,
        val statuses: List<BenchmarkSeriesHealth>
    )

    private data class InflationBenchmarkLoad(
        val lookup: TreeMap<LocalDate, BigDecimal>,
        val health: BenchmarkSeriesHealth?
    )

    private data class ScheduledBenchmarkLoad(
        val lookup: TreeMap<LocalDate, BigDecimal>,
        val health: BenchmarkSeriesHealth
    )

    private data class ScheduledBenchmarkPhaseWindow(
        val phase: EquityBenchmarkPhase,
        val from: LocalDate,
        val until: LocalDate
    )

    private data class ScheduledBenchmarkPhaseResult(
        val window: ScheduledBenchmarkPhaseWindow,
        val result: ReferenceSeriesResult
    )

    private data class ScheduledBenchmarkPhaseLoad(
        val window: ScheduledBenchmarkPhaseWindow,
        val prices: TreeMap<LocalDate, BigDecimal>,
        val fromCache: Boolean
    )

    private data class TargetMixBenchmarkLoad(
        val lookup: TreeMap<LocalDate, BigDecimal>,
        val health: BenchmarkSeriesHealth?
    )

    private companion object {
        val MONEY_CONTEXT: MathContext = MathContext.DECIMAL64
        val BASE_INDEX: BigDecimal = BigDecimal("100.0000")
        const val EQUITY_BENCHMARK_OVERLAP_DAYS = 7L
        const val EQUITY_BENCHMARK_OBSERVATION_DAYS = 14L
    }
}

data class PortfolioDailyHistory(
    val from: LocalDate,
    val until: LocalDate,
    val valuationState: ValuationState,
    val instrumentHistoryIssueCount: Int,
    val referenceSeriesIssueCount: Int,
    val benchmarkSeriesIssueCount: Int,
    val benchmarkStatuses: List<BenchmarkSeriesHealth> = emptyList(),
    val missingFxTransactions: Int,
    val unsupportedCorrectionTransactions: Int,
    val points: List<PortfolioDailyHistoryPoint>,
    val scope: PortfolioPerformanceScope = PortfolioPerformanceScope.ALL,
    val scopeInstrumentIds: Set<UUID> = emptySet(),
    val completeDailyEdoPrices: Boolean = true
)

data class PortfolioDailyHistoryPoint(
    val date: LocalDate,
    val totalBookValuePln: BigDecimal,
    val totalCurrentValuePln: BigDecimal,
    val netContributionsPln: BigDecimal,
    val cashBalancePln: BigDecimal,
    val totalCurrentValueUsd: BigDecimal?,
    val netContributionsUsd: BigDecimal?,
    val cashBalanceUsd: BigDecimal?,
    val totalCurrentValueAu: BigDecimal?,
    val netContributionsAu: BigDecimal?,
    val cashBalanceAu: BigDecimal?,
    val equityCurrentValuePln: BigDecimal,
    val bondCurrentValuePln: BigDecimal,
    val cashCurrentValuePln: BigDecimal,
    val equityAllocationPct: BigDecimal,
    val bondAllocationPct: BigDecimal,
    val cashAllocationPct: BigDecimal,
    val portfolioPerformanceIndex: BigDecimal?,
    val portfolioPerformanceIndexUsd: BigDecimal? = null,
    val benchmarkIndicesUsd: Map<String, BigDecimal> = emptyMap(),
    val benchmarkIndices: Map<String, BigDecimal> = emptyMap(),
    val activeHoldingCount: Int,
    val valuedHoldingCount: Int
)
