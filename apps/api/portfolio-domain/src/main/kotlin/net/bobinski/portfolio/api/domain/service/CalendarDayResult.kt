package net.bobinski.portfolio.api.domain.service

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

data class CalendarDayResult(
    val from: LocalDate,
    val until: LocalDate,
    val status: CalendarDayStatus,
    val amountPln: BigDecimal? = null,
    val percent: BigDecimal? = null
)

enum class CalendarDayStatus { AVAILABLE, INSUFFICIENT_HISTORY, MISSING_FX, UNSUPPORTED_CORRECTION, STALE, INCOMPLETE_VALUATION }

/** Both closes and the net flow come from the same UTC daily history, including non-trading days. */
fun PortfolioDailyHistory.calendarDayResult(): CalendarDayResult? {
    if (scope != PortfolioPerformanceScope.ALL) return null
    val start = until.minusDays(1)
    val today = points.lastOrNull()
    val yesterday = points.getOrNull(points.lastIndex - 1)
    if (yesterday?.date != start || today?.date != until) {
        return CalendarDayResult(start, until, CalendarDayStatus.INSUFFICIENT_HISTORY)
    }
    val issue = valuationIssue(yesterday, today)
    if (issue != null) return CalendarDayResult(start, until, issue)

    val opening = yesterday.totalCurrentValuePln
    val flow = today.netContributionsPln - yesterday.netContributionsPln
    val result = today.totalCurrentValuePln - opening - flow
    val percent = opening.takeIf { it.signum() > 0 }?.let {
        result.movePointRight(2).divide(it, 6, RoundingMode.HALF_UP)
    }
    return CalendarDayResult(start, until, CalendarDayStatus.AVAILABLE, result, percent)
}

private fun PortfolioDailyHistory.valuationIssue(
    yesterday: PortfolioDailyHistoryPoint,
    today: PortfolioDailyHistoryPoint
): CalendarDayStatus? = when {
    missingFxTransactions > 0 -> CalendarDayStatus.MISSING_FX
    unsupportedCorrectionTransactions > 0 -> CalendarDayStatus.UNSUPPORTED_CORRECTION
    valuationState == ValuationState.STALE -> CalendarDayStatus.STALE
    !completeDailyEdoPrices -> CalendarDayStatus.INCOMPLETE_VALUATION
    valuationState != ValuationState.MARK_TO_MARKET ||
        yesterday.valuedHoldingCount != yesterday.activeHoldingCount ||
        today.valuedHoldingCount != today.activeHoldingCount -> CalendarDayStatus.INCOMPLETE_VALUATION
    else -> null
}
