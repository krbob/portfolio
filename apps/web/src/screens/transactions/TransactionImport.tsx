import { TabBar } from '../../components/ui'
import { useLayoutEffect, useMemo, useRef, useState, type ReactNode, type FormEvent } from 'react'
import type { UseMutationResult } from '@tanstack/react-query'
import { ApiError } from '../../api/http'
import { ImportAuditPanel } from '../../components/ImportAuditPanel'
import type {
  CsvTransactionsImportPayload,
  ImportTransactionsPayload,
  ImportTransactionsPreviewResult,
  TransactionImportProfile,
} from '../../api/write-model'
import { t } from '../../lib/messages'
import { card } from '../../lib/styles'
import {
  buildImportResultMessage,
  normalizeOptionalValue,
  parseStructuredImportPayload,
  type ImportBatchMode,
  type ImportPreviewStatusFilter,
} from './transactions-helpers'
import { CsvTransactionImportForm } from './import/CsvTransactionImportForm'
import { StructuredTransactionImportForm } from './import/StructuredTransactionImportForm'

export interface TransactionImportProps {
  profileControls: ReactNode
  selectedImportProfile: TransactionImportProfile | null
  importProfileBlockingReason: string | null
  importProfileTemplate: string
  previewTransactionsCsvImportMutation: UseMutationResult<ImportTransactionsPreviewResult, Error, CsvTransactionsImportPayload>
  importTransactionsCsvMutation: UseMutationResult<
    { createdCount: number; skippedDuplicateCount: number },
    Error,
    CsvTransactionsImportPayload
  >
  previewTransactionsImportMutation: UseMutationResult<ImportTransactionsPreviewResult, Error, ImportTransactionsPayload>
  importTransactionsMutation: UseMutationResult<
    { createdCount: number; skippedDuplicateCount: number },
    Error,
    ImportTransactionsPayload
  >
}

