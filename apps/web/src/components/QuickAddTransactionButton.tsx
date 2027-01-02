import { useNavigate } from 'react-router-dom'
import { t } from '../lib/messages'
import { IconPlus } from './ui/icons'

export function QuickAddTransactionButton() {
  const navigate = useNavigate()
  return (
    <button type="button" className="quick-add"
      onClick={() => navigate('/transactions', { state: { transactionDraft: {} } })}
      aria-label={t('layout.quickAddTransaction')} title={t('layout.quickAddTransaction')}>
      <IconPlus /><span>{t('layout.quickAddTransaction')}</span>
    </button>
  )
}
