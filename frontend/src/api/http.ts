import { appLocale, t } from '@/i18n'
import axios from 'axios'
import type { AxiosInstance, InternalAxiosRequestConfig, AxiosResponse } from 'axios'
export interface ErrorMetadata {
  reason?: string
  details?: Record<string, unknown>
  fieldErrors?: { field: string; reason: string; message: string; details?: Record<string, unknown> }[]
}
export class ApiError extends Error implements ErrorMetadata {
  readonly reason?: string
  readonly details?: ErrorMetadata['details']
  readonly fieldErrors?: ErrorMetadata['fieldErrors']

  constructor(public code: string, message: string, metadata?: ErrorMetadata) {
    super(message)
    this.reason = metadata?.reason
    this.details = metadata?.details
    this.fieldErrors = metadata?.fieldErrors
  }
}
const http: AxiosInstance = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || '/api/v1',
  headers: { 'Content-Type': 'application/json' }, timeout: 15000,
})
http.interceptors.request.use((config: InternalAxiosRequestConfig) => {
  config.headers.set('Accept-Language', appLocale.value)
  const token = localStorage.getItem('accessToken')
  if (token) config.headers.Authorization = `Bearer ${token}`
  else delete config.headers.Authorization
  return config
})
function rethrowTransportError(error: unknown): never {
  if (axios.isAxiosError(error) && !error.response && !axios.isCancel(error)) {
    throw new ApiError('C0002', t('api.http.networkUnavailable'))
  }
  throw error
}

let refreshPromise: Promise<string> | null = null
export function clearAuthAndRedirect() {
  localStorage.removeItem('accessToken'); localStorage.removeItem('refreshToken')
  window.dispatchEvent(new Event('auth:changed'))
  window.location.href = '/login'
}
async function refresh(): Promise<string> {
  const token = localStorage.getItem('refreshToken')
  if (!token) throw new ApiError('A0202', t('api.http.message'))
  const res = await axios.post(`${http.defaults.baseURL}/auth/refresh`, { refreshToken: token }, { timeout: 15000, headers: { 'Accept-Language': appLocale.value } }).catch(rethrowTransportError)
  if (res.data.code !== '00000') throw new ApiError(res.data.code, res.data.message, res.data)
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
  if (/^\/auth\/(login|register|activate|refresh|password\/|email\/)/.test(response.config.url || '')) throw new ApiError(code, message, body)
  if (code === 'A0201') {
    const original = response.config as InternalAxiosRequestConfig & { _retry?: boolean }
    if (original._retry) { clearAuthAndRedirect(); throw new ApiError(code, message, body) }
    original._retry = true
    try {
      original.headers.Authorization = `Bearer ${await refreshAccessToken()}`
      return http(original)
    } catch (error) { clearAuthAndRedirect(); throw error }
  }
  if (code === 'A0100' || code === 'A0202' || code === 'A0601' || code === 'A0603') clearAuthAndRedirect()
  throw new ApiError(code, message, body)
}, rethrowTransportError)
export default http
