import { useState, type ReactNode } from 'react'
import { usePhone } from '../../hooks/use-phone'
import { t } from '../../lib/messages'
import { btnGhost } from '../../lib/styles'
import { AnimatePresence } from './AnimatePresence'
import { Modal } from './Modal'

export function InvestorTable({ children }: { children: ReactNode }) {
  const [sort, setSort] = useState(false)
  return <div className="investor-table">
    <button className={btnGhost} type="button" aria-expanded={sort} onClick={() => setSort(!sort)}>
      {t('ui.sort')} ↕
    </button>
    {children}
  </div>
}

export function SelectionDetails({ token, open, onClose, children }: {
  token?: string | null
  open: boolean
  onClose: () => void
  children: ReactNode
}) {
  const phone = usePhone()
  if (!token) return null
  if (phone) return open && <Modal open onClose={onClose} title={t('ui.details')} variant="editor">{children}</Modal>
  return <div tabIndex={0} role="region" aria-label={t('ui.details')} className="selection-details">
    <AnimatePresence token={token}>{children}</AnimatePresence>
  </div>
}
