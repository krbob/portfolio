import { useEffect, useRef, useState, type ReactNode } from 'react'
import { createChart, type IChartApi } from 'lightweight-charts'
import { createPortfolioChartOptions, isInteractiveChartEnvironment } from '../../lib/chart-theme'

interface ChartContainerProps {
  height?: number
  title?: string
  subtitle?: string
  legend?: ReactNode
  headerControl?: ReactNode
  dataTable?: ReactNode
  onChartReady: (chart: IChartApi) => void | (() => void)
}

export function ChartContainer({
  height = 320,
  title,
  subtitle,
  legend,
  headerControl,
  dataTable,
  onChartReady,
}: ChartContainerProps) {
  const containerRef = useRef<HTMLDivElement | null>(null)
  const chartRef = useRef<IChartApi | null>(null)
  const onChartReadyRef = useRef(onChartReady)
  const initialHeightRef = useRef(height)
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
    <div data-no-pull>
      {(title || legend || headerControl) && (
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
        className={`transition-opacity duration-300 ${chartReady ? 'opacity-100' : 'opacity-0'}`}
        aria-hidden="true"
        inert
      />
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
