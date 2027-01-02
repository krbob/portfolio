import { createContext, useContext, useEffect, useRef, type ReactNode } from 'react'
import { useBlocker } from 'react-router-dom'
import { t } from './messages'

const UnsavedChanges = createContext<Set<symbol> | null>(null)

export function NavigationGuard({ children }: { children: ReactNode }) {
  const editors = useRef(new Set<symbol>())
  useBlocker(() => editors.current.size > 0 && !window.confirm(t('ui.discard')))
  return <UnsavedChanges.Provider value={editors.current}>{children}</UnsavedChanges.Provider>
}

export function useUnsavedChanges(dirty: boolean) {
  const editors = useContext(UnsavedChanges)
  useEffect(() => {
    if (!dirty) return
    const id = Symbol()
    function warn(event: BeforeUnloadEvent) {
      event.preventDefault()
      event.returnValue = true
    }
    editors?.add(id)
    window.addEventListener('beforeunload', warn)
    return () => {
      editors?.delete(id)
      window.removeEventListener('beforeunload', warn)
    }
  }, [dirty, editors])
}
