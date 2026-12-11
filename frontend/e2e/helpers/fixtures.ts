import { expect, type APIRequestContext } from '@playwright/test'
import { randomUUID } from 'node:crypto'
export const api = process.env.E2E_API_BASE_URL || 'http://localhost:8080/api/v1'
export async function call(request: APIRequestContext, method: string, path: string, token?: string, data?: unknown) {
  const res = await request.fetch(`${api}${path}`, { method, headers: token ? { Authorization: `Bearer ${token}` } : {}, data })
  const body = await res.json(); expect(body.code, `${method} ${path}: ${body.message}`).toBe('00000'); return body.data
}
export async function adminToken(request: APIRequestContext) {
  return (await call(request, 'POST', '/auth/login', undefined, { userNo: 'A000001', password: 'password' })).accessToken as string
}
export async function createUser(request: APIRequestContext) {
  const admin = await adminToken(request), userNo = `E${randomUUID().replaceAll('-', '').slice(0, 15)}`, password = 'Password123'
  await call(request, 'POST', '/auth/register', undefined, { userNo, password, email: `${userNo}@example.test`, realName: '浏览器测试用户' })
  const listing = await call(request, 'GET', `/admin/users?keyword=${userNo}`, admin)
  const id = listing.items.find((u: { userNo: string }) => u.userNo === userNo).id as string
  await call(request, 'PATCH', `/admin/users/${id}`, admin, { status: 'ACTIVE' })
  const token = (await call(request, 'POST', '/auth/login', undefined, { userNo, password })).accessToken as string
  return { admin, userNo, password, id, token }
}
export async function createSeat(request: APIRequestContext) {
  const admin = await adminToken(request)
  const library = await call(request, 'POST', '/admin/libraries', admin, { name: `浏览器馆-${randomUUID().slice(0, 8)}` })
  const seat = await call(request, 'POST', '/seats', admin, { libraryId: library.id, seatNo: 'E2E-01', floor: 1, area: 'QUIET' })
  return { admin, library, seat }
}
export function futureSlot(seatId: string) {
  const date = new Date(Date.now() + 86_400_000).toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' })
  return { seatId, date, startTime: '10:00', endTime: '11:00' }
}
