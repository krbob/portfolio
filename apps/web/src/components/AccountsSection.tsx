import type { CatalogEditorProps } from './CatalogActions'
import { useEffect, useState, type FormEvent } from 'react'
import type { Account } from '../api/write-model'
import { useCreateAccount } from '../hooks/use-write-model'
import { t } from '../lib/messages'
import { labelAccountType } from '../lib/labels'
import { label as labelClass, input, btnPrimary } from '../lib/styles'

const initialForm = {
  name: '',
  institution: '',
  type: 'BROKERAGE',
  baseCurrency: 'PLN',
}

export function AccountsSection({ account, onClose, onDirty }: CatalogEditorProps & { account?: Account }) {
  const createAccountMutation = useCreateAccount(account?.id)
  const [form, setForm] = useState(account ?? initialForm)

  const [original] = useState(form)
  useEffect(() => {
    onDirty?.(JSON.stringify(form) !== JSON.stringify(original))
  }, [form, original, onDirty])

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    createAccountMutation.mutate(form, {
      onSuccess: onClose,
    })
  }

  return (
      <form className="grid grid-cols-1 gap-3 sm:grid-cols-2" onSubmit={handleSubmit}>
        <label>
          <span className={labelClass}>{t('accounts.name')}</span>
          <input
            className={input}
            value={form.name}
            onChange={(event) => setForm((current) => ({ ...current, name: event.target.value }))}
            placeholder="Interactive Brokers"
            required
          />
        </label>

        <label>
          <span className={labelClass}>{t('accounts.institution')}</span>
          <input
            className={input}
            value={form.institution}
            onChange={(event) =>
              setForm((current) => ({ ...current, institution: event.target.value }))
            }
            placeholder="Interactive Brokers"
            required
          />
        </label>

        <label>
          <span className={labelClass}>{t('accounts.type')}</span>
          <select
            className={input}
            disabled={!!account} value={form.type}
            onChange={(event) => setForm((current) => ({ ...current, type: event.target.value }))}
          >
            <option value="BROKERAGE">{labelAccountType('BROKERAGE')}</option>
            <option value="BOND_REGISTER">{labelAccountType('BOND_REGISTER')}</option>
            <option value="CASH">{labelAccountType('CASH')}</option>
          </select>
        </label>

        <label>
          <span className={labelClass}>{t('accounts.baseCurrency')}</span>
          <input
            className={input}
            disabled={!!account} value={form.baseCurrency}
            onChange={(event) =>
              setForm((current) => ({ ...current, baseCurrency: event.target.value.toUpperCase() }))
            }
            maxLength={3}
            required
          />
        </label>

        <div className="col-span-full flex items-center gap-3 mt-2">
          <button className={btnPrimary} type="submit" disabled={createAccountMutation.isPending}>
            {createAccountMutation.isPending ? t('common.saving') : t(account ? 'common.save' : 'accounts.addAccount')}
          </button>
          {createAccountMutation.error && <p className="text-sm text-red-400">{createAccountMutation.error.message}</p>}
        </div>
      </form>
  )
}
