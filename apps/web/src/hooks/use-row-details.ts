import { useLocation, useNavigate } from 'react-router-dom'

// Associate the open row with this history entry. Returning from a draft restores
// the correct account and instrument even after filters, sorting or a rotation.
export function useRowDetails() {
  const { pathname, search, hash, state } = useLocation()
  const navigate = useNavigate()
  const activeKey: string | null = typeof state?.detailKey === 'string' ? state.detailKey : null
  function select(key: string | null) {
    void navigate({ pathname, search, hash }, { replace: true, state: { ...state, detailKey: key } })
  }
  return [activeKey, select] as const
}
