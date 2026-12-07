import { test, expect } from '@playwright/test'
import { dashboard, payload, onlineReport, process } from './fixtures/online-analytics'
import legacy from './fixtures/ai5-report.json' with { type: 'json' }
import zh from '../src/i18n/zh-CN/admin.json' with { type: 'json' }
import en from '../src/i18n/en-US/admin.json' with { type: 'json' }

// Browser UI verification uses fixed API facts. Real HTTP/PostgreSQL/SSE/PDF are covered by OnlineAdaptersHttpTest.
for (const locale of ['zh-CN', 'en-US'] as const) for (const width of [390, 1440]) {
  test(`online dashboard, assistant and historical reports ${locale} ${width}`, async ({ page }, info) => {
    const labels = locale === 'zh-CN' ? zh : en
    const failures: string[] = []; let requests = 0, busy = false
    page.on('pageerror', error => failures.push(error.message))
    await page.setViewportSize({ width, height: 950 })
    await page.clock.setFixedTime(new Date('2026-11-23T02:00:01Z'))
    await page.addInitScript(() => localStorage.setItem('accessToken', 'browser-fixture'))
    await page.route('**/api/v1/**', async route => {
      const url = new URL(route.request().url()), path = url.pathname.replace('/api/v1', '')
      let data: unknown
      if (path === '/users/me') data = { id: 'fixture-admin', realName: 'Fixture', userNo: 'fixture', role: 'ADMIN', status: 'ACTIVE', preferredLocale: locale }
      else if (path === '/admin/ai/status') data = { enabled: true, analyticsEnabled: true, analyticsMode: 'online' }
      else if (path === '/admin/analytics/filters') data = { libraries: [], locations: [] }
      else if (path === '/admin/analytics/waitlist-process') data = process
      else if (path === '/admin/analytics/dashboard') {
        requests++
        if (busy) { await route.fulfill({ json: { code: 'C0002', message: 'busy', reason: 'ANALYTICS_BUSY', data: null } }); return }
        const period = { ...dashboard.period, dateFrom: url.searchParams.get('dateFrom')!, dateTo: url.searchParams.get('dateTo')! }
        data = { ...dashboard, period, hours: url.searchParams.get('includeHours') === 'true' ? Array.from({ length: 24 }, (_, hour) => ({ businessDate: '2026-11-19', hour, usageSeconds: hour === 10 ? 3600 : 0 })) : [] }
      } else if (path === '/admin/ai/conversations') data = { id: 'chat-fixture', messages: [] }
      else if (path.endsWith('/messages')) {
        const result = { id: 'result-fixture', type: 'queryMetrics', queriedAt: dashboard.metadata.queriedAt, query: {}, data: payload }
        await route.fulfill({ contentType: 'text/event-stream', body: `event:start\ndata:{"requestId":"fixture"}\n\nevent:tool_result\ndata:${JSON.stringify(result)}\n\nevent:delta\ndata:{"text":"Verified 1"}\n\nevent:done\ndata:{}\n\n` }); return
      } else if (path === '/admin/ai/reports/live') data = onlineReport()
      else if (path === '/admin/ai/reports/legacy') data = legacy
      else data = { items: [], total: 0 }
      await route.fulfill({ json: { code: '00000', data } })
    })
    const noOverflow = async () => expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 2)).toBeTruthy()
    await page.goto('/admin/analytics')
    await expect(page.getByRole('heading', { name: labels.online.title, exact: true })).toBeVisible()
    await expect(page.getByText(labels.online.cutoff, { exact: false }).first()).toBeVisible()
    await expect(page.getByRole('heading', { name: labels.online.processTitle, exact: true })).toBeVisible()
    await expect(page.getByText(labels.online.insufficient, { exact: true })).toBeVisible()
    await expect(page.getByText(labels.online.matchSource, { exact: false }).last()).toBeVisible()
    expect(requests).toBe(1)
    await page.getByRole('button', { name: labels.online.loadHours }).click()
    await expect(page.locator('[style*="grid-template-columns"] > div')).toHaveCount(24)
    await noOverflow()
    busy = true
    await page.getByRole('button', { name: labels.AnalyticsPage.text5, exact: true }).click()
    await expect(page.getByRole('alert')).toContainText(labels.online.busy)
    await expect(page.getByRole('alert')).toContainText(labels.online.stale)
    expect(requests).toBe(3)
    busy = false
    await page.getByRole('button', { name: labels.online.retry, exact: true }).click()
    await expect(page.getByRole('alert')).toHaveCount(0)
    expect(requests).toBe(4)
    await page.screenshot({ path: info.outputPath('dashboard.png'), fullPage: true })
    await page.goto('/admin/ai')
    await expect(page.getByText(labels.online.assistantScope)).toBeVisible()
    await page.getByRole('textbox').fill('metrics')
    await page.getByRole('button', { name: labels.AiAnalyticsPage.AppButton3, exact: true }).click()
    await expect(page.getByText('Verified 1', { exact: true })).toBeVisible()
    await expect(page.getByRole('heading', { name: labels.online.source, exact: true })).toBeVisible()
    await noOverflow()
    await page.screenshot({ path: info.outputPath('assistant.png'), fullPage: true })
    await page.goto('/admin/ai/reports/live')
    await expect(page.locator('.report-paper')).toContainText(labels.online.source)
    await expect(page.locator('.report-paper')).toContainText(labels.online.cutoff)
    await expect(page.locator('.report-paper')).not.toContainText(labels.AnalyticsPage.summary2)
    await noOverflow()
    await page.screenshot({ path: info.outputPath('online-report.png'), fullPage: true })
    await page.goto('/admin/ai/reports/legacy')
    await expect(page.locator('.report-paper')).toContainText('weekly-v1')
    await expect(page.locator('.report-paper details')).not.toHaveCount(0)
    await noOverflow()
    expect(failures).toEqual([])
  })
}
