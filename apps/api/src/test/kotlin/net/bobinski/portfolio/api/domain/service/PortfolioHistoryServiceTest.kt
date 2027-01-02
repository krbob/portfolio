package net.bobinski.portfolio.api.domain.service

import kotlinx.coroutines.runBlocking
import net.bobinski.portfolio.api.domain.model.Account
import net.bobinski.portfolio.api.domain.model.AccountType
import net.bobinski.portfolio.api.domain.model.AssetClass
import net.bobinski.portfolio.api.domain.model.EdoTerms
import net.bobinski.portfolio.api.domain.model.Instrument
import net.bobinski.portfolio.api.domain.model.InstrumentKind
import net.bobinski.portfolio.api.domain.model.PortfolioTarget
import net.bobinski.portfolio.api.domain.model.PortfolioTargetPhase
import net.bobinski.portfolio.api.domain.model.Transaction
import net.bobinski.portfolio.api.domain.model.TransactionType
import net.bobinski.portfolio.api.domain.model.ValuationSource
import net.bobinski.portfolio.api.marketdata.model.HistoricalPricePoint
import net.bobinski.portfolio.api.marketdata.service.EdoLotValuationProvider
import net.bobinski.portfolio.api.marketdata.service.FxRateHistoryProvider
import net.bobinski.portfolio.api.marketdata.service.FxRateHistoryResult
import net.bobinski.portfolio.api.marketdata.service.HistoricalInstrumentValuationProvider
import net.bobinski.portfolio.api.marketdata.service.HistoricalInstrumentValuationResult
import net.bobinski.portfolio.api.marketdata.service.InflationAdjustmentProvider
import net.bobinski.portfolio.api.marketdata.service.InflationAdjustmentResult
import net.bobinski.portfolio.api.marketdata.service.InflationSeriesResult
import net.bobinski.portfolio.api.marketdata.service.InstrumentValuationFailureType
import net.bobinski.portfolio.api.marketdata.service.MonthlyInflationPoint
import net.bobinski.portfolio.api.marketdata.service.ReferenceSeriesProvider
import net.bobinski.portfolio.api.marketdata.service.ReferenceSeriesResult
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryAccountRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryInstrumentRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryPortfolioTargetRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryTransactionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID

class PortfolioHistoryServiceTest {

