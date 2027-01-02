import clsx from 'clsx'
import { type ReactNode, useEffect, useId, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { t } from '../../lib/messages'
import { IconClose } from './icons'
import { useDialogFocus } from './use-dialog-focus'

interface ModalProps {
  open: boolean
  onClose: () => void
  title: string
  children: ReactNode
  footer?: ReactNode
  variant?: 'sheet' | 'editor'
  size?: 'sm' | 'md' | 'lg' | 'xl' | '2xl'
}

const sizeClasses = {
  sm: 'max-w-sm',
  md: 'max-w-md',
  lg: 'max-w-lg',
  xl: 'max-w-xl',
  '2xl': 'max-w-2xl',
} as const

export function Modal({ open, onClose, title, children, footer, variant, size = 'md' }: ModalProps) {
  const titleId = useId()
  const panelRef = useRef<HTMLDivElement | null>(null)
  const [mounted, setMounted] = useState(false)
  const [visible, setVisible] = useState(false)

  useEffect(() => {
    if (open) {
      setMounted(true)
      // Trigger enter animation on next frame
      let enterFrame: number | undefined
      const mountFrame = requestAnimationFrame(() => {
        enterFrame = requestAnimationFrame(() => setVisible(true))
      })

      return () => {
        cancelAnimationFrame(mountFrame)
        if (enterFrame != null) cancelAnimationFrame(enterFrame)
      }
    } else {
      setVisible(false)
      // Fallback for environments where transitionend doesn't fire (e.g. jsdom)
      const timeout = setTimeout(() => setMounted(false), 250)
      return () => clearTimeout(timeout)
    }
  }, [open])

  // The software keyboard can shrink the visual viewport without changing 100dvh.
  useEffect(() => {
    const viewport = window.visualViewport
    const root = panelRef.current?.parentElement
    if (!viewport || !root || !mounted || !open || variant !== 'editor') return
    function fitEditor() {
      if (!viewport || !root || viewport.scale !== 1) return
      root.style.top = viewport.offsetTop + 'px'
      root.style.height = viewport.height + 'px'
      if (document.activeElement instanceof HTMLElement && root.contains(document.activeElement)) {
        document.activeElement.scrollIntoView?.({ block: 'nearest' })
      }
    }
    fitEditor()
    viewport.addEventListener('resize', fitEditor)
    viewport.addEventListener('scroll', fitEditor)
    return () => {
      viewport.removeEventListener('resize', fitEditor)
      viewport.removeEventListener('scroll', fitEditor)
    }
  }, [mounted, open, variant])

  function handleTransitionEnd() {
    if (!open && !visible) setMounted(false)
  }

  useEffect(() => {
    if (!open || !mounted) return undefined
    const previousOverflow = document.body.style.overflow
    const portalRoot = panelRef.current?.parentElement
    const backgroundElements = portalRoot
      ? Array.from(document.body.children).filter((element) => element !== portalRoot)
      : []
    const previousBackgroundState = backgroundElements.map((element) => ({
      element,
      ariaHidden: element.getAttribute('aria-hidden'),
      inert: element.hasAttribute('inert'),
    }))

    document.body.style.overflow = 'hidden'
    for (const element of backgroundElements) {
      element.setAttribute('aria-hidden', 'true')
      element.setAttribute('inert', '')
    }

    return () => {
      document.body.style.overflow = previousOverflow
      for (const { element, ariaHidden, inert } of previousBackgroundState) {
        if (ariaHidden == null) element.removeAttribute('aria-hidden')
        else element.setAttribute('aria-hidden', ariaHidden)
        if (!inert) element.removeAttribute('inert')
      }
    }
  }, [mounted, open])

  useDialogFocus(panelRef, open && mounted, onClose)

  if (!mounted) return null

  return createPortal(
    <div className={clsx("modal-root fixed inset-0 z-50 flex items-center justify-center p-4", variant)}>
      <div
        className={clsx(
          'fixed inset-0 bg-black/60 backdrop-blur-sm transition-opacity duration-200',
          visible ? 'opacity-100' : 'opacity-0',
        )}
        onClick={onClose}
        aria-hidden="true"
      />
      <div
        ref={panelRef}
        className={clsx(
          'relative flex max-h-[calc(100vh-2rem)] w-full flex-col overflow-hidden rounded-2xl border border-zinc-800 bg-zinc-900 shadow-2xl transition-[opacity,transform] duration-200 ease-out',
          sizeClasses[size],
          visible ? 'scale-100 opacity-100' : 'scale-95 opacity-0',
        )}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-hidden={open ? undefined : true}
        tabIndex={-1}
        onClick={(event) => event.stopPropagation()}
        onTransitionEnd={handleTransitionEnd}
      >
        <div className="flex items-center justify-between gap-2 border-b border-zinc-800 px-6 py-4">
          <h3 id={titleId} className="text-lg font-semibold">{title}</h3>
          <button
            type="button"
            onClick={onClose}
            className="rounded-lg p-2 text-zinc-400 hover:bg-zinc-800 hover:text-zinc-200 transition-colors"
            aria-label={t('common.close')}
          >
            <IconClose />
          </button>
        </div>
        <div className="overflow-y-auto px-6 py-5">{children}</div>
        {footer && (
          <div className="flex justify-end gap-3 border-t border-zinc-800 px-6 py-4">{footer}</div>
        )}
      </div>
    </div>,
    document.body,
  )
}
