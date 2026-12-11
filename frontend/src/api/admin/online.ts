import type { Metrics, AnalyticsFilters } from './analytics'
import type { AnalyticsMetric } from './ai'
export interface AnalyticsMetadata { contractVersion: 'online-v1'; metricVersion: string; source: 'BUSINESS_DB'; timezone: string; asOf: string; queriedAt: string }
export interface OnlineQuality { status: 'PASS' | 'WARN'; issues: { code: string; count: number }[] }
export interface OnlinePeriod {
  dateFrom: string; dateTo: string; periodStatus: 'COMPLETE' | 'IN_PROGRESS'; dataStatus: 'EMPTY' | 'HAS_RECORDS'
  granularity?: 'DAY' | 'WEEK' | 'MONTH'; buckets?: { dateFrom: string; dateTo: string; periodStatus: 'COMPLETE' | 'IN_PROGRESS'; dataStatus: 'EMPTY' | 'HAS_RECORDS'; metrics: Metrics }[]
  quality: OnlineQuality; summary: Metrics
  daily: { businessDate: string; periodStatus: 'COMPLETE' | 'IN_PROGRESS'; dataStatus: 'EMPTY' | 'HAS_RECORDS'; metrics: Metrics }[]
}
export interface OnlineDashboard { metadata: AnalyticsMetadata; filter: { libraryId: string | null; libraryName: string | null; floor: number | null; area: string | null }; period: OnlinePeriod; hours: { businessDate: string; hour: number; usageSeconds: number }[] }
export interface OnlineChange { delta: number | null; percentagePoints: number | null; relativeChange: number | null; reasonCode: string | null }
export interface OnlineComparison {
  metadata: AnalyticsMetadata
  filter: OnlineDashboard['filter']; current: OnlinePeriod; previous: OnlinePeriod | null; comparable: boolean; comparisonReason: string | null
  changes: Record<AnalyticsMetric, OnlineChange | null>
  ranking: { rank: number; libraryId: string; libraryName: string; value: number; numerator: number | null; denominator: number | null; smallSample: boolean; previousValue: number | null; change: OnlineChange | null }[]
  totalLibraries: number; excludedLibraries: number
}
export interface OnlineAnalyticsPayload extends OnlineComparison {
  kind: 'METRICS' | 'COMPARISON'; metric: AnalyticsMetric; groupBy: 'TOTAL' | 'LIBRARY'; direction: 'ASC' | 'DESC'; change: OnlineChange | null
}
export interface OnlineStatus { kind: 'STATUS'; mode: 'online'; enabled: boolean; available: boolean; reason: string | null }
export type OnlineFilters = AnalyticsFilters
export function isOnline(value: unknown): value is OnlineAnalyticsPayload {
  return hasOnlineMetadata(value) && 'current' in value && 'kind' in value
}
export function isOnlineDashboard(value: unknown): value is OnlineDashboard { return hasOnlineMetadata(value) && 'period' in value }
function hasOnlineMetadata(value: unknown): value is { metadata: AnalyticsMetadata } {
  return !!value && typeof value === 'object' && 'metadata' in value && (value as { metadata?: AnalyticsMetadata }).metadata?.contractVersion === 'online-v1'
}

export interface WaitlistProcess {
  kind?: 'WAITLIST_PROCESS'; metadata: AnalyticsMetadata; filter: OnlineDashboard['filter']
  dateFrom: string; dateTo: string; periodStatus: 'COMPLETE' | 'IN_PROGRESS'
  coverage: { collectionStartedAt: string | null; completeCount: number; incompleteCount: number; status: 'SUFFICIENT' | 'INSUFFICIENT'; reasonCodes: string[] }
  terminalReasons: { reason: string; count: number }[]
  notifiedConversion: { numerator: number; denominator: number; rate: number | null; sources: { waitlistConfirm: number; reservationMatch: number } }
  pendingNotifiedCount: number
  creationToTermination: { averageMinutes: number | null; sampleCount: number }
  creationToConversion: { averageMinutes: number | null; sampleCount: number }
}
export function isWaitlistProcess(value: unknown): value is WaitlistProcess {
  return hasOnlineMetadata(value) && 'coverage' in value && 'notifiedConversion' in value
}

export interface AnalyticsRecords {
  metadata: AnalyticsMetadata; filter: OnlineDashboard['filter']; dateFrom: string; dateTo: string; total: number; page: number; pageSize: number
  items: { id: string; seatId: string; seatNo: string; libraryId: string; libraryName: string; floor: number; area: string; date: string; startTime: string; endTime: string; status: string; complete?: boolean; notified?: boolean; reason?: string | null; source?: string | null; createdAt?: string | null; terminalAt?: string | null; notifiedAt?: string | null; expiresAt?: string | null; offeredStartTime?: string | null; offeredEndTime?: string | null }[]
}
export interface AnalyticsEvents {
  metadata: AnalyticsMetadata; waitlistId: string; complete: boolean; total: number; page: number; pageSize: number
  items: { id: string; occurredAt: string; type: string; fromStatus: string | null; toStatus: string; reason: string | null; source: string | null; offeredStartTime: string | null; offeredEndTime: string | null; notificationDeadline: string | null; reservationId: string | null }[]
}

export interface TrendObservation { date: string; value: number; numerator: number | null; denominator: number | null; smallSample: boolean }
export interface TrendSpan { start: TrendObservation; end: TrendObservation; pointCount: number; delta: number; percentagePoints: number | null; relativeChange: number | null; reasonCode: string | null }
export interface TrendResult {
  kind: 'TREND'; trendVersion: 'trend-v1'; metadata: AnalyticsMetadata; filter: OnlineDashboard['filter']; metric: AnalyticsMetric; period: OnlinePeriod
  dateFrom: string; dateTo: string; periodStatus: OnlinePeriod['periodStatus']; dataStatus: OnlinePeriod['dataStatus']; quality: OnlinePeriod['quality']; smallSampleThreshold: number
  validSampleCount: number; excludedDates: string[]; reasonCodes: string[]
  facts: { id: string; type: string; value: number; dates: string[]; spans: TrendSpan[]; samples: TrendObservation[]; text: string }[]
}
export function isTrend(value: unknown): value is TrendResult { return hasOnlineMetadata(value) && 'kind' in value && value.kind === 'TREND' }
