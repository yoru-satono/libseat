import { appLocale, t } from '@/i18n'
import type { ErrorMetadata } from './http'
import http, { ApiError, clearAuthAndRedirect, refreshAccessToken } from './http'
import type { Library, Seat, Reservation, Waitlist, SystemRules } from '@/types/api'

interface QueryPage<T> { items: T[]; total: number; page: number; pageSize: number; totalPages: number }
interface QuerySnapshot { id: string; query: Record<string, string | number | boolean | null>; queriedAt: string }
export type AiQueryResult = QuerySnapshot & (
  | { type: 'listLibraries'; data: QueryPage<Pick<Library, 'id' | 'name' | 'address'>> }
  | { type: 'searchAvailableSeats'; data: QueryPage<Omit<Seat, 'status' | 'posX' | 'posY'>> }
  | { type: 'listMyReservations'; data: QueryPage<Reservation> }
  | { type: 'getMyReservation'; data: Reservation }
  | { type: 'listMyWaitlists'; data: QueryPage<Waitlist> }
  | { type: 'getEffectiveRules'; data: { requestedLibraryName: string | null; source: 'GLOBAL' | 'LIBRARY'; rules: SystemRules; cancelBeforeMinutes: number; renewBeforeMinutes: number } }
)
export interface KnowledgeSource { number: number; sourceId: string; sectionId: string; title: string; heading: string; version: string; excerpt: string; url: string; score: number }
export interface KnowledgeEvidence { status: 'available' | 'empty' | 'unavailable'; indexVersion: string | null; sources: KnowledgeSource[] }
export interface KnowledgeSection { sourceId: string; sectionId: string; title: string; heading: string; version: string; body: string }
export interface AiMessage<T = AiQueryResult> { role: 'user' | 'assistant'; content: string; results?: T[]; knowledge?: KnowledgeEvidence | null }
export interface AiAction {
  id: string; conversationId: string; type: 'CREATE' | 'CANCEL'; status: 'PENDING' | 'SUCCEEDED' | 'FAILED' | 'EXPIRED' | 'CANCELLED'
  target: { seat: Pick<Seat, 'id' | 'libraryId' | 'libraryName' | 'seatNo' | 'floor' | 'area' | 'hasPower' | 'hasComputer' | 'hasWindow'>; reservationId: string | null; date: string; startTime: string; endTime: string }
  createdAt: string; expiresAt: string; completedAt: string | null; result: Reservation | null; error: ({ code: string; message: string } & ErrorMetadata) | null
}
export interface AiConversation<T = AiQueryResult> { id: string; expiresAt: string; messages: AiMessage<T>[]; generating: boolean; actions?: AiAction[] }
export interface AiEvent { event: string; data: Record<string, unknown> }

export const aiApi = {
  prepareAction: (conversation: string, type: 'CREATE' | 'CANCEL', sourceResultId: string, targetId: string) => http.post<{ data: AiAction }>(`/ai/conversations/${conversation}/actions`, { type, sourceResultId, targetId }),
  getAction: (id: string) => http.get<{ data: AiAction }>(`/ai/actions/${id}`),
  confirmAction: (id: string) => http.post<{ data: AiAction }>(`/ai/actions/${id}/confirm`, {}),
  dismissAction: (id: string) => http.delete<{ data: AiAction }>(`/ai/actions/${id}`),
  source: (source: string, section: string, version: string) => http.get<{ data: KnowledgeSection }>(`/ai/knowledge/sources/${encodeURIComponent(source)}/sections/${encodeURIComponent(section)}`, { params: { version } }),
  status: () => http.get<{ data: { enabled: boolean } }>('/ai/status'),
  create: () => http.post<{ data: AiConversation }>('/ai/conversations'),
  get: (id: string) => http.get<{ data: AiConversation }>(`/ai/conversations/${id}`),
  remove: (id: string) => http.delete(`/ai/conversations/${id}`),
  cancel: (id: string, requestId: string) => http.post(`/ai/conversations/${id}/cancel`, { requestId }),
}

