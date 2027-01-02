import { useState, type ReactNode } from 'react'
import { t } from '../../lib/messages'
import { btnGhost, btnPrimary, btnSecondary } from '../../lib/styles'
import { usePhone } from '../../hooks/use-phone'
import { Modal } from './Modal'

interface FilterBarProps {
  children: ReactNode
  activeCount: number
  onClear: () => void
  summary?: string
  collapsible?: boolean
}

export function FilterBar({ children, activeCount, onClear, summary, collapsible }: FilterBarProps) {
  const [open, setOpen] = useState(false)
  const phone = usePhone()
  const toggle = <button type="button" className={btnSecondary} aria-expanded={open} onClick={() => setOpen(!open)}>
    {t('ui.filters')}{activeCount > 0 && ' · ' + activeCount}
  </button>
  const clear = activeCount > 0 && <button type="button" className={btnGhost} onClick={onClear}>
    {t('ui.clear')} ({activeCount})
  </button>
  const fields = <div className="filter-fields">{children}</div>
  return (
    <div className={collapsible ? 'filters collapsible' : 'filters'}>
      <div className="filter-toggle">{toggle}</div>
      {phone ? open && <Modal open onClose={() => setOpen(false)} title={t('ui.filters')} variant="sheet"
        footer={<>{clear}<button className={btnPrimary} onClick={() => setOpen(false)}>{t('ui.apply')}</button></>}>
        {fields}
      </Modal> : <div className="filter-panel" data-open={open}>{fields}</div>}
      {clear}
      {summary && activeCount > 0 && <span className="text-xs text-ui-text-secondary">{summary}</span>}
    </div>
  )
}
