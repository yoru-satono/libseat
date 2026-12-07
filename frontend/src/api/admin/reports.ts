import http from '../http'
import type { AppLocale } from '@/i18n/locale'
import type { ApiResponse, PageResult } from '@/types/api'
import type { OnlinePeriod, AnalyticsMetadata, TrendResult, WaitlistProcess } from './online'
import type { AnalyticsPeriod } from './ai'

export interface ReportRequest { requestId: string; weekStart: string; libraryId?: string | null; floor?: number | null; area?: string | null }
export interface ReportPoint { date: string; value: number | null }
export interface ReportDocument {
  evidence: { filter: { libraryId: string | null; libraryName: string | null; floor: number | null; area: string | null }; current: AnalyticsPeriod | OnlinePeriod; previous: AnalyticsPeriod | OnlinePeriod; metadata?: AnalyticsMetadata; reportId?: string; currentTrends?: TrendResult[]; previousTrends?: TrendResult[]; currentWaitlist?: WaitlistProcess; previousWaitlist?: WaitlistProcess; comparable: boolean; queriedAt: string }
  metrics: { metric: string; label: string; current: string; previous: string; numeratorDenominator: string; previousNumeratorDenominator: string; change: string }[]
  facts: { id: string; text: string }[]
  trends: { title: string; unit: string; current: ReportPoint[]; previous: ReportPoint[] }[]
  allowedSuggestions: string[]
}
export interface AiReport {
  locale?: AppLocale
  id: string; query: ReportRequest; status: 'GENERATING' | 'READY' | 'FAILED'; document: ReportDocument | null
  provider: string; model: string; promptVersion: string; templateVersion: string; inputTokens: number; outputTokens: number
  usageKnown: boolean; durationMs: number; failureCode: string | null; failureMessage: string | null; createdAt: string; completedAt: string | null
  summary: string[]; highlights: string[]; suggestions: string[]
}
export const reportsApi = {
  create: (request: ReportRequest) => http.post<ApiResponse<AiReport>>('/admin/ai/reports', request),
  list: (page = 1) => http.get<ApiResponse<PageResult<AiReport>>>('/admin/ai/reports', { params: { page, pageSize: 20 } }),
  get: (id: string) => http.get<ApiResponse<AiReport>>(`/admin/ai/reports/${id}`),
  remove: (id: string) => http.delete(`/admin/ai/reports/${id}`),
  pdf: (id: string) => http.get<Blob>(`/admin/ai/reports/${id}/pdf`, { responseType: 'blob' }),
}
export function previousWeek(now = new Date()): string {
  const date = new Date(`${new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).format(now)}T00:00:00Z`)
  const weekday = date.getUTCDay() || 7
  date.setUTCDate(date.getUTCDate() - weekday - 6)
  return date.toISOString().slice(0, 10)
}
