import { test, expect } from '@playwright/test'
import { loginAs } from './helpers/auth'
import { call, adminToken } from './helpers/fixtures'
const name = () => `E2E测试图书馆_${Date.now()}`
test.beforeEach(async ({ page }) => { await loginAs(page, 'A000001'); await page.goto('/admin/libraries') })
test('图书馆列表正常加载', async ({ page }) => { await expect(page.getByRole('button', { name: '新增图书馆' })).toBeVisible() })
test('新建图书馆 → 列表出现新记录', async ({ page }) => {
  const title = name(); await page.getByRole('button', { name: '新增图书馆' }).click()
  const dialog = page.getByRole('dialog'); await dialog.getByLabel('名称').fill(title); await dialog.getByLabel('地址', { exact: true }).fill('测试地址')
  await dialog.getByRole('button', { name: '保存', exact: true }).click(); await expect(page.getByText(title, { exact: true })).toBeVisible()
})
test('编辑独立测试图书馆名称', async ({ page, request }) => {
  const admin = await adminToken(request), title = name(); await call(request, 'POST', '/admin/libraries', admin, { name: title }); await page.reload()
  await page.locator('.rounded-card').filter({ hasText: title }).getByRole('button', { name: '编辑', exact: true }).click()
  const dialog = page.getByRole('dialog'); await dialog.getByLabel('名称').fill(`${title}_编辑`); await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.getByText(`${title}_编辑`, { exact: true })).toBeVisible()
})
test('删除无关联记录的独立测试图书馆', async ({ page, request }) => {
  const admin = await adminToken(request), title = name(); await call(request, 'POST', '/admin/libraries', admin, { name: title }); await page.reload()
  page.once('dialog', dialog => dialog.accept()); await page.locator('.rounded-card').filter({ hasText: title }).getByRole('button', { name: '删除', exact: true }).click()
  await expect(page.getByText(title, { exact: true })).toHaveCount(0)
})
