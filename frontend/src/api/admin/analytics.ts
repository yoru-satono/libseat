import http from '../http'
import type { OnlineDashboard, OnlineComparison, WaitlistProcess, AnalyticsRecords, AnalyticsEvents } from './online'
import type { AnalyticsMetric, AnalyticsPayload } from './ai'
import type { ApiResponse } from '@/types/api'

export interface Metrics {
  checkedInUserCount?: number; usageMinutesPerCheckedInUser?: number | null
  rootCancellationNumerator?: number; rootCancellationDenominator?: number; rootCancellationRate?: number | null
  rootReservationCount: number; checkedRootCount: number; noShowRootCount: number
  activeRootCount: number; cancelledRootCount: number; usageSeconds: number; usageMinutes: number
  convertedWaitlistCount: number; expiredWaitlistCount: number; pendingWaitlistCount: number
  checkinNumerator: number; checkinDenominator: number; checkinRate: number | null
  noShowNumerator: number; noShowDenominator: number; noShowRate: number | null
  waitlistNumerator: number; waitlistDenominator: number; waitlistConversionRate: number | null
}
export interface AnalyticsFilters {
  libraries: { id: string; name: string }[]
  locations: { libraryId: string; floor: number; area: string }[]
}
export interface AnalyticsDashboard {
  summary: Metrics | null
  daily: ({ businessDate: string; published: boolean } & Partial<Metrics>)[]
  hours: { businessDate: string; hour: number; usageSeconds: number | null }[]
  partitions: { businessDate: string; modelRunId: string; inputRunId: string; asOf: string; quality: string; generatedAt: string }[]
  missingDates: string[]; coverage: 'NONE' | 'PARTIAL' | 'COMPLETE'; quality: 'PASS' | 'WARN' | null
  recentRuns: { workflowId: string; mode: string; status: string; dateFrom: string | null; dateTo: string | null; startedAt: string; finishedAt: string | null; errorPhase: string | null; errorType: string | null }[]
}
export interface AnalyticsQuery { dateFrom: string; dateTo: string; libraryId?: string; floor?: number; area?: string; includeHours?: boolean; granularity?: 'DAY' | 'WEEK' | 'MONTH' }
export const analyticsApi = {
  filters: (signal?: AbortSignal) => http.get<ApiResponse<AnalyticsFilters>>('/admin/analytics/filters', { signal }),
  dashboard: (params: AnalyticsQuery, signal?: AbortSignal) => http.get<ApiResponse<AnalyticsDashboard | OnlineDashboard>>('/admin/analytics/dashboard', { params, signal }),
  waitlistProcess: (params: AnalyticsQuery, signal?: AbortSignal) => http.get<ApiResponse<WaitlistProcess>>('/admin/analytics/waitlist-process', { params, signal }),
  records: (kind: 'reservation' | 'waitlist', params: AnalyticsQuery & { cohort?: string; state?: string; reason?: string; conversionSource?: string; page?: number; pageSize?: number }, signal?: AbortSignal) => http.get<ApiResponse<AnalyticsRecords>>(`/admin/analytics/${kind}-records`, { params, signal }),
  events: (id: string, page = 1, signal?: AbortSignal) => http.get<ApiResponse<AnalyticsEvents>>(`/admin/analytics/waitlist-records/${encodeURIComponent(id)}/events`, { params: {page,pageSize:100}, signal }),
  comparison: (params: Omit<AnalyticsQuery, 'includeHours'> & { previousFrom?: string; previousTo?: string; metric?: AnalyticsMetric; groupBy?: 'TOTAL' | 'LIBRARY'; direction?: 'ASC' | 'DESC'; compare?: boolean; excludeSmallSamples?: boolean }, signal?: AbortSignal) =>
    http.get<ApiResponse<OnlineComparison | AnalyticsPayload>>('/admin/analytics/comparison', { params, signal }),
}
