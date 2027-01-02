import { defineConfig } from 'vite'

// The offline test needs a real origin with a service worker, even during startup
// and reconnection. Serve a cash portfolio here, without the normal API proxy.
const portfolio = {
  asOf: '2026-12-18', valuationState: 'MARK_TO_MARKET', totalCurrentValuePln: '100',
  accountCount: 1, activeHoldingCount: 0, valuedHoldingCount: 0, cashBalancePln: '100',
}
const points = ['2026-12-17', portfolio.asOf].map(date => ({
  date, totalCurrentValuePln: '100', netContributionsPln: '100', portfolioPerformanceIndex: '100',
}))
const fixtures: Record<string, unknown> = {
  '/auth/session': { authEnabled: false, authenticated: true, mode: 'DISABLED' },
  '/meta': { name: 'Portfolio', stage: 'test', version: 'offline', capabilities: [], auth: { enabled: false } },
  '/portfolio/overview': portfolio,
  '/portfolio/history/daily': { ...portfolio, from: points[0].date, until: portfolio.asOf, points },
  '/portfolio/returns': { ...portfolio, periods: [], rollingReturns: [] },
  '/portfolio/allocation': { ...portfolio, configured: false, buckets: [] },
  '/portfolio/benchmark-settings': { enabledKeys: [], pinnedKeys: [], customBenchmarks: [], options: [] },
}

export default defineConfig({
  plugins: [{
    name: 'offline-portfolio-fixtures',
    configurePreviewServer(server) {
      server.middlewares.use('/api/v1', (request, response) => {
        if (request.method !== 'GET') {
          response.writeHead(405, { Allow: 'GET' }).end()
          return
        }
        const path = request.url?.split('?')[0] ?? ''
        response.setHeader('content-type', 'application/json')
        response.setHeader('cache-control', 'no-store')
        response.end(JSON.stringify(fixtures[path] ?? []))
      })
    },
  }],
})
