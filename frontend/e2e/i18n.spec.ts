import { expect, test, type Page } from '@playwright/test'

async function signIn(page: Page) {
  await page.goto('/login')
  await page.getByLabel('Student or staff ID').fill('S001')
  await page.getByLabel('Password', { exact: true }).fill('password')
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  await page.waitForURL('/')
}

test('browser language is used for guests and account preference follows the user', async ({ browser, baseURL }) => {
  let preference: 'zh-CN' | 'en-US' | null = null
  const patchLanguages: string[] = []
  let fail = false

  async function environment() {
    const context = await browser.newContext({ locale: 'en-GB', baseURL })
    await context.route('**/api/v1/**', async route => {
      const request = route.request()
      const path = new URL(request.url()).pathname
      let data: unknown = null
      if (path.endsWith('/auth/login')) data = { accessToken: 'fixture', refreshToken: 'fixture-refresh' }
      else if (path.endsWith('/users/me')) {
        if (request.method() === 'PATCH') {
          patchLanguages.push(request.headers()['accept-language'])
          if (fail) {
            await route.fulfill({ json: { code: 'C0002', message: 'Unavailable', data: null } })
            return
          }
          preference = request.postDataJSON().preferredLocale
        }
        data = { id: 'fixture-user', userNo: 'S001', preferredLocale: preference, realName: 'Reader', role: 'STUDENT', status: 'ACTIVE' }
      } else if (path.endsWith('/notifications/unread-count')) data = { count: 0 }
      else if (path.endsWith('/reservations')) data = { items: [], total: 0, page: 1, pageSize: 20, totalPages: 0 }
      else if (path.endsWith('/libraries')) data = []
      await route.fulfill({ json: { code: '00000', message: 'success', data } })
    })
    return context
  }

  const first = await environment()
  const second = await environment()
  try {
    const page = await first.newPage()
    await signIn(page)
    await expect(page.locator('html')).toHaveAttribute('lang', 'en-US')
    await page.getByLabel('Interface language').selectOption('zh-CN')
    await expect(page.locator('html')).toHaveAttribute('lang', 'zh-CN')
    await expect(page.getByLabel('界面语言')).toHaveValue('zh-CN')
    expect(patchLanguages).toEqual(['en-US'])

    const other = await second.newPage()
    await signIn(other)
    await expect(other.getByLabel('界面语言')).toHaveValue('zh-CN')
    fail = true
    await other.getByLabel('界面语言').selectOption('en-US')
    await expect(other.getByText('语言设置保存失败，请重试')).toBeVisible()
    await expect(other.getByLabel('界面语言')).toHaveValue('zh-CN')
    fail = false
    await other.getByLabel('界面语言').selectOption('en-US')
    await expect(other.getByLabel('Interface language')).toHaveValue('en-US')
    await other.reload()
    await expect(other.locator('html')).toHaveAttribute('lang', 'en-US')
    await other.getByLabel('Interface language').selectOption('zh-CN')
    await expect(other.locator('html')).toHaveAttribute('lang', 'zh-CN')
    await other.getByTitle('退出登录').click()
    await expect(other.locator('html')).toHaveAttribute('lang', 'en-US')
  } finally {
    await first.close()
    await second.close()
  }
})

test('unsupported browser language falls back to Chinese', async ({ browser, baseURL }) => {
  const context = await browser.newContext({ locale: 'fr-FR', baseURL })
  try {
    const page = await context.newPage()
    await page.goto('/login')
    await expect(page.locator('html')).toHaveAttribute('lang', 'zh-CN')
    await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible()
  } finally {
    await context.close()
  }
})

test('notification language refresh ignores a late response and preserves legacy text', async ({ page }) => {
  let preference = 'zh-CN', release!: () => void, requested!: () => void
  const held = new Promise<void>(resolve => { release = resolve })
  const started = new Promise<void>(resolve => { requested = resolve })
  await page.addInitScript(() => { localStorage.setItem('accessToken', 'fixture'); localStorage.setItem('refreshToken', 'fixture') })
  await page.route('**/api/v1/**', async route => {
    const req = route.request(), path = new URL(req.url()).pathname
    let data: unknown = null
    if (path.endsWith('/users/me')) {
      if (req.method() === 'PATCH') preference = req.postDataJSON().preferredLocale
      data = { id: 'reader', userNo: 'S001', realName: 'Reader', role: 'STUDENT', status: 'ACTIVE', preferredLocale: preference }
    } else if (path.endsWith('/notifications/unread-count')) data = { count: 2 }
    else if (path.endsWith('/notifications')) {
      const english = req.headers()['accept-language'] === 'en-US'
      if (english) { requested(); await held }
      const item = { type: 'RESERVATION_SUCCESS', isRead: false, relatedId: null, readAt: null, createdAt: '2026-12-02T09:00:00+08:00' }
      data = { items: [{ ...item, id: 'new', title: english ? 'Current notification' : '当前通知', content: english ? 'Current body' : '当前正文' }, { ...item, id: 'old', title: 'Legacy title', content: 'Legacy body' }], total: 2, page: 1, pageSize: 20, totalPages: 1 }
    }
    await route.fulfill({ json: { code: '00000', message: 'success', data } })
  })
  await page.goto('/notifications')
  await expect(page.getByText('当前通知', { exact: true })).toBeVisible()
  await page.getByLabel('界面语言').selectOption('en-US')
  await started
  await page.getByLabel('Interface language').selectOption('zh-CN')
  await expect(page.getByText('当前通知', { exact: true })).toBeVisible()
  const lateResponse = page.waitForResponse(res => new URL(res.url()).pathname.endsWith('/notifications') && res.request().headers()['accept-language'] === 'en-US')
  release(); await lateResponse
  await expect(page.getByText('Legacy title', { exact: true })).toBeVisible()
  await expect(page.getByText('Current notification', { exact: true })).toHaveCount(0)
  await expect(page.getByText('当前通知', { exact: true })).toBeVisible()
})
