import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { t } from '../../lib/messages'
import { btnPrimary } from '../../lib/styles'
import { IconClose } from '../ui/icons'

function buildAssets(page: Document) {
  const entry = page.querySelector('script[type="module"][src^="/assets/"]')?.getAttribute('src')
  if (!entry) return null
  const styles = Array.from(page.querySelectorAll('link[rel="stylesheet"][href^="/assets/"]'), link => link.getAttribute('href'))
  return [entry, ...styles].join('|')
}

async function fetchBuildAssets({ signal }: { signal: AbortSignal }) {
  // Unlike '/', this non-navigation request bypasses the service worker's shell cache.
  const response = await fetch('/index.html', { cache: 'no-store', signal })
  if (!response.ok || response.redirected) return null
  return buildAssets(new DOMParser().parseFromString(await response.text(), 'text/html'))
}

export function AppUpdateNotice() {
  const [current] = useState(() => buildAssets(document))
  const [dismissed, setDismissed] = useState<string | null>(null)
  const { data: available } = useQuery({
    queryKey: ['web-build'],
    queryFn: fetchBuildAssets,
    enabled: Boolean(current),
    staleTime: 60_000,
    retry: false,
  })

  if (!available || available === current || available === dismissed) return null

  return (
    <div className="fixed inset-x-4 bottom-[calc(6rem+var(--safe-bottom))] z-30 mx-auto flex max-w-md items-center gap-2 rounded-ui-card border border-ui-border-strong bg-ui-surface-raised p-3 shadow-xl">
      <p role="status" className="flex-1 text-sm">{t('app.updateAvailable')}</p>
      <button type="button" className={btnPrimary} onClick={() => window.location.reload()}>
        {t('app.reload')}
      </button>
      <button type="button" className="p-2 text-ui-text-muted" aria-label={t('common.close')} onClick={() => setDismissed(available)}>
        <IconClose />
      </button>
    </div>
  )
}
