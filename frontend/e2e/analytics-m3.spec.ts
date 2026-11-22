import { test, expect } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'

test.skip(process.env.PLAYWRIGHT_M3 !== '1', 'Run the dedicated M3 verifier')
test.setTimeout(60_000)

for (const width of [1440, 768, 390]) {
  test(`运营分析真实接口与布局 ${width}`, async ({ page }) => {
    const auth = JSON.parse(readFileSync(process.env.PLAYWRIGHT_M3_AUTH_FILE!, 'utf8'))
    await page.setViewportSize({ width, height: 1000 })
    const failures: string[] = []
    page.on('pageerror', e => failures.push(e.message))
    await page.addInitScript(token => localStorage.setItem('accessToken', token), auth.adminToken)
    await page.goto('/admin/analytics')
    await expect(page.getByRole('heading', { name: '运营分析', exact: true })).toBeVisible()
    await page.getByLabel('开始日期').fill('2026-08-22')
    await page.getByLabel('结束日期').fill('2026-11-21')
    const response = page.waitForResponse(r => r.url().includes('/analytics/dashboard') && r.url().includes('2026-08-22'))
    await page.getByRole('button', { name: '查询日报' }).click()
    const payload = (await (await response).json()).data
    await expect(page.getByRole('region', { name: '核心指标' })).toBeVisible()
    await expect(page.getByText('部分日期未发布', { exact: false })).toBeVisible()
    await expect(page.locator('.metric-value').first()).toContainText(payload.summary.rootReservationCount.toLocaleString('zh-CN'))
    if (payload.recentRuns[0]?.status === 'FAILED') {
      await expect(page.getByText('最近任务未成功结束', { exact: false })).toBeVisible()
    }
    await expect(page.locator('.heat-cell')).toHaveCount(payload.daily.length * 24)
    await page.getByLabel('趋势指标').selectOption('usageMinutes')
    await expect(page.getByRole('img', { name: '记录使用时长每日趋势' })).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 2)).toBeTruthy()
    await page.screenshot({ path: join(process.env.PLAYWRIGHT_M3_ARTIFACT_ROOT!, `analytics-${width}.png`), fullPage: true })
    // Query errors preserve the real, previously loaded response.
    await page.route('**/analytics/dashboard?**', route => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 'C0002', message: '分析服务暂时不可用', data: null }) }))
    await page.getByRole('button', { name: '查询日报' }).click()
    await expect(page.getByRole('alert')).toContainText('下方保留上次查询结果')
    await expect(page.locator('.metric-value').first()).toContainText(payload.summary.rootReservationCount.toLocaleString('zh-CN'))
    expect(failures).toEqual([])
  })
}

test('未来预约空分母与普通用户权限', async ({ page }) => {
  const auth = JSON.parse(readFileSync(process.env.PLAYWRIGHT_M3_AUTH_FILE!, 'utf8'))
  await page.addInitScript(token => localStorage.setItem('accessToken', token), auth.adminToken)
  await page.goto('/admin/analytics')
  await page.getByLabel('开始日期').fill(auth.futureDate)
  await page.getByLabel('结束日期').fill(auth.futureDate)
  await expect(page.getByRole('button', { name: '查询日报' })).toBeEnabled()
  await page.getByRole('button', { name: '查询日报' }).focus()
  await page.getByRole('button', { name: '查询日报' }).press('Enter')
  await expect(page.getByText('暂无可判定数据').first()).toBeVisible()
  const student = await page.context().newPage()
  await student.addInitScript(token => localStorage.setItem('accessToken', token), auth.studentToken)
  await student.goto('/admin/analytics')
  await expect(student).toHaveURL(/\/$/)
  await student.close()
})
