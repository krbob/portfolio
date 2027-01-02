package net.bobinski.portfolio.api.domain.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import net.bobinski.portfolio.api.domain.model.Account
import net.bobinski.portfolio.api.domain.model.AssetClass
import net.bobinski.portfolio.api.domain.model.Instrument
import net.bobinski.portfolio.api.domain.model.InstrumentKind
import net.bobinski.portfolio.api.domain.model.ValuationSource
import net.bobinski.portfolio.api.domain.model.EdoTerms
import net.bobinski.portfolio.api.domain.model.AccountType
import net.bobinski.portfolio.api.domain.model.Transaction
import net.bobinski.portfolio.api.domain.model.TransactionType
import net.bobinski.portfolio.api.marketdata.service.FxRateHistoryProvider
import net.bobinski.portfolio.api.marketdata.service.FxRateHistoryResult
import net.bobinski.portfolio.api.marketdata.service.HistoricalInstrumentValuationProvider
import net.bobinski.portfolio.api.marketdata.service.HistoricalInstrumentValuationResult
import net.bobinski.portfolio.api.marketdata.service.InflationAdjustmentProvider
import net.bobinski.portfolio.api.marketdata.service.InflationAdjustmentResult
import net.bobinski.portfolio.api.marketdata.service.InflationSeriesResult
import net.bobinski.portfolio.api.marketdata.service.MonthlyInflationPoint
import net.bobinski.portfolio.api.marketdata.service.ReferenceSeriesProvider
import net.bobinski.portfolio.api.marketdata.service.ReferenceSeriesResult
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryAccountRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryAppPreferenceRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryInstrumentRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryOperationalStateRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryPortfolioTargetRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryTransactionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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
import java.util.concurrent.atomic.AtomicInteger

class PortfolioReturnsServiceTest {

    @Test
    fun `January first counts one day and includes its flows and benchmark movement`() = runBlocking {
        val fixture = returnsFixture(Clock.fixed(Instant.parse("2027-01-01T12:00:00Z"), ZoneOffset.UTC))
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction("2026-12-30"))
        fixture.transactionRepository.save(depositTransaction("2027-01-01", "500").copy(id = UUID.randomUUID()))
        fixture.transactionRepository.save(interestTransaction("2027-01-01", "1"))
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(listOf(pricePoint("2026-12-30", "4")))
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(listOf(
            pricePoint("2026-12-30", "100"), pricePoint("2027-01-01", "100.10")
        ))

