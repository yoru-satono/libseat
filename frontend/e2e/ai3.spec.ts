import { expect, test } from '@playwright/test'

for (const width of [1440, 768, 390]) {
  test(`AI3 explicit confirmation and lost-response recovery at ${width}px`, async ({ page }, info) => {
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.message))
    await page.setViewportSize({ width, height: 900 })
    const seat = { id: 'seat-1', libraryId: 'library', libraryName: '中心图书馆东区', seatNo: '0-Q-001', floor: 0, area: 'QUIET', hasPower: true, hasComputer: false, hasWindow: true }
    const query = { id: 'source-1', type: 'searchAvailableSeats', query: { date: '2026-11-27', startTime: '14:00', endTime: '16:00' }, queriedAt: new Date().toISOString(), data: { items: [seat], total: 1, page: 1, pageSize: 5, totalPages: 1 } }
    let action: Record<string, any> | null = null, confirms = 0
    await page.addInitScript(() => {
      localStorage.setItem('accessToken', 'fixture'); localStorage.setItem('refreshToken', 'fixture')
      sessionStorage.setItem('libseat.ai.conversation.user-1', 'conversation')
    })
    await page.route('**/api/v1/**', async route => {
      const path = new URL(route.request().url()).pathname
      if (path.endsWith('/confirm')) {
        confirms++; expect(route.request().postDataJSON()).toEqual({})
        action = { ...action, status: 'SUCCEEDED', completedAt: new Date().toISOString(), result: { id: 'reservation-1' } }
        await route.abort('failed'); return
      }
      if (path.endsWith('/conversations/conversation/actions')) {
        expect(route.request().postDataJSON()).toEqual({ type: 'CREATE', sourceResultId: 'source-1', targetId: 'seat-1' })
        action = { id: 'action-1', conversationId: 'conversation', type: 'CREATE', status: 'PENDING', target: { seat, reservationId: null, date: '2026-11-27', startTime: '14:00', endTime: '16:00' }, createdAt: new Date().toISOString(), expiresAt: new Date(Date.now() + 300000).toISOString(), result: null, error: null }
        await route.fulfill({ json: { code: '00000', data: action } }); return
      }
      let data: unknown = null
      if (path.endsWith('/users/me')) data = { id: 'user-1', realName: '读者', userNo: 'S001', role: 'STUDENT', status: 'ACTIVE' }
      else if (path.endsWith('/ai/status')) data = { enabled: true }
      else if (path.includes('/ai/actions/')) data = action
      else if (path.endsWith('/ai/conversations/conversation')) data = { id: 'conversation', generating: false, messages: [{ role: 'assistant', content: '查询完成', results: [query] }], actions: action ? [action] : [] }
      else if (path.endsWith('/notifications/unread-count')) data = { unreadCount: 0 }
      await route.fulfill({ json: { code: '00000', data } })
    })
    await page.goto('/ai')
    await page.getByRole('button', { name: '预约此座位' }).click()
    await expect(page.getByRole('button', { name: '确认预约', exact: true })).toBeVisible()
    expect(confirms).toBe(0)
    await page.getByRole('region', { name: '操作确认' }).scrollIntoViewIfNeeded()
    await page.screenshot({ path: info.outputPath(`ai3-pending-${width}.png`), fullPage: true })
    await page.getByRole('button', { name: '确认预约', exact: true }).click()
    await expect(page.getByText('预约已成功创建', { exact: false })).toBeVisible()
    expect(confirms).toBe(1)
    await page.reload()
    await expect(page.getByText('预约编号：reservation-1')).toBeVisible()
    await expect(page.getByRole('link', { name: '查看预约详情' })).toHaveAttribute('href', '/reservations/reservation-1')
    expect(confirms).toBe(1)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await page.screenshot({ path: info.outputPath(`ai3-success-${width}.png`), fullPage: true })
    expect(errors).toEqual([])
  })
}
