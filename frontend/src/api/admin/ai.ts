import http from '../http'
import { streamAiMessage, type AiConversation, type AiEvent } from '../ai'
import type { ApiResponse } from '@/types/api'
import type { OnlineAnalyticsPayload, OnlineStatus, WaitlistProcess, TrendResult } from './online'
import type { Metrics } from './analytics'
export type AnalyticsMetric = 'ROOT_RESERVATIONS' | 'CHECKIN_RATE' | 'NO_SHOW_RATE' | 'USAGE_MINUTES' | 'WAITLIST_CONVERSION_RATE' | 'CHECKED_IN_USERS' | 'USAGE_MINUTES_PER_CHECKED_IN_USER' | 'ROOT_CANCELLATION_RATE'
export interface AnalyticsPeriod {
  dateFrom: string; dateTo: string; summary?: Metrics | null
  coverage: 'COMPLETE' | 'PARTIAL' | 'NONE'; publishedDays: number; missingDates: string[]; quality: string | null
  asOfFrom?: string | null; asOfTo?: string | null
  daily?: { businessDate: string; published: boolean; value: number | null; numerator: number | null; denominator: number | null }[]
  partitions: { businessDate: string; modelRunId: string; inputRunId: string; asOf: string; quality: string; generatedAt: string }[]
}
export interface AnalyticsChange { delta: number | null; percentagePoints: number | null; relativeChange: number | null; reason: string | null; reasonCode?: 'ZERO_DENOMINATOR' | 'ZERO_BASELINE' }
export interface AnalyticsPayload {
  kind: 'METRICS' | 'COMPARISON' | 'PUBLICATION'; metric?: AnalyticsMetric; groupBy?: 'TOTAL' | 'LIBRARY'; direction?: 'ASC' | 'DESC'
  filter?: { libraryId: string | null; libraryName?: string | null; floor: number | null; area: string | null }
  current: AnalyticsPeriod; previous?: AnalyticsPeriod | null; comparable?: boolean; comparisonReason?: string | null; change?: AnalyticsChange | null
  ranking?: { rank: number; libraryId: string; libraryName: string; value: number; numerator: number | null; denominator: number | null; previousValue: number | null; change: AnalyticsChange | null }[]
  excludedLibraries?: number; totalLibraries?: number
}
export interface AnalyticsResult {
  id: string; type: 'getAnalyticsFilters' | 'queryMetrics' | 'comparePeriods' | 'getPublicationStatus' | 'getAnalyticsStatus' | 'getWaitlistProcess' | 'queryTrends'; query: Record<string, unknown>; queriedAt: string
  data: AnalyticsPayload | OnlineAnalyticsPayload | OnlineStatus | WaitlistProcess | TrendResult | { items: { id: string; name: string }[]; total: number; page: number; pageSize: number; locations: { libraryId: string; floor: number; area: string }[] }
}
export const adminAiApi = {
  status: () => http.get<ApiResponse<{ enabled: boolean; analyticsEnabled: boolean; analyticsMode?: 'online' | 'offline' }>>('/admin/ai/status'),
  create: () => http.post<ApiResponse<AiConversation<AnalyticsResult>>>('/admin/ai/conversations'),
  get: (id: string) => http.get<ApiResponse<AiConversation<AnalyticsResult>>>(`/admin/ai/conversations/${id}`),
  remove: (id: string) => http.delete(`/admin/ai/conversations/${id}`),
  cancel: (id: string, requestId: string) => http.post(`/admin/ai/conversations/${id}/cancel`, { requestId }),
  stream: (id: string, message: string, signal: AbortSignal, handler: (event: AiEvent) => void) => streamAiMessage(id, message, signal, handler, '/admin/ai'),
}
