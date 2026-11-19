import { test, expect } from '@playwright/test'
import { loginAs } from './helpers/auth'
import { call, createUser } from './helpers/fixtures'
test.beforeEach(async ({ page }) => { await loginAs(page, 'A000001') })
test('用户列表正常加载', async ({ page }) => { await page.goto('/admin/users'); await expect(page.locator('tbody tr').first()).toBeVisible() })
test('搜索用户只返回匹配记录', async ({ page, request }) => {
  const user = await createUser(request); await page.goto('/admin/users'); await page.getByPlaceholder('搜索学号/姓名').fill(user.userNo)
  await page.getByRole('button', { name: '查询', exact: true }).click(); await expect(page.locator('tbody tr')).toHaveCount(1); await expect(page.locator('tbody tr')).toContainText(user.userNo)
})
test('锁定独立测试用户且不影响其他用例', async ({ page, request }) => {
  const user = await createUser(request); await page.goto('/admin/users'); await page.getByPlaceholder('搜索学号/姓名').fill(user.userNo); await page.getByRole('button', { name: '查询', exact: true }).click()
  const row = page.locator('tbody tr').filter({ hasText: user.userNo }); await row.getByRole('button', { name: '编辑', exact: true }).click()
  const dialog = page.getByRole('dialog'); await dialog.locator('select').selectOption('LOCKED'); await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(row).toContainText('已锁定'); const profile = await call(request, 'GET', `/admin/users/${user.id}`, user.admin); expect(profile.status).toBe('LOCKED')
})
test('待审核申请列表正常加载', async ({ page }) => { await page.goto('/admin/change-requests'); await expect(page.getByText('信息修改申请', { exact: true }).last()).toBeVisible() })
for (const [action, button, confirm, toast] of [['APPROVED', '批准', '确认批准', '已批准'], ['REJECTED', '拒绝', '确认拒绝', '已拒绝']] as const) {
  test(`审核独立申请 ${action}`, async ({ page, request }) => {
    const user = await createUser(request), value = `新姓名${Date.now()}`
    const record = await call(request, 'POST', '/users/me/change-requests', user.token, { fieldName: 'realName', newValue: value })
    await page.goto('/admin/change-requests'); await page.locator('.card').filter({ hasText: value }).getByRole('button', { name: button, exact: true }).click()
    const dialog = page.getByRole('dialog'); await dialog.locator('textarea').fill('浏览器测试'); await dialog.getByRole('button', { name: confirm, exact: true }).click()
    await expect(page.getByText(toast, { exact: true }).first()).toBeVisible()
    const records = await call(request, 'GET', '/users/me/change-requests', user.token); expect(records.items.find((entry: { id: string }) => entry.id === record.id).status).toBe(action)
  })
}
