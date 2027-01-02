import type { ReactNode } from 'react'
import { IconDashboard, IconData, IconPerformance, IconPortfolio, IconSettings, IconStrategy, IconTransactions } from '../ui/icons'
import { tFor } from '../../lib/messages'
import { appRoutes } from '../../lib/routes'

export interface NavItem {
  to: string
  label: {
    en: string
    pl: string
  }
  icon: ReactNode
  end?: boolean
}

export const investingNav: NavItem[] = [
  {
    to: '/',
    label: { en: 'Dashboard', pl: 'Pulpit' },
    end: true,
    icon: <IconDashboard />,
  },
  {
    to: '/portfolio',
    label: { en: 'Portfolio', pl: 'Portfel' },
    icon: <IconPortfolio />,
  },
  {
    to: '/performance',
    label: { en: 'Performance', pl: 'Wyniki' },
    icon: <IconPerformance />,
  },
  {
    to: '/transactions',
    label: { en: 'Transactions', pl: 'Transakcje' },
    icon: <IconTransactions />,
  },
]

export const managementNav: NavItem[] = [
  {
    to: '/strategy',
    label: { en: 'Strategy', pl: 'Strategia' },
    icon: <IconStrategy />,
  },
  {
    to: '/data',
    label: { en: 'Data', pl: 'Dane' },
    icon: <IconData />,
  },
  {
    to: '/system',
    label: { en: 'System', pl: 'System' },
    icon: <IconSettings />,
  },
]

export const navSections = [
  {
    label: {
      en: 'Investing',
      pl: 'Inwestowanie',
    },
    items: investingNav,
  },
  {
    label: {
      en: 'Management',
      pl: 'Zarządzanie',
    },
    items: managementNav,
  },
]

export function resolveRouteTitle(pathname: string, language: 'en' | 'pl') {
  if (pathname.startsWith(appRoutes.setup)) {
    return tFor('setup.pageTitle', language)
  }

  if (pathname.startsWith(appRoutes.strategy.base)) return tFor('strategy.title', language)
  const item = [...investingNav, ...managementNav].find((entry) => matchesRoute(pathname, entry))
  return item?.label[language] ?? 'Portfolio'
}

function matchesRoute(pathname: string, item: NavItem) {
  if (item.end && pathname === item.to) {
    return true
  }
  return !item.end && pathname.startsWith(item.to)
}
