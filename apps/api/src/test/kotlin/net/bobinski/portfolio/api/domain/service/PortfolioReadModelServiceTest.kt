package net.bobinski.portfolio.api.domain.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import net.bobinski.portfolio.api.config.AppJsonFactory
import net.bobinski.portfolio.api.domain.model.Account
import net.bobinski.portfolio.api.domain.model.AccountType
import net.bobinski.portfolio.api.domain.model.AssetClass
import net.bobinski.portfolio.api.domain.model.EdoTerms
import net.bobinski.portfolio.api.domain.model.Instrument
import net.bobinski.portfolio.api.domain.model.InstrumentKind
import net.bobinski.portfolio.api.domain.model.Transaction
import net.bobinski.portfolio.api.domain.model.TransactionType
import net.bobinski.portfolio.api.domain.model.ValuationSource
import net.bobinski.portfolio.api.marketdata.model.HistoricalPricePoint
import net.bobinski.portfolio.api.marketdata.service.CurrentInstrumentValuationProvider
import net.bobinski.portfolio.api.marketdata.service.CurrentValuationContext
import net.bobinski.portfolio.api.marketdata.service.EdoLotValuationProvider
import net.bobinski.portfolio.api.marketdata.service.FxRateHistoryProvider
import net.bobinski.portfolio.api.marketdata.service.FxRateHistoryResult
import net.bobinski.portfolio.api.marketdata.service.HistoricalInstrumentValuationResult
import net.bobinski.portfolio.api.marketdata.service.InstrumentValuation
import net.bobinski.portfolio.api.marketdata.service.InstrumentValuationFailureType
import net.bobinski.portfolio.api.marketdata.service.InstrumentValuationResult
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryAccountRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryAppPreferenceRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryInstrumentRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryOperationalStateRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryPortfolioTargetRepository
import net.bobinski.portfolio.api.persistence.inmemory.InMemoryTransactionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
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

class PortfolioReadModelServiceTest {

    @Test
    fun `EDO draft uses FIFO through its date including scheduled purchases and excluding the edited redemption`() = runBlocking {
        val fixture = portfolioFixture()
        val edo = edoInstrument()
        fixture.accountRepository.save(account())
        fixture.instrumentRepository.save(edo)
        val first = LocalDate.parse("2026-03-20")
        val second = first.plusDays(2)
        val payment = second.plusDays(1)
        val journal = fixture.transactionRepository
        journal.save(buyTransaction(instrumentId = edo.id, quantity = "5", grossAmount = "500", feeAmount = "0", tradeDate = first))
        journal.save(buyTransaction(instrumentId = edo.id, quantity = "3", grossAmount = "300", feeAmount = "0", tradeDate = second))
        val redemption = redeemTransaction(
            instrumentId = edo.id, quantity = "6", grossAmount = "600", taxAmount = "0", tradeDate = payment
        )
        journal.save(redemption)
        suspend fun lots(date: LocalDate, exclude: UUID? = null) =
            fixture.service.edoRedemptionLots(ACCOUNT_ID, date, exclude).map { it.purchaseDate to it.quantity.toInt() }

        assertTrue(fixture.service.holdings().isEmpty())
        assertTrue(lots(first.minusDays(1)).isEmpty())
        assertEquals(listOf(first to 5), lots(first))
        assertEquals(listOf(first to 5, second to 3), lots(payment, redemption.id))
        assertEquals(listOf(second to 2), lots(payment))
        assertTrue(fixture.service.holdings().isEmpty())
    }

    @Test
    fun `editing a redemption previews lots before its own creation time and id on the draft date`() = runBlocking {
        val fixture = portfolioFixture()
        val edo = edoInstrument()
        fixture.accountRepository.save(account())
        fixture.instrumentRepository.save(edo)
        val journal = fixture.transactionRepository
        val first = LocalDate.parse("2026-03-20")
        val second = first.plusDays(1)
        val date = second.plusDays(1)
        journal.save(buyTransaction(instrumentId = edo.id, quantity = "5", grossAmount = "500", feeAmount = "0", tradeDate = first))
        journal.save(buyTransaction(instrumentId = edo.id, quantity = "5", grossAmount = "500", feeAmount = "0", tradeDate = second))
        val earlier = redeemTransaction(
            instrumentId = edo.id, quantity = "5", grossAmount = "500", taxAmount = "0", tradeDate = date
        ).copy(id = UUID(0, 1))
        val later = earlier.copy(id = UUID(0, 2))
        journal.save(later)
        journal.save(earlier)
        suspend fun lots(edited: Transaction, draftDate: LocalDate = date) =
            fixture.service.edoRedemptionLots(ACCOUNT_ID, draftDate, edited.id).map { it.purchaseDate to it.quantity.toInt() }

        assertEquals(listOf(first to 5, second to 5), lots(earlier))
        assertEquals(listOf(second to 5), lots(later))
        assertTrue(fixture.service.edoRedemptionLots(ACCOUNT_ID, date, null).isEmpty())

        journal.delete(later.id)
        val moved = earlier.copy(
            id = UUID(0, 3), tradeDate = date.plusDays(1), settlementDate = date.plusDays(1),
            createdAt = earlier.createdAt.minusSeconds(1)
        )
        journal.save(moved)
        assertEquals(listOf(first to 5, second to 5), lots(moved, date))
        assertEquals(listOf(second to 5), lots(earlier, date.plusDays(1)))
    }

