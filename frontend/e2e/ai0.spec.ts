import { expect, test, type Page } from '@playwright/test'

// UI fixtures only: backend ownership/cancellation is exercised by AiHttpIntegrationTest.
async function prepare(page: Page, enabled = true) {
  await page.addInitScript(() => {
    localStorage.setItem('accessToken', 'ui-fixture')
    localStorage.setItem('refreshToken', 'ui-fixture-refresh')
  })
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith('/messages')) {
      const text = '先阅读二十五分钟，再休息五分钟。'.repeat(12) + '<script>window.untrusted = true</script>'
      const body = `event:start\ndata:{"requestId":"ui-request"}\n\nevent:delta\ndata:${JSON.stringify({ text })}\n\nevent:done\ndata:{"usageKnown":false}\n\n`
      await route.fulfill({ contentType: 'text/event-stream', body }); return
    }
    let data: unknown = null
    if (path.endsWith('/users/me')) data = { id: 'ui-user', userNo: 'S001', realName: '读者', role: 'STUDENT', status: 'ACTIVE' }
    else if (path.endsWith('/ai/status')) data = { enabled }
    else if (path.endsWith('/ai/conversations')) data = { id: 'ui-conversation', messages: [], generating: false }
    else if (path.endsWith('/notifications/unread-count')) data = { count: 0, unreadCount: 0 }
    await route.fulfill({ json: { code: '00000', data, message: 'success' } })
  })
}

for (const width of [1440, 768, 390]) {
  test(`AI chat at ${width}px`, async ({ page }, info) => {
    const errors: string[] = []
    page.on('pageerror', error => errors.push(error.message))
    await page.setViewportSize({ width, height: 900 })
    await prepare(page)
    await page.goto('/ai')
    await expect(page.getByRole('heading', { name: '今天想聊些什么？' })).toBeVisible()
    await page.screenshot({ path: info.outputPath(`ai0-empty-${width}.png`), fullPage: true })
    await page.getByRole('textbox', { name: '发送消息' }).fill('帮我安排阅读计划')
    await page.getByRole('button', { name: '发送', exact: true }).click()
    await expect(page.getByText('先阅读二十五分钟', { exact: false })).toBeVisible()
    await expect(page.getByRole('button', { name: '发送', exact: true })).toBeVisible()
    expect(await page.evaluate(() => (window as any).untrusted)).toBeUndefined()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await page.screenshot({ path: info.outputPath(`ai0-answer-${width}.png`), fullPage: true })
    await page.getByRole('button', { name: '新对话' }).click()
    await expect(page.getByRole('heading', { name: '今天想聊些什么？' })).toBeVisible()
    expect(errors).toEqual([])
  })
}

test('disabled assistant remains readable without input', async ({ page }) => {
  await prepare(page, false)
  await page.goto('/ai')
  await expect(page.getByRole('heading', { name: 'AI 助手尚未启用' })).toBeVisible()
  await expect(page.getByRole('textbox', { name: '发送消息' })).toBeDisabled()
})

test('anonymous visitor is redirected to login', async ({ page }) => {
  await page.goto('/ai')
  await expect(page).toHaveURL(/\/login\?redirect=/)
})

test('stream failures display the localized server message and retain the input', async ({ page }) => {
  await prepare(page)
  await page.route('**/api/v1/ai/conversations/*/messages', async route => {
    expect(route.request().headers()['accept-language']).toBe('zh-CN')
    await route.fulfill({
      contentType: 'text/event-stream',
      body: 'event:error\ndata:{"code":"C0002","reason":"AI_RESPONSE_TIMEOUT","message":"回答超时，请重试"}\n\n',
    })
  })
  await page.goto('/ai')
  const input = page.getByRole('textbox', { name: '发送消息' })
  await input.fill('查看可用座位')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.getByText('回答超时，请重试', { exact: true })).toBeVisible()
  await expect(input).toHaveValue('查看可用座位')
})

test('switching language keeps the AI draft and active stream', async ({ page }) => {
  await prepare(page)
  let preference = 'zh-CN', cancellations = 0, release!: () => void
  const gate = new Promise<void>(resolve => { release = resolve })
  await page.route('**/api/v1/users/me', route => {
    if (route.request().method() === 'PATCH') preference = route.request().postDataJSON().preferredLocale
    return route.fulfill({ json: { code: '00000', data: { id: 'ui-user', userNo: 'S001', realName: 'Reader', role: 'STUDENT', status: 'ACTIVE', preferredLocale: preference } } })
  })
  await page.route('**/api/v1/ai/conversations/*/cancel', route => { cancellations++; return route.fulfill({ json: { code: '00000', data: null } }) })
  await page.route('**/api/v1/ai/conversations/*/messages', async route => {
    await gate
    await route.fulfill({ contentType: 'text/event-stream', body: 'event:start\ndata:{"requestId":"active"}\n\nevent:delta\ndata:{"text":"Completed original request"}\n\nevent:done\ndata:{}\n\n' })
  })
  await page.goto('/ai')
  await page.locator('#ai-message').fill('unsaved draft')
  await page.getByLabel('界面语言').selectOption('en-US')
  await expect(page.locator('#ai-message')).toHaveValue('unsaved draft')
  await page.getByRole('button', { name: 'Send', exact: true }).click()
  await page.getByLabel('Interface language').selectOption('zh-CN')
  await expect(page.getByRole('button', { name: '停止生成', exact: true })).toBeVisible()
  release()
  await expect(page.getByText('Completed original request')).toBeVisible()
  expect(cancellations).toBe(0)
})
