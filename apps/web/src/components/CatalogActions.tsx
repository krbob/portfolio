import { useUnsavedChanges } from '../lib/unsaved-changes'
import { useState, type ReactNode } from 'react'
import { t } from '../lib/messages'
import { btnPrimary, btnSecondary } from '../lib/styles'
import { Modal } from './ui/Modal'

export interface CatalogEditorProps {
  onClose: () => void
  onCancel?: () => void
  onDirty?: (dirty: boolean) => void
}

export function CatalogActions({ selected, add, edit, render }: {
  selected?: string
  add: string
  edit: string
  render: (id: string | null, editor: CatalogEditorProps) => ReactNode
}) {
  const [editor, setEditor] = useState<{ title: string; id: string | null }>()
  const [dirty, setDirty] = useState(false)
  useUnsavedChanges(dirty)
  function close() {
    setDirty(false)
    setEditor(undefined)
  }
  function cancel() {
    if (!dirty || window.confirm(t('ui.discard'))) close()
  }
  return (
    <div className="mb-3 flex flex-wrap gap-2">
      <button type="button" onClick={() => setEditor({ title: add, id: null })} className={btnPrimary}>+ {add}</button>
      {selected && <button type="button" className={btnSecondary} onClick={() => setEditor({ title: edit, id: selected })}>{edit}</button>}
      {editor !== undefined && <Modal open onClose={cancel} variant="editor" size="2xl" title={editor.title}>
        {render(editor.id, { onClose: close, onCancel: cancel, onDirty: setDirty })}
      </Modal>}
    </div>
  )
}

export function CatalogFallback({ children, retry }: { children: ReactNode; retry: () => void }) {
  return <>
    <p className="mb-3 text-ui-highlight">{t('ui.noQuotes')} <button className={btnSecondary} onClick={retry}>{t('common.retry')}</button></p>
    {children}
  </>
}
