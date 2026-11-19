import { test, expect } from '@playwright/test'
import { loginAs } from './helpers/auth'
import { createUser, createSeat, futureSlot } from './helpers/fixtures'
test('匿名用户可浏览座位列表', async ({ page }) => { await page.goto('/seats'); await expect(page.getByTestId('seat-card').first()).toBeVisible() })
test('筛选图书馆只返回该馆座位', async ({ page, request }) => {
  const { library } = await createSeat(request); await page.goto('/seats'); await page.getByRole('button', { name: '全部图书馆', exact: true }).click(); await page.getByRole('option', { name: library.name, exact: true }).click(); await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page.getByTestId('seat-card')).toHaveCount(1); await expect(page.getByTestId('seat-card')).toContainText(library.name)
})
for (const valid of [true, false]) {
  test(valid ? '完整预约流程：登录、筛选、预约、记录可见' : '预约时长不足时显示业务错误', async ({ page, request }) => {
    const user = await createUser(request), { library, seat } = await createSeat(request); await loginAs(page, user.userNo, user.password); await page.goto('/seats')
    await page.getByRole('button', { name: '全部图书馆', exact: true }).click(); await page.getByRole('option', { name: library.name, exact: true }).click(); await page.getByRole('button', { name: '查询', exact: true }).click()
    await expect(page.getByTestId('seat-card')).toHaveCount(1); await page.getByRole('button', { name: '预约', exact: true }).click(); const modal = page.getByRole('dialog', { name: '预约座位' })
    const slot = futureSlot(seat.id); await modal.locator('input[type="date"]').fill(slot.date); await modal.locator('input[type="time"]').first().fill(slot.startTime); await modal.locator('input[type="time"]').last().fill(valid ? slot.endTime : '10:20')
    await modal.getByRole('button', { name: '确认预约', exact: true }).click()
    if (valid) { await expect(page.getByText('预约成功！', { exact: true })).toBeVisible(); await page.goto('/reservations'); await expect(page.getByText('E2E-01', { exact: true })).toBeVisible() }
    else await expect(modal.getByText(/时长不得少于/)).toBeVisible()
  })
}
