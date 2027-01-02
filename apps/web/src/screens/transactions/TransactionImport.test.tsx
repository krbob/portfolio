import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '../../api/http'
import { I18nProvider } from '../../lib/i18n'
import { TransactionImport, type TransactionImportProps } from './TransactionImport'

vi.mock('../../components/ImportAuditPanel', () => ({ ImportAuditPanel: () => null }))
afterEach(cleanup)

const valid = { previewToken: 'revision-a', duplicateExistingCount: 0, duplicateBatchCount: 0, totalRowCount: 1, importableRowCount: 1, duplicateRowCount: 0, invalidRowCount: 0, rows: [] }

function setup(locale = 'en-GB') {
  const csvPreview = vi.fn()
  const csvSave = vi.fn()
  const jsonPreview = vi.fn()
  const jsonSave = vi.fn()
  const withRevision = (updatedAt: string) => {
    const props = {
      profileControls: null,
      selectedImportProfile: { id: 'p', updatedAt, name: 'Broker', skipDuplicatesByDefault: true },
      importProfileBlockingReason: null, importProfileTemplate: '',
      previewTransactionsCsvImportMutation: { mutate: csvPreview },
      importTransactionsCsvMutation: { mutate: csvSave },
      previewTransactionsImportMutation: { mutate: jsonPreview },
      importTransactionsMutation: { mutate: jsonSave },
    } as unknown as TransactionImportProps
    return <I18nProvider localeOverride={locale}><TransactionImport {...props} /></I18nProvider>
  }
  const view = render(withRevision('1'))
  const updateProfile = () => view.rerender(withRevision('2'))
  const preview = () => fireEvent.click(screen.getByRole('button', { name: locale === 'pl-PL' ? 'Podgląd importu' : 'Preview import' }))
  const change = (value: string) => fireEvent.change(view.container.querySelector('textarea')!, { target: { value } })
  const submit = () => view.container.querySelector<HTMLButtonElement>('[type=submit]')!
  return { csvPreview, csvSave, jsonPreview, jsonSave, updateProfile, change, preview, submit }
}

describe('Transaction import preview', () => {
  it('rejects late previews, including changes to the same saved profile and A → B → A edits', () => {
    const { csvPreview, csvSave, updateProfile, change, preview, submit } = setup()
    change('a')
    expect(submit()).toBeDisabled()
    fireEvent.submit(submit().form!)
    expect(csvSave).not.toHaveBeenCalled()
    preview()
    updateProfile()
    act(() => csvPreview.mock.calls[0][1].onSuccess(valid))
    expect(submit()).toBeDisabled()
    preview()
    change('b')
    change('a')
    act(() => csvPreview.mock.calls[1][1].onSuccess(valid))
    expect(submit()).toBeDisabled()
    preview()
    act(() => csvPreview.mock.calls[2][1].onSuccess(valid))
    expect(submit()).toBeEnabled()
    fireEvent.click(submit())
    expect(csvSave.mock.calls[0][0]).toEqual({ ...csvPreview.mock.calls[2][0], expectedPreviewToken: valid.previewToken })
    expect(submit()).toBeDisabled()
    act(() => csvSave.mock.calls[0][1].onSuccess({ createdCount: 1, skippedDuplicateCount: 0 }))
    expect(screen.getByRole('status')).toHaveTextContent('1')
  })

  it('requires a new preview after a server conflict and never submits without a token', () => {
    const { csvPreview, csvSave, change, preview, submit } = setup()
    change('input')
    preview()
    act(() => csvPreview.mock.calls[0][1].onSuccess({ ...valid, previewToken: null }))
    expect(submit()).toBeDisabled()
    expect(screen.getByRole('alert')).toHaveTextContent(/Update the server/)
    preview()
    act(() => csvPreview.mock.calls[1][1].onSuccess(valid))
    fireEvent.click(submit())
    act(() => csvSave.mock.calls[0][1].onError(new ApiError('stale', 409)))
    expect(screen.getByRole('alert')).toHaveTextContent(/preview the import again/)
    expect(submit()).toBeDisabled()
    preview()
    act(() => csvPreview.mock.calls[2][1].onSuccess({ ...valid, previewToken: 'revision-b' }))
    fireEvent.click(submit())
    expect(csvSave.mock.calls[1][0]).toMatchObject({ csv: 'input', expectedPreviewToken: 'revision-b' })
  })

  it('shows resolved values and localized CSV issues in Polish', () => {
    const { csvPreview, change, preview, submit } = setup('pl-PL')
    change('input')
    preview()
    act(() => csvPreview.mock.calls[0][1].onSuccess({
      ...valid, totalRowCount: 2, invalidRowCount: 1,
      rows: [
        { rowNumber: 2, status: 'IMPORTABLE', message: 'Ready to import.', accountName: 'IKE',
          instrumentName: 'World ETF', type: 'BUY', grossAmount: '100.50', currency: 'USD' },
        { rowNumber: 3, status: 'INVALID', message: 'Missing header', issueCode: 'MISSING_HEADER', issueField: 'Ticker' },
      ],
    }))
    expect(screen.getByText('IKE · World ETF')).toBeVisible()
    expect(screen.getByText(/Wiersz 2 · Kupno/)).toHaveTextContent('100,50 USD')
    expect(screen.getByText('Gotowy do importu')).toBeVisible()
    expect(screen.getByText(/Brakuje kolumny „Ticker”/)).toBeVisible()
    expect(screen.queryByText(/Ready to import|Missing header/)).not.toBeInTheDocument()
    expect(submit()).toBeDisabled()
  })

  it('keeps the most recently selected CSV and invalidates it when the format changes', async () => {
    const { csvPreview, preview, submit } = setup()
    const file = screen.getByLabelText('Choose CSV file')
    let resolve!: (value: string) => void
    const slow = new Promise<string>(done => { resolve = done })
    fireEvent.change(file, { target: { files: [{ name: 'old.csv', text: () => slow }] } })
    await act(async () => {
      fireEvent.change(file, { target: { files: [{ name: 'new.csv', text: async () => 'new' }] } })
      resolve('old')
    })
    preview()
    expect(csvPreview.mock.calls[0][0]).toMatchObject({ csv: 'new', sourceFileName: 'new.csv' })
    fireEvent.click(screen.getByRole('tab', { name: 'Structured JSON' }))
    act(() => csvPreview.mock.calls[0][1].onSuccess(valid))
    fireEvent.click(screen.getByRole('tab', { name: 'CSV with profile' }))
    expect(submit()).toBeDisabled()
  })

  it('requires a current structured preview and blocks invalid and unskipped duplicate rows', () => {
    const { jsonSave, jsonPreview, change, preview, submit } = setup()
    fireEvent.click(screen.getByRole('tab', { name: 'Structured JSON' }))
    change('[{}]')
    fireEvent.submit(submit().form!)
    expect(jsonSave).not.toHaveBeenCalled()
    preview()
    act(() => jsonPreview.mock.calls[0][1].onSuccess({ ...valid, invalidRowCount: 1 }))
    expect(submit()).toBeDisabled()
    preview()
    act(() => jsonPreview.mock.calls[1][1].onSuccess(valid))
    expect(submit()).toBeEnabled()
    fireEvent.click(screen.getByRole('checkbox'))
    expect(submit()).toBeDisabled()
    preview()
    act(() => jsonPreview.mock.calls[2][1].onSuccess({ ...valid, duplicateRowCount: 1 }))
    expect(submit()).toBeDisabled()
  })
})
