import { QueryClient, keepPreviousData } from '@tanstack/react-query'

export const LIVE_QUERY_STALE_TIME_MS = 60_000
export const DEFAULT_QUERY_STALE_TIME_MS = 5 * 60_000

export const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: DEFAULT_QUERY_STALE_TIME_MS,
      retry: 1,
      refetchOnWindowFocus: true,
      placeholderData: keepPreviousData,
    },
    mutations: {
      retry: false,
    },
  },
})

// Both transaction edits and a new trade day can change every performance scope.
export function invalidatePortfolioViews(client: QueryClient) {
  return Promise.all([
    'portfolio-accounts',
    'portfolio-allocation',
    'portfolio-allocation-contribution-plan',
    'portfolio-targets',
    'portfolio-overview',
    'portfolio-holdings',
    'portfolio-daily-history',
    'portfolio-returns',
    'portfolio-alerts',
  ].map((key) => client.invalidateQueries({ queryKey: [key] })))
}

// A restored page can report pageshow or focus without a visibility transition.
// Let Query decide which active reads are stale, even when events arrive together.
export function listenForAppFocus(notify: () => void) {
  let lastVisibleAt = -Infinity
  function onResume() {
    if (document.visibilityState === 'hidden') {
      lastVisibleAt = -Infinity
    } else {
      const now = Date.now()
      if (now - lastVisibleAt < 1_000 && now >= lastVisibleAt) return
      lastVisibleAt = now
    }
    notify()
  }

  document.addEventListener('visibilitychange', onResume)
  window.addEventListener('pageshow', onResume)
  window.addEventListener('focus', onResume)
  return () => {
    document.removeEventListener('visibilitychange', onResume)
    window.removeEventListener('pageshow', onResume)
    window.removeEventListener('focus', onResume)
  }
}
