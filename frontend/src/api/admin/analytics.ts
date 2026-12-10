import http from '../http'
import type { OnlineDashboard, OnlineComparison, WaitlistProcess, AnalyticsRecords, AnalyticsEvents } from './online'
import type { AnalyticsMetric } from './ai'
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
export interface AnalyticsQuery { dateFrom: string; dateTo: string; libraryId?: string; floor?: number; area?: string; includeHours?: boolean; granularity?: 'DAY' | 'WEEK' | 'MONTH' }
export const analyticsApi = {
  filters: (signal?: AbortSignal) => http.get<ApiResponse<AnalyticsFilters>>('/admin/analytics/filters', { signal }),
  dashboard: (params: AnalyticsQuery, signal?: AbortSignal) => http.get<ApiResponse<OnlineDashboard>>('/admin/analytics/dashboard', { params, signal }),
  waitlistProcess: (params: AnalyticsQuery, signal?: AbortSignal) => http.get<ApiResponse<WaitlistProcess>>('/admin/analytics/waitlist-process', { params, signal }),
  records: (kind: 'reservation' | 'waitlist', params: AnalyticsQuery & { cohort?: string; state?: string; reason?: string; conversionSource?: string; page?: number; pageSize?: number }, signal?: AbortSignal) => http.get<ApiResponse<AnalyticsRecords>>(`/admin/analytics/${kind}-records`, { params, signal }),
  events: (id: string, page = 1, signal?: AbortSignal) => http.get<ApiResponse<AnalyticsEvents>>(`/admin/analytics/waitlist-records/${encodeURIComponent(id)}/events`, { params: {page,pageSize:100}, signal }),
  comparison: (params: Omit<AnalyticsQuery, 'includeHours'> & { previousFrom?: string; previousTo?: string; metric?: AnalyticsMetric; groupBy?: 'TOTAL' | 'LIBRARY'; direction?: 'ASC' | 'DESC'; compare?: boolean; excludeSmallSamples?: boolean }, signal?: AbortSignal) =>
    http.get<ApiResponse<OnlineComparison>>('/admin/analytics/comparison', { params, signal }),
}