/** Parse lines rather than packets: UTF-8 characters and SSE frames may span reads. */
export async function readAiEvents(body: ReadableStream<Uint8Array>, onEvent: (event: AiEvent) => void) {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  let buffer = '', event = '', data: string[] = [], done = false
  let eventSize = 0
  function line(value: string) {
    if (!value) {
      if (data.length) {
        const payload = JSON.parse(data.join('\n')) as Record<string, unknown>
        if (event === 'error') throw new ApiError(String(payload.code || 'C0002'), String(payload.message || t('api.ai.message')),
          { reason: typeof payload.reason === 'string' ? payload.reason : undefined, details: payload.details as ErrorMetadata['details'], fieldErrors: payload.fieldErrors as ErrorMetadata['fieldErrors'] })
        onEvent({ event, data: payload })
        if (event === 'done') done = true
      }
      event = ''; data = []; eventSize = 0
    } else if (value.startsWith('event:')) event = value.slice(6).trim()
    else if (value.startsWith('data:')) {
      eventSize += value.length
      if (eventSize > 524288) throw new ApiError('C0002', t('api.ai.message2'))
      data.push(value.slice(5).replace(/^ /, ''))
    }
  }
  try {
    while (!done) {
      const chunk = await reader.read()
      buffer += decoder.decode(chunk.value, { stream: !chunk.done })
      let end: number
      while ((end = buffer.indexOf('\n')) >= 0 && !done) {
        line(buffer.slice(0, end).replace(/\r$/, ''))
        buffer = buffer.slice(end + 1)
      }
      if (buffer.length > 524288) throw new ApiError('C0002', t('api.ai.message2'))
      if (chunk.done) break
    }
    if (!done) throw new ApiError('C0002', t('api.ai.message3'))
  } finally {
    await reader.cancel().catch(() => {})
    reader.releaseLock()
  }
}

export async function streamAiMessage(id: string, message: string, signal: AbortSignal, onEvent: (event: AiEvent) => void, path: '/ai' | '/admin/ai' = '/ai') {
  const controller = new AbortController()
  const abort = () => controller.abort(signal.reason)
  signal.addEventListener('abort', abort, { once: true })
  if (signal.aborted) abort()
  const timer = setTimeout(() => controller.abort(new DOMException(t('api.ai.message4'), 'TimeoutError')), 70000)
  try {
    for (let attempt = 0; attempt < 2; attempt++) {
      const response = await fetch(`${http.defaults.baseURL}${path}/conversations/${id}/messages`, {
        method: 'POST', signal: controller.signal,
        headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream, application/json', 'Accept-Language': appLocale.value,
          Authorization: `Bearer ${localStorage.getItem('accessToken') || ''}` },
        body: JSON.stringify({ message }),
      }).catch((error: unknown) => {
        if (controller.signal.aborted || !(error instanceof TypeError)) throw error
        throw new ApiError('C0002', t('api.ai.message5'))
      })
      if (response.headers.get('content-type')?.includes('application/json')) {
        const body = await response.json()
        if (body.code === 'A0201' && attempt === 0) {
          try { await refreshAccessToken(); continue }
          catch (error) { clearAuthAndRedirect(); throw error }
        }
        if (['A0100', 'A0201', 'A0202', 'A0601', 'A0603'].includes(body.code)) clearAuthAndRedirect()
        throw new ApiError(body.code || 'C0002', body.message || t('api.ai.message'), body)
      }
      if (!response.ok || !response.headers.get('content-type')?.includes('text/event-stream') || !response.body) {
        throw new ApiError('C0002', t('api.ai.message5'))
      }
      await readAiEvents(response.body, onEvent)
      return
    }
  } finally {
    clearTimeout(timer)
    signal.removeEventListener('abort', abort)
  }
}
