import { test, expect } from '@playwright/test'
import { loginAs } from './helpers/auth'
import { call, createUser, createSeat, futureSlot } from './helpers/fixtures'
test.beforeEach(async ({ page, request }) => {
  const user = await createUser(request), { seat } = await createSeat(request); await call(request, 'POST', '/reservations', user.token, futureSlot(seat.id))
  await loginAs(page, user.userNo, user.password); await page.goto('/notifications')
})
test('通知中心页面正常加载', async ({ page }) => { await expect(page.getByRole('heading', { name: '通知中心' })).toBeVisible() })
test('未读通知显示蓝色边框', async ({ page }) => { await expect(page.getByTestId('unread-item')).toHaveClass(/border-primary-500/) })
test('预约产生一条未读通知', async ({ page }) => { await expect(page.getByTestId('unread-item')).toHaveCount(1); await expect(page.getByText('预约成功', { exact: true })).toBeVisible() })
test('全部标为已读后清除未读标识', async ({ page }) => { await expect(page.getByTestId('unread-item')).toHaveCount(1); await page.getByRole('button', { name: '全部标为已读' }).click(); await expect(page.getByTestId('unread-item')).toHaveCount(0) })
test('删除通知后条目消失', async ({ page }) => { await page.getByTitle('删除', { exact: true }).click(); await expect(page.getByText('暂无通知', { exact: true })).toBeVisible() })