export function TransactionImport({
  profileControls,
  selectedImportProfile,
  importProfileBlockingReason,
  importProfileTemplate,
  previewTransactionsCsvImportMutation,
  importTransactionsCsvMutation,
  previewTransactionsImportMutation,
  importTransactionsMutation,
}: TransactionImportProps) {
  const [importBatchMode, setImportBatchMode] = useState<ImportBatchMode>('csv')
  const [importCsv, setImportCsv] = useState('')
  const [importSkipDuplicates, setImportSkipDuplicates] = useState(true)
  const [importSourceFileName, setImportSourceFileName] = useState('')
  const [importSourceLabel, setImportSourceLabel] = useState('')
  const [importFeedback, setImportFeedback] = useState<string | null>(null)
  const [importError, setImportError] = useState<string | null>(null)
  const [importPreview, setImportPreview] = useState<ImportTransactionsPreviewResult | null>(null)
  const [importPreviewStatusFilter, setImportPreviewStatusFilter] = useState<ImportPreviewStatusFilter>('ALL')
  const [structuredImportJson, setStructuredImportJson] = useState('')
  const [structuredImportSkipDuplicates, setStructuredImportSkipDuplicates] = useState(true)
  const [structuredImportFeedback, setStructuredImportFeedback] = useState<string | null>(null)
  const [structuredImportError, setStructuredImportError] = useState<string | null>(null)
  const [structuredImportPreview, setStructuredImportPreview] = useState<ImportTransactionsPreviewResult | null>(null)
  const [structuredImportPreviewStatusFilter, setStructuredImportPreviewStatusFilter] =
    useState<ImportPreviewStatusFilter>('ALL')

  const profileSyncKey = JSON.stringify(selectedImportProfile)
  const [fileError, setFileError] = useState(false)
  const [reading, setReading] = useState(false)
  const fileRequest = useRef(0)
  const previewRequest = useRef(0)
  const saving = importTransactionsCsvMutation.isPending || importTransactionsMutation.isPending
  const importBlockedByPreview = !importPreview?.previewToken || importPreview.invalidRowCount > 0 ||
    (!importSkipDuplicates && importPreview.duplicateRowCount > 0)
  const structuredImportBlockedByPreview = !structuredImportPreview || structuredImportPreview.invalidRowCount > 0 ||
    (!structuredImportSkipDuplicates && structuredImportPreview.duplicateRowCount > 0)

  useLayoutEffect(() => {
    setImportSkipDuplicates(selectedImportProfile?.skipDuplicatesByDefault ?? true)
  }, [profileSyncKey, selectedImportProfile?.skipDuplicatesByDefault])

  useLayoutEffect(() => {
    previewRequest.current++
    setImportPreview(null)
    setStructuredImportPreview(null)
    setImportError(null)
    setStructuredImportError(null)
    setImportPreviewStatusFilter('ALL')
    setStructuredImportPreviewStatusFilter('ALL')
  }, [importBatchMode, profileSyncKey, importProfileBlockingReason, importCsv, importSkipDuplicates,
    importSourceFileName, importSourceLabel, structuredImportJson, structuredImportSkipDuplicates])

  function changeCsv(text: string) {
    fileRequest.current++
    setFileError(false)
    setReading(false)
    setImportCsv(text)
    setImportError(null)
    setImportFeedback(null)
  }

  async function loadCsv(file: File) {
    const request = ++fileRequest.current
    previewRequest.current++
    setFileError(false)
    setReading(true)
    setImportError(null)
    setImportPreview(null)
    setImportCsv('')
    setImportFeedback(null)
    setImportSourceFileName(file.name)
    try {
      const text = await file.text()
      if (request === fileRequest.current) setImportCsv(text)
    } catch {
      if (request === fileRequest.current) setFileError(true)
    } finally {
      if (request === fileRequest.current) setReading(false)
    }
  }

  const visibleImportPreviewRows = useMemo(() => {
    if (importPreview == null || importPreviewStatusFilter === 'ALL') {
      return importPreview?.rows ?? []
    }

    return importPreview.rows.filter((row) => row.status === importPreviewStatusFilter)
  }, [importPreview, importPreviewStatusFilter])

  const visibleStructuredImportPreviewRows = useMemo(() => {
    if (structuredImportPreview == null || structuredImportPreviewStatusFilter === 'ALL') {
      return structuredImportPreview?.rows ?? []
    }

    return structuredImportPreview.rows.filter((row) => row.status === structuredImportPreviewStatusFilter)
  }, [structuredImportPreview, structuredImportPreviewStatusFilter])

  function handleImportPreview() {
    if (reading || saving || importProfileBlockingReason || !importCsv.trim()) return
    const request = ++previewRequest.current
    setImportPreview(null)
    setImportFeedback(null)
    setImportError(null)

    if (selectedImportProfile == null) {
      setImportPreview(null)
      setImportError(importProfileBlockingReason ?? t('import.saveProfileBeforePreview'))
      return
    }

    previewTransactionsCsvImportMutation.mutate(
      {
        profileId: selectedImportProfile.id,
        csv: importCsv,
        skipDuplicates: importSkipDuplicates,
        sourceFileName: normalizeOptionalValue(importSourceFileName),
        sourceLabel: normalizeOptionalValue(importSourceLabel),
      },
      {
        onSuccess: (result) => {
          if (request !== previewRequest.current) return
          if (!result.previewToken) {
            setImportError(t('import.missingToken'))
            return
          }
          setImportPreview(result)
        },
        onError: (error) => {
          if (request !== previewRequest.current) return
          setImportError(error instanceof ApiError && error.status === 400
            ? t('import.checkCsv')
            : t('import.previewFailed'))
        },
      },
    )
  }

  function handleImportSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (reading || saving || !importPreview?.previewToken || importBlockedByPreview || importProfileBlockingReason || previewTransactionsCsvImportMutation.isPending) return
    setImportPreview(null)
    setImportFeedback(null)
    setImportError(null)

    if (selectedImportProfile == null) {
      setImportError(importProfileBlockingReason ?? t('import.saveProfileBeforeImport'))
      return
    }

    importTransactionsCsvMutation.mutate(
      {
        expectedPreviewToken: importPreview.previewToken,
        profileId: selectedImportProfile.id,
        csv: importCsv,
        skipDuplicates: importSkipDuplicates,
        sourceFileName: normalizeOptionalValue(importSourceFileName),
        sourceLabel: normalizeOptionalValue(importSourceLabel),
      },
      {
        onSuccess: (result) => {
          setImportFeedback(buildImportResultMessage(result.createdCount, result.skippedDuplicateCount))
          setImportCsv('')
          setImportSourceFileName('')
          setImportSourceLabel('')
          setImportPreview(null)
        },
        onError: (error) => {
          setImportError(error instanceof ApiError && error.status === 409
            ? t('import.previewChanged')
            : t('import.importFailed'))
        },
      },
    )
  }

  function handleStructuredImportPreview() {
    if (saving || !structuredImportJson.trim()) return
    const request = ++previewRequest.current
    setStructuredImportPreview(null)
    setStructuredImportFeedback(null)
    setStructuredImportError(null)

    try {
      const payload = parseStructuredImportPayload(structuredImportJson, structuredImportSkipDuplicates)
      previewTransactionsImportMutation.mutate(payload, {
        onSuccess: (result) => {
          if (request === previewRequest.current) setStructuredImportPreview(result)
        },
        onError: (error) => {
          if (request === previewRequest.current) setStructuredImportError(error.message)
        },
      })
    } catch (error) {
      setStructuredImportPreview(null)
      setStructuredImportError(error instanceof Error ? error.message : t('import.previewFailed'))
    }
  }

  function handleStructuredImportSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (saving || structuredImportBlockedByPreview || previewTransactionsImportMutation.isPending) return
    setStructuredImportPreview(null)
    setStructuredImportFeedback(null)
    setStructuredImportError(null)

    try {
      const payload = parseStructuredImportPayload(structuredImportJson, structuredImportSkipDuplicates)
      importTransactionsMutation.mutate(payload, {
        onSuccess: (result) => {
          setStructuredImportFeedback(buildImportResultMessage(result.createdCount, result.skippedDuplicateCount))
          setStructuredImportJson('')
          setStructuredImportPreview(null)
        },
        onError: (error) => {
          setStructuredImportError(error.message)
        },
      })
    } catch (error) {
      setStructuredImportError(error instanceof Error ? error.message : t('import.importFailed'))
    }
  }

  return (
    <>
      <section className={card}>
        <fieldset disabled={saving} className="min-w-0 space-y-4">
          <TabBar<ImportBatchMode> idBase="transactions-import-mode" ariaLabel={t('import.batchModeLabel')}
            value={importBatchMode} tabs={[
              { value: 'csv', label: t('import.csvWithProfile') },
              { value: 'structured', label: t('import.structuredJson') },
            ]} onChange={mode => {
              if (mode === importBatchMode || saving) return
              fileRequest.current++
              setFileError(false)
              setReading(false)
              setImportBatchMode(mode)
              setImportFeedback(null)
              setStructuredImportFeedback(null)
            }} />
        {importBatchMode === 'csv' && <>
          <label className="block cursor-pointer rounded-ui-control focus-within:ring-2 focus-within:ring-ui-action">
            <span className="inline-flex min-h-11 items-center rounded-ui-control border border-ui-border-strong px-4 text-sm text-ui-action">{t('ui.csv')}</span>
            <input className="sr-only" type="file" accept=".csv,text/csv,text/plain" onChange={event => {
              const file = event.target.files?.[0]
              event.target.value = ''
              if (file) void loadCsv(file)
            }} />
          </label>
          {profileControls}
        </>}
        {importBatchMode === 'csv' ? (
          <CsvTransactionImportForm
            selectedImportProfile={selectedImportProfile}
            importProfileBlockingReason={importProfileBlockingReason}
            importProfileTemplate={importProfileTemplate}
            importCsv={importCsv}
            importSkipDuplicates={importSkipDuplicates}
            importSourceFileName={importSourceFileName}
            importSourceLabel={importSourceLabel}
            importBlockedByPreview={importBlockedByPreview}
            importPreview={importPreview}
            importPreviewStatusFilter={importPreviewStatusFilter}
            visibleImportPreviewRows={visibleImportPreviewRows}
            importFeedback={importFeedback}
            importErrorMessage={fileError ? t('ui.csvReadError') : importError}
            previewPending={reading || previewTransactionsCsvImportMutation.isPending}
            importPending={importTransactionsCsvMutation.isPending}
            onSubmit={handleImportSubmit}
            onPreview={handleImportPreview}
            onImportCsvChange={changeCsv}
            onSkipDuplicatesChange={setImportSkipDuplicates}
            onSourceFileNameChange={setImportSourceFileName}
            onSourceLabelChange={setImportSourceLabel}
            onPreviewStatusFilterChange={setImportPreviewStatusFilter}
          />
        ) : (
          <StructuredTransactionImportForm
            structuredImportJson={structuredImportJson}
            structuredImportSkipDuplicates={structuredImportSkipDuplicates}
            structuredImportBlockedByPreview={structuredImportBlockedByPreview}
            structuredImportPreview={structuredImportPreview}
            structuredImportPreviewStatusFilter={structuredImportPreviewStatusFilter}
            visibleStructuredImportPreviewRows={visibleStructuredImportPreviewRows}
            structuredImportFeedback={structuredImportFeedback}
            structuredImportErrorMessage={structuredImportError}
            previewPending={previewTransactionsImportMutation.isPending}
            importPending={importTransactionsMutation.isPending}
            onSubmit={handleStructuredImportSubmit}
            onPreview={handleStructuredImportPreview}
            onStructuredImportJsonChange={text => { setStructuredImportFeedback(null); setStructuredImportJson(text) }}
            onSkipDuplicatesChange={setStructuredImportSkipDuplicates}
            onPreviewStatusFilterChange={setStructuredImportPreviewStatusFilter}
          />
        )}
        </fieldset>
      </section>

      <section className={card}>
        <ImportAuditPanel
          title={t('import.recentImports')}
          description={t('import.recentImportsDescription')}
          limit={8}
        />
      </section>
    </>
  )
}
