import { NavLink } from 'react-router-dom'
import { useAuthSession, useLogout } from '../../hooks/use-auth-session'
import { investingNav, managementNav } from './navigation'
import { useI18n } from '../../lib/i18n'
import { t } from '../../lib/messages'
import { AppSwitcher } from '../AppSwitcher'
import { QuickAddTransactionButton } from '../QuickAddTransactionButton'

export function Sidebar({ onNavigate }: { onNavigate?: () => void }) {
  const { language } = useI18n()
  const session = useAuthSession()
  const logout = useLogout()
  return (
    <nav className="side-nav" aria-label={t('layout.navigation')}>
      <div className="brand">
        {!onNavigate && <strong>Portfolio</strong>}
        <AppSwitcher compact={!onNavigate} onNavigate={onNavigate} />
      </div>
      <div className="nav-links">
        {(onNavigate ? managementNav : [...investingNav, ...managementNav]).map(item => (
          <NavLink key={item.to} to={item.to} end={item.end} onClick={onNavigate} title={item.label[language]}>
            {item.icon}<span>{item.label[language]}</span>
          </NavLink>
        ))}
      </div>
      {session.data?.authEnabled && (
        <button className="my-2 py-2 text-sm text-ui-text-secondary" onClick={() => {
          onNavigate?.()
          logout.mutate()
        }} disabled={logout.isPending}>
          {t(logout.isPending ? 'layout.signingOut' : 'layout.signOut')}
        </button>
      )}
      {!onNavigate && <QuickAddTransactionButton />}
    </nav>
  )
}
