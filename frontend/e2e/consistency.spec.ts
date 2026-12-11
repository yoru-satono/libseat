import { test, expect } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { api, call, createSeat, createUser, futureSlot } from './helpers/fixtures'
import { loginAs } from './helpers/auth'

for (const mobile of [false, true]) {
  test((mobile ? '移动端' : '桌面端') + '保留零楼层、负楼层并正确清空筛选', async ({ page, request }) => {
    await page.setViewportSize(mobile ? { width: 390, height: 844 } : { width: 1440, height: 1000 })
    const { admin, library, seat } = await createSeat(request)
    await call(request, 'POST', '/seats', admin, { libraryId: library.id, seatNo: 'ZERO', floor: 0, area: 'QUIET' })
    await call(request, 'POST', '/seats', admin, { libraryId: library.id, seatNo: 'BASEMENT', floor: -1, area: 'QUIET' })
    await page.goto('/seats')
    async function openFilter() {
      if (mobile) await page.getByRole('button', { name: '筛选', exact: true }).click()
      return mobile ? page.getByRole('dialog', { name: '筛选条件' }) : page.locator('aside')
    }
    let filter = await openFilter()
    await filter.getByRole('button', { name: '全部图书馆', exact: true }).click()
    await page.getByRole('option', { name: library.name, exact: true }).click()
    for (const floor of ['0', '-1', '1', '']) {
      if (floor !== '0') filter = await openFilter()
      await filter.getByLabel('楼层', { exact: true }).fill(floor)
      const pending = page.waitForResponse(r => {
        const url = new URL(r.url())
        return url.pathname === '/api/v1/seats' && url.searchParams.get('libraryId') === library.id
      })
      await filter.getByRole('button', { name: '查询', exact: true }).click()
      const response = await pending, payload = await response.json()
      expect(payload.code).toBe('00000')
      expect(new URL(response.url()).searchParams.get('floor')).toBe(floor || null)
      expect(payload.data.items).toHaveLength(floor === '' ? 3 : 1)
      if (floor !== '') expect(payload.data.items[0].floor).toBe(Number(floor))
      await expect(page.getByTestId('seat-card')).toHaveCount(floor === '' ? 3 : 1)
    }
    expect(seat.floor).toBe(1)
  })
}

test('预约审计可在页面单独筛选', async ({ page, request }) => {
  const user = await createUser(request), { admin, seat } = await createSeat(request)
  const reservation = await call(request, 'POST', '/reservations', user.token, futureSlot(seat.id))
  await call(request, 'DELETE', '/admin/reservations/' + reservation.id, admin)
  await loginAs(page, 'A000001')
  await page.goto('/admin/audit-logs')
  await page.getByRole('main').locator('select').selectOption('reservation')
  const pending = page.waitForResponse(r => new URL(r.url()).pathname === '/api/v1/admin/audit-logs'
    && new URL(r.url()).searchParams.get('targetType') === 'reservation')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  const response = await pending, payload = await response.json()
  expect(new URL(response.url()).searchParams.get('page')).toBe('1')
  expect(payload.code).toBe('00000')
  expect(payload.data.items.length).toBeGreaterThan(0)
  expect(payload.data.items.every((item: { targetType: string }) => item.targetType === 'reservation')).toBe(true)
  expect(payload.data.items.some((item: { targetId: string }) => item.targetId === reservation.id)).toBe(true)
  expect(payload.data.items.some((item: { targetId: string; actionType: string }) => item.targetId === reservation.id && item.actionType === 'CANCEL_RESERVATION')).toBe(true)
  await expect(page.locator('tbody')).toContainText('取消预约')
})

