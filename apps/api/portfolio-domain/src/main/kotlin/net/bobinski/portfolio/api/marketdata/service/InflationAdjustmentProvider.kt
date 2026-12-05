package net.bobinski.portfolio.api.marketdata.service

import java.math.BigDecimal
import java.time.YearMonth

interface InflationAdjustmentProvider {
    suspend fun cumulativeSince(from: YearMonth): InflationAdjustmentResult
    suspend fun monthlySeries(from: YearMonth, untilExclusive: YearMonth): InflationSeriesResult

    suspend fun cumulativeBetween(from: YearMonth, untilExclusive: YearMonth): InflationAdjustmentResult {
        var until = untilExclusive
        while (until > from) {
            when (val series = monthlySeries(from, until)) {
                is InflationSeriesResult.Success -> return InflationAdjustmentResult.Success(
                    series.from, series.until,
                    series.points.fold(BigDecimal.ONE) { total, point ->
                        total.multiply(point.multiplier).setScale(12, java.math.RoundingMode.HALF_UP)
                    }.stripTrailingZeros(),
                    series.fromCache
                )
                is InflationSeriesResult.Failure -> until = until.minusMonths(1)
            }
        }
        return InflationAdjustmentResult.Failure("No published CPI window is available.")
    }
}

sealed interface InflationAdjustmentResult {
    data class Success(
        val from: YearMonth,
        val until: YearMonth,
        val multiplier: BigDecimal,
        val fromCache: Boolean = false
    ) : InflationAdjustmentResult

    data class Failure(
        val reason: String,
        val missingMonth: YearMonth? = null
    ) : InflationAdjustmentResult
}

sealed interface InflationSeriesResult {
    data class Success(
        val from: YearMonth,
        val until: YearMonth,
        val points: List<MonthlyInflationPoint>,
        val fromCache: Boolean = false
    ) : InflationSeriesResult

    data class Failure(
        val reason: String
    ) : InflationSeriesResult
}

data class MonthlyInflationPoint(
    val month: YearMonth,
    val multiplier: BigDecimal
)
