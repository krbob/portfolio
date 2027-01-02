import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { PortfolioAllocationSummary } from '../api/read-model'
import { I18nProvider } from '../lib/i18n'
import { ContributionPlannerPanel } from './ContributionPlannerPanel'

const { mutate, reset, plan } = vi.hoisted(() => ({ mutate: vi.fn(), reset: vi.fn(), plan: vi.fn() }))
vi.mock('../hooks/use-read-model', () => ({
  usePortfolioContributionPlan: (amount: string | null) => {
    plan(amount)
    return {}
  },
  usePortfolioManualContributionPreview: () => ({ mutate, reset }),
}))

afterEach(() => {
  cleanup()
  vi.clearAllMocks()
})

function setup() {
  render(
    <I18nProvider localeOverride="en-GB">
      <ContributionPlannerPanel allocation={{ configured: true, buckets: [] } as unknown as PortfolioAllocationSummary} />
    </I18nProvider>,
  )
  fireEvent.click(screen.getByRole('button', { name: 'Split manually instead' }))
  return {
    change: (field: string, value: string) => fireEvent.change(screen.getByLabelText(field), { target: { value } }),
    submit: () => fireEvent.click(screen.getByRole('button', { name: 'Preview post-contribution mix' })),
  }
}

describe('Contribution amounts', () => {
  it.each([['Equities', '-15'], ['Bonds', '1.2.3'], ['Cash', '10abc'], ['Cash', '1,234'], ['Bonds', '1e3']])(
    'keeps the original %s entry %s visible and blocks submission even with another valid amount',
    (field, invalid) => {
      const { change, submit } = setup()
      change('Equities', '120')
      change('Bonds', '100')
      change(field, invalid)
      submit()
      const input = screen.getByLabelText(field)
      expect(input).toHaveValue(invalid)
      expect(input).toHaveAttribute('aria-invalid', 'true')
      expect(input).toHaveAccessibleDescription(/two decimal places/)
      expect(mutate).not.toHaveBeenCalled()
      change(field, '12.30')
      expect(input).toHaveAttribute('aria-invalid', 'false')
      submit()
      expect(mutate).toHaveBeenCalledOnce()
    },
  )

  it('accepts comma and dot decimals, treats empty buckets as zero and blocks a zero total', () => {
    const { change, submit } = setup()
    change('Cash', '00.00')
    submit()
    expect(mutate).not.toHaveBeenCalled()
    expect(screen.getByRole('alert')).toHaveTextContent(/positive total/)
    change('Equities', '0012,5')
    change('Cash', '0.01')
    submit()
    expect(mutate).toHaveBeenCalledWith({ equitiesAmountPln: '12.50', bondsAmountPln: '0.00', cashAmountPln: '0.01' })
  })

  it('rejects a negative amount in the suggested planner without removing its sign', () => {
    const { change } = setup()
    change('Contribution amount', '-500')
    fireEvent.click(screen.getByRole('button', { name: 'Calculate contribution plan' }))
    expect(screen.getByLabelText('Contribution amount')).toHaveValue('-500')
    expect(screen.getByRole('alert')).toHaveTextContent(/positive PLN amount/)
    expect(plan).toHaveBeenLastCalledWith(null)
  })
})
