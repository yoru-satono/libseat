import { expect, test } from '@playwright/test'
for (const width of [1440, 768, 390]) {
  test(`AI4 comparisons ranking evidence and partial coverage at ${width}px`, async ({ page }, info) => {
    await page.setViewportSize({ width, height: 1000 }); const errors: string[] = []; page.on('pageerror', error => errors.push(error.message))
    let history: unknown[] = [], calls = 0
    const period = { dateFrom: '2026-11-03', dateTo: '2026-11-04', summary: { rootReservationCount: 24, cancelledRootCount: 0, noShowRate: 0.5, noShowNumerator: 2, noShowDenominator: 4 }, coverage: 'COMPLETE', publishedDays: 2, missingDates: [], quality: 'PASS', asOfFrom: '2026-11-05T00:00:00Z', asOfTo: '2026-11-05T00:00:00Z', daily: [{ businessDate: '2026-11-03', value: 0.4, published: true }, { businessDate: '2026-11-04', value: 0.6, published: true }], partitions: [{ businessDate: '2026-11-03', modelRunId: 'model-fixture', inputRunId: 'input-fixture', asOf: '2026-11-05T00:00:00Z', quality: 'PASS', generatedAt: '2026-11-05T01:00:00Z' }] }
    const change = { delta: 0.4, percentagePoints: 40, relativeChange: 4, reason: null }
    await page.addInitScript(() => { localStorage.setItem('accessToken', 'fixture'); localStorage.setItem('refreshToken', 'fixture'); sessionStorage.setItem('libseat.ai.conversation.admin-1', 'personal') })
    await page.route('**/api/v1/**', async route => {
      const path = new URL(route.request().url()).pathname; let data: unknown = null
      if (path.endsWith('/users/me')) data = { id: 'admin-1', realName: '运营管理员', userNo: 'A001', role: 'ADMIN', status: 'ACTIVE' }
      else if (path.endsWith('/admin/ai/status')) data = { enabled: true, analyticsEnabled: true }
      else if (path.endsWith('/admin/ai/conversations')) data = { id: 'analytics', messages: [], generating: false }
      else if (path.endsWith('/messages')) {
        expect(path).toContain('/admin/ai/'); calls++
        const partial = calls > 1
        const result = { id: `r${calls}`, type: 'comparePeriods', query: {}, queriedAt: new Date().toISOString(), data: { kind: 'COMPARISON', metric: 'NO_SHOW_RATE', groupBy: 'LIBRARY', direction: 'DESC', filter: { libraryId: null, floor: 0, area: 'QUIET' }, current: partial ? { ...period, coverage: 'PARTIAL', missingDates: ['2026-11-04'], publishedDays: 1 } : period, previous: { ...period, dateFrom: '2026-11-01', dateTo: '2026-11-02', summary: { ...period.summary, noShowRate: 0.1 } }, comparable: !partial, comparisonReason: partial ? '所选日期未完整发布，暂不计算差值或排名' : null, change: partial ? null : change, excludedLibraries: 1, ranking: partial ? [] : [{ rank: 1, libraryId: 'a', libraryName: '中心图书馆东区', value: 0.5, numerator: 2, denominator: 4, change }] } }
        const text = partial ? '日期未完整发布，请先核对缺失日期。' : '已按同一快照比较两期，排名与变化见结果卡片。'
        history = [...history, { role: 'user', content: route.request().postDataJSON().message }, { role: 'assistant', content: text, results: [result] }]
        await route.fulfill({ contentType: 'text/event-stream', body: `event:start\ndata:{"requestId":"req"}\n\nevent:tool_result\ndata:${JSON.stringify(result)}\n\nevent:delta\ndata:${JSON.stringify({ text })}\n\nevent:done\ndata:{"usageKnown":true,"inputTokens":10,"outputTokens":3}\n\n` }); return
      } else if (path.endsWith('/admin/ai/conversations/analytics')) data = { id: 'analytics', messages: history, generating: false }
      await route.fulfill({ json: { code: '00000', data } })
    })
    await page.goto('/admin/ai'); await expect(page.getByRole('heading', { name: 'AI 运营助手', exact: true })).toBeVisible()
    await page.getByRole('textbox', { name: '运营问题' }).fill('比较两期各馆爽约率'); await page.getByRole('button', { name: '发送', exact: true }).click()
    await expect(page.getByText('+40', { exact: true }).first()).toBeVisible(); await expect(page.getByRole('table')).toBeVisible()
    await page.getByText('发布证据与批次', { exact: true }).click(); await expect(page.getByText(/模型批次 model-fixture/).first()).toBeVisible()
    await page.evaluate(() => window.scrollTo(0, 0)); await page.screenshot({ path: info.outputPath(`ai4-comparison-${width}.png`), fullPage: true })
    await page.reload(); await expect(page.getByRole('table')).toBeVisible(); expect(await page.evaluate(() => sessionStorage.getItem('libseat.ai.conversation.admin-1'))).toBe('personal')
    await page.getByRole('textbox', { name: '运营问题' }).fill('检查未完整的比较'); await page.getByRole('button', { name: '发送', exact: true }).click()
    await expect(page.getByText('所选日期未完整发布，暂不计算差值或排名')).toBeVisible(); expect(calls).toBe(2)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await page.screenshot({ path: info.outputPath(`ai4-partial-${width}.png`), fullPage: true }); expect(errors).toEqual([])
  })
}
