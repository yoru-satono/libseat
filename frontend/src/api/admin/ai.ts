import http from '../http'
import { streamAiMessage, type AiConversation, type AiEvent } from '../ai'
import type { ApiResponse } from '@/types/api'
import type { OnlineAnalyticsPayload, OnlineStatus, WaitlistProcess, TrendResult } from './online'
import type { Metrics } from './analytics'
export type AnalyticsMetric = 'ROOT_RESERVATIONS' | 'CHECKIN_RATE' | 'NO_SHOW_RATE' | 'USAGE_MINUTES' | 'WAITLIST_CONVERSION_RATE' | 'CHECKED_IN_USERS' | 'USAGE_MINUTES_PER_CHECKED_IN_USER' | 'ROOT_CANCELLATION_RATE'
export interface AnalyticsChange { delta: number | null; percentagePoints: number | null; relativeChange: number | null; reason: string | null; reasonCode?: 'ZERO_DENOMINATOR' | 'ZERO_BASELINE' }
export interface AnalyticsResult {
  id: string; type: 'getAnalyticsFilters' | 'queryMetrics' | 'comparePeriods' | 'getAnalyticsStatus' | 'getWaitlistProcess' | 'queryTrends'; query: Record<string, unknown>; queriedAt: string
  data: OnlineAnalyticsPayload | OnlineStatus | WaitlistProcess | TrendResult | { items: { id: string; name: string }[]; total: number; page: number; pageSize: number; locations: { libraryId: string; floor: number; area: string }[] }
}
export const adminAiApi = {
  status: () => http.get<ApiResponse<{ enabled: boolean; analyticsEnabled: boolean; analyticsMode?: 'online' }>>('/admin/ai/status'),
  create: () => http.post<ApiResponse<AiConversation<AnalyticsResult>>>('/admin/ai/conversations'),
  get: (id: string) => http.get<ApiResponse<AiConversation<AnalyticsResult>>>(`/admin/ai/conversations/${id}`),
  remove: (id: string) => http.delete(`/admin/ai/conversations/${id}`),
  cancel: (id: string, requestId: string) => http.post(`/admin/ai/conversations/${id}/cancel`, { requestId }),
  stream: (id: string, message: string, signal: AbortSignal, handler: (event: AiEvent) => void) => streamAiMessage(id, message, signal, handler, '/admin/ai'),
}
