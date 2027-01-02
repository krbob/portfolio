import { expect, test } from '@playwright/test'

test('main seeded flow renders across core routes @smoke', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByRole('heading', { level: 1, name: 'Pulpit', exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Portfel' })).toBeVisible()

  await page.getByRole('link', { name: 'Portfel' }).click()
  await expect(page).toHaveURL(/\/portfolio\/holdings$/)
  await expect(page.getByRole('heading', { level: 1, name: 'Portfel', exact: true })).toBeVisible()
  await expect(page.locator('main').getByText('EDO1235').first()).toBeVisible()

  await page.getByRole('tab', { name: 'Konta' }).click()
  await expect(page).toHaveURL(/\/portfolio\/accounts$/)
  await expect(page.locator('main').getByText('Treasury Bonds Register').first()).toBeVisible()

  await page.getByRole('link', { name: 'Transakcje' }).click()
  await expect(page).toHaveURL(/\/transactions$/)
  await expect(page.getByRole('heading', { level: 1, name: 'Transakcje', exact: true })).toBeVisible()
  await expect(page.getByRole('searchbox')).toBeVisible()

  await page.getByRole('link', { name: 'Wyniki' }).click()
  await expect(page).toHaveURL(/\/performance$/)
  await expect(page.getByRole('heading', { level: 1, name: 'Wyniki', exact: true })).toBeVisible()
  await expect(page.locator('main').getByText('Benchmarki').first()).toBeVisible()

  await page.getByRole('link', { name: 'Strategia' }).click()
  await expect(page).toHaveURL(/\/strategy$/)
  await expect(page.getByRole('heading', { level: 1, name: 'Strategia portfela', exact: true })).toBeVisible()
})
