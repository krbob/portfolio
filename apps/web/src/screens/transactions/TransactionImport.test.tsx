import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { I18nProvider } from '../../lib/i18n'
import { TransactionImport, type TransactionImportProps } from './TransactionImport'

vi.mock('../../components/ImportAuditPanel', () => ({ ImportAuditPanel: () => null }))
afterEach(cleanup)

const valid = { totalRowCount: 1, importableRowCount: 1, duplicateRowCount: 0, invalidRowCount: 0, rows: [] }

function setup() {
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
    return <I18nProvider localeOverride="en-GB"><TransactionImport {...props} /></I18nProvider>
  }
  const view = render(withRevision('1'))
  const updateProfile = () => view.rerender(withRevision('2'))
  const preview = () => fireEvent.click(screen.getByRole('button', { name: 'Preview import' }))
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
    expect(csvSave.mock.calls[0][0]).toEqual(csvPreview.mock.calls[2][0])
    expect(submit()).toBeDisabled()
    act(() => csvSave.mock.calls[0][1].onSuccess({ createdCount: 1, skippedDuplicateCount: 0 }))
    expect(screen.getByRole('status')).toHaveTextContent('1')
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
