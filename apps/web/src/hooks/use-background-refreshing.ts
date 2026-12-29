import { createContext, useContext } from 'react'

export const PullRefreshContext = createContext(false)

// A manual pull has one status for the whole screen, including assistive tech.
export function useLocalRefreshIndicator(active: boolean) {
  const pulling = useContext(PullRefreshContext)
  return active && !pulling
}

export function useBackgroundRefreshing(queries: Array<{ isFetching: boolean; isLoading: boolean }>): boolean {
  return useLocalRefreshIndicator(queries.some((q) => q.isFetching && !q.isLoading))
}
