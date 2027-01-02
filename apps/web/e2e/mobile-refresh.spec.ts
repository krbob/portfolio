import { expect, test, type Page } from '@playwright/test'

test.use({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true, serviceWorkers: 'block' })

test('@smoke pulling from the top refreshes fresh data in place and offers a new build', async ({ page }) => {
  let reads = 0
  let newBuild = false
  await page.route('**/index.html', async route => {
    if (!newBuild) return route.continue()
    await route.fulfill({ contentType: 'text/html', body: '<script type="module" src="/assets/index-new.js"></script>' })
  })
  await page.route('**/api/v1/portfolio/overview?preferCached=true', async route => {
    reads++
    await route.continue()
  })
  await page.goto('/')
  await expect(page.getByRole('button', { name: /^Aktualność danych/ })).toBeVisible()
  await expect.poll(() => reads).toBe(1)
  await expect(page.getByRole('button', { name: 'Przeładuj' })).toHaveCount(0)

  const release = await pullDown(page)
  expect(reads).toBe(1)
  newBuild = true
  const originalMain = await page.locator('main').elementHandle()
  await release()
  await expect.poll(() => reads).toBe(2)
  await expect(page.getByRole('button', { name: 'Przeładuj' })).toBeVisible()
  expect(await originalMain!.evaluate(node => node.isConnected)).toBe(true)
  await page.getByRole('button', { name: 'Zamknij', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Przeładuj' })).toHaveCount(0)
})

for (const path of ['/portfolio/holdings', '/performance']) {
  test(`@smoke one pull on ${path} keeps a single indicator and stable content through the final market status read`, async ({ page }) => {
    const holdings = Promise.withResolvers<void>()
    const snapshots = Promise.withResolvers<void>()
    let pulling = false
    let snapshotReads = 0
    const requestUrl = path === '/performance' ? '**/api/v1/portfolio/history/daily*' : '**/api/v1/portfolio/holdings'
    await page.route(requestUrl, async route => {
      if (pulling) await holdings.promise
      await route.continue()
    })
    await page.route('**/api/v1/portfolio/market-data-snapshots', async route => {
      if (pulling) {
        snapshotReads++
        await snapshots.promise
      }
      await route.fulfill({ json: [{
        snapshotType: 'QUOTE', identity: 'stock-quote:VWRA.L', status: 'FRESH',
        provenance: { source: 'YAHOO_FINANCE', marketDate: '2026-03-20', currency: 'USD', status: 'FRESH' },
      }] })
    })
    await page.setViewportSize({ width: 390, height: 700 })
    await page.goto(path)
    await page.addStyleTag({ content: '* { animation: none !important; transition: none !important; }' })
    const anchor = path === '/performance'
      ? page.getByRole('group', { name: 'Zakres wyników' })
      : page.getByText(/^Widoczne pozycje/)
    await expect(anchor).toBeVisible()
    await expect(page.locator('.freshness')).toBeVisible()
    const indicator = page.getByText('Odświeżanie…', { exact: true })
    await expect(indicator).toHaveCount(0)

    try {
      const release = await pullDown(page)
      const initialY = (await anchor.boundingBox())!.y
      pulling = true
      const requested = page.waitForRequest(requestUrl)
      await release()
      await requested
      await expect(indicator).toHaveCount(1)
      await expect(indicator).toBeVisible()
      await expect(indicator).toHaveCSS('position', 'fixed')
      const original = await indicator.elementHandle()
      expect((await anchor.boundingBox())!.y).toBe(initialY)
      expect(snapshotReads).toBe(0)

      holdings.resolve()
      await expect.poll(() => snapshotReads).toBe(1)
      await expect(indicator).toHaveCount(1)
      expect(await original!.evaluate(node => node.isConnected)).toBe(true)
      expect((await anchor.boundingBox())!.y).toBe(initialY)

      snapshots.resolve()
      await expect(indicator).toHaveCount(0)
      expect((await anchor.boundingBox())!.y).toBe(initialY)
      expect(snapshotReads).toBe(1)
    } finally {
      holdings.resolve()
      snapshots.resolve()
    }
  })
}

async function pullDown(page: Page) {
  const heading = page.locator('main h1').first()
  const box = (await heading.boundingBox())!
  const point = (dy: number) => ({ x: box.x + 12, y: box.y + 10 + dy })
  const moves = [20, 45, 70, 110]
  // WebKit exposes touch events but has no Chrome DevTools session.
  if (page.context().browser()?.browserType().name() === 'webkit') {
    const touches = (dy: number) => [{ identifier: 1, clientX: point(dy).x, clientY: point(dy).y }]
    await heading.dispatchEvent('touchstart', { touches: touches(0) })
    for (const dy of moves) await heading.dispatchEvent('touchmove', { touches: touches(dy), cancelable: true })
    await expect(page.getByText('Puść, aby odświeżyć')).toBeVisible()
    return () => heading.dispatchEvent('touchend', { touches: [] })
  }
  const session = await page.context().newCDPSession(page)
  await session.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [point(0)] })
  for (const dy of moves) {
    await session.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [point(dy)] })
  }
  await expect(page.getByText('Puść, aby odświeżyć')).toBeVisible()
  return () => session.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })
}
