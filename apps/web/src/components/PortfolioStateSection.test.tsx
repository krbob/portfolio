import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { I18nProvider } from '../lib/i18n'
import { PortfolioStateSection } from './PortfolioStateSection'

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

it('keeps a pending file when changing mode and discards a late preview after changing files', async () => {
  const file = deferred<string>()
  const preview = deferred<Response>()
  const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async url =>
    String(url).includes('/state/preview') ? preview.promise : Response.json([]))
  render(<QueryClientProvider client={new QueryClient()}>
    <I18nProvider localeOverride="en-GB"><PortfolioStateSection /></I18nProvider>
  </QueryClientProvider>)
  const choose = (name: string, text: Promise<string>) => fireEvent.change(document.querySelector('input[type=file]')!, {
    target: { files: [{ name, text: () => text }] },
  })
  choose('first.json', file.promise)
  fireEvent.change(screen.getByRole('combobox'), { target: { value: 'REPLACE' } })
  await act(async () => file.resolve('{"schemaVersion":5}'))
  const check = screen.getByText('Preview snapshot')
  expect(check).toBeEnabled()
  await act(async () => { fireEvent.click(check) })
  expect(fetchMock.mock.calls.some(([, init]) => String(init?.body).includes('REPLACE'))).toBe(true)
  await act(async () => { choose('second.json', Promise.resolve('{"schemaVersion":4}')) })
  await act(async () => preview.resolve(Response.json({ isValid: true })))
  expect(screen.queryByPlaceholderText('REPLACE')).toBeNull()
  expect(screen.queryByText('Preview summary')).toBeNull()
})

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>(done => { resolve = done })
  return { promise, resolve }
}
