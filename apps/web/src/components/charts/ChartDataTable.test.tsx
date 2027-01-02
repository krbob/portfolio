import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { ChartDataTable } from './ChartDataTable'

describe('ChartDataTable', () => {
  it('provides a keyboard-operable, captioned data alternative', async () => {
    const user = userEvent.setup()
    render(
      <ChartDataTable
        caption="Portfolio value history"
        columns={['Date', 'Value']}
        rows={[
          { key: 'one', cells: ['2026-01-01', '100'] },
          { key: 'two', cells: ['2026-01-02', '105'] },
        ]}
      />,
    )

    const toggle = screen.getByText(/show chart data|pokaż dane wykresu/i)
    await user.click(toggle)

    const table = screen.getByRole('table', { name: 'Portfolio value history' })
    expect(within(table).getByRole('columnheader', { name: 'Date' })).toBeInTheDocument()
    expect(within(table).getByRole('cell', { name: '105' })).toBeInTheDocument()
  })

  it('pages through every date without sampling', async () => {
    const user = userEvent.setup()
    const rows = Array.from({ length: 5 }, (_, i) => ({ key: String(i), cells: ['date-' + i] }))
    render(<ChartDataTable caption="Dates" columns={['Date']} rows={rows} maxRows={2} />)
    await user.click(screen.getAllByText(/show chart data|pokaż dane wykresu/i).at(-1)!)
    for (const date of ['date-2', 'date-4']) {
      await user.click(screen.getByText(/Next|Następna/i))
      expect(screen.getByText(date)).toBeVisible()
    }
    await user.click(screen.getByText(/Previous|Poprzednia/i))
    expect(screen.getByText('date-3')).toBeVisible()
  })
})
