import { useState, type ReactNode } from 'react'
import { t } from '../../lib/messages'
import { th, thRight, td, tdRight } from '../../lib/styles'

export interface ChartDataRow {
  key: string
  cells: ReactNode[]
}

export interface ChartDataTableProps {
  caption: string
  columns: string[]
  rows: ChartDataRow[]
  maxRows?: number
}

export function ChartDataTable({ caption, columns, rows, maxRows = 48 }: ChartDataTableProps) {
  const [page, setPage] = useState(0)
  const size = Math.max(1, maxRows)
  const pages = Math.ceil(rows.length / size)
  const index = Math.min(page, Math.max(0, pages - 1))
  const visible = rows.slice(index * size, (index + 1) * size)

  return (
    <details className="mt-3 rounded-lg border border-zinc-800 bg-zinc-950/30 text-sm">
      <summary className="cursor-pointer px-3 py-2 font-medium text-zinc-300">
        {t('chart.showData')}
      </summary>
      <div className="border-t border-zinc-800 p-3">
        {pages > 1 && <div className="mb-2 flex items-center justify-between gap-2">
          <button type="button" className="text-ui-action" disabled={!index} onClick={() => setPage(index - 1)}>{t('ui.previous')}</button>
          <span role="status">{index + 1} / {pages}</span>
          <button type="button" className="text-ui-action" disabled={index >= pages - 1} onClick={() => setPage(index + 1)}>{t('ui.next')}</button>
        </div>}
        <div key={index} role="region" aria-label={caption} tabIndex={0} className="metric-list max-h-80 overflow-auto">
          <table className="w-full">
            <caption className="sr-only">{caption}</caption>
            <thead className="sticky top-0 bg-zinc-950">
              <tr>
                {columns.map((column, index) => (
                  <th key={column} scope="col" className={index ? thRight : th}>{column}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {visible.map((row) => (
                <tr key={row.key} className="border-b border-zinc-800/50 last:border-0">
                  {row.cells.map((cell, index) => (
                    <td data-label={index ? columns[index] : undefined} key={`${row.key}:${columns[index] ?? index}`} className={`${index ? tdRight : td} whitespace-nowrap text-zinc-300`}>
                      {cell}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
    </details>
  )
}
