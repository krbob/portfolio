import { onlineManager, useQueryClient, type QueryFilters } from '@tanstack/react-query'
import { useEffect, useState, type RefObject } from 'react'
import { useToast } from '../../hooks/use-toast'
import { t } from '../../lib/messages'

const THRESHOLD = 80
const EXCLUDED = 'input, textarea, select, button, a, [contenteditable], [role="dialog"], [role="slider"], canvas, [data-no-pull]'

// Recheck the UI build separately. A gesture should not restart session bootstrapping.
const viewQueries: QueryFilters = {
  type: 'active',
  predicate: ({ queryKey }) => !['auth-session', 'app-meta', 'web-build'].includes(String(queryKey[0])),
}

function canPull(main: HTMLElement, target: EventTarget | null) {
  if (!(target instanceof Element) || target.closest(EXCLUDED)) return false
  if (window.innerWidth >= 1024 || window.scrollY > 0 || main.scrollTop > 0) return false
  if (window.visualViewport && window.visualViewport.scale > 1) return false
  for (let node: Element | null = target; node && node !== main; node = node.parentElement) {
    if (node.scrollHeight > node.clientHeight && /auto|scroll/.test(getComputedStyle(node).overflowY)) return false
  }
  return true
}

export function PullToRefresh({ mainRef }: { mainRef: RefObject<HTMLElement | null> }) {
  const client = useQueryClient()
  const { error } = useToast()
  const [distance, setDistance] = useState(0)
  const [refreshing, setRefreshing] = useState(false)

  useEffect(() => {
    const main = mainRef.current
    if (!main) return
    let start: { x: number; y: number } | undefined
    let pull = 0
    let busy = false

    function reset() {
      start = undefined
      pull = 0
      setDistance(0)
    }

    const onStart = (event: TouchEvent) => {
      reset()
      if (!busy && event.touches.length === 1 && canPull(main, event.target)) {
        start = { x: event.touches[0].clientX, y: event.touches[0].clientY }
      }
    }

    const onMove = (event: TouchEvent) => {
      if (!start) return
      if (event.touches.length !== 1 || !event.cancelable || window.scrollY > 0 || main.scrollTop > 0) {
        return reset()
      }
      const dx = Math.abs(event.touches[0].clientX - start.x)
      const dy = event.touches[0].clientY - start.y
      if (!pull && Math.max(dx, Math.abs(dy)) < 5) return
      if (dy <= dx) return reset()
      event.preventDefault()
      pull = dy
      setDistance(dy)
    }

    async function onEnd() {
      const ready = pull >= THRESHOLD
      reset()
      if (!ready) return
      if (!onlineManager.isOnline() || !navigator.onLine) {
        error(t('mobile.refreshOffline'))
        return
      }
      busy = true
      setRefreshing(true)
      try {
        void client.refetchQueries({ type: 'active', queryKey: ['web-build'] }, { cancelRefetch: false })
        await client.refetchQueries(viewQueries, { cancelRefetch: false })
        if (client.getQueryCache().findAll(viewQueries).some(query => query.state.status === 'error')) {
          error(t('mobile.refreshFailed'))
        }
      } finally {
        busy = false
        setRefreshing(false)
      }
    }

    main.addEventListener('touchstart', onStart, { passive: true })
    main.addEventListener('touchmove', onMove, { passive: false })
    main.addEventListener('touchend', onEnd)
    main.addEventListener('touchcancel', reset)
    document.addEventListener('visibilitychange', reset)
    return () => {
      main.removeEventListener('touchstart', onStart)
      main.removeEventListener('touchmove', onMove)
      main.removeEventListener('touchend', onEnd)
      main.removeEventListener('touchcancel', reset)
      document.removeEventListener('visibilitychange', reset)
    }
  }, [client, error, mainRef])

  if (!refreshing && !distance) return null
  const progress = Math.min(distance / THRESHOLD, 1)
  const offset = 60 * (1 - Math.exp(-distance / 62)) - 30
  if (refreshing) {
    return (
      <span role="status" className="shrink-0">
        <span aria-hidden="true" className="block size-5 rounded-full border-2 border-ui-action border-t-transparent motion-safe:animate-spin" />
        <span className="sr-only">{t('common.refreshing')}</span>
      </span>
    )
  }

  return (
    <div
      role="status"
      className="pointer-events-none fixed inset-x-0 top-[calc(4rem+var(--safe-top))] z-20 mx-auto flex w-fit items-center gap-2 rounded-full border border-ui-border-strong bg-ui-surface-raised px-4 py-2 text-sm text-ui-text shadow-lg lg:hidden"
      style={{ transform: `translateY(${offset}px)`, opacity: Math.min(1, progress * 2) }}
    >
      <svg
        aria-hidden="true"
        className="size-5 text-ui-action"
        style={{ transform: `rotate(${progress * 270}deg)` }}
        viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round"
      >
        <path d="M20 12a8 8 0 1 1-3-6.25L19 8m0-5v5h-5" />
      </svg>
      {progress === 1 ? t('mobile.release') : t('mobile.pull')}
    </div>
  )
}
