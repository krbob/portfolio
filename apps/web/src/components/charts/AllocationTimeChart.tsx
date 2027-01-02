import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { AreaSeries, type IChartApi, type ISeriesApi, type MouseEventParams, type Time } from 'lightweight-charts'
import type { PortfolioDailyHistoryPoint } from '../../api/read-model'
import { chartPalette, chartPriceFormat } from '../../lib/chart-theme'
import { formatDate, formatPercent } from '../../lib/format'
import { t } from '../../lib/messages'
import { ChartContainer, ChartLegendItem } from './ChartContainer'
import { ChartDataTable } from './ChartDataTable'

interface AllocationTimeChartProps {
  points: PortfolioDailyHistoryPoint[]
  height?: number
}

export function AllocationTimeChart({ points, height = 280 }: AllocationTimeChartProps) {
  const [hoveredPoint, setHoveredPoint] = useState<PortfolioDailyHistoryPoint | null>(null)
  const chartRef = useRef<IChartApi | null>(null)
  const hasMountedRef = useRef(false)
  const equitySeriesRef = useRef<ISeriesApi<'Area'> | null>(null)
  const bondSeriesRef = useRef<ISeriesApi<'Area'> | null>(null)
  const cashSeriesRef = useRef<ISeriesApi<'Area'> | null>(null)
  const latestPoint = points.at(-1) ?? null
  const activePoint = hoveredPoint ?? latestPoint
  const pointsByDate = useMemo(
    () => new Map(points.map((point) => [point.date, point])),
    [points],
  )
  const pointsRef = useRef(points)
  const pointsByDateRef = useRef(pointsByDate)
  pointsRef.current = points
  pointsByDateRef.current = pointsByDate

  const updateSeriesData = useCallback(() => {
    equitySeriesRef.current?.setData(pointsRef.current.map((point) => ({ time: point.date, value: Number(point.equityAllocationPct) })))
    bondSeriesRef.current?.setData(pointsRef.current.map((point) => ({ time: point.date, value: Number(point.bondAllocationPct) })))
    cashSeriesRef.current?.setData(pointsRef.current.map((point) => ({ time: point.date, value: Number(point.cashAllocationPct) })))
    chartRef.current?.timeScale().fitContent()
  }, [])

  const handleCrosshairMove = useCallback((param: MouseEventParams<Time>) => {
    const timeKey = normalizeChartTime(param.time)
    setHoveredPoint(timeKey ? pointsByDateRef.current.get(timeKey) ?? null : null)
  }, [])

  const onChartReady = useCallback((chart: IChartApi) => {
    chartRef.current = chart
    const priceFormat = chartPriceFormat('percent')
    equitySeriesRef.current = chart.addSeries(AreaSeries, {
      priceFormat,
      lineColor: chartPalette.equities,
      topColor: chartPalette.equityFill,
      bottomColor: chartPalette.equityFade,
      lineWidth: 2,
    })
    bondSeriesRef.current = chart.addSeries(AreaSeries, {
      priceFormat,
      lineColor: chartPalette.bonds,
      topColor: chartPalette.bondFill,
      bottomColor: chartPalette.bondFade,
      lineWidth: 2,
    })
    cashSeriesRef.current = chart.addSeries(AreaSeries, {
      priceFormat,
      lineColor: chartPalette.cash,
      topColor: chartPalette.cashFill,
      bottomColor: chartPalette.cashFade,
      lineWidth: 2,
    })

    chart.subscribeCrosshairMove(handleCrosshairMove)
    updateSeriesData()

    return () => {
      chart.unsubscribeCrosshairMove(handleCrosshairMove)
      chartRef.current = null
      equitySeriesRef.current = null
      bondSeriesRef.current = null
      cashSeriesRef.current = null
    }
  }, [handleCrosshairMove, updateSeriesData])

  useEffect(() => {
    if (!hasMountedRef.current) {
      hasMountedRef.current = true
      return
    }
    setHoveredPoint((current) => (current?.date ? pointsByDate.get(current.date) ?? null : null))
    updateSeriesData()
  }, [points, pointsByDate, updateSeriesData])

  return (
    <div>
      <div className="mb-3 flex flex-col gap-3 lg:flex-row lg:items-start lg:justify-between">
        <div>
          <h3 className="text-sm font-semibold text-zinc-200">
            {t('allocation.title')}
          </h3>
          <p className="mt-0.5 text-xs text-zinc-400">
            {t('allocation.subtitle')}
          </p>
        </div>

        <div className="rounded-xl border border-zinc-800/80 bg-zinc-900/70 px-3 py-2 lg:min-w-[22rem]">
          <div className="grid gap-3 sm:grid-cols-[minmax(8rem,1fr)_auto] sm:items-center">
            <div className="min-w-0">
              <p className="text-[11px] uppercase tracking-[0.18em] text-zinc-400 whitespace-nowrap">
                {hoveredPoint ? t('allocation.selectedDate') : t('allocation.latestDate')}
              </p>
              <p className="mt-1 text-sm font-semibold text-zinc-100 whitespace-nowrap">
                {activePoint ? formatDate(activePoint.date) : t('common.noData')}
              </p>
            </div>

            <div className="grid grid-cols-3 gap-2 text-left sm:gap-4 sm:text-right">
              <AllocationMetric
                color={chartPalette.equities}
                label={t('allocation.equities')}
                value={activePoint?.equityAllocationPct ?? null}
              />
              <AllocationMetric
                color={chartPalette.bonds}
                label={t('allocation.bonds')}
                value={activePoint?.bondAllocationPct ?? null}
              />
              <AllocationMetric
                color={chartPalette.cash}
                label={t('allocation.cash')}
                value={activePoint?.cashAllocationPct ?? null}
              />
            </div>
          </div>
        </div>
      </div>

      <ChartContainer
        height={height}
        legend={
          <>
            <ChartLegendItem color={chartPalette.equities} label={t('allocation.equities')} />
            <ChartLegendItem color={chartPalette.bonds} label={t('allocation.bonds')} />
            <ChartLegendItem color={chartPalette.cash} label={t('allocation.cash')} />
          </>
        }
        dataTable={
          <ChartDataTable
            caption={t('allocation.title')}
            columns={[
              t('chart.date'),
              t('allocation.equities'),
              t('allocation.bonds'),
              t('allocation.cash'),
            ]}
            rows={points.map((point) => ({
              key: point.date,
              cells: [
                formatDate(point.date),
                formatPercent(point.equityAllocationPct, { maximumFractionDigits: 2 }),
                formatPercent(point.bondAllocationPct, { maximumFractionDigits: 2 }),
                formatPercent(point.cashAllocationPct, { maximumFractionDigits: 2 }),
              ],
            }))}
          />
        }
        onChartReady={onChartReady}
      />
    </div>
  )
}

function AllocationMetric({
  color,
  label,
  value,
}: {
  color: string
  label: string
  value: string | number | null | undefined
}) {
  return (
    <div className="min-w-0">
      <p className="flex items-center justify-start gap-1 text-[10px] uppercase tracking-[0.08em] text-zinc-400 whitespace-nowrap sm:justify-end sm:gap-1.5 sm:text-[11px] sm:tracking-[0.12em]">
        <span className="inline-block h-2 w-2 shrink-0 rounded-full" style={{ backgroundColor: color }} />
        {label}
      </p>
      <p className="mt-1 text-sm font-semibold text-zinc-100 tabular-nums">
        {formatPercent(value, { maximumFractionDigits: 2 })}
      </p>
    </div>
  )
}

function normalizeChartTime(time: Time | undefined): string | null {
  if (time == null) {
    return null
  }

  if (typeof time === 'string') {
    return time
  }

  if (typeof time === 'number') {
    return new Date(time * 1000).toISOString().slice(0, 10)
  }

  return `${time.year}-${String(time.month).padStart(2, '0')}-${String(time.day).padStart(2, '0')}`
}