    @Test
    fun `scheduled transactions stay in the journal but do not change balances holdings or FX until trade date`() = runBlocking {
        val today = LocalDate.parse("2026-03-13")
        val tomorrow = today.plusDays(1)
        val fixture = portfolioFixture(coalesceComputations = true)
        fixture.accountRepository.save(account())
        val etf = etfInstrument("VWCE", "VWCE.DE")
        fixture.instrumentRepository.save(etf)
        val funding = depositTransaction(grossAmount = "125", tradeDate = tomorrow)
        val tax = funding.copy(id = UUID.randomUUID(), type = TransactionType.TAX)
        val purchase = buyTransaction(
            instrumentId = etf.id, quantity = "1", grossAmount = "100", feeAmount = "2",
            currency = "EUR", tradeDate = tomorrow
        )
        val journal = fixture.transactionRepository
        journal.save(depositTransaction(tradeDate = today).copy(settlementDate = tomorrow))
        journal.save(funding)
        journal.save(tax)
        journal.save(purchase)
        fixture.fxRateProvider.beforeLoad = { error("Scheduled trades must not load FX") }

        assertEquals(4, journal.list().size)
        val overview = fixture.service.overview()
        assertEquals(BigDecimal("2000.00"), overview.cashBalancePln)
        assertEquals(BigDecimal("2000.00"), overview.totalCurrentValuePln)
        assertEquals(BigDecimal("2000.00"), overview.netContributionsPln)
        assertEquals(0, overview.missingFxTransactions)
        assertTrue(fixture.service.holdings().isEmpty())
        assertEquals(0, fixture.valuationProvider.invocationCount)
        assertEquals(overview.netContributionsPln, fixture.service.accounts().single().netContributionsPln)

        journal.save(funding.copy(tradeDate = today))
        journal.save(tax.copy(tradeDate = today))
        val account = fixture.service.accounts().single()
        assertEquals(BigDecimal("2000.00"), account.cashBalancePln)
        assertEquals(BigDecimal("2125.00"), account.netContributionsPln)
    }

