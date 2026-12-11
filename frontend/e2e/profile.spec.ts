import { test, expect } from '@playwright/test'
import { loginAs } from './helpers/auth'
import { createUser } from './helpers/fixtures'
let user: Awaited<ReturnType<typeof createUser>>
test.beforeEach(async ({ page, request }) => { user = await createUser(request); await loginAs(page, user.userNo, user.password); await page.goto('/profile') })
test('个人资料显示本人学号', async ({ page }) => { await expect(page.getByText(user.userNo, { exact: true })).toBeVisible() })
test('修改手机号后显示保存成功', async ({ page }) => {
  await page.getByRole('button', { name: '编辑手机/密码', exact: true }).click(); const dialog = page.getByRole('dialog')
  await dialog.locator('input[type="tel"]').fill('13912345678'); await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(page.getByText('已保存', { exact: true })).toBeVisible(); await expect(page.getByText('13912345678', { exact: true })).toBeVisible()
})
test('提交姓名修改申请后出现待审核记录', async ({ page }) => {
  await page.getByRole('button', { name: '申请修改关键信息', exact: true }).click(); const dialog = page.getByRole('dialog')
  await dialog.locator('select').selectOption('realName'); await dialog.locator('input').fill('测试新姓名'); await dialog.getByRole('button', { name: '提交申请', exact: true }).click()
  await expect(page.getByText('待审核', { exact: true })).toBeVisible(); await expect(page.getByText(/测试新姓名/)).toBeVisible()
})
test('导出预约记录触发 Excel 下载', async ({ page }) => {
  const downloading = page.waitForEvent('download'); await page.getByRole('button', { name: /导出/ }).click(); expect((await downloading).suggestedFilename()).toMatch(/\.xlsx$/)
})