        val periods = fixture.service.returns().periods
        val ytd = periods.first { it.key == ReturnPeriodKey.YTD }
        assertEquals(LocalDate.parse("2026-12-31"), ytd.from)
        assertEquals(1L, ytd.dayCount)
        assertFalse(ytd.clippedToInception)
        for (metric in listOf(ytd.nominalPln, ytd.nominalUsd)) {
            assertEquals(BigDecimal("0.001"), metric?.moneyWeightedReturn)
            assertEquals(BigDecimal("0.001"), metric?.timeWeightedReturn)
        }
        assertEquals(BigDecimal("0.001"), ytd.benchmarks.first { it.key == "VWRA" }.nominalPln?.timeWeightedReturn)
        assertBigDecimalValue("500", requireNotNull(ytd.breakdown).netExternalFlowsPln)
        assertNull(ytd.realPln)
        assertNull(ytd.realUsd)
        assertNull(ytd.usdInflationMissingMonth)
        val max = periods.first { it.key == ReturnPeriodKey.MAX }
        assertEquals(max.from, max.requestedFrom)
        assertFalse(max.clippedToInception)
        assertTrue(periods.first { it.key == ReturnPeriodKey.ONE_YEAR }.clippedToInception)
    }

    @Test
    fun `real YTD includes January first with January CPI even when history begins on December 31`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction("2025-12-31"))
        fixture.transactionRepository.save(interestTransaction("2026-01-01", "20"))
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(listOf(pricePoint("2025-12-31", "4")))
        val jan = YearMonth.parse("2026-01")
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(jan, jan.plusMonths(2), BigDecimal("1.02"))
        fixture.usdInflationProvider.monthlySeries = fixedMonthlySeries(jan, jan.plusMonths(1), BigDecimal("1.02"))

        val ytd = fixture.service.returns().periods.first { it.key == ReturnPeriodKey.YTD }
        assertBigDecimalValue("1000", requireNotNull(ytd.breakdown).openingValuePln)
        assertBigDecimalValue("0", requireNotNull(ytd.breakdown).netExternalFlowsPln)
        assertEquals(jan, ytd.inflation?.from)
        assertEquals(jan, ytd.usdInflation?.from)
        assertEquals(jan.plusMonths(2), ytd.inflation?.until)
        assertEquals(jan.plusMonths(1), ytd.usdInflation?.until)
        assertEquals(BigDecimal("0.02"), ytd.nominalPln?.moneyWeightedReturn)
        assertEquals(BigDecimal.ZERO, ytd.realPln?.timeWeightedReturn)
        assertEquals(BigDecimal.ZERO, ytd.realUsd?.moneyWeightedReturn)
    }

    @Test
    fun `a newly opened portfolio has no same day rate`() = runBlocking {
        val fixture = returnsFixture(Clock.fixed(Instant.parse("2027-01-01T12:00:00Z"), ZoneOffset.UTC))
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction("2027-01-01"))

        val ytd = fixture.service.returns().periods.first { it.key == ReturnPeriodKey.YTD }
        assertTrue(ytd.clippedToInception)
        assertEquals(0L, ytd.dayCount)
        assertNull(ytd.nominalPln)
        assertBigDecimalValue("1000", requireNotNull(ytd.breakdown).netExternalFlowsPln)
    }

    @Test
    fun `postponing an older tax invalidates both memoized history and returns`() = runBlocking {
        val fixture = returnsFixture(coalesceComputations = true)
        fixture.accountRepository.save(account().copy(updatedAt = Instant.parse("2026-02-28T10:00:00Z")))
        fixture.transactionRepository.save(depositTransaction())
        val tax = taxTransaction("2026-02-27", "25")
        fixture.transactionRepository.save(tax)

        suspend fun taxes() = requireNotNull(fixture.service.returns().periods.last().breakdown).taxesPln
        suspend fun cash() = fixture.historyService.dailyHistory().points.last().cashBalancePln
        assertBigDecimalValue("-25", taxes())
        assertBigDecimalValue("975", cash())

        val tomorrow = LocalDate.parse("2026-03-02")
        fixture.transactionRepository.save(tax.copy(
            tradeDate = tomorrow, settlementDate = tomorrow, updatedAt = Instant.parse("2026-03-01T10:00:00Z")
        ))
        assertBigDecimalValue("0", taxes())
        assertBigDecimalValue("1000", cash())
    }

    @Test
    fun `a ledger of scheduled trades has no history or returns in any scope`() = runBlocking {
        val fixture = returnsFixture(coalesceComputations = true)
        fixture.accountRepository.save(account())
        val etf = scopeInstrument("ETF", AssetClass.EQUITIES)
        fixture.instrumentRepository.save(etf)
        fixture.transactionRepository.save(trade(etf, "2026-03-03", "100"))

        for (scope in PortfolioPerformanceScope.entries) {
            val history = fixture.historyService.dailyHistory(scope = scope)
            assertEquals(LocalDate.parse("2026-03-01"), history.from)
            assertEquals(history.from, history.until)
            assertTrue(history.points.isEmpty())
            assertTrue(fixture.service.returns(scope).periods.isEmpty())
        }
        assertEquals(0, fixture.referenceProvider.goldInvocationCount)
    }

    @Test
    fun `asset class returns include linked costs and income and classify ETFs and EDO by asset class`() = runBlocking {
        val fixture = returnsFixture(coalesceComputations = true)
        fixture.accountRepository.save(account())
        val equities = scopeInstrument("equity", AssetClass.EQUITIES)
        val bondEtf = scopeInstrument("bond-etf", AssetClass.BONDS)
        val edo = scopeInstrument("edo", AssetClass.BONDS, InstrumentKind.BOND_EDO)
        listOf(equities, bondEtf, edo).forEach { fixture.instrumentRepository.save(it) }
        fixture.historyProvider.prices[equities.id] = listOf(pricePoint("2025-03-01", "100"), pricePoint("2026-03-01", "120"))
        fixture.historyProvider.prices[bondEtf.id] = listOf(pricePoint("2025-03-01", "100"), pricePoint("2026-03-01", "105"))
        fixture.edoProvider.prices = listOf(pricePoint("2025-03-01", "100"), pricePoint("2026-03-01", "106"))
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2025-03-01", "4")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2025-03-01", "10000")))
        val transactions = listOf(
            depositTransaction(),
            trade(equities, "2025-03-01", "100", fee = "10"),
            trade(bondEtf, "2025-03-01", "100"),
            trade(edo, "2025-03-01", "100"),
            interestTransaction(amount = "10").copy(instrumentId = equities.id, id = UUID.randomUUID()),
            feeTransaction(amount = "2").copy(instrumentId = equities.id, id = UUID.randomUUID()),
            taxTransaction(amount = "3").copy(instrumentId = equities.id, id = UUID.randomUUID()),
            interestTransaction(amount = "100"),
            feeTransaction(amount = "50")
        )
        transactions.forEach { fixture.transactionRepository.save(it) }
        val equityHistory = fixture.historyService.dailyHistory(scope = PortfolioPerformanceScope.EQUITIES)
        val bondHistory = fixture.historyService.dailyHistory(scope = PortfolioPerformanceScope.BONDS)
        val allHistory = fixture.historyService.dailyHistory()
        assertEquals(LocalDate.parse("2025-02-28"), equityHistory.from)
        assertEquals(100.0, requireNotNull(equityHistory.points.first().portfolioPerformanceIndex).toDouble())
        assertEquals(100.0, requireNotNull(equityHistory.points.first().portfolioPerformanceIndexUsd).toDouble())
        assertEquals(100.0 * 125.0 / 110.0, requireNotNull(equityHistory.points.last().portfolioPerformanceIndex).toDouble(), 1e-3)
        assertEquals(120.0, equityHistory.points.last().totalCurrentValuePln.toDouble())
        assertEquals(0, equityHistory.points.last().cashBalancePln.signum())
        assertEquals(105.0, equityHistory.points.last().netContributionsPln.toDouble())
        assertEquals(211.0, bondHistory.points.last().totalCurrentValuePln.toDouble())
        assertEquals(1076.0, allHistory.points.last().totalCurrentValuePln.toDouble())

        val equity = fixture.service.returns(PortfolioPerformanceScope.EQUITIES).periods.first { it.key == ReturnPeriodKey.MAX }
        val bonds = fixture.service.returns(PortfolioPerformanceScope.BONDS).periods.first { it.key == ReturnPeriodKey.MAX }
        val all = fixture.service.returns().periods.first { it.key == ReturnPeriodKey.MAX }
        assertEquals(125.0 / 110.0 - 1, requireNotNull(equity.nominalPln?.timeWeightedReturn).toDouble(), 1e-8)
        assertEquals(125.0 / 110.0 - 1, requireNotNull(equity.nominalPln?.moneyWeightedReturn).toDouble(), 1e-8)
        assertEquals(0.055, requireNotNull(bonds.nominalPln?.timeWeightedReturn).toDouble(), 1e-8)
        assertEquals(0.055, requireNotNull(bonds.nominalPln?.moneyWeightedReturn).toDouble(), 1e-8)
        assertEquals(0.076, requireNotNull(all.nominalPln?.moneyWeightedReturn).toDouble(), 1e-8)
        val breakdown = requireNotNull(equity.breakdown)
        assertEquals(15.0, breakdown.netInvestmentResultPln.toDouble())
        assertEquals(-12.0, breakdown.feesPln.toDouble())
        assertEquals(-3.0, breakdown.taxesPln.toDouble())
        assertEquals(10.0, breakdown.interestAndCouponsPln.toDouble())
        assertEquals(20.0, breakdown.marketAndFxPln.toDouble())
        assertEquals(transactions.toSet(), fixture.transactionRepository.list().toSet())
    }

    @Test
    fun `scoped TWR links a full exit and reentry and ignores FX changes while no assets are held`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        val instrument = scopeInstrument("equity", AssetClass.EQUITIES)
        fixture.instrumentRepository.save(instrument)
        fixture.historyProvider.prices[instrument.id] = listOf(
            pricePoint("2025-03-01", "100"), pricePoint("2025-06-01", "110"),
            pricePoint("2026-02-01", "100"), pricePoint("2026-03-01", "120")
        )
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(
            pricePoint("2025-03-01", "4"), pricePoint("2025-09-01", "5")
        ))
        listOf(
            depositTransaction(),
            trade(instrument, "2025-03-01", "100"),
            trade(instrument, "2025-06-01", "110", type = TransactionType.SELL),
            trade(instrument, "2026-02-01", "100", fee = "10")
        ).forEach { fixture.transactionRepository.save(it) }
        val history = fixture.historyService.dailyHistory(scope = PortfolioPerformanceScope.EQUITIES)
        val emptyPoint = history.points.first { it.date == LocalDate.parse("2025-10-01") }
        assertEquals(0, emptyPoint.totalCurrentValuePln.signum())
        assertEquals(110.0, requireNotNull(emptyPoint.portfolioPerformanceIndex).toDouble(), 1e-4)
        assertEquals(110.0, requireNotNull(emptyPoint.portfolioPerformanceIndexUsd).toDouble(), 1e-4)
        assertEquals(120.0, requireNotNull(history.points.last().portfolioPerformanceIndex).toDouble(), 1e-3)
        assertEquals(120.0, requireNotNull(history.points.last().portfolioPerformanceIndexUsd).toDouble(), 1e-3)
        val returns = fixture.service.returns(history)
        val max = returns.periods.first { it.key == ReturnPeriodKey.MAX }
        val ytd = returns.periods.first { it.key == ReturnPeriodKey.YTD }
        assertEquals(0.2, requireNotNull(max.nominalPln?.timeWeightedReturn).toDouble(), 1e-8)
        assertEquals(0.2, requireNotNull(max.nominalUsd?.timeWeightedReturn).toDouble(), 1e-8)
        assertEquals(120.0 / 110.0 - 1, requireNotNull(ytd.nominalPln?.timeWeightedReturn).toDouble(), 1e-8)
    }

    @Test
    fun `an empty asset class has no returns and missing FX in another class does not poison it`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        assertTrue(fixture.historyService.dailyHistory(scope = PortfolioPerformanceScope.BONDS).points.isEmpty())
        assertTrue(fixture.service.returns(PortfolioPerformanceScope.BONDS).periods.isEmpty())
        val equities = scopeInstrument("equity", AssetClass.EQUITIES)
        val bonds = scopeInstrument("bonds", AssetClass.BONDS)
        listOf(equities, bonds).forEach { fixture.instrumentRepository.save(it) }
        listOf(equities, bonds).forEach { fixture.historyProvider.prices[it.id] = listOf(pricePoint("2025-03-01", "100")) }
        fixture.transactionRepository.save(trade(equities, "2025-03-01", "25").copy(currency = "EUR"))
        fixture.transactionRepository.save(trade(bonds, "2025-03-01", "100"))
        val incomplete = fixture.historyService.dailyHistory(scope = PortfolioPerformanceScope.EQUITIES)
        assertEquals(1, incomplete.missingFxTransactions)
        assertTrue(incomplete.points.all { it.portfolioPerformanceIndex == null })
        assertTrue(fixture.service.returns(incomplete).periods.all { it.nominalPln == null && it.nominalUsd == null })
        val history = fixture.historyService.dailyHistory(scope = PortfolioPerformanceScope.BONDS)
        assertEquals(0, history.missingFxTransactions)
        assertEquals(ValuationState.STALE, history.valuationState)
        assertEquals(0.0, requireNotNull(fixture.service.returns(history).periods.last().nominalPln?.moneyWeightedReturn).toDouble(), 1e-8)
    }

    @Test
    fun `scoped returns withhold book value substitutions until daily holding coverage is complete`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        val instrument = scopeInstrument("late-history", AssetClass.EQUITIES)
        fixture.instrumentRepository.save(instrument)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(trade(instrument, "2025-03-01", "100"))
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2025-02-28", "4")))
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2025-02-28", "10000")))
        fixture.historyProvider.prices[instrument.id] = listOf(
            pricePoint("2025-03-03", "100"), pricePoint("2026-03-01", "110")
        )

        val incomplete = fixture.historyService.dailyHistory(scope = PortfolioPerformanceScope.EQUITIES)
        assertTrue(incomplete.points.any { it.activeHoldingCount > it.valuedHoldingCount })
        assertEquals(ValuationState.PARTIALLY_VALUED, incomplete.valuationState)
        assertTrue(incomplete.points.all { it.portfolioPerformanceIndex == null && it.portfolioPerformanceIndexUsd == null })
        val returns = fixture.service.returns(incomplete)
        assertTrue(returns.periods.all { it.nominalPln == null && it.nominalUsd == null && it.realPln == null && it.realUsd == null })
        assertTrue(returns.drawdowns.observations.isEmpty())

        fixture.historyProvider.prices[instrument.id] = listOf(pricePoint("2025-03-01", "100")) + fixture.historyProvider.prices.getValue(instrument.id)
        val complete = fixture.historyService.dailyHistory(scope = PortfolioPerformanceScope.EQUITIES)
        assertEquals(ValuationState.MARK_TO_MARKET, complete.valuationState)
        assertTrue(complete.points.all { it.portfolioPerformanceIndex != null && it.portfolioPerformanceIndexUsd != null })
        assertEquals(0.1, requireNotNull(fixture.service.returns(complete).periods.last().nominalPln?.timeWeightedReturn).toDouble(), 1e-8)
    }

    private fun scopeInstrument(name: String, assetClass: AssetClass, kind: InstrumentKind = InstrumentKind.ETF): Instrument = Instrument(
        id = UUID.nameUUIDFromBytes(name.toByteArray()), name = name, kind = kind, assetClass = assetClass,
        symbol = if (kind == InstrumentKind.BOND_EDO) null else name, currency = "PLN",
        valuationSource = if (kind == InstrumentKind.BOND_EDO) ValuationSource.EDO_CALCULATOR else ValuationSource.STOCK_ANALYST,
        edoTerms = if (kind == InstrumentKind.BOND_EDO) EdoTerms(YearMonth.parse("2025-03"), 600, 200) else null,
        isActive = true, createdAt = CREATED_AT, updatedAt = CREATED_AT
    )

    private fun trade(instrument: Instrument, date: String, gross: String, fee: String = "0", type: TransactionType = TransactionType.BUY): Transaction =
        depositTransaction(date, gross).copy(
            id = UUID.randomUUID(), instrumentId = instrument.id, type = type,
            quantity = BigDecimal.ONE, unitPrice = BigDecimal(gross), feeAmount = BigDecimal(fee)
        )

    @Test
    fun `real USD uses US CPI and its own publication window including stale provenance`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(pricePoint("2025-03-01", "4")))
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            YearMonth.parse("2025-03"), YearMonth.parse("2026-03"), BigDecimal("1.05")
        )
        fixture.usdInflationProvider.between = InflationAdjustmentResult.Success(
            YearMonth.parse("2025-03"), YearMonth.parse("2026-02"), BigDecimal("1.02"), fromCache = true
        )

        val result = fixture.service.returns().periods.first { it.key == ReturnPeriodKey.MAX }

        assertEquals(1.0 / 1.02 - 1.0, requireNotNull(result.realUsd?.timeWeightedReturn).toDouble(), 0.000001)
        assertEquals(1.0 / 1.02 - 1.0, requireNotNull(result.realUsd?.moneyWeightedReturn).toDouble(), 0.000001)
        assertEquals(1.0 / 1.05 - 1.0, requireNotNull(result.realPln?.timeWeightedReturn).toDouble(), 0.000001)
        assertEquals(YearMonth.parse("2026-02"), result.usdInflation?.until)
        assertEquals(YearMonth.parse("2026-03"), result.inflation?.until)
        assertTrue(result.usdInflationFromCache)
        assertNull(result.usdInflationMissingMonth)
        fixture.usdInflationProvider.between = InflationAdjustmentResult.Failure(
            "US CPI boundary missing", missingMonth = YearMonth.parse("2025-02")
        )
        val unavailable = fixture.service.returns().periods.first { it.key == ReturnPeriodKey.MAX }
        assertNull(unavailable.realUsd)
        assertNull(unavailable.usdInflation)
        assertEquals(YearMonth.parse("2025-02"), unavailable.usdInflationMissingMonth)
        assertNotNull(unavailable.nominalUsd)
        assertNotNull(unavailable.realPln)
        fixture.usdInflationProvider.between = InflationAdjustmentResult.Failure("US CPI request failed")
        val outage = fixture.service.returns().periods.first { it.key == ReturnPeriodKey.MAX }
        assertNull(outage.realUsd)
        assertNull(outage.usdInflationMissingMonth)
    }

    @Test
    fun `USD TWR uses valuation FX for native USD deposits with a recorded execution rate`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction(amount = "250").copy(
            currency = "USD", fxRateToPln = BigDecimal("4.4")
        ))
        fixture.transactionRepository.save(interestTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = listOf(
            pricePoint("2025-03-01", "4"), pricePoint("2026-03-01", "5")
        ))

        val result = fixture.service.returns().periods.first { it.key == ReturnPeriodKey.MAX }

        assertEquals(240.0 / 275.0 - 1.0, requireNotNull(result.nominalUsd?.timeWeightedReturn).toDouble(), 0.000001)
    }

    @Test
    fun `parallel history and returns reuse one daily analytics snapshot`() = runBlocking {
        val fixture = returnsFixture(coalesceComputations = true)
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = emptyList())
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = emptyList())
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(prices = emptyList())
        fixture.referenceProvider.bond = ReferenceSeriesResult.Success(prices = emptyList())
        val historyStarted = CompletableDeferred<Unit>()
        val releaseHistory = CompletableDeferred<Unit>()
        fixture.referenceProvider.beforeGold = {
            historyStarted.complete(Unit)
            releaseHistory.await()
        }

        val history = async(Dispatchers.Default) { fixture.historyService.dailyHistory() }
        historyStarted.await()
        val returns = async(Dispatchers.Default) { fixture.service.returns() }
        yield()
        releaseHistory.complete(Unit)

        history.await()
        returns.await()
        assertEquals(1, fixture.referenceProvider.goldInvocationCount)
    }

    @Test
    fun `daily analytics snapshot is reused until canonical revision changes`() = runBlocking {
        val fixture = returnsFixture(coalesceComputations = true)
        val originalAccount = account()
        fixture.accountRepository.save(originalAccount)
        fixture.transactionRepository.save(depositTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(prices = emptyList())
        fixture.referenceProvider.gold = ReferenceSeriesResult.Success(prices = emptyList())
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(prices = emptyList())
        fixture.referenceProvider.bond = ReferenceSeriesResult.Success(prices = emptyList())

        fixture.historyService.dailyHistory()
        fixture.historyService.dailyHistory()
        assertEquals(1, fixture.referenceProvider.goldInvocationCount)

        fixture.accountRepository.save(
            originalAccount.copy(
                name = "Renamed brokerage",
                updatedAt = Instant.parse("2025-03-02T12:00:00Z")
            )
        )
        fixture.historyService.dailyHistory()

        assertEquals(2, fixture.referenceProvider.goldInvocationCount)
    }

    @Test
    fun `returns compute nominal and real mwrr for pln and usd`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(interestTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "4.00"),
                pricePoint("2026-03-01", "4.00")
            )
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "108.00")
            )
        )
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold not required.")
        fixture.inflationProvider.result = InflationAdjustmentResult.Success(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            multiplier = BigDecimal("1.05")
        )
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            firstMultiplier = BigDecimal("1.05")
        )

        val returns = fixture.service.returns()

        val oneYear = returns.periods.first { it.key == ReturnPeriodKey.ONE_YEAR }
        val max = returns.periods.first { it.key == ReturnPeriodKey.MAX }
        val oneYearNominalPln = requireNotNull(oneYear.nominalPln)
        val oneYearNominalUsd = requireNotNull(oneYear.nominalUsd)
        val oneYearRealPln = requireNotNull(oneYear.realPln)
        val oneYearInflation = requireNotNull(oneYear.inflation)
        val vwraBenchmark = oneYear.benchmarks.first { it.key == BenchmarkKey.VWRA.name }
        val vwraBenchmarkNominalPln = requireNotNull(vwraBenchmark.nominalPln)

        assertEquals(LocalDate.parse("2026-03-01"), returns.asOf)
        assertEquals(LocalDate.parse("2025-03-01"), oneYear.from)
        assertEquals(BigDecimal("0.1"), oneYearNominalPln.moneyWeightedReturn)
        assertEquals(BigDecimal("0.1"), oneYearNominalPln.annualizedMoneyWeightedReturn)
        assertEquals(BigDecimal("0.1"), oneYearNominalPln.timeWeightedReturn)
        assertEquals(BigDecimal("0.1"), oneYearNominalPln.annualizedTimeWeightedReturn)
        assertEquals(BigDecimal("0.1"), oneYearNominalUsd.moneyWeightedReturn)
        assertEquals(BigDecimal("0.1"), oneYearNominalUsd.timeWeightedReturn)
        assertNotNull(oneYear.realPln)
        assertEquals(BigDecimal("-0.0476190476"), oneYearRealPln.moneyWeightedReturn)
        assertEquals(BigDecimal("-0.0476190476"), oneYearRealPln.timeWeightedReturn)
        assertEquals(BigDecimal("1.05"), oneYearInflation.multiplier)
        assertEquals(BenchmarkKey.VWRA.name, vwraBenchmark.key)
        assertEquals(BigDecimal("0.08"), vwraBenchmarkNominalPln.timeWeightedReturn)
        assertEquals(BigDecimal("0.1"), max.nominalPln!!.moneyWeightedReturn)

        val rollingOneYear = returns.rollingReturns.first { it.key == RollingReturnWindowKey.ONE_YEAR }
        assertEquals(BigDecimal("0.1"), rollingOneYear.latest?.totalReturn)
        assertEquals(BigDecimal("0.1"), rollingOneYear.best?.totalReturn)
        assertEquals(BigDecimal("0.1"), rollingOneYear.worst?.totalReturn)
    }

    @Test
    fun `returns expose multi-asset benchmark family when series are available`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction(tradeDate = "2024-03-01"))
        fixture.transactionRepository.save(interestTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "4.00"),
                pricePoint("2026-03-01", "4.00")
            )
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Failure("Equity benchmark not required.")
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold not required.")
        fixture.referenceProvider.benchmarksBySymbol["V80A.DE"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "109.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["V60A.DE"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "107.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["V40A.DE"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "105.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["V20A.DE"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "103.00")
            )
        )
        fixture.inflationProvider.result = InflationAdjustmentResult.Success(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            multiplier = BigDecimal("1.02")
        )
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            firstMultiplier = BigDecimal("1.02")
        )

        val returns = fixture.service.returns()
        val oneYear = returns.periods.first { it.key == ReturnPeriodKey.ONE_YEAR }
        val benchmarkKeys = oneYear.benchmarks.map { it.key }.toSet()

        assertEquals(
            setOf(
                BenchmarkKey.VWRA.name,
                BenchmarkKey.V80A.name,
                BenchmarkKey.V60A.name,
                BenchmarkKey.V40A.name,
                BenchmarkKey.V20A.name,
                BenchmarkKey.VAGF.name,
                BenchmarkKey.INFLATION.name
            ),
            benchmarkKeys
        )
    }

    @Test
    fun `returns respect benchmark settings and include custom benchmark`() = runBlocking {
        val fixture = returnsFixture()
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf(BenchmarkKey.V80A.name, "EUROPE_600"),
                pinnedKeys = listOf("EUROPE_600"),
                customBenchmarks = listOf(
                    SaveCustomBenchmarkCommand(
                        key = "EUROPE_600",
                        label = "Europe 600",
                        symbol = "EXSA.DE"
                    )
                )
            )
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction(tradeDate = "2024-03-01"))
        fixture.transactionRepository.save(interestTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "4.00"),
                pricePoint("2026-03-01", "4.00")
            )
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "108.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["V80A.DE"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "109.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["EXSA.DE"] = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "111.00")
            )
        )
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold not required.")
        fixture.inflationProvider.result = InflationAdjustmentResult.Success(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            multiplier = BigDecimal("1.02")
        )
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            firstMultiplier = BigDecimal("1.02")
        )

        val returns = fixture.service.returns()
        val oneYear = returns.periods.first { it.key == ReturnPeriodKey.ONE_YEAR }

        assertEquals(listOf("EUROPE_600", BenchmarkKey.V80A.name), oneYear.benchmarks.map { it.key })
        assertEquals("Europe 600", oneYear.benchmarks.first().label)
        assertTrue(oneYear.benchmarks.first().pinned)
    }

    @Test
    fun `returns keep unavailable configured benchmarks with explicit status`() = runBlocking {
        val fixture = returnsFixture()
        fixture.benchmarkSettingsService.update(
            SavePortfolioBenchmarkSettingsCommand(
                enabledKeys = listOf("EUROPE_600"),
                pinnedKeys = emptyList(),
                customBenchmarks = listOf(
                    SaveCustomBenchmarkCommand(
                        key = "EUROPE_600",
                        label = "Europe 600",
                        symbol = "EXSA.DE"
                    )
                )
            )
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction(tradeDate = "2024-03-01"))
        fixture.transactionRepository.save(interestTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "4.00"),
                pricePoint("2026-03-01", "4.00")
            )
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "100.00"),
                pricePoint("2026-03-01", "108.00")
            )
        )
        fixture.referenceProvider.benchmarksBySymbol["EXSA.DE"] = ReferenceSeriesResult.Failure("Upstream timeout.")
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold not required.")
        fixture.inflationProvider.result = InflationAdjustmentResult.Success(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            multiplier = BigDecimal("1.02")
        )
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            firstMultiplier = BigDecimal("1.02")
        )

        val returns = fixture.service.returns()
        val oneYear = returns.periods.first { it.key == ReturnPeriodKey.ONE_YEAR }
        val customBenchmark = oneYear.benchmarks.first { it.key == "EUROPE_600" }

        assertEquals(BenchmarkSeriesStatus.UNAVAILABLE, customBenchmark.status)
        assertEquals(null, customBenchmark.nominalPln)
    }

    @Test
    fun `real pln aligns to CPI-covered full months only`() = runBlocking {
        val fixture = returnsFixture(
            clock = Clock.fixed(Instant.parse("2026-03-19T12:00:00Z"), ZoneOffset.UTC)
        )
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction(tradeDate = "2024-03-01"))
        fixture.transactionRepository.save(interestTransaction(tradeDate = "2026-03-01"))
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-19", "4.00"),
                pricePoint("2026-03-19", "4.00")
            )
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-19", "100.00"),
                pricePoint("2026-03-19", "110.00")
            )
        )
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold not required.")
        fixture.inflationProvider.result = InflationAdjustmentResult.Success(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            multiplier = BigDecimal("1.05")
        )
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            firstMultiplier = BigDecimal("1.05")
        )

        val returns = fixture.service.returns()
        val oneYear = returns.periods.first { it.key == ReturnPeriodKey.ONE_YEAR }
        val oneYearRealPln = requireNotNull(oneYear.realPln)
        val oneYearInflation = requireNotNull(oneYear.inflation)

        assertEquals(BigDecimal("0.1"), oneYear.nominalPln!!.moneyWeightedReturn)
        assertEquals(BigDecimal("-0.0476190476"), oneYearRealPln.moneyWeightedReturn)
        assertEquals(YearMonth.parse("2025-03"), oneYearInflation.from)
        assertEquals(YearMonth.parse("2026-03"), oneYearInflation.until)
    }

    @Test
    fun `returns expose period breakdown across flows income and costs`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(interestTransaction(amount = "100.00"))
        fixture.transactionRepository.save(feeTransaction())
        fixture.transactionRepository.save(taxTransaction())
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "4.00"),
                pricePoint("2026-03-01", "4.00")
            )
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Failure("Equity benchmark not required.")
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold not required.")
        fixture.inflationProvider.result = InflationAdjustmentResult.Success(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            multiplier = BigDecimal("1.05")
        )
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            firstMultiplier = BigDecimal("1.05")
        )

        val returns = fixture.service.returns()
        val oneYear = returns.periods.first { it.key == ReturnPeriodKey.ONE_YEAR }
        val breakdown = requireNotNull(oneYear.breakdown)

        assertBigDecimalValue("0.00", breakdown.openingValuePln)
        assertBigDecimalValue("1075.00", breakdown.closingValuePln)
        assertBigDecimalValue("1075.00", breakdown.netChangePln)
        assertBigDecimalValue("1000.00", breakdown.netExternalFlowsPln)
        assertBigDecimalValue("100.00", breakdown.interestAndCouponsPln)
        assertBigDecimalValue("-10.00", breakdown.feesPln)
        assertBigDecimalValue("-15.00", breakdown.taxesPln)
        assertBigDecimalValue("0.00", breakdown.marketAndFxPln)
        assertBigDecimalValue("75.00", breakdown.netInvestmentResultPln)
        assertEquals(true, returns.returnInputsComplete)
        assertEquals(0, breakdown.skippedFxTransactionCount)
    }

    @Test
    fun `returns keep breakdown when a period transaction has missing fx`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(interestTransaction(currency = "USD"))
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "4.00"),
                pricePoint("2026-03-01", "4.00")
            )
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Failure("Equity benchmark not required.")
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold not required.")
        fixture.inflationProvider.result = InflationAdjustmentResult.Success(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            multiplier = BigDecimal("1.05")
        )
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            firstMultiplier = BigDecimal("1.05")
        )

        val returns = fixture.service.returns()
        val oneYear = returns.periods.first { it.key == ReturnPeriodKey.ONE_YEAR }
        val breakdown = requireNotNull(oneYear.breakdown)

        assertBigDecimalValue("1000.00", breakdown.netExternalFlowsPln)
        assertBigDecimalValue("0.00", breakdown.interestAndCouponsPln)
        assertEquals(false, returns.returnInputsComplete)
        assertEquals(1, breakdown.skippedFxTransactionCount)
    }

    @Test
    fun `returns expose drawdown summary from performance index`() = runBlocking {
        val fixture = returnsFixture()
        fixture.accountRepository.save(account())
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(feeTransaction(tradeDate = "2025-09-01", amount = "200.00"))
        fixture.transactionRepository.save(interestTransaction(amount = "100.00"))
        fixture.referenceProvider.usd = ReferenceSeriesResult.Success(
            prices = listOf(
                pricePoint("2025-03-01", "4.00"),
                pricePoint("2026-03-01", "4.00")
            )
        )
        fixture.referenceProvider.equity = ReferenceSeriesResult.Failure("Equity benchmark not required.")
        fixture.referenceProvider.gold = ReferenceSeriesResult.Failure("Gold not required.")
        fixture.inflationProvider.result = InflationAdjustmentResult.Success(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            multiplier = BigDecimal("1.05")
        )
        fixture.inflationProvider.monthlySeries = fixedMonthlySeries(
            from = YearMonth.parse("2025-03"),
            until = YearMonth.parse("2026-03"),
            firstMultiplier = BigDecimal("1.05")
        )

        val returns = fixture.service.returns()
        val maxDrawdown = requireNotNull(returns.drawdowns.max)
        val currentDrawdown = requireNotNull(returns.drawdowns.current)
        val episode = returns.drawdowns.episodes.first()

        assertEquals(LocalDate.parse("2025-09-01"), maxDrawdown.date)
        assertEquals(BigDecimal("-0.2"), maxDrawdown.drawdown)
        assertEquals(BigDecimal("-0.1"), currentDrawdown.drawdown)
        assertEquals(BigDecimal("-0.2"), episode.depth)
        assertEquals(DrawdownEpisodeStatus.ONGOING, episode.status)
    }

    private fun assertBigDecimalValue(expected: String, actual: BigDecimal) {
        assertTrue(
            actual.compareTo(BigDecimal(expected)) == 0,
            "Expected <$expected> but was <${actual.toPlainString()}>"
        )
    }

    private fun returnsFixture(
        clock: Clock = Clock.fixed(Instant.parse("2026-03-01T12:00:00Z"), ZoneOffset.UTC),
        coalesceComputations: Boolean = false
    ): ReturnsFixture {
        val accountRepository = InMemoryAccountRepository()
        val instrumentRepository = InMemoryInstrumentRepository()
        val portfolioTargetRepository = InMemoryPortfolioTargetRepository()
        val appPreferenceRepository = InMemoryAppPreferenceRepository()
        val transactionRepository = InMemoryTransactionRepository()
        val referenceProvider = FakeReferenceSeriesProvider()
        val historyProvider = FakeHistoricalInstrumentValuationProvider()
        val edoLotValuationProvider = FakeEdoLotValuationProvider()
        val fxRateProvider = FakeFxRateHistoryProvider()
        val inflationProvider = FakeInflationAdjustmentProvider()
        val usdInflationProvider = FakeInflationAdjustmentProvider()
        val json = net.bobinski.portfolio.api.config.AppJsonFactory.create()
        val auditLogService = AuditLogService(
            auditEventRepository = net.bobinski.portfolio.api.persistence.inmemory.InMemoryAuditEventRepository(),
            clock = clock
        )
        val benchmarkSettingsService = PortfolioBenchmarkSettingsService(
            appPreferenceService = AppPreferenceService(
                repository = appPreferenceRepository,
                json = json,
                clock = clock
            ),
            auditLogService = auditLogService,
            clock = clock
        )
        val computationCoordinator = if (coalesceComputations) ReadModelComputationCoordinator() else null
        val cacheDescriptorService = if (coalesceComputations) {
            PortfolioReadModelCacheDescriptorService(
                accountRepository = accountRepository,
                appPreferenceRepository = appPreferenceRepository,
                operationalStateService = OperationalStateService(
                    repository = InMemoryOperationalStateRepository(),
                    json = json,
                    clock = clock
                ),
                instrumentRepository = instrumentRepository,
                portfolioTargetRepository = portfolioTargetRepository,
                transactionRepository = transactionRepository,
                marketDataCacheFingerprint = "returns-test",
                clock = clock
            )
        } else {
            null
        }
        val historyService = PortfolioHistoryService(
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
            clock = clock,
            cacheDescriptorService = cacheDescriptorService,
            computationCoordinator = computationCoordinator
        )
        val service = PortfolioReturnsService(
            transactionRepository = transactionRepository,
            portfolioHistoryService = historyService,
            transactionFxConversionService = TransactionFxConversionService(fxRateHistoryProvider = fxRateProvider),
            referenceSeriesProvider = referenceProvider,
            inflationAdjustmentProvider = inflationProvider,
            benchmarkSettingsService = benchmarkSettingsService,
            clock = clock,
            cacheDescriptorService = cacheDescriptorService,
            computationCoordinator = computationCoordinator,
            usdInflationAdjustmentProvider = usdInflationProvider
        )

        return ReturnsFixture(
            instrumentRepository = instrumentRepository,
            historyProvider = historyProvider,
            edoProvider = edoLotValuationProvider,
            service = service,
            historyService = historyService,
            accountRepository = accountRepository,
            transactionRepository = transactionRepository,
            referenceProvider = referenceProvider,
            inflationProvider = inflationProvider,
            usdInflationProvider = usdInflationProvider,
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

    private fun depositTransaction(
        tradeDate: String = "2025-03-01",
        amount: String = "1000.00"
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("returns-deposit".toByteArray()),
        accountId = ACCOUNT_ID,
        instrumentId = null,
        type = TransactionType.DEPOSIT,
        tradeDate = LocalDate.parse(tradeDate),
        settlementDate = LocalDate.parse(tradeDate),
        quantity = null,
        unitPrice = null,
        grossAmount = BigDecimal(amount),
        feeAmount = BigDecimal.ZERO,
        taxAmount = BigDecimal.ZERO,
        currency = "PLN",
        fxRateToPln = null,
        notes = "",
        createdAt = CREATED_AT,
        updatedAt = CREATED_AT
    )

    private fun interestTransaction(
        tradeDate: String = "2026-03-01",
        amount: String = "100.00",
        currency: String = "PLN"
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("returns-interest".toByteArray()),
        accountId = ACCOUNT_ID,
        instrumentId = null,
        type = TransactionType.INTEREST,
        tradeDate = LocalDate.parse(tradeDate),
        settlementDate = LocalDate.parse(tradeDate),
        quantity = null,
        unitPrice = null,
        grossAmount = BigDecimal(amount),
        feeAmount = BigDecimal.ZERO,
        taxAmount = BigDecimal.ZERO,
        currency = currency,
        fxRateToPln = null,
        notes = "",
        createdAt = CREATED_AT.plusSeconds(1),
        updatedAt = CREATED_AT.plusSeconds(1)
    )

    private fun feeTransaction(
        tradeDate: String = "2026-03-01",
        amount: String = "10.00"
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("returns-fee".toByteArray()),
        accountId = ACCOUNT_ID,
        instrumentId = null,
        type = TransactionType.FEE,
        tradeDate = LocalDate.parse(tradeDate),
        settlementDate = LocalDate.parse(tradeDate),
        quantity = null,
        unitPrice = null,
        grossAmount = BigDecimal(amount),
        feeAmount = BigDecimal.ZERO,
        taxAmount = BigDecimal.ZERO,
        currency = "PLN",
        fxRateToPln = null,
        notes = "",
        createdAt = CREATED_AT.plusSeconds(2),
        updatedAt = CREATED_AT.plusSeconds(2)
    )

    private fun taxTransaction(
        tradeDate: String = "2026-03-01",
        amount: String = "15.00"
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("returns-tax".toByteArray()),
        accountId = ACCOUNT_ID,
        instrumentId = null,
        type = TransactionType.TAX,
        tradeDate = LocalDate.parse(tradeDate),
        settlementDate = LocalDate.parse(tradeDate),
        quantity = null,
        unitPrice = null,
        grossAmount = BigDecimal(amount),
        feeAmount = BigDecimal.ZERO,
        taxAmount = BigDecimal.ZERO,
        currency = "PLN",
        fxRateToPln = null,
        notes = "",
        createdAt = CREATED_AT.plusSeconds(3),
        updatedAt = CREATED_AT.plusSeconds(3)
    )

    private fun pricePoint(date: String, closePricePln: String) =
        net.bobinski.portfolio.api.marketdata.model.HistoricalPricePoint(
            date = LocalDate.parse(date),
            closePricePln = BigDecimal(closePricePln)
        )

    private data class ReturnsFixture(
        val instrumentRepository: InMemoryInstrumentRepository,
        val historyProvider: FakeHistoricalInstrumentValuationProvider,
        val edoProvider: FakeEdoLotValuationProvider,
        val service: PortfolioReturnsService,
        val historyService: PortfolioHistoryService,
        val accountRepository: InMemoryAccountRepository,
        val transactionRepository: InMemoryTransactionRepository,
        val referenceProvider: FakeReferenceSeriesProvider,
        val inflationProvider: FakeInflationAdjustmentProvider,
        val usdInflationProvider: FakeInflationAdjustmentProvider,
        val benchmarkSettingsService: PortfolioBenchmarkSettingsService
    )

    private class FakeReferenceSeriesProvider : ReferenceSeriesProvider {
        var usd: ReferenceSeriesResult = ReferenceSeriesResult.Failure("USD not set.")
        var gold: ReferenceSeriesResult = ReferenceSeriesResult.Failure("Gold not set.")
        var equity: ReferenceSeriesResult = ReferenceSeriesResult.Failure("Equity benchmark not set.")
        var bond: ReferenceSeriesResult = ReferenceSeriesResult.Failure("Bond benchmark not set.")
        val benchmarksBySymbol: MutableMap<String, ReferenceSeriesResult> = linkedMapOf()
        private val goldInvocations = AtomicInteger()
        val goldInvocationCount: Int
            get() = goldInvocations.get()
        var beforeGold: suspend () -> Unit = {}

        override suspend fun usdPln(from: LocalDate, to: LocalDate): ReferenceSeriesResult = usd

        override suspend fun goldPln(from: LocalDate, to: LocalDate): ReferenceSeriesResult {
            goldInvocations.incrementAndGet()
            beforeGold()
            return gold
        }

        override suspend fun equityBenchmarkPln(from: LocalDate, to: LocalDate): ReferenceSeriesResult = equity

        override suspend fun bondBenchmarkPln(from: LocalDate, to: LocalDate): ReferenceSeriesResult = bond

        override suspend fun benchmarkPln(symbol: String, from: LocalDate, to: LocalDate): ReferenceSeriesResult =
            benchmarksBySymbol[symbol]
                ?: if (symbol == "VWRA.L") equity else ReferenceSeriesResult.Failure("No fake benchmark for $symbol.")
    }

    private class FakeHistoricalInstrumentValuationProvider : HistoricalInstrumentValuationProvider {
        val prices = mutableMapOf<UUID, List<net.bobinski.portfolio.api.marketdata.model.HistoricalPricePoint>>()
        override suspend fun dailyPriceSeries(
            instrument: net.bobinski.portfolio.api.domain.model.Instrument,
            from: LocalDate,
            to: LocalDate
        ): HistoricalInstrumentValuationResult = HistoricalInstrumentValuationResult.Success(prices = prices[instrument.id].orEmpty())
    }

    private class FakeEdoLotValuationProvider : net.bobinski.portfolio.api.marketdata.service.EdoLotValuationProvider {
        var prices = emptyList<net.bobinski.portfolio.api.marketdata.model.HistoricalPricePoint>()
        override suspend fun value(lotTerms: net.bobinski.portfolio.api.domain.model.EdoLotTerms) =
            throw UnsupportedOperationException("Not used in returns tests.")

        override suspend fun dailyPriceSeries(
            lotTerms: net.bobinski.portfolio.api.domain.model.EdoLotTerms,
            from: LocalDate,
            to: LocalDate
        ): HistoricalInstrumentValuationResult = HistoricalInstrumentValuationResult.Success(prices = prices)
    }

    private class FakeFxRateHistoryProvider : FxRateHistoryProvider {
        override suspend fun dailyRateToPln(
            currency: String,
            from: LocalDate,
            to: LocalDate
        ): FxRateHistoryResult = FxRateHistoryResult.Failure("FX not required.")
    }

    private class FakeInflationAdjustmentProvider : InflationAdjustmentProvider {
        var between: InflationAdjustmentResult? = null
        override suspend fun cumulativeBetween(from: YearMonth, untilExclusive: YearMonth): InflationAdjustmentResult =
            between ?: super.cumulativeBetween(from, untilExclusive)

        var result: InflationAdjustmentResult = InflationAdjustmentResult.Failure("Inflation not set.")
        var monthlySeries: InflationSeriesResult = InflationSeriesResult.Failure("Monthly inflation not set.")

        override suspend fun cumulativeSince(from: YearMonth): InflationAdjustmentResult = result

        override suspend fun monthlySeries(from: YearMonth, untilExclusive: YearMonth): InflationSeriesResult = monthlySeries
    }

    private fun fixedMonthlySeries(
        from: YearMonth,
        until: YearMonth,
        firstMultiplier: BigDecimal
    ): InflationSeriesResult.Success {
        val months = generateSequence(from) { current -> current.plusMonths(1) }
            .takeWhile { month -> month.isBefore(until) }
            .toList()
        val points = months.mapIndexed { index, month ->
            MonthlyInflationPoint(
                month = month,
                multiplier = if (index == 0) firstMultiplier else BigDecimal.ONE
            )
        }
        return InflationSeriesResult.Success(
            from = from,
            until = until,
            points = points
        )
    }

    private companion object {
        val ACCOUNT_ID: UUID = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val CREATED_AT: Instant = Instant.parse("2025-03-01T12:00:00Z")
    }
}
