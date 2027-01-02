import { useState, type ReactNode } from 'react'
import { t } from '../lib/messages'
import { btnPrimary, btnSecondary } from '../lib/styles'
import { Modal } from './ui/Modal'

export function CatalogActions({ selected, add, edit, render }: {
  selected?: string
  add: string
  edit: string
  render: (id: string | null, close: () => void) => ReactNode
}) {
  const [editor, setEditor] = useState<{ title: string; form: ReactNode }>()
  const close = () => setEditor(undefined)
  return (
    <div className="mb-3 flex flex-wrap gap-2">
      <button type="button" onClick={() => setEditor({ title: add, form: render(null, close) })} className={btnPrimary}>+ {add}</button>
      {selected && <button type="button" className={btnSecondary} onClick={() => setEditor({ title: edit, form: render(selected, close) })}>{edit}</button>}
      {editor !== undefined && <Modal open onClose={close} variant="editor" size="2xl" title={editor.title}>
        {editor.form}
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
