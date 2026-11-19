import { test, expect } from '@playwright/test'
import { loginAs } from './helpers/auth'
import { createUser } from './helpers/fixtures'

const api = process.env.E2E_API_BASE_URL || 'http://localhost:8080/api/v1'

test('签到 → 详情签退 → 候补用户确认剩余预约', async ({ page, request, browser }) => {
  const ownerFixture = await createUser(request), guestFixture = await createUser(request)
  const admin = ownerFixture.admin
  const adminHeaders = { Authorization: `Bearer ${admin}` }
  const libRes = await request.post(`${api}/admin/libraries`, { headers: adminHeaders, data: { name: `checkout-${Date.now()}` } })
  const lib = (await libRes.json()).data
  const seatRes = await request.post(`${api}/seats`, { headers: adminHeaders, data: { libraryId: lib.id, seatNo: 'CHECKOUT-01', floor: 1, area: 'QUIET' } })
  const seat = (await seatRes.json()).data
  const ruleRes = await request.get(`${api}/admin/system-rules`, { headers: adminHeaders })
  const { id: _id, libraryId: _lib, libraryName: _name, updatedAt: _at, ...rules } = (await ruleRes.json()).data
  await request.put(`${api}/admin/libraries/${lib.id}/system-rules`, { headers: adminHeaders, data: { ...rules, openTimeStart: '00:00', openTimeEnd: '23:59', singleMinMinutes: 15, checkinEarlyMinutes: 60 } })
  const qrRes = await request.get(`${api}/admin/seats/${seat.id}/qr-token`, { headers: adminHeaders })
  const qr = (await qrRes.json()).data.qrToken
  await loginAs(page, ownerFixture.userNo, ownerFixture.password)
  const owner = await page.evaluate(() => localStorage.getItem('accessToken'))
  const ownerHeaders = { Authorization: `Bearer ${owner}` }
  let start = new Date(Date.now() + 120_000), end = new Date(start.getTime() + 1800_000)
  const day = (value: Date) => value.toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' })
  if (day(start) !== day(end)) { start = new Date(`${day(end)}T00:01:00+08:00`); end = new Date(start.getTime() + 1800_000) }
  const formatTime = (value: Date) => value.toLocaleTimeString('sv-SE', { timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit' })
  const slot = { seatId: seat.id, date: start.toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' }), startTime: formatTime(start), endTime: formatTime(end) }
  const created = await request.post(`${api}/reservations`, { headers: ownerHeaders, data: slot })
  const r = await created.json(); expect(r.code).toBe('00000')
  const guest = guestFixture.token, guestHeaders = { Authorization: `Bearer ${guest}` }
  const joined = await request.post(`${api}/waitlists`, { headers: guestHeaders, data: slot })
  const waiting = await joined.json(); expect(waiting.code).toBe('00000')

  await page.goto('/reservations')
  const card = page.locator('div.rounded-card').filter({ hasText: 'CHECKOUT-01' }).filter({ has: page.getByRole('button', { name: '签到', exact: true }) }).last()
  page.once('dialog', dialog => dialog.accept(qr))
  await card.getByRole('button', { name: '签到', exact: true }).click()
  await expect(page.getByText('签到成功！')).toBeVisible()
  await page.goto(`/reservations/${r.data.id}`)
  await page.getByRole('button', { name: '签退', exact: true }).click()
  await page.getByRole('dialog', { name: '确认签退' }).getByRole('button', { name: '确认签退' }).click()
  await expect(page.getByText('已完成', { exact: true })).toBeVisible()
  await expect(page.getByText(/完成时间：/)).toBeVisible()
  await expect(page.getByRole('button', { name: '签退', exact: true })).toHaveCount(0)
  await expect(page.getByRole('dialog', { name: '确认签退' })).not.toBeVisible()
  await page.screenshot({ path: 'test-results/checkout-completed.png', fullPage: true })

  const context = await browser.newContext({ baseURL: process.env.PLAYWRIGHT_BASE_URL || 'http://localhost:5173' })
  try {
    const guestPage = await context.newPage()
    await guestPage.goto(process.env.PLAYWRIGHT_BASE_URL || 'http://localhost:5173')
    await guestPage.evaluate(access => localStorage.setItem('accessToken', access), guest)
    await guestPage.goto('/waitlists')
    await guestPage.getByRole('button', { name: '确认预约剩余时段' }).last().click()
    await expect(guestPage.getByText('候补预约成功')).toBeVisible()
    const after = await request.get(`${api}/waitlists`, { headers: guestHeaders, params: { status: 'CONVERTED' } })
    expect((await after.json()).data.items.some((entry: { id: string }) => entry.id === waiting.data.id)).toBe(true)
  } finally { await context.close() }
})