    @Test
    fun `weekend result includes EDO accrual with the exchange closed and excludes external flows`() = runBlocking {
        val fixture = historyFixture(Clock.fixed(Instant.parse("2026-03-08T12:00:00Z"), ZoneOffset.UTC))
        val friday = LocalDate.parse("2026-03-06")
        val sunday = friday.plusDays(2)
        val etf = etfInstrument()
        val edo = edoInstrument()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction(tradeDate = friday))
        for (instrument in listOf(etf, edo)) {
            fixture.instrumentRepository.save(instrument)
            fixture.transactionRepository.save(buyTransaction(instrument.id, feeAmount = "0", tradeDate = friday))
        }
        fixture.transactionRepository.save(depositTransaction("500", tradeDate = sunday))
        fixture.transactionRepository.save(depositTransaction("200", tradeDate = sunday).copy(type = TransactionType.WITHDRAWAL))
        fixture.historyProvider.values[etf.id] = HistoricalInstrumentValuationResult.Success(
            prices = listOf(pricePoint("2026-03-06", "100"))
        )
        val prices = listOf(pricePoint("2026-03-06", "100"), pricePoint("2026-03-07", "100"), pricePoint("2026-03-08", "100.02"))
        fixture.edoLotValuationProvider.values[friday] = HistoricalInstrumentValuationResult.Success(prices = prices)
        val history = fixture.service.dailyHistory()
        assertEquals(
            CalendarDayResult(sunday.minusDays(1), sunday, CalendarDayStatus.AVAILABLE, BigDecimal("0.20"), BigDecimal("0.010000")),
            history.calendarDayResult()
        )
        fixture.edoLotValuationProvider.values[friday] = HistoricalInstrumentValuationResult.Success(prices = prices.dropLast(1))
        assertEquals(CalendarDayStatus.INCOMPLETE_VALUATION, fixture.service.dailyHistory().calendarDayResult()?.status)
    }

    @Test
    fun `calendar result distinguishes zero from unavailable and never bridges missing dates`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        val history = fixture.service.dailyHistory()
        val today = history.points.last()
        val yesterday = history.points[1]
        assertEquals(BigDecimal("0.00"), history.calendarDayResult()?.amountPln)
        assertEquals(null, history.copy(scope = PortfolioPerformanceScope.BONDS).calendarDayResult())
        val missing = history.copy(points = listOf(history.points.first(), today))
        assertEquals(CalendarDayStatus.INSUFFICIENT_HISTORY, missing.calendarDayResult()?.status)
        val zero = yesterday.copy(totalCurrentValuePln = BigDecimal.ZERO)
        assertEquals(null, history.copy(points = listOf(zero, today)).calendarDayResult()?.percent)
        assertEquals(CalendarDayStatus.MISSING_FX, history.copy(missingFxTransactions = 1).calendarDayResult()?.status)
        assertEquals(CalendarDayStatus.UNSUPPORTED_CORRECTION, history.copy(unsupportedCorrectionTransactions = 1).calendarDayResult()?.status)
        assertEquals(CalendarDayStatus.STALE, history.copy(valuationState = ValuationState.STALE).calendarDayResult()?.status)
        val partial = history.copy(points = listOf(yesterday.copy(activeHoldingCount = 1), today))
        assertEquals(CalendarDayStatus.INCOMPLETE_VALUATION, partial.calendarDayResult()?.status)
        assertEquals(null, partial.calendarDayResult()?.amountPln)
    }

    @Test
    fun `USD index preserves FX precision beyond currency cents`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(
            pricePoint("2026-03-01", "4.1234"), pricePoint("2026-03-02", "4.5678")
        ))
        val last = fixture.service.dailyHistory().points.last()
        assertEquals(100.0 * 4.1234 / 4.5678, requireNotNull(last.portfolioPerformanceIndexUsd).toDouble(), 0.00000001)
    }

    @Test
    fun `USD TWR removes deposits and converts benchmark with each days FX`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction(grossAmount = "1000"))
        fixture.transactionRepository.save(depositTransaction(grossAmount = "1000", tradeDate = LocalDate.parse("2026-03-02")))
        fixture.transactionRepository.save(depositTransaction(grossAmount = "500", tradeDate = LocalDate.parse("2026-03-03"))
            .copy(type = TransactionType.WITHDRAWAL))
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(
            pricePoint("2026-03-01", "4"), pricePoint("2026-03-02", "5"), pricePoint("2026-03-03", "4")
        ))
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(prices = listOf(
            pricePoint("2026-03-01", "100"), pricePoint("2026-03-02", "110"), pricePoint("2026-03-03", "120")
        ))

        val points = fixture.service.dailyHistory().points

        assertEquals(listOf(100.0, 100.0, 100.0), points.map { it.portfolioPerformanceIndex?.toDouble() })
        assertEquals(listOf(100.0, 80.0, 100.0), points.map { it.portfolioPerformanceIndexUsd?.toDouble() })
        assertEquals(listOf(100.0, 88.0, 120.0), points.map { it.benchmarkIndicesUsd["VWRA"]?.toDouble() })
    }

    @Test
    fun `USD TWR never uses future FX or falls back to PLN`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-02", "4")))

        val points = fixture.service.dailyHistory().points

        assertTrue(points.all { it.portfolioPerformanceIndex != null })
        assertTrue(points.all { it.portfolioPerformanceIndexUsd == null })
    }

    @Test
    fun `daily history tracks current value and contributions`() = runBlocking {
        val fixture = historyFixture()
        val account = account()
        val instrument = etfInstrument()
        fixture.accountRepository.save(account)
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(buyTransaction(instrument.id))
        fixture.historyProvider.values[instrument.id] = HistoricalInstrumentValuationResult.Success(
            prices = listOf(
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-03", "110.00")
            )
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "4.00"),
                pricePoint("2026-03-03", "4.10")
            )
        )
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "12000.00"),
                pricePoint("2026-03-03", "12100.00")
            )
        )

        val history = fixture.service.dailyHistory()

        assertEquals(ValuationState.MARK_TO_MARKET, history.valuationState)
        assertEquals(3, history.points.size)
        assertEquals(BigDecimal("2000.00"), history.points[0].totalCurrentValuePln)
        assertEquals(BigDecimal("2045.00"), history.points[1].totalCurrentValuePln)
        assertEquals(BigDecimal("2095.00"), history.points[2].totalCurrentValuePln)
        assertEquals(BigDecimal("2000.00"), history.points[2].netContributionsPln)
        assertEquals(BigDecimal("500"), history.points[2].netContributionsUsd)
        assertEquals(BigDecimal("0.16666667"), history.points[2].netContributionsAu)
        assertEquals(BigDecimal("52.51"), history.points[2].equityAllocationPct)
        assertEquals(1, history.points[2].valuedHoldingCount)
        assertEquals(BigDecimal("510.97560976"), history.points[2].totalCurrentValueUsd)
        assertEquals(BigDecimal("0.1731405"), history.points[2].totalCurrentValueAu)
    }

    @Test
    fun `daily history falls back to book basis when price history is unavailable`() = runBlocking {
        val fixture = historyFixture()
        val account = account()
        val instrument = etfInstrument()
        fixture.accountRepository.save(account)
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(buyTransaction(instrument.id))
        fixture.historyProvider.values[instrument.id] = HistoricalInstrumentValuationResult.Failure(
            type = InstrumentValuationFailureType.UNAVAILABLE,
            reason = "History API unavailable."
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Failure("USD series unavailable.")
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold series unavailable.")

        val history = fixture.service.dailyHistory()

        assertEquals(ValuationState.BOOK_ONLY, history.valuationState)
        assertEquals(1, history.instrumentHistoryIssueCount)
        assertEquals(2, history.referenceSeriesIssueCount)
        assertEquals(BigDecimal("2000.00"), history.points[1].totalCurrentValuePln)
        assertEquals(0, history.points[1].valuedHoldingCount)
        assertEquals(null, history.points[1].totalCurrentValueUsd)
    }

    @Test
    fun `daily history marks stale valuations when latest prices are delayed`() = runBlocking {
        val fixture = historyFixture(clock = Clock.fixed(Instant.parse("2026-03-13T12:00:00Z"), ZoneOffset.UTC))
        val account = account()
        val instrument = etfInstrument()
        fixture.accountRepository.save(account)
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(buyTransaction(instrument.id))
        fixture.historyProvider.values[instrument.id] = HistoricalInstrumentValuationResult.Success(
            prices = listOf(
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-09", "110.00")
            )
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "4.00")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "12000.00")))

        val history = fixture.service.dailyHistory()

        assertEquals(ValuationState.STALE, history.valuationState)
        assertEquals(1, history.points.last().valuedHoldingCount)
        assertEquals(BigDecimal("2095.00"), history.points.last().totalCurrentValuePln)
    }

    @Test
    fun `daily history tolerates long holiday weekends for london-listed series`() = runBlocking {
        val fixture = historyFixture(clock = Clock.fixed(Instant.parse("2026-04-07T20:00:00Z"), ZoneOffset.UTC))
        val account = account()
        val instrument = etfInstrument().copy(symbol = "VWRA.L")
        fixture.accountRepository.save(account)
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(buyTransaction(instrument.id))
        fixture.historyProvider.values[instrument.id] = HistoricalInstrumentValuationResult.Success(
            prices = listOf(
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-04-02", "110.00")
            )
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "4.00")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "12000.00")))

        val history = fixture.service.dailyHistory()

        assertEquals(ValuationState.MARK_TO_MARKET, history.valuationState)
        assertEquals(0, history.instrumentHistoryIssueCount)
        assertEquals(1, history.points.last().valuedHoldingCount)
        assertEquals(BigDecimal("2095.00"), history.points.last().totalCurrentValuePln)
    }

    @Test
    fun `daily history counts cached histories and reference series as degraded`() = runBlocking {
        val fixture = historyFixture()
        val account = account()
        val instrument = etfInstrument()
        fixture.accountRepository.save(account)
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(buyTransaction(instrument.id))
        fixture.historyProvider.values[instrument.id] = HistoricalInstrumentValuationResult.Success(
            prices = listOf(
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-03", "110.00")
            ),
            fromCache = true
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(pricePoint("2026-03-01", "4.00")),
            fromCache = true
        )
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(
            prices = listOf(pricePoint("2026-03-01", "12000.00")),
            fromCache = true
        )

        val history = fixture.service.dailyHistory()

        assertEquals(1, history.instrumentHistoryIssueCount)
        assertEquals(2, history.referenceSeriesIssueCount)
        assertEquals(ValuationState.STALE, history.valuationState)
        assertEquals(BigDecimal("2095.00"), history.points.last().totalCurrentValuePln)
    }

    @Test
    fun `daily history resolves missing fx from historical rates`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(
            depositTransaction(
                grossAmount = "100.00",
                currency = "USD"
            )
        )
        fixture.fxRateProvider.values["USD"] = FxRateHistoryResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "4.00")
            )
        )

        val history = fixture.service.dailyHistory()

        assertEquals(0, history.missingFxTransactions)
        assertEquals(3, history.points.size)
        assertEquals(BigDecimal("400.00"), history.points[0].totalCurrentValuePln)
        assertEquals(BigDecimal("400.00"), history.points[2].netContributionsPln)
    }

    @Test
    fun `daily history keeps foreign position quantities when transaction fx is unavailable`() = runBlocking {
        val fixture = historyFixture()
        val instrument = etfInstrument().copy(name = "VWRA", symbol = "VWRA.L", currency = "USD")
        fixture.accountRepository.save(account())
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction(grossAmount = "2000.00", currency = "USD"))
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = instrument.id,
                quantity = "10",
                grossAmount = "1900.00",
                feeAmount = "5.00",
                currency = "USD"
            )
        )
        fixture.historyProvider.values[instrument.id] = HistoricalInstrumentValuationResult.Success(
            prices = listOf(
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-03", "110.00")
            )
        )

        val history = fixture.service.dailyHistory()

        assertEquals(2, history.missingFxTransactions)
        assertEquals(ValuationState.PARTIALLY_VALUED, history.valuationState)
        assertEquals(1, history.points.last().activeHoldingCount)
        assertEquals(1, history.points.last().valuedHoldingCount)
        assertEquals(BigDecimal("1100.00"), history.points.last().equityCurrentValuePln)
        assertEquals(BigDecimal("1100.00"), history.points.last().totalCurrentValuePln)
    }

    @Test
    fun `daily history exposes portfolio and benchmark indices`() = runBlocking {
        val fixture = historyFixture()
        val instrument = etfInstrument()
        fixture.accountRepository.save(account())
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(buyTransaction(instrument.id))
        fixture.historyProvider.values[instrument.id] = HistoricalInstrumentValuationResult.Success(
            prices = listOf(
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-03", "110.00")
            )
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "4.00")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "12000.00")))
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-02", "110.00"),
                pricePoint("2026-03-03", "121.00")
            )
        )
        fixture.referenceProvider.bond = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-03", "110.25")
            )
        )
        fixture.inflationProvider.resultByMonth = mapOf(
            YearMonth.parse("2026-03") to InflationAdjustmentResult.Success(
                from = YearMonth.parse("2026-03"),
                until = YearMonth.parse("2026-03"),
                multiplier = BigDecimal("1.02")
            )
        )
        fixture.portfolioTargetRepository.replaceSchedule(
            listOf(targetPhase("2026-03-01", equities = "0.80", bonds = "0.20"))
        )

        val history = fixture.service.dailyHistory()
        val lastPoint = history.points.last()

        assertTrue(history.points.first().portfolioPerformanceIndex!!.compareTo(BigDecimal("100")) == 0)
        assertNotNull(lastPoint.benchmarkIndices["VWRA"])
        assertNotNull(lastPoint.benchmarkIndices["INFLATION"])
        assertNotNull(lastPoint.benchmarkIndices["TARGET_MIX"])
        val statusesByKey = history.benchmarkStatuses.associate { it.key to it.status }
        assertEquals(BenchmarkSeriesStatus.HEALTHY, statusesByKey[BenchmarkKey.VWRA.name])
        assertEquals(BenchmarkSeriesStatus.HEALTHY, statusesByKey[BenchmarkKey.INFLATION.name])
        assertEquals(BenchmarkSeriesStatus.HEALTHY, statusesByKey[BenchmarkKey.TARGET_MIX.name])
        assertTrue(lastPoint.benchmarkIndices["VWRA"]!!.compareTo(BigDecimal("121")) == 0)
        assertTrue(lastPoint.benchmarkIndices["TARGET_MIX"]!!.compareTo(BigDecimal("118.81")) == 0)
    }

    @Test
    fun `daily history chain-links scheduled equity benchmarks and reuses the chain in target mix`() = runBlocking {
        val fixture = historyFixture(
            clock = Clock.fixed(Instant.parse("2026-03-05T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.portfolioTargetRepository.replaceSchedule(
            listOf(targetPhase("2026-03-01", equities = "1.00", bonds = "0.00"))
        )
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.VWRA.name, BenchmarkKey.TARGET_MIX.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "OLD.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-04"),
                        symbol = "NEW.EX"
                    )
                )
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["OLD.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-02", "110.00"),
                pricePoint("2026-03-03", "121.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["NEW.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-03", "200.00"),
                pricePoint("2026-03-04", "220.00"),
                pricePoint("2026-03-05", "242.00")
            )
        )

        val history = fixture.service.dailyHistory()
        val equityIndex = history.points.map { point -> point.benchmarkIndices[BenchmarkKey.VWRA.name] }
        val targetMixIndex = history.points.map { point -> point.benchmarkIndices[BenchmarkKey.TARGET_MIX.name] }

        assertEquals(
            listOf("100", "110", "121", "133.1", "146.41"),
            equityIndex.map { value -> value?.stripTrailingZeros()?.toPlainString() }
        )
        assertEquals(
            equityIndex.map { value -> value?.stripTrailingZeros() },
            targetMixIndex.map { value -> value?.stripTrailingZeros() }
        )
        assertEquals(setOf("OLD.EX", "NEW.EX"), fixture.referenceProvider.requestedBenchmarkSymbols.toSet())
        assertEquals(
            BenchmarkSeriesStatus.HEALTHY,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }.status
        )
        assertEquals(
            BenchmarkSeriesStatus.HEALTHY,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.TARGET_MIX.name }.status
        )
    }

    @Test
    fun `scheduled equity benchmark isolates repeated-symbol phases to their actual ranges`() = runBlocking {
        val fixture = historyFixture(
            clock = Clock.fixed(Instant.parse("2026-03-15T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.VWRA.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "SAME.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-06"),
                        symbol = "MIDDLE.EX"
                    ),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-11"),
                        symbol = "SAME.EX"
                    )
                )
            )
        )
        val expectedRequests = listOf(
            BenchmarkRequest("SAME.EX", "2026-03-01", "2026-03-05"),
            BenchmarkRequest("MIDDLE.EX", "2026-03-01", "2026-03-10"),
            BenchmarkRequest("SAME.EX", "2026-03-04", "2026-03-15")
        )
        fixture.referenceProvider.benchmarkResultsByRequest[expectedRequests[0]] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-05", "110.00")
            )
        )
        fixture.referenceProvider.benchmarkResultsByRequest[expectedRequests[1]] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-05", "200.00"),
                pricePoint("2026-03-06", "220.00"),
                pricePoint("2026-03-10", "242.00")
            )
        )
        fixture.referenceProvider.benchmarkResultsByRequest[expectedRequests[2]] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-10", "300.00"),
                pricePoint("2026-03-11", "330.00"),
                pricePoint("2026-03-15", "363.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["SAME.EX"] =
            ReferenceSeriesResult.Failure("A later observation is invalid.")

        val history = fixture.service.dailyHistory()

        assertEquals(expectedRequests, fixture.referenceProvider.requestedBenchmarkRequests)
        assertEquals(
            "161.051",
            history.points.last().benchmarkIndices[BenchmarkKey.VWRA.name]
                ?.stripTrailingZeros()
                ?.toPlainString()
        )
        assertEquals(
            BenchmarkSeriesStatus.HEALTHY,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }.status
        )
    }

    @Test
    fun `scheduled equity benchmark is unavailable when replacement lacks previous-day overlap`() = runBlocking {
        val fixture = historyFixture(
            clock = Clock.fixed(Instant.parse("2026-03-05T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.portfolioTargetRepository.replaceSchedule(
            listOf(targetPhase("2026-03-01", equities = "1.00", bonds = "0.00"))
        )
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.VWRA.name, BenchmarkKey.TARGET_MIX.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "OLD.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-04"),
                        symbol = "NEW.EX"
                    )
                )
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["OLD.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-03", "121.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["NEW.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-04", "220.00"),
                pricePoint("2026-03-05", "242.00")
            )
        )

        val history = fixture.service.dailyHistory()

        assertTrue(history.points.all { point -> BenchmarkKey.VWRA.name !in point.benchmarkIndices })
        assertTrue(history.points.all { point -> BenchmarkKey.TARGET_MIX.name !in point.benchmarkIndices })
        assertEquals(
            BenchmarkSeriesStatus.UNAVAILABLE,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }.status
        )
        val equityIssue = history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }.issue.orEmpty()
        assertTrue(equityIssue.contains("NEW.EX"))
        assertTrue(equityIssue.contains("2026-03-04"))
        assertEquals(
            BenchmarkSeriesStatus.UNAVAILABLE,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.TARGET_MIX.name }.status
        )
    }

    @Test
    fun `scheduled equity benchmark is unavailable when replacement has only pre-switch observations`() = runBlocking {
        val fixture = historyFixture(
            clock = Clock.fixed(Instant.parse("2026-03-05T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.VWRA.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "OLD.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-04"),
                        symbol = "NEW.EX"
                    )
                )
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["OLD.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-03", "121.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["NEW.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(pricePoint("2026-03-03", "200.00"))
        )

        val history = fixture.service.dailyHistory()

        assertTrue(history.points.all { point -> BenchmarkKey.VWRA.name !in point.benchmarkIndices })
        val health = history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }
        assertEquals(BenchmarkSeriesStatus.UNAVAILABLE, health.status)
        assertTrue(health.issue.orEmpty().contains("NEW.EX"))
        assertTrue(health.issue.orEmpty().contains("on or after"))
    }

    @Test
    fun `scheduled equity benchmark accepts the first trading observation after a weekend switch`() = runBlocking {
        val fixture = historyFixture(
            clock = Clock.fixed(Instant.parse("2026-03-09T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.VWRA.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "OLD.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-07"),
                        symbol = "NEW.EX"
                    )
                )
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["OLD.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-06", "110.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["NEW.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-06", "200.00"),
                pricePoint("2026-03-09", "220.00")
            )
        )

        val history = fixture.service.dailyHistory()

        assertEquals(
            "121",
            history.points.last().benchmarkIndices[BenchmarkKey.VWRA.name]
                ?.stripTrailingZeros()
                ?.toPlainString()
        )
        assertEquals(
            BenchmarkSeriesStatus.HEALTHY,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }.status
        )
    }

    @Test
    fun `target mix preserves scheduled equity symbol and switch date in its issue`() = runBlocking {
        val fixture = historyFixture(
            clock = Clock.fixed(Instant.parse("2026-03-05T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.portfolioTargetRepository.replaceSchedule(
            listOf(targetPhase("2026-03-01", equities = "1.00", bonds = "0.00"))
        )
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.TARGET_MIX.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "OLD.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-04"),
                        symbol = "NEW.EX"
                    )
                )
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["OLD.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(pricePoint("2026-03-01", "100.00"))
        )
        fixture.referenceProvider.benchmarksBySymbol["NEW.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(pricePoint("2026-03-04", "220.00"))
        )

        val history = fixture.service.dailyHistory()

        assertTrue(history.points.all { point -> BenchmarkKey.TARGET_MIX.name !in point.benchmarkIndices })
        assertTrue(history.benchmarkStatuses.none { status -> status.key == BenchmarkKey.VWRA.name })
        val targetMixHealth = history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.TARGET_MIX.name }
        assertEquals(BenchmarkSeriesStatus.UNAVAILABLE, targetMixHealth.status)
        assertTrue(targetMixHealth.issue.orEmpty().contains("NEW.EX"))
        assertTrue(targetMixHealth.issue.orEmpty().contains("2026-03-04"))
    }

    @Test
    fun `scheduled equity benchmark does not rebase onto a later phase when its starting phase is empty`() = runBlocking {
        val fixture = historyFixture(
            clock = Clock.fixed(Instant.parse("2026-03-05T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.VWRA.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "OLD.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-04"),
                        symbol = "NEW.EX"
                    )
                )
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["OLD.EX"] = ReferenceSeriesResult.Success(prices = emptyList())
        fixture.referenceProvider.benchmarksBySymbol["NEW.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-03", "200.00"),
                pricePoint("2026-03-04", "220.00"),
                pricePoint("2026-03-05", "242.00")
            )
        )

        val history = fixture.service.dailyHistory()

        assertTrue(history.points.all { point -> BenchmarkKey.VWRA.name !in point.benchmarkIndices })
        assertEquals(
            BenchmarkSeriesStatus.UNAVAILABLE,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }.status
        )
    }

    @Test
    fun `scheduled equity benchmark and target mix are stale when an active phase comes from cache`() = runBlocking {
        val fixture = historyFixture(
            clock = Clock.fixed(Instant.parse("2026-03-05T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.portfolioTargetRepository.replaceSchedule(
            listOf(targetPhase("2026-03-01", equities = "1.00", bonds = "0.00"))
        )
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.VWRA.name, BenchmarkKey.TARGET_MIX.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "OLD.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-03-04"),
                        symbol = "NEW.EX"
                    )
                )
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["OLD.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-03", "121.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["NEW.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-03", "200.00"),
                pricePoint("2026-03-05", "242.00")
            ),
            fromCache = true
        )

        val history = fixture.service.dailyHistory()

        assertNotNull(history.points.last().benchmarkIndices[BenchmarkKey.VWRA.name])
        assertNotNull(history.points.last().benchmarkIndices[BenchmarkKey.TARGET_MIX.name])
        assertEquals(
            BenchmarkSeriesStatus.STALE,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }.status
        )
        assertEquals(
            BenchmarkSeriesStatus.STALE,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.TARGET_MIX.name }.status
        )
    }

    @Test
    fun `scheduled equity benchmark ignores phases outside the history range`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.VWRA.name),
                pinnedKeys = emptyList(),
                customBenchmarks = emptyList(),
                equityBenchmarkSchedule = listOf(
                    SaveEquityBenchmarkPhaseCommand(effectiveFrom = null, symbol = "PAST.EX"),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-02-01"),
                        symbol = "CURRENT.EX"
                    ),
                    SaveEquityBenchmarkPhaseCommand(
                        effectiveFrom = LocalDate.parse("2026-04-01"),
                        symbol = "FUTURE.EX"
                    )
                )
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["CURRENT.EX"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-03", "121.00")
            )
        )

        val history = fixture.service.dailyHistory()

        assertEquals(listOf("CURRENT.EX"), fixture.referenceProvider.requestedBenchmarkSymbols)
        assertTrue(history.points.last().benchmarkIndices[BenchmarkKey.VWRA.name]!!.compareTo(BigDecimal("121")) == 0)
        assertEquals(
            BenchmarkSeriesStatus.HEALTHY,
            history.benchmarkStatuses.single { status -> status.key == BenchmarkKey.VWRA.name }.status
        )
    }

    @Test
    fun `daily history starts target mix when required benchmark leg becomes available`() = runBlocking {
        val fixture = historyFixture()
        val instrument = etfInstrument()
        fixture.accountRepository.save(account())
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(buyTransaction(instrument.id))
        fixture.historyProvider.values[instrument.id] = HistoricalInstrumentValuationResult.Success(
            prices = listOf(
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-03", "110.00")
            )
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "4.00")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "12000.00")))
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-02", "110.00"),
                pricePoint("2026-03-03", "121.00")
            )
        )
        fixture.referenceProvider.bond = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-03", "110.25")
            )
        )
        fixture.portfolioTargetRepository.replaceSchedule(
            listOf(targetPhase("2026-03-01", equities = "0.80", bonds = "0.20"))
        )

        val history = fixture.service.dailyHistory()

        assertEquals(null, history.points.first().benchmarkIndices["TARGET_MIX"])
        assertTrue(history.points[1].benchmarkIndices["TARGET_MIX"]!!.compareTo(BigDecimal("100")) == 0)
        assertNotNull(history.points.last().benchmarkIndices["TARGET_MIX"])
    }

    @Test
    fun `daily history applies target phases without rewriting earlier benchmark returns`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "4.00")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "12000.00")))
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-02", "110.00"),
                pricePoint("2026-03-03", "121.00")
            )
        )
        fixture.referenceProvider.bond = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-02", "105.00"),
                pricePoint("2026-03-03", "110.25")
            )
        )
        fixture.portfolioTargetRepository.replaceSchedule(
            listOf(
                targetPhase("2026-03-01", equities = "1.00", bonds = "0.00"),
                targetPhase("2026-03-03", equities = "0.00", bonds = "1.00")
            )
        )

        val history = fixture.service.dailyHistory()

        assertTrue(history.points[0].benchmarkIndices[BenchmarkKey.TARGET_MIX.name]!!.compareTo(BigDecimal("100")) == 0)
        assertTrue(history.points[1].benchmarkIndices[BenchmarkKey.TARGET_MIX.name]!!.compareTo(BigDecimal("110")) == 0)
        assertTrue(history.points[2].benchmarkIndices[BenchmarkKey.TARGET_MIX.name]!!.compareTo(BigDecimal("115.5")) == 0)
    }

    @Test
    fun `target mix health ignores a stale component used only before the history range`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(pricePoint("2026-03-01", "4.00"))
        )
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(
            prices = listOf(pricePoint("2026-03-01", "12000.00"))
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-02", "101.00"),
                pricePoint("2026-03-03", "102.00")
            ),
            fromCache = true
        )
        fixture.referenceProvider.bond = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2026-03-01", "100.00"),
                pricePoint("2026-03-02", "101.00"),
                pricePoint("2026-03-03", "102.00")
            )
        )
        fixture.portfolioTargetRepository.replaceSchedule(
            listOf(
                targetPhase("2025-01-01", equities = "1.00", bonds = "0.00"),
                targetPhase("2026-02-01", equities = "0.00", bonds = "1.00")
            )
        )

        val targetMixHealth = fixture.service.dailyHistory().benchmarkStatuses
            .single { status -> status.key == BenchmarkKey.TARGET_MIX.name }

        assertEquals(BenchmarkSeriesStatus.HEALTHY, targetMixHealth.status)
    }

    @Test
    fun `daily history keeps inflation benchmark when latest CPI coverage lags current month`() = runBlocking {
        val fixture = historyFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(
            depositTransaction(tradeDate = LocalDate.parse("2025-12-01"))
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2025-12-01", "4.00")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2025-12-01", "12000.00")))
        fixture.referenceProvider.equity = ReferenceSeriesResult.Failure("Equity benchmark not required.")
        fixture.referenceProvider.bond = ReferenceSeriesResult.Failure("Bond benchmark not required.")
        fixture.inflationProvider.resultByMonth = mapOf(
            YearMonth.parse("2025-12") to InflationAdjustmentResult.Success(
                from = YearMonth.parse("2025-12"),
                until = YearMonth.parse("2026-01"),
                multiplier = BigDecimal("1.02")
            )
        )

        val history = fixture.service.dailyHistory()
        val lastPoint = history.points.last()

        assertNotNull(lastPoint.benchmarkIndices["INFLATION"])
        assertTrue(lastPoint.benchmarkIndices["INFLATION"]!!.compareTo(BigDecimal("100")) > 0)
    }

    @Test
    fun `daily history removes redeemed EDO lots after redemption date`() = runBlocking {
        val fixture = historyFixture()
        val edo = edoInstrument()
        fixture.accountRepository.save(account())
        fixture.instrumentRepository.save(edo)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = edo.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "0.00",
                tradeDate = LocalDate.parse("2026-03-02")
            )
        )
        fixture.transactionRepository.save(
            redeemTransaction(
                instrumentId = edo.id,
                quantity = "10",
                grossAmount = "1080.00",
                taxAmount = "15.20",
                tradeDate = LocalDate.parse("2026-03-03")
            )
        )
        fixture.edoLotValuationProvider.values[LocalDate.parse("2026-03-02")] =
            HistoricalInstrumentValuationResult.Success(
                prices = listOf(
                    pricePoint("2026-03-02", "100.00"),
                    pricePoint("2026-03-03", "108.00")
                )
            )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "4.00")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2026-03-01", "12000.00")))

        val history = fixture.service.dailyHistory()

        assertEquals(BigDecimal("2000.00"), history.points[0].totalCurrentValuePln)
        assertEquals(BigDecimal("2000.00"), history.points[1].totalCurrentValuePln)
        assertEquals(BigDecimal("2064.80"), history.points[2].totalCurrentValuePln)
        assertEquals(0, history.points[2].valuedHoldingCount)
    }

    private fun historyFixture(
        clock: Clock = Clock.fixed(Instant.parse("2026-03-03T12:00:00Z"), ZoneOffset.UTC)
    ): HistoryFixture {
        val accountRepository = InMemoryAccountRepository()
        val instrumentRepository = InMemoryInstrumentRepository()
        val portfolioTargetRepository = InMemoryPortfolioTargetRepository()
        val transactionRepository = InMemoryTransactionRepository()
        val historyProvider = FakeHistoricalInstrumentValuationProvider()
        val edoLotValuationProvider = FakeEdoLotValuationProvider()
        val referenceProvider = FakeReferenceSeriesProvider()
        val fxRateProvider = FakeFxRateHistoryProvider()
        val inflationProvider = FakeInflationAdjustmentProvider()
        val appPreferenceRepository = net.bobinski.portfolio.api.persistence.inmemory.InMemoryAppPreferenceRepository()
        val auditLogService = AuditLogService(
            auditEventRepository = net.bobinski.portfolio.api.persistence.inmemory.InMemoryAuditEventRepository(),
            clock = clock
        )
        val benchmarkSettingsService = PortfolioBenchmarkSettingsService(
            appPreferenceService = AppPreferenceService(
                repository = appPreferenceRepository,
                json = net.bobinski.portfolio.api.config.AppJsonFactory.create(),
                clock = clock
            ),
            auditLogService = auditLogService,
            clock = clock
        )
        val service = PortfolioHistoryService(
            accountRepository = accountRepository,
            instrumentRepository = instrumentRepository,
            portfolioTargetRepository = portfolioTargetRepository,
            transactionRepository = transactionRepository,
            historicalInstrumentValuationProvider = historyProvider,
            edoLotValuationProvider = edoLotValuationProvider,
            referenceSeriesProvider = referenceProvider,
            inflationAdjustmentProvider = inflationProvider,
            transactionFxConversionService = TransactionFxConversionService(fxRateHistoryProvider = fxRateProvider),
            benchmarkSettingsService = benchmarkSettingsService,
            clock = clock
        )
        return HistoryFixture(
            service = service,
            accountRepository = accountRepository,
            instrumentRepository = instrumentRepository,
            portfolioTargetRepository = portfolioTargetRepository,
            transactionRepository = transactionRepository,
            historyProvider = historyProvider,
            edoLotValuationProvider = edoLotValuationProvider,
            referenceProvider = referenceProvider,
            fxRateProvider = fxRateProvider,
            inflationProvider = inflationProvider,
            benchmarkSettingsService = benchmarkSettingsService
        )
    }

    private fun account(): Account = Account(
        id = ACCOUNT_ID,
        name = "Primary",
        institution = "Broker",
        type = AccountType.BROKERAGE,
        baseCurrency = "PLN",
        isActive = true,
        createdAt = CREATED_AT,
        updatedAt = CREATED_AT
    )

    private fun etfInstrument(): Instrument = Instrument(
        id = UUID.fromString("20000000-0000-0000-0000-000000000001"),
        name = "VWCE",
        kind = InstrumentKind.ETF,
        assetClass = AssetClass.EQUITIES,
        symbol = "VWCE.DE",
        currency = "EUR",
        valuationSource = ValuationSource.STOCK_ANALYST,
        isActive = true,
        createdAt = CREATED_AT,
        updatedAt = CREATED_AT
    )

    private fun edoInstrument(): Instrument = Instrument(
        id = UUID.fromString("30000000-0000-0000-0000-000000000001"),
        name = "EDO0336",
        kind = InstrumentKind.BOND_EDO,
        assetClass = AssetClass.BONDS,
        symbol = null,
        currency = "PLN",
        valuationSource = ValuationSource.EDO_CALCULATOR,
        edoTerms = EdoTerms(
            seriesMonth = YearMonth.parse("2026-03"),
            firstPeriodRateBps = 500,
            marginBps = 150
        ),
        isActive = true,
        createdAt = CREATED_AT,
        updatedAt = CREATED_AT
    )

    private fun depositTransaction(
        grossAmount: String = "2000.00",
        currency: String = "PLN",
        fxRateToPln: BigDecimal? = null,
        tradeDate: LocalDate = LocalDate.parse("2026-03-01")
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("history-deposit-$tradeDate-$grossAmount-$currency".toByteArray()),
        accountId = ACCOUNT_ID,
        instrumentId = null,
        type = TransactionType.DEPOSIT,
        tradeDate = tradeDate,
        settlementDate = tradeDate,
        quantity = null,
        unitPrice = null,
        grossAmount = BigDecimal(grossAmount),
        feeAmount = BigDecimal.ZERO,
        taxAmount = BigDecimal.ZERO,
        currency = currency,
        fxRateToPln = fxRateToPln,
        notes = "",
        createdAt = CREATED_AT,
        updatedAt = CREATED_AT
    )

    private fun buyTransaction(
        instrumentId: UUID,
        quantity: String = "10",
        grossAmount: String = "1000.00",
        feeAmount: String = "5.00",
        currency: String = "PLN",
        tradeDate: LocalDate = LocalDate.parse("2026-03-02")
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("history-buy-$instrumentId-$tradeDate".toByteArray()),
        accountId = ACCOUNT_ID,
        instrumentId = instrumentId,
        type = TransactionType.BUY,
        tradeDate = tradeDate,
        settlementDate = tradeDate,
        quantity = BigDecimal(quantity),
        unitPrice = BigDecimal("100.00"),
        grossAmount = BigDecimal(grossAmount),
        feeAmount = BigDecimal(feeAmount),
        taxAmount = BigDecimal.ZERO,
        currency = currency,
        fxRateToPln = null,
        notes = "",
        createdAt = CREATED_AT.plusSeconds(tradeDate.dayOfMonth.toLong()),
        updatedAt = CREATED_AT.plusSeconds(tradeDate.dayOfMonth.toLong())
    )

    private fun redeemTransaction(
        instrumentId: UUID,
        quantity: String,
        grossAmount: String,
        taxAmount: String,
        tradeDate: LocalDate
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("history-redeem-$instrumentId-$tradeDate".toByteArray()),
        accountId = ACCOUNT_ID,
        instrumentId = instrumentId,
        type = TransactionType.REDEEM,
        tradeDate = tradeDate,
        settlementDate = tradeDate,
        quantity = BigDecimal(quantity),
        unitPrice = BigDecimal("108.00"),
        grossAmount = BigDecimal(grossAmount),
        feeAmount = BigDecimal.ZERO,
        taxAmount = BigDecimal(taxAmount),
        currency = "PLN",
        fxRateToPln = null,
        notes = "",
        createdAt = CREATED_AT.plusSeconds(tradeDate.dayOfMonth.toLong()),
        updatedAt = CREATED_AT.plusSeconds(tradeDate.dayOfMonth.toLong())
    )

    private fun pricePoint(date: String, closePricePln: String): HistoricalPricePoint =
        HistoricalPricePoint(
            date = LocalDate.parse(date),
            closePricePln = BigDecimal(closePricePln)
        )

    private fun targetPhase(
        effectiveFrom: String,
        equities: String,
        bonds: String
    ): PortfolioTargetPhase {
        val date = LocalDate.parse(effectiveFrom)
        return PortfolioTargetPhase(
            id = UUID.nameUUIDFromBytes("target-phase-$effectiveFrom".toByteArray()),
            effectiveFrom = date,
            targets = listOf(
                PortfolioTarget(
                    id = UUID.nameUUIDFromBytes("target-equities-$effectiveFrom".toByteArray()),
                    assetClass = AssetClass.EQUITIES,
                    targetWeight = BigDecimal(equities),
                    createdAt = CREATED_AT,
                    updatedAt = CREATED_AT
                ),
                PortfolioTarget(
                    id = UUID.nameUUIDFromBytes("target-bonds-$effectiveFrom".toByteArray()),
                    assetClass = AssetClass.BONDS,
                    targetWeight = BigDecimal(bonds),
                    createdAt = CREATED_AT,
                    updatedAt = CREATED_AT
                )
            ),
            createdAt = CREATED_AT,
            updatedAt = CREATED_AT
        )
    }

    private data class HistoryFixture(
        val service: PortfolioHistoryService,
        val accountRepository: InMemoryAccountRepository,
        val instrumentRepository: InMemoryInstrumentRepository,
        val portfolioTargetRepository: InMemoryPortfolioTargetRepository,
        val transactionRepository: InMemoryTransactionRepository,
        val historyProvider: FakeHistoricalInstrumentValuationProvider,
        val edoLotValuationProvider: FakeEdoLotValuationProvider,
        val referenceProvider: FakeReferenceSeriesProvider,
        val fxRateProvider: FakeFxRateHistoryProvider,
        val inflationProvider: FakeInflationAdjustmentProvider,
        val benchmarkSettingsService: PortfolioBenchmarkSettingsService
    )

    private data class BenchmarkRequest(
        val symbol: String,
        val from: LocalDate,
        val to: LocalDate
    ) {
        constructor(symbol: String, from: String, to: String) : this(
            symbol = symbol,
            from = LocalDate.parse(from),
            to = LocalDate.parse(to)
        )
    }

    private class FakeHistoricalInstrumentValuationProvider : HistoricalInstrumentValuationProvider {
        val values: MutableMap<UUID, HistoricalInstrumentValuationResult> = linkedMapOf()

        override suspend fun dailyPriceSeries(
            instrument: Instrument,
            from: LocalDate,
            to: LocalDate
        ): HistoricalInstrumentValuationResult = values[instrument.id]
            ?: HistoricalInstrumentValuationResult.Failure(
                type = InstrumentValuationFailureType.UNAVAILABLE,
                reason = "No fake history for ${instrument.name}."
            )
    }

    private class FakeEdoLotValuationProvider : EdoLotValuationProvider {
        val values: MutableMap<LocalDate, HistoricalInstrumentValuationResult> = linkedMapOf()

        override suspend fun value(lotTerms: net.bobinski.portfolio.api.domain.model.EdoLotTerms) =
            throw UnsupportedOperationException("Not used in history tests.")

        override suspend fun dailyPriceSeries(
            lotTerms: net.bobinski.portfolio.api.domain.model.EdoLotTerms,
            from: LocalDate,
            to: LocalDate
        ): HistoricalInstrumentValuationResult = values[lotTerms.purchaseDate]
            ?: HistoricalInstrumentValuationResult.Failure(
                type = InstrumentValuationFailureType.UNAVAILABLE,
                reason = "No fake EDO lot history for ${lotTerms.purchaseDate}."
            )
    }

    private class FakeReferenceSeriesProvider : ReferenceSeriesProvider {
        var usd: ReferenceSeriesResult = ReferenceSeriesResult.Failure("USD not set.")
        var gold: ReferenceSeriesResult = ReferenceSeriesResult.Failure("Gold not set.")
        var equity: ReferenceSeriesResult = ReferenceSeriesResult.Failure("Equity benchmark not set.")
        var bond: ReferenceSeriesResult = ReferenceSeriesResult.Failure("Bond benchmark not set.")
        val benchmarksBySymbol: MutableMap<String, ReferenceSeriesResult> = linkedMapOf()
        val benchmarkResultsByRequest: MutableMap<BenchmarkRequest, ReferenceSeriesResult> = linkedMapOf()
        val requestedBenchmarkSymbols: MutableList<String> = mutableListOf()
        val requestedBenchmarkRequests: MutableList<BenchmarkRequest> = mutableListOf()

        override suspend fun usdPln(from: LocalDate, to: LocalDate): ReferenceSeriesResult = usd

        override suspend fun goldPln(from: LocalDate, to: LocalDate): ReferenceSeriesResult = gold

        override suspend fun equityBenchmarkPln(from: LocalDate, to: LocalDate): ReferenceSeriesResult = equity

        override suspend fun bondBenchmarkPln(from: LocalDate, to: LocalDate): ReferenceSeriesResult = bond

        override suspend fun benchmarkPln(symbol: String, from: LocalDate, to: LocalDate): ReferenceSeriesResult {
            val request = BenchmarkRequest(symbol = symbol, from = from, to = to)
            requestedBenchmarkSymbols += symbol
            requestedBenchmarkRequests += request
            return benchmarkResultsByRequest[request]
                ?: benchmarksBySymbol[symbol]
                ?: if (symbol == "VWRA.L") equity else ReferenceSeriesResult.Failure("No fake benchmark for $symbol.")
        }
    }

    private class FakeFxRateHistoryProvider : FxRateHistoryProvider {
        val values: MutableMap<String, FxRateHistoryResult> = linkedMapOf()

        override suspend fun dailyRateToPln(
            currency: String,
            from: LocalDate,
            to: LocalDate
        ): FxRateHistoryResult = values[currency]
            ?: FxRateHistoryResult.Failure("No fake FX history for $currency.")
    }

    private class FakeInflationAdjustmentProvider : InflationAdjustmentProvider {
        var resultByMonth: Map<YearMonth, InflationAdjustmentResult> = emptyMap()
        var monthlySeriesByRange: Map<Pair<YearMonth, YearMonth>, InflationSeriesResult> = emptyMap()

        override suspend fun cumulativeSince(from: YearMonth): InflationAdjustmentResult =
            resultByMonth[from] ?: InflationAdjustmentResult.Failure("No fake inflation window for $from.")

        override suspend fun monthlySeries(from: YearMonth, untilExclusive: YearMonth): InflationSeriesResult {
            monthlySeriesByRange[from to untilExclusive]?.let { return it }

            val months = generateSequence(from) { current -> current.plusMonths(1) }
                .takeWhile { month -> month.isBefore(untilExclusive) }
                .toList()
            if (months.isEmpty()) {
                return InflationSeriesResult.Success(from = from, until = untilExclusive, points = emptyList())
            }

            val cumulative = months.associateWith { month ->
                resultByMonth[month] as? InflationAdjustmentResult.Success
                    ?: return InflationSeriesResult.Failure("No fake monthly inflation for $month.")
            }

            val points = months.mapIndexed { index, month ->
                val current = cumulative.getValue(month)
                val multiplier = if (index == months.lastIndex) {
                    current.multiplier
                } else {
                    val next = cumulative.getValue(months[index + 1])
                    current.multiplier.divide(next.multiplier, 12, java.math.RoundingMode.HALF_UP)
                }
                MonthlyInflationPoint(month = month, multiplier = multiplier)
            }

            return InflationSeriesResult.Success(
                from = from,
                until = untilExclusive,
                points = points
            )
        }
    }

    private companion object {
        val ACCOUNT_ID: UUID = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val CREATED_AT: Instant = Instant.parse("2026-03-01T12:00:00Z")
    }
}
