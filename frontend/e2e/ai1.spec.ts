import { expect, test } from '@playwright/test'

for (const width of [1440, 768, 390]) {
  test(`AI1 query cards and restored history at ${width}px`, async ({ page }, info) => {
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.message))
    await page.setViewportSize({ width, height: 900 })
    const base = { id: 'query-seat', query: { date: '2026-11-27', startTime: '14:00', endTime: '16:00' }, queriedAt: '2026-11-26T10:00:00+08:00' }
    const results = [
      { ...base, type: 'searchAvailableSeats', data: { items: [{ id: 'seat-1', libraryName: '中心图书馆东区分馆', seatNo: 'B1-Q-001', floor: -1, area: 'QUIET', hasPower: true, hasComputer: true, hasWindow: false }], total: 1, page: 1, pageSize: 5, totalPages: 1 } },
      { ...base, id: 'query-reservation', type: 'getMyReservation', data: { id: 'reservation-1', libraryName: '中心图书馆', seatNo: '0-Q-001', date: '2026-11-27', startTime: '14:00', endTime: '16:00', status: 'ACTIVE', canCancel: true } },
      { ...base, id: 'query-rules', type: 'getEffectiveRules', data: { source: 'GLOBAL', requestedLibraryName: '中心图书馆', cancelBeforeMinutes: 30, renewBeforeMinutes: 15, rules: { openTimeStart: '07:00', openTimeEnd: '22:00', advanceDaysMax: 7, singleMinMinutes: 30, singleMaxHours: 4, dailyMaxHours: 6, checkinEarlyMinutes: 10, checkinLateMinutes: 15, noShowThreshold: 3, suspendDays: 7, updatedAt: '2026-11-26T10:00:00+08:00' } } },
      { ...base, id: 'query-waitlists', type: 'listMyWaitlists', data: { items: [{ id: 'waitlist-1', libraryName: '中心图书馆', seatNo: 'A001', date: '2026-11-27', startTime: '14:00', endTime: '16:00', offeredStartTime: '14:30', offeredEndTime: '15:30', expiresAt: '2026-11-27T15:00:00+08:00', status: 'NOTIFIED' }], total: 1, page: 1, pageSize: 10, totalPages: 1 } },
    ]
    let saved = false
    await page.addInitScript(() => { localStorage.setItem('accessToken', 'fixture'); localStorage.setItem('refreshToken', 'fixture') })
    await page.route('**/api/v1/**', async route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/messages')) {
        saved = true
        const body = 'event:start\ndata:{"requestId":"request"}\n\n' + results.map(result => `event:tool_result\ndata:${JSON.stringify(result)}\n\n`).join('') + 'event:delta\ndata:{"text":"查询完成。以下是查询时的业务数据。"}\n\nevent:done\ndata:{"usageKnown":true}\n\n'
        await route.fulfill({ contentType: 'text/event-stream', body }); return
      }
      let data: unknown = null
      if (path.endsWith('/users/me')) data = { id: 'user-1', realName: '读者', userNo: 'S001', role: 'STUDENT', status: 'ACTIVE' }
      else if (path.endsWith('/ai/status')) data = { enabled: true }
      else if (path.includes('/ai/conversations')) data = { id: 'conversation-1', messages: saved ? [{ role: 'user', content: '查空位、预约、规则和候补' }, { role: 'assistant', content: '查询完成。以下是查询时的业务数据。', results }] : [], generating: false }
      else if (path.endsWith('/notifications/unread-count')) data = { unreadCount: 0 }
      await route.fulfill({ json: { code: '00000', data } })
    })
    await page.goto('/ai')
    await page.getByRole('textbox', { name: '发送消息' }).fill('查空位、预约、规则和候补')
    await page.getByRole('button', { name: '发送', exact: true }).click()
    await expect(page.getByText('B1-Q-001', { exact: false })).toHaveCount(1)
    await page.getByRole('region', { name: '空位查询' }).scrollIntoViewIfNeeded()
    await expect(page.getByText('-1 层 · 安静区 · 电源 · 电脑')).toBeVisible()
    await page.screenshot({ path: info.outputPath(`ai1-seats-${width}.png`), fullPage: true })
    await page.getByRole('region', { name: '有效规则' }).scrollIntoViewIfNeeded()
    await expect(page.getByText('使用全局回退规则', { exact: false })).toBeVisible()
    await page.screenshot({ path: info.outputPath(`ai1-rules-${width}.png`), fullPage: true })
    await page.getByRole('region', { name: '我的候补' }).scrollIntoViewIfNeeded()
    await expect(page.getByText('通知时段：14:30–15:30')).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    const link = page.getByRole('link', { name: '查看预约详情' })
    await expect(link).toHaveAttribute('href', '/reservations/reservation-1')
    await page.reload()
    await expect(page.getByText('B1-Q-001', { exact: false })).toHaveCount(1)
    expect(errors).toEqual([])
  })
}