test('空院系旧值保持 null，候补响应包含楼层与区域', async ({ page, request }) => {
  const user = await createUser(request), { seat } = await createSeat(request)
  const profile = await call(request, 'GET', '/users/me', user.token)
  expect(profile.department).toBeNull()
  const change = await call(request, 'POST', '/users/me/change-requests', user.token, { fieldName: 'department', newValue: '一致性回归院系' })
  expect(change.oldValue).toBeNull()
  for (const [url, token] of [['/users/me/change-requests', user.token], ['/admin/change-requests', user.admin]]) {
    const list = await call(request, 'GET', url!, token)
    expect(list.items.find((item: { id: string }) => item.id === change.id).oldValue).toBeNull()
  }
  const slot = futureSlot(seat.id)
  const waitlist = await call(request, 'POST', '/waitlists', user.token, slot)
  const records = await call(request, 'GET', '/waitlists', user.token)
  for (const item of [waitlist, records.items.find((item: { id: string }) => item.id === waitlist.id)]) {
    expect(item.floor).toBe(seat.floor)
    expect(item.area).toBe(seat.area)
  }
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await loginAs(page, user.userNo, user.password)
  await page.goto('/profile')
  await expect(page.getByText('院系： → 一致性回归院系', { exact: true })).toBeVisible()
  expect(errors).toEqual([])
})

test('空白名称更新被拒绝，null、省略及正常局部更新继续可用', async ({ request }) => {
  const { admin, library, seat } = await createSeat(request)
  for (const blank of ['', '  ', '\t\r\n', '\u2003']) {
    for (const [route, data] of [
      ['/seats/' + seat.id, { seatNo: blank }],
      ['/admin/libraries/' + library.id, { name: blank }],
    ] as const) {
      const response = await request.put(api + route, { headers: { Authorization: 'Bearer ' + admin }, data })
      expect((await response.json()).code).toBe('A0400')
    }
    expect((await call(request, 'GET', '/seats/' + seat.id)).seatNo).toBe(seat.seatNo)
    expect((await call(request, 'GET', '/libraries/' + library.id)).name).toBe(library.name)
  }
  expect((await call(request, 'PUT', '/seats/' + seat.id, admin, { seatNo: null, hasPower: true })).seatNo).toBe(seat.seatNo)
  expect((await call(request, 'PUT', '/seats/' + seat.id, admin, { hasWindow: true })).hasWindow).toBe(true)
  expect((await call(request, 'PUT', '/admin/libraries/' + library.id, admin, { name: null, address: 'New address' })).name).toBe(library.name)
  expect((await call(request, 'PUT', '/admin/libraries/' + library.id, admin, { address: 'Other address' })).address).toBe('Other address')
  expect((await call(request, 'PUT', '/seats/' + seat.id, admin, { seatNo: ' Renamed ' })).seatNo).toBe(' Renamed ')
  expect((await call(request, 'PUT', '/admin/libraries/' + library.id, admin, { name: ' Renamed-' + randomUUID() + ' ' })).name).toMatch(/^ Renamed-.* $/)
})

test('并发同字段申请仅成功一次，处理后允许重新提交', async ({ request }) => {
  for (let round = 0; round < 3; round++) {
    const user = await createUser(request)
    const responses = await Promise.all(Array.from({ length: 5 }, (_, i) => request.post(api + '/users/me/change-requests', {
      headers: { Authorization: 'Bearer ' + user.token }, data: { fieldName: 'department', newValue: '并发回归-' + i },
    }).then(r => r.json())))
    expect(responses.filter(r => r.code === '00000')).toHaveLength(1)
    expect(responses.filter(r => r.code === 'A0400')).toHaveLength(4)
    expect(responses.filter(r => r.code === 'A0400').every(r => r.message === '该字段已有待审核申请')).toBe(true)
    const listing = await call(request, 'GET', '/users/me/change-requests', user.token)
    const pending = listing.items.filter((i: { fieldName: string; status: string }) => i.fieldName === 'department' && i.status === 'PENDING')
    expect(pending).toHaveLength(1)
    await call(request, 'POST', '/users/me/change-requests', user.token, { fieldName: 'realName', newValue: '不同字段' })
    const action = round % 2 === 0 ? 'APPROVED' : 'REJECTED'
    await call(request, 'PATCH', '/admin/change-requests/' + pending[0].id, user.admin, { action })
    await call(request, 'POST', '/users/me/change-requests', user.token, { fieldName: 'department', newValue: '处理后重提' })
  }
})
