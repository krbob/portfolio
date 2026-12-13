import { expect, test } from '@playwright/test'

test.use({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true })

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
  const title = page.locator('main h2').first()
  await expect(page.getByRole('button', { name: /^Aktualność danych/ })).toBeVisible()
  expect(reads).toBe(1)
  await expect(page.getByRole('button', { name: 'Przeładuj' })).toHaveCount(0)

  const box = (await title.boundingBox())!
  const session = await page.context().newCDPSession(page)
  const point = (dy: number) => ({ x: box.x + 12, y: box.y + 10 + dy })
  await session.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [point(0)] })
  for (const dy of [20, 45, 70, 110]) {
    await session.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [point(dy)] })
  }
  await expect(page.getByText('Puść, aby odświeżyć')).toBeVisible()
  expect(reads).toBe(1)
  newBuild = true
  const originalMain = await page.locator('main').elementHandle()
  await session.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] })
  await expect.poll(() => reads).toBe(2)
  await expect(page.getByRole('button', { name: 'Przeładuj' })).toBeVisible()
  expect(await originalMain!.evaluate(node => node.isConnected)).toBe(true)
  await page.getByRole('button', { name: 'Zamknij', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Przeładuj' })).toHaveCount(0)
})
