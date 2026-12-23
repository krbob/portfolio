import { focusManager, useQueryClient } from '@tanstack/react-query'
import { createContext, useContext, useEffect, useState, type ReactNode } from 'react'
import { invalidatePortfolioViews } from './query-client'

// Match the API's UTC valuation day even when the device is in another time zone.
function utcDay() {
  return new Date().toISOString().slice(0, 10)
}

const PortfolioDay = createContext<string | null>(null)

export function usePortfolioDay() {
  return useContext(PortfolioDay) ?? utcDay()
}

export function PortfolioDayProvider({ children }: { children: ReactNode }) {
  const client = useQueryClient()
  const [day, setDay] = useState(utcDay)

  useEffect(() => {
    function checkDay() {
      const today = utcDay()
      if (today === day) return
      setDay(today)
      void invalidatePortfolioViews(client)
    }

    const midnight = new Date(day)
    midnight.setUTCHours(24, 0, 0, 0)
    const timer = window.setTimeout(checkDay, midnight.getTime() - Date.now())
    // A suspended tab may miss the timer while the device is asleep.
    const unsubscribe = focusManager.subscribe((focused) => {
      if (focused) checkDay()
    })
    return () => {
      window.clearTimeout(timer)
      unsubscribe()
    }
  }, [client, day])

  return <PortfolioDay value={day}>{children}</PortfolioDay>
}