    @Test
    fun `parallel overview and holdings share one prioritized snapshot including transaction fx`() = runBlocking {
        val fixture = portfolioFixture(coalesceComputations = true)
        fixture.accountRepository.save(account())
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        fixture.instrumentRepository.save(vwce)
        fixture.transactionRepository.save(depositTransaction(grossAmount = "500.00", currency = "USD"))
        fixture.fxRateProvider.values["USD"] = FxRateHistoryResult.Success(
            prices = listOf(pricePoint(date = "2026-03-01", closePricePln = "4.00"))
        )
        val fxLoads = AtomicInteger()
        fixture.fxRateProvider.beforeLoad = {
            assertNotNull(currentCoroutineContext()[CurrentValuationContext.Key])
            fxLoads.incrementAndGet()
        }
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = vwce.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "5.00"
            )
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-03-10")
            )
        )
        val valuationStarted = CompletableDeferred<Unit>()
        val releaseValuation = CompletableDeferred<Unit>()
        fixture.valuationProvider.beforeValue = {
            assertNotNull(currentCoroutineContext()[CurrentValuationContext.Key])
            valuationStarted.complete(Unit)
            releaseValuation.await()
        }

        val overview = async(Dispatchers.Default) { fixture.service.overview() }
        valuationStarted.await()
        val holdings = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            fixture.service.holdings()
        }
        releaseValuation.complete(Unit)

        assertEquals(BigDecimal("2195.00"), overview.await().totalCurrentValuePln)
        assertEquals(BigDecimal("1200.00"), holdings.await().single().currentValuePln)
        assertEquals(1, fixture.valuationProvider.invocationCount)
        assertEquals(1, fxLoads.get())
        assertNull(currentCoroutineContext()[CurrentValuationContext.Key])
    }

    @Test
    fun `overview uses current valuations when all holdings are valued`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        fixture.instrumentRepository.save(vwce)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = vwce.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "5.00"
            )
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-03-10")
            )
        )

        val overview = fixture.service.overview()
        val holdings = fixture.service.holdings()

        assertEquals(ValuationState.MARK_TO_MARKET, overview.valuationState)
        assertEquals(BigDecimal("2000.00"), overview.totalBookValuePln)
        assertEquals(BigDecimal("2195.00"), overview.totalCurrentValuePln)
        assertEquals(BigDecimal("1200.00"), overview.investedCurrentValuePln)
        assertEquals(BigDecimal("195.00"), overview.totalUnrealizedGainPln)
        assertEquals(1, overview.valuedHoldingCount)
        assertEquals(0, overview.unvaluedHoldingCount)
        assertEquals(BigDecimal("120.00"), holdings.single().currentPricePln)
        assertEquals(BigDecimal("1200.00"), holdings.single().currentValuePln)
        assertEquals(BigDecimal("195.00"), holdings.single().unrealizedGainPln)
        assertEquals(HoldingValuationStatus.VALUED, holdings.single().valuationStatus)
    }

    @Test
    fun `holdings expose current market price in native currency alongside PLN`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        fixture.instrumentRepository.save(vwce)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = vwce.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "5.00"
            )
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("520.00"),
                pricePerUnitNative = BigDecimal("129.87"),
                valuedAt = LocalDate.parse("2026-03-10")
            )
        )

        val holding = fixture.service.holdings().single()

        assertEquals(BigDecimal("129.87"), holding.currentPriceNative)
        assertEquals(BigDecimal("520.00"), holding.currentPricePln)
        assertEquals(BigDecimal("5200.00"), holding.currentValuePln)
    }

    @Test
    fun `overview falls back to book basis for unvalued holdings`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        val spyl = etfInstrument(name = "SPYL", symbol = "SPYL.DE")
        fixture.instrumentRepository.save(vwce)
        fixture.instrumentRepository.save(spyl)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = vwce.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "5.00"
            )
        )
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = spyl.id,
                quantity = "5",
                grossAmount = "500.00",
                feeAmount = "0.00",
                tradeDate = LocalDate.parse("2026-03-03")
            )
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-03-10")
            )
        )
        fixture.valuationProvider.values[spyl.id] = InstrumentValuationResult.Failure(
            type = InstrumentValuationFailureType.UNAVAILABLE,
            reason = "Quote service unavailable."
        )

        val overview = fixture.service.overview()
        val holdings = fixture.service.holdings().associateBy { it.instrumentName }

        assertEquals(ValuationState.PARTIALLY_VALUED, overview.valuationState)
        assertEquals(BigDecimal("2000.00"), overview.totalBookValuePln)
        assertEquals(BigDecimal("2195.00"), overview.totalCurrentValuePln)
        assertEquals(BigDecimal("1700.00"), overview.investedCurrentValuePln)
        assertEquals(BigDecimal("195.00"), overview.totalUnrealizedGainPln)
        assertEquals(1, overview.valuedHoldingCount)
        assertEquals(1, overview.unvaluedHoldingCount)
        assertEquals(1, overview.valuationIssueCount)
        assertEquals(HoldingValuationStatus.UNAVAILABLE, holdings.getValue("SPYL").valuationStatus)
        assertEquals("Quote service unavailable.", holdings.getValue("SPYL").valuationIssue)
        assertEquals(null, holdings.getValue("SPYL").currentValuePln)
    }

    @Test
    fun `overview marks stale market valuations without falling back to book basis`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        fixture.instrumentRepository.save(vwce)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = vwce.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "5.00"
            )
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-03-09")
            )
        )

        val overview = fixture.service.overview()
        val holding = fixture.service.holdings().single()
        val account = fixture.service.accounts().single()

        assertEquals(ValuationState.STALE, overview.valuationState)
        assertEquals(1, overview.valuedHoldingCount)
        assertEquals(0, overview.unvaluedHoldingCount)
        assertEquals(BigDecimal("2195.00"), overview.totalCurrentValuePln)
        assertEquals(HoldingValuationStatus.STALE, holding.valuationStatus)
        assertEquals("Last market valuation is from 2026-03-09.", holding.valuationIssue)
        assertEquals(ValuationState.STALE, account.valuationState)
    }

    @Test
    fun `overview tolerates long holiday weekends for london-listed quotes`() = runBlocking {
        val fixture = portfolioFixture(clock = Clock.fixed(Instant.parse("2026-04-07T20:00:00Z"), ZoneOffset.UTC))
        fixture.accountRepository.save(account())
        val vwra = etfInstrument(name = "VWRA", symbol = "VWRA.L")
        fixture.instrumentRepository.save(vwra)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = vwra.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "5.00"
            )
        )
        fixture.valuationProvider.values[vwra.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-04-02")
            )
        )

        val overview = fixture.service.overview()
        val holding = fixture.service.holdings().single()

        assertEquals(ValuationState.MARK_TO_MARKET, overview.valuationState)
        assertEquals(HoldingValuationStatus.VALUED, holding.valuationStatus)
        assertEquals(null, holding.valuationIssue)
    }

    @Test
    fun `overview marks cached market valuations as stale with cache-specific issue`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        fixture.instrumentRepository.save(vwce)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = vwce.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "5.00"
            )
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            valuation = InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-03-10")
            ),
            fromCache = true
        )

        val overview = fixture.service.overview()
        val holding = fixture.service.holdings().single()

        assertEquals(ValuationState.STALE, overview.valuationState)
        assertEquals(HoldingValuationStatus.STALE, holding.valuationStatus)
        assertEquals("Using cached market valuation from 2026-03-10.", holding.valuationIssue)
        assertEquals(BigDecimal("2195.00"), overview.totalCurrentValuePln)
    }

    @Test
    fun `overview resolves missing fx from historical rates`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account(baseCurrency = "USD"))
        fixture.transactionRepository.save(
            depositTransaction(
                grossAmount = "100.00",
                currency = "USD"
            )
        )
        fixture.fxRateProvider.values["USD"] = FxRateHistoryResult.Success(
            prices = listOf(
                pricePoint(date = "2026-03-01", closePricePln = "4.00")
            )
        )

        val overview = fixture.service.overview()

        assertEquals(BigDecimal("400.00"), overview.totalBookValuePln)
        assertEquals(BigDecimal("400.00"), overview.totalCurrentValuePln)
        assertEquals(BigDecimal("400.00"), overview.cashBalancePln)
        assertEquals(BigDecimal("400.00"), overview.netContributionsPln)
        assertEquals(1, overview.cashBalances.size)
        assertEquals("USD", overview.cashBalances.single().currency)
        assertEquals(0, overview.cashBalances.single().amount.compareTo(BigDecimal("100")))
        assertEquals(BigDecimal("400.00"), overview.cashBalances.single().bookValuePln)
        assertEquals(1, overview.netContributionBalances.size)
        assertEquals("USD", overview.netContributionBalances.single().currency)
        assertEquals(0, overview.missingFxTransactions)
    }

    @Test
    fun `missing fx never removes foreign holdings from current market value`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account(baseCurrency = "USD"))
        val vwra = etfInstrument(name = "VWRA", symbol = "VWRA.L", currency = "USD")
        fixture.instrumentRepository.save(vwra)
        repeat(3) { index ->
            val depositDate = LocalDate.parse("2026-03-01").plusDays(index.toLong() * 2)
            val buyDate = depositDate.plusDays(1)
            fixture.transactionRepository.save(
                depositTransaction(
                    grossAmount = "19000.00",
                    currency = "USD",
                    tradeDate = depositDate
                )
            )
            fixture.transactionRepository.save(
                buyTransaction(
                    instrumentId = vwra.id,
                    quantity = "100",
                    grossAmount = "18900.00",
                    feeAmount = "10.00",
                    currency = "USD",
                    tradeDate = buyDate
                )
            )
        }
        fixture.valuationProvider.values[vwra.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("714.65"),
                valuedAt = LocalDate.parse("2026-03-13")
            )
        )

        val overview = fixture.service.overview()
        val holding = fixture.service.holdings().single()
        val accountSummary = fixture.service.accounts().single()

        assertEquals(6, overview.missingFxTransactions)
        assertEquals(false, overview.costBasisComplete)
        assertEquals(false, overview.cashBalanceComplete)
        assertEquals(false, overview.netContributionsComplete)
        assertEquals(false, accountSummary.costBasisComplete)
        assertEquals(false, accountSummary.cashBalanceComplete)
        assertEquals(false, accountSummary.netContributionsComplete)
        assertEquals(false, holding.costBasisComplete)
        assertNull(holding.unrealizedGainPln)
        assertEquals("USD", accountSummary.cashBalances.single().currency)
        assertEquals(0, accountSummary.cashBalances.single().amount.compareTo(BigDecimal("270")))
        assertEquals(ValuationState.PARTIALLY_VALUED, overview.valuationState)
        assertEquals(1, overview.activeHoldingCount)
        assertEquals(1, overview.valuedHoldingCount)
        assertEquals(BigDecimal("214395.00"), overview.equityCurrentValuePln)
        assertEquals(BigDecimal("214395.00"), overview.totalCurrentValuePln)
        assertEquals(0, holding.quantity.compareTo(BigDecimal("300")))
        assertEquals(BigDecimal("214395.00"), holding.currentValuePln)
        assertTrue(holding.valuationIssue?.contains("unavailable for 3 holding transaction(s)") == true)
        assertEquals(ValuationState.PARTIALLY_VALUED, accountSummary.valuationState)
    }

    @Test
    fun `unconverted cash remains native and does not invalidate another account`() = runBlocking {
        val fixture = portfolioFixture()
        val reserve = account(id = UUID.randomUUID(), name = "Reserve")
        fixture.accountRepository.save(account(baseCurrency = "USD"))
        fixture.accountRepository.save(reserve)
        fixture.transactionRepository.save(depositTransaction(grossAmount = "100", currency = "USD"))
        fixture.transactionRepository.save(depositTransaction(accountId = reserve.id))

        val accounts = fixture.service.accounts().associateBy { it.accountId }
        val foreign = accounts.getValue(ACCOUNT_ID)
        assertEquals(false, foreign.cashBalanceComplete)
        assertEquals(false, foreign.netContributionsComplete)
        assertEquals(true, foreign.costBasisComplete)
        assertEquals(false, foreign.cashBalances.single().conversionComplete)
        assertEquals(0, foreign.cashBalances.single().amount.compareTo(BigDecimal("100")))
        assertEquals(true, accounts.getValue(reserve.id).cashBalanceComplete)
        assertEquals(true, accounts.getValue(reserve.id).netContributionsComplete)
        val overview = fixture.service.overview()
        assertEquals(false, overview.cashBalanceComplete)
        assertEquals(true, overview.cashBalances.single { it.currency == "PLN" }.conversionComplete)
        assertNull(overview.dailyChangePln)
    }

    @Test
    fun `missing purchase FX taints cost until the position closes but leaves converted deposits intact`() = runBlocking {
        val fixture = portfolioFixture()
        val stock = etfInstrument("VWRA", "VWRA.L", "USD")
        fixture.accountRepository.save(account())
        fixture.instrumentRepository.save(stock)
        fixture.transactionRepository.save(depositTransaction())
        val buy = buyTransaction(instrumentId = stock.id, quantity = "2", grossAmount = "200", feeAmount = "0", currency = "USD")
        fixture.transactionRepository.save(buy)
        val sale = buy.copy(
            id = UUID.randomUUID(), tradeDate = buy.tradeDate.plusDays(1), settlementDate = null, type = TransactionType.SELL,
            quantity = BigDecimal.ONE, grossAmount = BigDecimal("100"), fxRateToPln = BigDecimal("4")
        )
        fixture.transactionRepository.save(sale)
        assertEquals(false, fixture.service.holdings().single().costBasisComplete)
        assertEquals(true, fixture.service.overview().netContributionsComplete)
        fixture.transactionRepository.save(sale.copy(id = UUID.randomUUID(), tradeDate = sale.tradeDate.plusDays(1)))
        fixture.transactionRepository.save(buy.copy(
            id = UUID.randomUUID(), tradeDate = buy.tradeDate.plusDays(3), settlementDate = null, fxRateToPln = BigDecimal("4")
        ))
        val reopened = fixture.service.holdings().single()
        assertEquals(true, reopened.costBasisComplete)
        assertEquals(BigDecimal("800.00"), reopened.costBasisPln)
        assertEquals(false, fixture.service.overview().cashBalanceComplete)
    }

    @Test
    fun `overview removes redeemed EDO lots from holdings and leaves redemption cash`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val edo = edoInstrument()
        fixture.instrumentRepository.save(edo)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = edo.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "0.00"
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

        val overview = fixture.service.overview()
        val holdings = fixture.service.holdings()

        assertEquals(BigDecimal("2064.80"), overview.totalCurrentValuePln)
        assertEquals(BigDecimal("2064.80"), overview.cashBalancePln)
        assertEquals(0, overview.investedCurrentValuePln.compareTo(BigDecimal.ZERO))
        assertTrue(holdings.isEmpty())
    }

    @Test
    fun `holdings expose EDO lots grouped by purchase date`() = runBlocking {
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val edo = edoInstrument()
        fixture.instrumentRepository.save(edo)
        fixture.transactionRepository.save(depositTransaction(grossAmount = "15000.00"))
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = edo.id,
                quantity = "70",
                grossAmount = "7000.00",
                feeAmount = "0.00",
                tradeDate = LocalDate.parse("2026-03-02")
            )
        )
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = edo.id,
                quantity = "30",
                grossAmount = "3000.00",
                feeAmount = "0.00",
                tradeDate = LocalDate.parse("2026-03-12")
            )
        )
        fixture.edoLotValuationProvider.values[LocalDate.parse("2026-03-02")] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("102.10"),
                valuedAt = LocalDate.parse("2026-03-13")
            )
        )
        fixture.edoLotValuationProvider.values[LocalDate.parse("2026-03-12")] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("100.40"),
                valuedAt = LocalDate.parse("2026-03-13")
            )
        )

        val holding = fixture.service.holdings().single()

        assertEquals("EDO0336", holding.instrumentName)
        assertEquals(0, holding.quantity.compareTo(BigDecimal("100")))
        assertEquals(BigDecimal("101.59"), holding.currentPricePln)
        assertEquals(BigDecimal("10159.00"), holding.currentValuePln)
        assertEquals(2, holding.edoLots.size)
        assertEquals(LocalDate.parse("2026-03-02"), holding.edoLots[0].purchaseDate)
        assertEquals(0, holding.edoLots[0].quantity.compareTo(BigDecimal("70")))
        assertEquals(BigDecimal("7147.00"), holding.edoLots[0].currentValuePln)
        assertEquals(LocalDate.parse("2026-03-12"), holding.edoLots[1].purchaseDate)
        assertEquals(0, holding.edoLots[1].quantity.compareTo(BigDecimal("30")))
        assertEquals(BigDecimal("3012.00"), holding.edoLots[1].currentValuePln)
    }

    @Test
    fun `accounts expose per-account cash weights and gains`() = runBlocking {
        val fixture = portfolioFixture()
        val primary = account()
        val reserve = account(
            id = UUID.fromString("10000000-0000-0000-0000-000000000002"),
            name = "Reserve"
        )
        fixture.accountRepository.save(primary)
        fixture.accountRepository.save(reserve)
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        fixture.instrumentRepository.save(vwce)
        fixture.transactionRepository.save(
            depositTransaction(
                accountId = primary.id,
                grossAmount = "2000.00"
            )
        )
        fixture.transactionRepository.save(
            buyTransaction(
                accountId = primary.id,
                instrumentId = vwce.id,
                quantity = "10",
                grossAmount = "1000.00",
                feeAmount = "5.00"
            )
        )
        fixture.transactionRepository.save(
            depositTransaction(
                accountId = reserve.id,
                grossAmount = "500.00",
                tradeDate = LocalDate.parse("2026-03-03")
            )
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-03-10")
            )
        )

        val accounts = fixture.service.accounts()

        val primarySummary = accounts.first { it.accountId == primary.id }
        val reserveSummary = accounts.first { it.accountId == reserve.id }

        assertEquals(ValuationState.MARK_TO_MARKET, primarySummary.valuationState)
        assertEquals(BigDecimal("995.00"), primarySummary.cashBalancePln)
        assertEquals(BigDecimal("1200.00"), primarySummary.investedCurrentValuePln)
        assertEquals(BigDecimal("2195.00"), primarySummary.totalCurrentValuePln)
        assertEquals(BigDecimal("195.00"), primarySummary.totalUnrealizedGainPln)
        assertEquals(BigDecimal("81.45"), primarySummary.portfolioWeightPct)
        assertEquals(listOf("PLN"), primarySummary.cashBalances.map { it.currency })
        assertEquals(BigDecimal("995"), primarySummary.cashBalances.single().amount)
        assertEquals(BigDecimal("500.00"), reserveSummary.cashBalancePln)
        assertEquals(BigDecimal("18.55"), reserveSummary.portfolioWeightPct)
        assertEquals(listOf("PLN"), reserveSummary.cashBalances.map { it.currency })
        assertEquals(0, reserveSummary.activeHoldingCount)
    }

    @Test
    fun `accounts keep native cash balances split by currency`() = runBlocking {
        val fixture = portfolioFixture()
        val account = account(baseCurrency = "USD")
        fixture.accountRepository.save(account)
        fixture.transactionRepository.save(
            depositTransaction(
                accountId = account.id,
                grossAmount = "1000.00",
                currency = "PLN"
            )
        )
        fixture.transactionRepository.save(
            depositTransaction(
                accountId = account.id,
                grossAmount = "100.00",
                currency = "USD"
            )
        )
        fixture.fxRateProvider.values["USD"] = FxRateHistoryResult.Success(
            prices = listOf(
                pricePoint(date = "2026-03-01", closePricePln = "4.00")
            )
        )

        val summary = fixture.service.accounts().single()

        assertEquals(BigDecimal("1400.00"), summary.cashBalancePln)
        assertEquals(listOf("PLN", "USD"), summary.cashBalances.map { it.currency })
        assertEquals(0, summary.cashBalances[0].amount.compareTo(BigDecimal("1000")))
        assertEquals(BigDecimal("1000.00"), summary.cashBalances[0].bookValuePln)
        assertEquals(0, summary.cashBalances[1].amount.compareTo(BigDecimal("100")))
        assertEquals(BigDecimal("400.00"), summary.cashBalances[1].bookValuePln)
        assertEquals(listOf("PLN", "USD"), summary.netContributionBalances.map { it.currency })
    }

    @Test
    fun `overview computes totalPreviousCloseValuePln from equity and EDO holdings`() = runBlocking {
        // Portfolio: 1 equity ETF (10 shares, current=120, previousClose=118)
        //            1 EDO bond  (50 units,  current=102.10, previousClose=102.00)
        //            deposit=8000, buy equity 1005 (1000+5 fee), buy EDO 5000 → cash=1995
        // Expected: currentValue       = (10 * 120) + (50 * 102.10) + 1995 = 1200 + 5105 + 1995 = 8300
        // Expected: previousCloseValue = (10 * 118) + (50 * 102.00) + 1995 = 1180 + 5100 + 1995 = 8275
        // Daily change = 8300 - 8275 = +25
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        val edo = edoInstrument()
        fixture.instrumentRepository.save(vwce)
        fixture.instrumentRepository.save(edo)
        fixture.transactionRepository.save(depositTransaction(grossAmount = "8000.00"))
        fixture.transactionRepository.save(
            buyTransaction(instrumentId = vwce.id, quantity = "10", grossAmount = "1000.00", feeAmount = "5.00")
        )
        fixture.transactionRepository.save(
            buyTransaction(
                instrumentId = edo.id, quantity = "50", grossAmount = "5000.00", feeAmount = "0.00",
                tradeDate = LocalDate.parse("2026-03-02")
            )
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-03-13"),
                previousClosePln = BigDecimal("118.00")
            )
        )
        fixture.edoLotValuationProvider.values[LocalDate.parse("2026-03-02")] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("102.10"),
                valuedAt = LocalDate.parse("2026-03-13"),
                previousClosePln = BigDecimal("102.00")
            )
        )

        val overview = fixture.service.overview()

        // currentValue = 10*120 + 50*102.10 + 1995 = 8300.00
        assertEquals(BigDecimal("8300.00"), overview.totalCurrentValuePln)
        // previousCloseValue = 10*118 + 50*102.00 + 1995 = 8275.00
        assertEquals(BigDecimal("8275.00"), overview.totalPreviousCloseValuePln)
        assertEquals(true, overview.previousCloseComplete)
        assertEquals(BigDecimal("25.00"), overview.dailyChangePln)
        assertEquals(BigDecimal("0.302115"), overview.dailyChangePct)
        val date = LocalDate.parse("2026-03-02")
        val edoQuote = fixture.edoLotValuationProvider.values.getValue(date) as InstrumentValuationResult.Success
        fixture.edoLotValuationProvider.values[date] = edoQuote.copy(valuation = edoQuote.valuation.copy(previousClosePln = null))
        assertNull(fixture.service.overview().dailyChangePln)
    }

    @Test
    fun `overview withholds daily change when previousClose is missing`() = runBlocking {
        // Instrument without previousClose should contribute zero to daily change
        val fixture = portfolioFixture()
        fixture.accountRepository.save(account())
        val vwce = etfInstrument(name = "VWCE", symbol = "VWCE.DE")
        fixture.instrumentRepository.save(vwce)
        fixture.transactionRepository.save(depositTransaction())
        fixture.transactionRepository.save(
            buyTransaction(instrumentId = vwce.id, quantity = "10", grossAmount = "1000.00", feeAmount = "5.00")
        )
        fixture.valuationProvider.values[vwce.id] = InstrumentValuationResult.Success(
            InstrumentValuation(
                pricePerUnitPln = BigDecimal("120.00"),
                valuedAt = LocalDate.parse("2026-03-13")
                // NO previousClosePln
            )
        )

        val overview = fixture.service.overview()

        assertEquals(false, overview.previousCloseComplete)
        assertNull(overview.totalPreviousCloseValuePln)
        assertNull(overview.dailyChangePln)
        assertNull(overview.dailyChangePct)
    }

    private fun portfolioFixture(
        clock: Clock = Clock.fixed(Instant.parse("2026-03-13T12:00:00Z"), ZoneOffset.UTC),
        coalesceComputations: Boolean = false
    ): PortfolioFixture {
        val accountRepository = InMemoryAccountRepository()
        val instrumentRepository = InMemoryInstrumentRepository()
        val transactionRepository = InMemoryTransactionRepository()
        val valuationProvider = FakeCurrentInstrumentValuationProvider()
        val edoLotValuationProvider = FakeEdoLotValuationProvider()
        val fxRateProvider = FakeFxRateHistoryProvider()
        val computationCoordinator = if (coalesceComputations) ReadModelComputationCoordinator() else null
        val cacheDescriptorService = if (coalesceComputations) {
            PortfolioReadModelCacheDescriptorService(
                accountRepository = accountRepository,
                appPreferenceRepository = InMemoryAppPreferenceRepository(),
                operationalStateService = OperationalStateService(
                    repository = InMemoryOperationalStateRepository(),
                    json = AppJsonFactory.create(),
                    clock = clock
                ),
                instrumentRepository = instrumentRepository,
                portfolioTargetRepository = InMemoryPortfolioTargetRepository(),
                transactionRepository = transactionRepository,
                marketDataCacheFingerprint = "read-model-test",
                clock = clock
            )
        } else {
            null
        }
        val service = PortfolioReadModelService(
            accountRepository = accountRepository,
            instrumentRepository = instrumentRepository,
            transactionRepository = transactionRepository,
            currentInstrumentValuationProvider = valuationProvider,
            edoLotValuationProvider = edoLotValuationProvider,
            transactionFxConversionService = TransactionFxConversionService(fxRateHistoryProvider = fxRateProvider),
            clock = clock,
            cacheDescriptorService = cacheDescriptorService,
            computationCoordinator = computationCoordinator
        )
        return PortfolioFixture(
            service = service,
            accountRepository = accountRepository,
            instrumentRepository = instrumentRepository,
            transactionRepository = transactionRepository,
            valuationProvider = valuationProvider,
            edoLotValuationProvider = edoLotValuationProvider,
            fxRateProvider = fxRateProvider
        )
    }

    private fun account(
        id: UUID = ACCOUNT_ID,
        name: String = "Primary",
        baseCurrency: String = "PLN"
    ): Account = Account(
        id = id,
        name = name,
        institution = "Broker",
        type = AccountType.BROKERAGE,
        baseCurrency = baseCurrency,
        isActive = true,
        createdAt = CREATED_AT,
        updatedAt = CREATED_AT
    )

    private fun etfInstrument(name: String, symbol: String, currency: String = "EUR"): Instrument {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        return Instrument(
            id = id,
            name = name,
            kind = InstrumentKind.ETF,
            assetClass = AssetClass.EQUITIES,
            symbol = symbol,
            currency = currency,
            valuationSource = ValuationSource.STOCK_ANALYST,
            isActive = true,
            createdAt = CREATED_AT,
            updatedAt = CREATED_AT
        )
    }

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
        accountId: UUID = ACCOUNT_ID,
        grossAmount: String = "2000.00",
        currency: String = "PLN",
        fxRateToPln: BigDecimal? = null,
        tradeDate: LocalDate = LocalDate.parse("2026-03-01")
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("deposit-$accountId-$tradeDate-$grossAmount-$currency".toByteArray()),
        accountId = accountId,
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
        accountId: UUID = ACCOUNT_ID,
        instrumentId: UUID,
        quantity: String,
        grossAmount: String,
        feeAmount: String,
        currency: String = "PLN",
        tradeDate: LocalDate = LocalDate.parse("2026-03-02")
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("$accountId-$instrumentId-$tradeDate".toByteArray()),
        accountId = accountId,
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
        accountId: UUID = ACCOUNT_ID,
        instrumentId: UUID,
        quantity: String,
        grossAmount: String,
        taxAmount: String,
        tradeDate: LocalDate
    ): Transaction = Transaction(
        id = UUID.nameUUIDFromBytes("redeem-$accountId-$instrumentId-$tradeDate".toByteArray()),
        accountId = accountId,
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

    private data class PortfolioFixture(
        val service: PortfolioReadModelService,
        val accountRepository: InMemoryAccountRepository,
        val instrumentRepository: InMemoryInstrumentRepository,
        val transactionRepository: InMemoryTransactionRepository,
        val valuationProvider: FakeCurrentInstrumentValuationProvider,
        val edoLotValuationProvider: FakeEdoLotValuationProvider,
        val fxRateProvider: FakeFxRateHistoryProvider
    )

    private class FakeCurrentInstrumentValuationProvider : CurrentInstrumentValuationProvider {
        val values: MutableMap<UUID, InstrumentValuationResult> = linkedMapOf()
        private val invocations = AtomicInteger()
        val invocationCount: Int
            get() = invocations.get()
        var beforeValue: suspend () -> Unit = {}

        override suspend fun value(instrument: Instrument): InstrumentValuationResult {
            invocations.incrementAndGet()
            beforeValue()
            return values[instrument.id]
                ?: InstrumentValuationResult.Failure(
                    type = InstrumentValuationFailureType.UNAVAILABLE,
                    reason = "No fake valuation for ${instrument.name}."
                )
        }
    }

    private class FakeEdoLotValuationProvider : EdoLotValuationProvider {
        val values: MutableMap<LocalDate, InstrumentValuationResult> = linkedMapOf()

        override suspend fun value(lotTerms: net.bobinski.portfolio.api.domain.model.EdoLotTerms): InstrumentValuationResult =
            values[lotTerms.purchaseDate]
                ?: InstrumentValuationResult.Failure(
                    type = InstrumentValuationFailureType.UNAVAILABLE,
                    reason = "No fake EDO lot valuation for ${lotTerms.purchaseDate}."
                )

        override suspend fun dailyPriceSeries(
            lotTerms: net.bobinski.portfolio.api.domain.model.EdoLotTerms,
            from: LocalDate,
            to: LocalDate
        ): HistoricalInstrumentValuationResult =
            throw UnsupportedOperationException("Not used in read model tests.")
    }

    private class FakeFxRateHistoryProvider : FxRateHistoryProvider {
        val values: MutableMap<String, FxRateHistoryResult> = linkedMapOf()
        var beforeLoad: suspend () -> Unit = {}

        override suspend fun dailyRateToPln(
            currency: String,
            from: LocalDate,
            to: LocalDate
        ): FxRateHistoryResult {
            beforeLoad()
            return values[currency] ?: FxRateHistoryResult.Failure("No fake FX history for $currency.")
        }
    }

    private companion object {
        val ACCOUNT_ID: UUID = UUID.fromString("10000000-0000-0000-0000-000000000001")
        val CREATED_AT: Instant = Instant.parse("2026-03-01T12:00:00Z")
    }
}
