package net.bobinski.portfolio.api.domain.service

import net.bobinski.portfolio.api.domain.model.AssetClass
import net.bobinski.portfolio.api.domain.model.Transaction
import net.bobinski.portfolio.api.domain.model.TransactionType
import java.math.BigDecimal
import java.util.UUID

enum class PortfolioPerformanceScope(val assetClass: AssetClass?) {
    ALL(null),
    EQUITIES(AssetClass.EQUITIES),
    BONDS(AssetClass.BONDS);

    internal fun transactions(transactions: List<Transaction>, instrumentIds: Set<UUID>): List<Transaction> {
        if (this == ALL) return transactions
        return transactions.filter {
            it.instrumentId in instrumentIds && it.type != TransactionType.DEPOSIT && it.type != TransactionType.WITHDRAWAL
        }
    }

    /** Capital crossing the selected boundary, positive into the portfolio/asset class. */
    internal fun flowInto(type: TransactionType, amounts: ConvertedTransactionAmounts): BigDecimal =
        if (this == ALL) {
            when (type) {
                TransactionType.DEPOSIT -> amounts.grossPln
                TransactionType.WITHDRAWAL -> amounts.grossPln.negate()
                else -> BigDecimal.ZERO
            }
        } else {
            when (type) {
                TransactionType.BUY -> amounts.grossPln.add(amounts.feePln).add(amounts.taxPln)
                TransactionType.SELL, TransactionType.REDEEM ->
                    amounts.grossPln.subtract(amounts.feePln).subtract(amounts.taxPln).negate()
                TransactionType.INTEREST -> amounts.grossPln.negate()
                TransactionType.FEE, TransactionType.TAX -> amounts.grossPln
                else -> BigDecimal.ZERO
            }
        }
}

internal fun PortfolioDailyHistory.hasCompleteScopedReturnInputs(): Boolean =
    missingFxTransactions == 0 && unsupportedCorrectionTransactions == 0 &&
        points.all { it.valuedHoldingCount == it.activeHoldingCount } &&
        (valuationState == ValuationState.MARK_TO_MARKET || valuationState == ValuationState.STALE)
