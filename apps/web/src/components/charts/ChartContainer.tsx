import { useEffect, useRef, useState, type ReactElement, type ReactNode } from 'react'
import type { ChartDataTableProps } from './ChartDataTable'
import { createChart, type IChartApi } from 'lightweight-charts'
import { createPortfolioChartOptions, isInteractiveChartEnvironment } from '../../lib/chart-theme'

interface ChartContainerProps {
  height?: number
  title?: string
  subtitle?: string
  legend?: ReactNode
  headerControl?: ReactNode
  dataTable?: ReactElement<ChartDataTableProps>
  compact?: boolean
  onChartReady: (chart: IChartApi) => void | (() => void)
}

export function ChartContainer({
  height = 320,
  title,
  subtitle,
  legend,
  headerControl,
  dataTable,
  compact,
  onChartReady,
}: ChartContainerProps) {
  const containerRef = useRef<HTMLDivElement | null>(null)
  const chartRef = useRef<IChartApi | null>(null)
  const onChartReadyRef = useRef(onChartReady)
  const initialHeightRef = useRef(height)
  const [cursor, setCursor] = useState<string>()
  const rows = dataTable?.props.rows ?? []
  const active = cursor ? rows.findIndex(row => row.key === cursor) : -1
  const row = rows[active < 0 ? rows.length - 1 : active]
  const readout = row?.cells.map((cell, index) => index ? dataTable?.props.columns[index] + ' ' + cell : cell).join(' · ')
  function pointAt(clientX: number) {
    const node = containerRef.current
    if (!node) return
    const time = chartRef.current?.timeScale().coordinateToTime(clientX - node.getBoundingClientRect().left)
    if (typeof time === 'string') setCursor(time)
  }
  const [chartReady, setChartReady] = useState(false)

  useEffect(() => {
    onChartReadyRef.current = onChartReady
  }, [onChartReady])

  useEffect(() => {
    if (!containerRef.current || !isInteractiveChartEnvironment()) return

    const chart = createChart(
      containerRef.current,
      createPortfolioChartOptions(containerRef.current.clientWidth, initialHeightRef.current),
    )
    chartRef.current = chart

    const cleanup = onChartReadyRef.current(chart)
    const frameId = requestAnimationFrame(() => setChartReady(true))

    const resizeObserver = new ResizeObserver(() => {
      if (containerRef.current) {
        chart.applyOptions({ width: containerRef.current.clientWidth })
        chart.timeScale().fitContent()
      }
    })
    resizeObserver.observe(containerRef.current)

    return () => {
      cancelAnimationFrame(frameId)
      resizeObserver.disconnect()
      cleanup?.()
      chartRef.current = null
      chart.remove()
    }
  }, [])

  useEffect(() => {
    if (!chartRef.current || !containerRef.current) return
    chartRef.current.applyOptions({
      height,
      width: containerRef.current.clientWidth,
    })
  }, [height])

  return (
    <div data-no-pull className={compact ? 'compact-chart' : 'chart'}>
      {!compact && (title || legend || headerControl) && (
        <div className="mb-3 flex min-h-10 flex-col gap-3 md:flex-row md:items-start md:justify-between">
          {title && (
            <div className="min-w-0">
              <h3 className="text-sm font-semibold text-zinc-200">{title}</h3>
              {subtitle && <p className="mt-0.5 text-xs text-zinc-400">{subtitle}</p>}
            </div>
          )}
          {(legend || headerControl) && (
            <div className="flex min-w-0 flex-col gap-3 sm:flex-row sm:items-center md:ml-auto md:justify-end">
              {legend && <div className="flex flex-wrap items-center gap-x-4 gap-y-2">{legend}</div>}
              {headerControl}
            </div>
          )}
        </div>
      )}
      <div
        ref={containerRef}
        className={`transition-opacity duration-200 ${chartReady ? 'opacity-100' : 'opacity-0'}`}
        onPointerMove={event => pointAt(event.clientX)}
        onPointerDown={event => pointAt(event.clientX)}
        onPointerLeave={event => { if (event.pointerType === 'mouse' && !event.currentTarget.parentElement?.matches(':focus-within')) setCursor(undefined) }}
        onTouchMove={event => { if (event.touches.length === 1) pointAt(event.touches[0].clientX) }}
        style={{ touchAction: 'pan-y pinch-zoom' }}
      />
      {row && <div className="chart-cursor">
        <input type="range" min={0} max={rows.length - 1} value={active >= 0 ? active : rows.length - 1}
          aria-label={title ?? dataTable?.props.caption} aria-valuetext={readout}
          onFocus={() => setCursor(row.key)}
          onBlur={() => setCursor(undefined)}
          onChange={event => setCursor(rows[event.currentTarget.valueAsNumber].key)} />
        {active >= 0 ? <output>{readout}</output> : <div className="flex flex-wrap gap-3">{compact ? legend : null}</div>}
      </div>}
      {dataTable}
    </div>
  )
}

export function ChartLegendItem({ color, label, dashed }: { color: string; label: string; dashed?: boolean }) {
  return (
    <span className="flex items-center gap-1.5 text-xs text-zinc-400">
      <span
        className="inline-block h-0.5 w-3 rounded-full"
        style={{
          backgroundColor: color,
          ...(dashed ? { backgroundImage: `repeating-linear-gradient(90deg, ${color} 0 4px, transparent 4px 7px)`, backgroundColor: 'transparent' } : {}),
        }}
      />
      {label}
    </span>
  )
}
