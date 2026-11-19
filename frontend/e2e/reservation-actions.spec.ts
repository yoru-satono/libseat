import { test, expect } from '@playwright/test'
import { loginAs } from './helpers/auth'
import { call, createUser, createSeat, futureSlot } from './helpers/fixtures'
test.beforeEach(async ({ page, request }) => {
  const user = await createUser(request), { seat } = await createSeat(request)
  await call(request, 'POST', '/reservations', user.token, futureSlot(seat.id)); await loginAs(page, user.userNo, user.password); await page.goto('/reservations')
})
test('取消 ACTIVE 预约后状态变为 CANCELLED', async ({ page }) => {
  await page.getByRole('button', { name: '取消', exact: true }).click(); await page.getByRole('dialog').getByRole('button', { name: '确认取消', exact: true }).click()
  await expect(page.getByText('已取消', { exact: true }).last()).toBeVisible(); await expect(page.getByRole('button', { name: '取消', exact: true })).toHaveCount(0)
})
test('未签到预约不显示续约按钮', async ({ page }) => {
  await expect(page.getByRole('button', { name: '取消', exact: true })).toBeVisible(); await expect(page.getByRole('button', { name: '续约', exact: true })).toHaveCount(0)
})
