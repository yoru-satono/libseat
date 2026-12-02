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
