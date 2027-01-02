import type { PortfolioDailyHistoryPoint, PortfolioReturnPeriod } from '../../api/read-model'
import type { Period } from './PerformanceScreenSections'

export function filterByPeriod(
  points: PortfolioDailyHistoryPoint[],
  period: Period,
  window?: Pick<PortfolioReturnPeriod, 'from' | 'until'>,
) {
  if (window?.from && window.until) {
    return points.filter(point => point.date >= window.from && point.date <= window.until)
  }
  // The chart can arrive before returns. Match LocalDate.minusYears even on February 29.
  if (period === 'MAX' || points.length === 0) return points
  const latest = new Date(points.at(-1)!.date)
  const year = latest.getUTCFullYear()
  const years = period === '1Y' ? 1 : period === '3Y' ? 3 : 5
  const cutoff = new Date(latest)
  if (period === 'YTD') {
    cutoff.setUTCFullYear(year - 1, 11, 31)
  } else {
    cutoff.setUTCFullYear(year - years)
    if (cutoff.getUTCMonth() !== latest.getUTCMonth()) cutoff.setUTCDate(0)
  }
  const cutoffStr = cutoff.toISOString().slice(0, 10)
  return points.filter(point => point.date >= cutoffStr)
}
