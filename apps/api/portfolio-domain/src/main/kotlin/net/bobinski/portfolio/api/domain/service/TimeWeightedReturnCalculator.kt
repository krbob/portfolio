package net.bobinski.portfolio.api.domain.service

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.util.TreeMap

internal object TimeWeightedReturnCalculator {
    private val moneyContext: MathContext = MathContext.DECIMAL64
    private val baseIndex: BigDecimal = BigDecimal("100.0000")

    data class Point(
        val date: LocalDate,
        val value: BigDecimal,
        val externalFlowIntoPortfolio: BigDecimal = BigDecimal.ZERO
    )

    fun buildIndex(points: List<Point>, fundedStarts: Boolean = false): TreeMap<LocalDate, BigDecimal> {
        val lookup = TreeMap<LocalDate, BigDecimal>()
        if (points.isEmpty()) {
            return lookup
        }

        var currentIndex: BigDecimal? = null
        var previousPoint: Point? = null

        points.sortedBy(Point::date).forEach { point ->
            val index = currentIndex
            val previous = previousPoint

            when {
                index == null && point.isEmptyOpening(previous, fundedStarts) -> {
                    currentIndex = baseIndex
                    lookup[point.date] = baseIndex
                }

                index == null && point.value.signum() > 0 -> {
                    currentIndex = baseIndex.multiply(initialFactor(point, fundedStarts), moneyContext).index()
                    lookup[point.date] = currentIndex
                }

                index != null && previous != null -> {
                    dailyFactor(
                        previousValue = previous.value,
                        currentValue = point.value,
                        externalFlowIntoPortfolio = point.externalFlowIntoPortfolio,
                        allowFlatZero = fundedStarts,
                        fundedStarts = fundedStarts
                    )?.let { factor ->
                        currentIndex = index
                            .multiply(factor, moneyContext)
                            .index()
                        lookup[point.date] = currentIndex
                    } ?: if (fundedStarts) return TreeMap() else Unit
                }
            }

            previousPoint = point
        }

        return lookup
    }

    fun totalFactor(points: List<Point>, fundedStarts: Boolean = false): Double? {
        val ordered = points.sortedBy(Point::date)
        if (ordered.isEmpty()) {
            return 1.0
        }

        var totalFactor = initialFactor(ordered.first(), fundedStarts).toDouble()
        var previous = ordered.first()
        for (point in ordered.drop(1)) {
            val factor = dailyFactor(
                previousValue = previous.value,
                currentValue = point.value,
                externalFlowIntoPortfolio = point.externalFlowIntoPortfolio,
                allowFlatZero = true,
                fundedStarts = fundedStarts
            ) ?: return null
            val factorValue = factor.toDouble()
            if (!factorValue.isFinite()) {
                return null
            }
            totalFactor *= factorValue
            previous = point
        }

        return totalFactor
    }

    private fun dailyFactor(
        previousValue: BigDecimal,
        currentValue: BigDecimal,
        externalFlowIntoPortfolio: BigDecimal,
        allowFlatZero: Boolean,
        fundedStarts: Boolean = false
    ): BigDecimal? {
        val netGrowthValue = currentValue.subtract(externalFlowIntoPortfolio, moneyContext)
        return when {
            previousValue.signum() == 0 && fundedStarts && externalFlowIntoPortfolio.signum() > 0 ->
                currentValue.divide(externalFlowIntoPortfolio, 12, RoundingMode.HALF_UP)
            previousValue.signum() == 0 && allowFlatZero && netGrowthValue.signum() == 0 -> BigDecimal.ONE
            previousValue.signum() <= 0 -> null
            else -> netGrowthValue.divide(previousValue, 12, RoundingMode.HALF_UP)
                .takeIf { factor -> factor.signum() >= 0 }
        }
    }

    private fun Point.isEmptyOpening(previous: Point?, fundedStarts: Boolean): Boolean =
        fundedStarts && previous == null && value.signum() == 0 && externalFlowIntoPortfolio.signum() == 0

    private fun initialFactor(point: Point, fundedStarts: Boolean): BigDecimal =
        if (fundedStarts && point.externalFlowIntoPortfolio.signum() > 0) {
            point.value.divide(point.externalFlowIntoPortfolio, 12, RoundingMode.HALF_UP)
        } else BigDecimal.ONE

    private fun BigDecimal.index(): BigDecimal = setScale(4, RoundingMode.HALF_UP).stripTrailingZeros()
}
