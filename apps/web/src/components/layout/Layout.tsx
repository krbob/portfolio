import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { NavLink, useLocation, useNavigationType } from 'react-router-dom'
import { useI18n } from '../../lib/i18n'
import { t } from '../../lib/messages'
import { PortfolioDayProvider } from '../../lib/portfolio-day'
import { QuickAddTransactionButton } from '../QuickAddTransactionButton'
import { MarketDataStatusBar } from '../MarketDataStatusBar'
import { Modal } from '../ui/Modal'
import { AppUpdateNotice } from './AppUpdateNotice'
import { PullToRefresh } from './PullToRefresh'
import { Sidebar } from './Sidebar'
import { investingNav, resolveRouteTitle } from './navigation'

export function Layout({ children }: { children: ReactNode }) {
  const { pathname, hash } = useLocation()
  const navigationType = useNavigationType()
  const mainRef = useRef<HTMLElement>(null)
  const positions = useRef(new Map<string, number>())
  const [more, setMore] = useState(false)
  const { language } = useI18n()
  const title = resolveRouteTitle(pathname, language)

  useEffect(() => { document.title = title + ' · Portfolio' }, [title])
  useEffect(() => {
    const close = () => { if (window.innerWidth >= 768) setMore(false) }
    window.addEventListener('resize', close)
    return () => window.removeEventListener('resize', close)
  }, [])

  const previous = useRef(pathname)
  useLayoutEffect(() => {
    const main = mainRef.current
    if (!main) return
    const changed = previous.current !== pathname
    previous.current = pathname
    if (changed) {
      main.scrollTop = 0
      main.focus({ preventScroll: true })
      setMore(false)
    }
    const offset = navigationType === 'POP' && changed ? positions.current.get(pathname) : undefined
    if ((!hash && !offset) || hash === '#content') return
    let attempts = 0
    const timer = window.setInterval(() => {
      const target = hash ? document.getElementById(hash.slice(1)) : null
      if (target) target.scrollIntoView?.({ block: 'start' })
      if (offset && !hash) main.scrollTop = offset
      if (target || (!hash && offset === main.scrollTop) || ++attempts > 60) window.clearInterval(timer)
    }, 50)
    return () => window.clearInterval(timer)
  }, [pathname, hash, navigationType])

  return (
    <div className="app-shell">
      <a className="skip" href="#content">{t('ui.skip')}</a>
      <aside className="rail"><Sidebar /></aside>
      <PullToRefresh mainRef={mainRef}>
        <main id="content" tabIndex={-1} ref={mainRef} onScroll={event => positions.current.set(pathname, event.currentTarget.scrollTop)}>
          <div className="workspace">
            <header className="masthead">
              <h1>{title}</h1>
              <MarketDataStatusBar />
              <div className="phone-tools">
                <QuickAddTransactionButton />
                <button type="button" aria-label={t('layout.openNavigation')} aria-expanded={more} onClick={() => setMore(true)}>•••</button>
              </div>
            </header>
            <PortfolioDayProvider>{children}</PortfolioDayProvider>
          </div>
        </main>
      </PullToRefresh>
      <nav className="bottom-nav" aria-label={t('layout.navigation')}>
        {investingNav.map((item, index) => (
          <NavLink key={item.to} to={item.to} end={item.end}>
            {item.icon}{index === 0 ? t('ui.home') : index === 3 ? t('ui.entries') : item.label[language]}
          </NavLink>
        ))}
        <button type="button" aria-expanded={more} onClick={() => setMore(true)}
          className={/^\/(strategy|data|system)/.test(pathname) ? 'text-ui-action' : ''}>
          <span aria-hidden="true">•••</span>{t('ui.more')}
        </button>
      </nav>
      {more && <Modal open onClose={() => setMore(false)} title={t('layout.navigation')} variant="sheet">
        <Sidebar onNavigate={() => setMore(false)} />
      </Modal>}
      <AppUpdateNotice />
    </div>
  )
}
