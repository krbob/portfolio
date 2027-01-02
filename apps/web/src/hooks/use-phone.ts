import { useSyncExternalStore } from 'react'

function listen(onChange: () => void) {
  window.addEventListener('resize', onChange)
  return () => window.removeEventListener('resize', onChange)
}

export function usePhone() {
  return useSyncExternalStore(listen, () => window.innerWidth < 768)
}
