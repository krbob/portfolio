import { onlineManager, QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { useRef } from 'react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { MARKET_DATA_SNAPSHOTS_QUERY_KEY } from '../../hooks/use-read-model'
import { t } from '../../lib/messages'
import { ToastProvider } from '../ui'
import { PullToRefresh } from './PullToRefresh'

function mount() {
  vi.stubGlobal('innerWidth', 390)
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } })
  const fetchView = vi.fn(async () => 'current')
  const fetchSnapshots = vi.fn(async () => [])
  const fetchOther = vi.fn(async () => 'other')
  client.setQueryDefaults(['inactive'], { queryFn: fetchOther })
  client.setQueryData(['inactive'], 'saved')

  function View() {
    const ref = useRef<HTMLElement>(null)
    const { data } = useQuery({ queryKey: ['transactions'], queryFn: fetchView, initialData: 'saved' })
    useQuery({ queryKey: MARKET_DATA_SNAPSHOTS_QUERY_KEY, queryFn: fetchSnapshots, initialData: [] })
    useQuery({ queryKey: ['auth-session'], queryFn: fetchOther, initialData: 'session' })
    useQuery({ queryKey: ['disabled'], queryFn: fetchOther, enabled: false })
    return (
      <PullToRefresh mainRef={ref}>
        <main ref={ref}>
          <p>{data}</p>
          <input defaultValue="draft" />
          <div data-no-pull>chart</div>
        </main>
      </PullToRefresh>
    )
  }
  render(<QueryClientProvider client={client}><ToastProvider><View /></ToastProvider></QueryClientProvider>)
  return { main: screen.getByRole('main'), fetchView, fetchSnapshots, fetchOther }
}

function pull(target: HTMLElement, dy = 110, dx = 0) {
  fireEvent.touchStart(target, { touches: [{ clientY: 20, clientX: 20 }] })
  fireEvent.touchMove(target, { touches: [{ clientY: 20 + dy, clientX: 20 + dx }] })
}

describe('mobile pull to refresh', () => {
  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    onlineManager.setOnline(true)
  })

  it('refreshes only mounted view data on release and keeps the previous values until it finishes', async () => {
    const { main, fetchView, fetchOther } = mount()
    let finish!: (value: string) => void
    fetchView.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    pull(main)
    const indicator = screen.getByRole('status')
    expect(indicator).toHaveTextContent(t('mobile.release'))
    expect(fetchView).not.toHaveBeenCalled()
    fireEvent.touchEnd(main)
    expect(screen.getByRole('status')).toBe(indicator)
    expect(indicator).toHaveTextContent(t('common.refreshing'))
    expect(screen.getByText('saved')).toBeVisible()
    pull(main)
    fireEvent.touchEnd(main)
    finish('updated')
    expect(await screen.findByText('updated')).toBeVisible()
    expect(screen.getByRole('textbox')).toHaveValue('draft')
    expect(fetchView).toHaveBeenCalledTimes(1)
    expect(fetchOther).not.toHaveBeenCalled()
  })

  it('also waits for market status on screens without valuations and reports a failed status read', async () => {
    const { main, fetchSnapshots } = mount()
    let fail!: (reason: Error) => void
    fetchSnapshots.mockImplementationOnce(() => new Promise((_, reject) => { fail = reject }))
    pull(main)
    fireEvent.touchEnd(main)
    await waitFor(() => expect(fetchSnapshots).toHaveBeenCalledTimes(1))
    expect(screen.getByRole('status')).toHaveTextContent(t('common.refreshing'))
    fail(new Error('unavailable'))
    expect(await screen.findByText(t('mobile.refreshFailed'))).toBeVisible()
    expect(screen.queryByText(t('common.refreshing'))).toBeNull()
    expect(screen.getByText('current')).toBeVisible()
  })

  it('leaves scrolling, horizontal swipes, inputs, charts and cancelled gestures alone', () => {
    const { main, fetchView } = mount()
    main.scrollTop = 100
    pull(main)
    fireEvent.touchEnd(main)
    main.scrollTop = 0
    vi.stubGlobal('scrollY', 120)
    pull(main)
    fireEvent.touchEnd(main)
    vi.stubGlobal('scrollY', 0)
    for (const target of [screen.getByRole('textbox'), screen.getByText('chart')]) {
      pull(target)
      fireEvent.touchEnd(target)
    }
    pull(main, 100, 150)
    fireEvent.touchEnd(main)
    pull(main, 35)
    fireEvent.touchEnd(main)
    pull(main)
    fireEvent.touchCancel(main)
    fireEvent.touchEnd(main)
    pull(main)
    fireEvent.touchMove(main, { touches: [{}, {}] })
    fireEvent.touchEnd(main)
    vi.stubGlobal('innerWidth', 1280)
    pull(main)
    fireEvent.touchEnd(main)
    expect(fetchView).not.toHaveBeenCalled()
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('reports offline and failed reads without discarding previous values', async () => {
    const { main, fetchView } = mount()
    onlineManager.setOnline(false)
    pull(main)
    fireEvent.touchEnd(main)
    expect(screen.getByText(t('mobile.refreshOffline'))).toBeVisible()
    expect(fetchView).not.toHaveBeenCalled()
    onlineManager.setOnline(true)
    fetchView.mockRejectedValueOnce(new Error('unavailable'))
    pull(main)
    fireEvent.touchEnd(main)
    expect(await screen.findByText(t('mobile.refreshFailed'))).toBeVisible()
    await waitFor(() => expect(screen.queryByText(t('common.refreshing'))).toBeNull())
    expect(screen.getByText('saved')).toBeVisible()
  })
})
