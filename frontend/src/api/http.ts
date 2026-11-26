import axios from 'axios'
import type { AxiosInstance, InternalAxiosRequestConfig, AxiosResponse } from 'axios'
export class ApiError extends Error {
  constructor(public code: string, message: string) { super(message) }
}
const http: AxiosInstance = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || '/api/v1',
  headers: { 'Content-Type': 'application/json' }, timeout: 15000,
})
http.interceptors.request.use((config: InternalAxiosRequestConfig) => {
  const token = localStorage.getItem('accessToken')
  if (token) config.headers.Authorization = `Bearer ${token}`
  else delete config.headers.Authorization
  return config
})
let refreshPromise: Promise<string> | null = null
export function clearAuthAndRedirect() {
  localStorage.removeItem('accessToken'); localStorage.removeItem('refreshToken')
  window.dispatchEvent(new Event('auth:changed'))
  window.location.href = '/login'
}
async function refresh(): Promise<string> {
  const token = localStorage.getItem('refreshToken')
  if (!token) throw new ApiError('A0202', '请重新登录')
  const res = await axios.post(`${http.defaults.baseURL}/auth/refresh`, { refreshToken: token }, { timeout: 15000 })
  if (res.data.code !== '00000') throw new ApiError(res.data.code, res.data.message)
  const { accessToken, refreshToken } = res.data.data
  localStorage.setItem('accessToken', accessToken); localStorage.setItem('refreshToken', refreshToken)
  window.dispatchEvent(new Event('auth:changed'))
  return accessToken
}
export function refreshAccessToken(): Promise<string> {
  if (!refreshPromise) refreshPromise = refresh().finally(() => { refreshPromise = null })
  return refreshPromise
}
http.interceptors.response.use(async (response: AxiosResponse) => {
  let body = response.data
  if (response.config.responseType === 'blob') {
    const contentType = String(response.headers?.['content-type'] || body?.type || '')
    if (!contentType.includes('json')) return response
    body = JSON.parse(await (body as Blob).text())
  }
  const { code, message } = body
  if (code === '00000') return response
  // Public mail/login errors belong to their own page; A0201 can also be an expired email token.
  if (/^\/auth\/(login|register|activate|refresh|password\/|email\/)/.test(response.config.url || '')) throw new ApiError(code, message)
  if (code === 'A0201') {
    const original = response.config as InternalAxiosRequestConfig & { _retry?: boolean }
    if (original._retry) { clearAuthAndRedirect(); throw new ApiError(code, message) }
    original._retry = true
    try {
      original.headers.Authorization = `Bearer ${await refreshAccessToken()}`
      return http(original)
    } catch (error) { clearAuthAndRedirect(); throw error }
  }
  if (code === 'A0100' || code === 'A0202' || code === 'A0601' || code === 'A0603') clearAuthAndRedirect()
  throw new ApiError(code, message)
})
export default http
