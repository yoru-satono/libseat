import { expect, test } from '@playwright/test'

for (const width of [1440, 768, 390]) {
  test(`AI2 sources, reading and changed version at ${width}px`, async ({ page }, info) => {
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.message))
    await page.setViewportSize({ width, height: 900 })
    let expired = false
    const evidence = { status: 'available', indexVersion: 'generation', sources: [{ number: 1, sourceId: 'user-guide', sectionId: 'cancel-booking', title: 'LibSeat 用户操作与规则', heading: '如何取消预约及取消截止时间', version: '1234567890abcdef', score: .9 }] }
    await page.addInitScript(() => { localStorage.setItem('accessToken', 'fixture'); localStorage.setItem('refreshToken', 'fixture') })
    await page.route('**/api/v1/**', async route => {
      const path = new URL(route.request().url()).pathname
      if (path.includes('/knowledge/sources/')) {
        await route.fulfill({ json: expired ? { code: 'A0410', message: '来源已更新' } : { code: '00000', data: { title: 'LibSeat 用户操作与规则', heading: '如何取消预约及取消截止时间', version: '1234567890abcdef', body: '用户只能取消待签到 ACTIVE 状态的预约。恰好开始前30分钟仍允许取消，晚于该时刻不能取消。\n\n判断某条预约现在能否取消，需要重新查询本人预约详情中的 canCancel。' } } }); return
      }
      if (path.endsWith('/messages')) {
        await route.fulfill({ contentType: 'text/event-stream', body: `event:start\ndata:{"requestId":"request"}\n\nevent:knowledge_sources\ndata:${JSON.stringify(evidence)}\n\nevent:delta\ndata:{"text":"在预约详情取消；仅待签到状态，开始前30分钟截止。[1]"}\n\nevent:done\ndata:{"usageKnown":true}\n\n` }); return
      }
      let data: unknown = null
      if (path.endsWith('/users/me')) data = { id: 'user-1', realName: '读者', userNo: 'S001', role: 'STUDENT', status: 'ACTIVE' }
      else if (path.endsWith('/ai/status')) data = { enabled: true }
      else if (path.includes('/ai/conversations')) data = { id: 'conversation', messages: [], generating: false }
      else if (path.endsWith('/notifications/unread-count')) data = { unreadCount: 0 }
      await route.fulfill({ json: { code: '00000', data } })
    })
    await page.goto('/ai')
    await page.getByRole('textbox', { name: '发送消息' }).fill('如何取消预约？')
    await page.getByRole('button', { name: '发送', exact: true }).click()
    const link = page.getByRole('link', { name: '[1] 如何取消预约及取消截止时间' })
    await link.scrollIntoViewIfNeeded(); await expect(link).toBeVisible()
    await page.screenshot({ path: info.outputPath(`ai2-citations-${width}.png`), fullPage: true })
    await link.click()
    await expect(page.getByRole('heading', { name: '如何取消预约及取消截止时间' })).toBeVisible()
    await expect(page.getByText('恰好开始前30分钟', { exact: false })).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await page.screenshot({ path: info.outputPath(`ai2-source-${width}.png`), fullPage: true })
    expired = true; await page.reload()
    await expect(page.getByRole('alert')).toContainText('来源已更新、不可用或无权访问')
    expect(errors).toEqual([])
  })
}
