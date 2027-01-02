import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { IconClose } from './icons'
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
  const opener = useRef<HTMLElement | null>(null)
  useEffect(() => {
    // Restore after the modal releases inert and its own focus trap.
    if (open || !opener.current) return
    const row = opener.current
    opener.current = null
    if (!row.isConnected) return
    row.focus({ preventScroll: true })
    row.scrollIntoView?.({ block: 'nearest' })
  }, [open])
  if (!token || !open) return null
  return <DetailPanel key={token} onClose={row => {
    opener.current = row
    onClose()
  }}>{children}</DetailPanel>
}

function DetailPanel({ onClose, children }: { onClose: (row: HTMLElement | null) => void; children: ReactNode }) {
  const anchor = useRef<HTMLSpanElement>(null)
  const [docked, setDocked] = useState(false)
  useLayoutEffect(() => {
    const grid = anchor.current?.parentElement
    if (!grid) return
    const row = grid.querySelector<HTMLElement>('tr[aria-selected="true"]')
    row?.focus({ preventScroll: true })
    // With a 16px gutter and 2:1 split, this leaves 840px inside the table border.
    const measure = () => setDocked(grid.clientWidth >= 1280)
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(measure)
    observer.observe(grid)
    return () => observer.disconnect()
  }, [])

  function dismiss() {
    const row = anchor.current?.parentElement?.querySelector<HTMLElement>('tr[aria-selected="true"]')
    onClose(row ?? null)
  }
  useLayoutEffect(() => {
    if (!docked) return
    function escape(event: KeyboardEvent) {
      if (event.key === 'Escape' && !document.querySelector('[aria-modal="true"]')) dismiss()
    }
    document.addEventListener('keydown', escape)
    return () => document.removeEventListener('keydown', escape)
  })

  return <>
    <span ref={anchor} hidden />
    {docked ? <aside className="selection-details" aria-label={t('ui.details')}>
      <div className="flex items-center justify-between gap-2">
        <h2 className="font-semibold">{t('ui.details')}</h2>
        <button type="button" className={btnGhost} onClick={dismiss} aria-label={t('common.close')}><IconClose /></button>
      </div>
      <AnimatePresence token="detail">{children}</AnimatePresence>
    </aside> : <Modal open onClose={dismiss} title={t('ui.details')} size="lg" variant="editor">{children}</Modal>}
  </>
}
