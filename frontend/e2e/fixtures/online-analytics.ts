import type { OnlineDashboard, OnlineAnalyticsPayload, WaitlistProcess } from '../../src/api/admin/online'
import type { AiReport } from '../../src/api/admin/reports'
import currentReport from './report-v2.json' with { type: 'json' }

// Same normal business case as test/fixtures/analytics/cases.json: one completed root, 3600 seconds.
export const dashboard: OnlineDashboard = {
  metadata: { contractVersion: 'online-v1', metricVersion: '2.0', source: 'BUSINESS_DB', timezone: 'Asia/Shanghai', asOf: '2026-11-23T02:00:00Z', queriedAt: '2026-11-23T02:00:01Z' },
  filter: { libraryId: null, libraryName: null, floor: null, area: null },
  period: {
    dateFrom: '2026-11-19', dateTo: '2026-11-19', periodStatus: 'COMPLETE', dataStatus: 'HAS_RECORDS', quality: { status: 'PASS', issues: [] },
    summary: { checkedInUserCount: 1, usageMinutesPerCheckedInUser: 60, rootCancellationNumerator: 0, rootCancellationDenominator: 1, rootCancellationRate: 0, rootReservationCount: 1, checkedRootCount: 1, noShowRootCount: 0, activeRootCount: 0, cancelledRootCount: 0, usageSeconds: 3600, usageMinutes: 60,
      convertedWaitlistCount: 0, expiredWaitlistCount: 0, pendingWaitlistCount: 0, checkinNumerator: 1, checkinDenominator: 1, checkinRate: 1,
      noShowNumerator: 0, noShowDenominator: 1, noShowRate: 0, waitlistNumerator: 0, waitlistDenominator: 0, waitlistConversionRate: null },
    daily: [],
  }, hours: [],
}
dashboard.period.daily = [{ businessDate: '2026-11-19', periodStatus: 'COMPLETE', dataStatus: 'HAS_RECORDS', metrics: { ...dashboard.period.summary } }]
export const payload: OnlineAnalyticsPayload = {
  metadata: dashboard.metadata, filter: dashboard.filter, current: dashboard.period, previous: null, comparable: true, comparisonReason: null,
  kind: 'METRICS', metric: 'ROOT_RESERVATIONS', groupBy: 'TOTAL', direction: 'DESC', change: null,
  changes: { ROOT_RESERVATIONS: null, CHECKIN_RATE: null, NO_SHOW_RATE: null, USAGE_MINUTES: null, WAITLIST_CONVERSION_RATE: null, CHECKED_IN_USERS: null, USAGE_MINUTES_PER_CHECKED_IN_USER: null, ROOT_CANCELLATION_RATE: null },
  ranking: [], totalLibraries: 1, excludedLibraries: 0,
}
export const process: WaitlistProcess = {
  kind: 'WAITLIST_PROCESS', metadata: dashboard.metadata, filter: dashboard.filter,
  dateFrom: '2026-11-19', dateTo: '2026-11-19', periodStatus: 'COMPLETE',
  coverage: { collectionStartedAt: '2026-11-20T00:00:00+08:00', completeCount: 4, incompleteCount: 2, status: 'INSUFFICIENT', reasonCodes: ['BEFORE_COLLECTION', 'INCOMPLETE_PROCESS'] },
  terminalReasons: [{ reason: 'CONVERTED', count: 2 }, { reason: 'CANCELLED', count: 1 }],
  notifiedConversion: { numerator: 2, denominator: 3, rate: 0.66666667, sources: { waitlistConfirm: 1, reservationMatch: 1 } },
  pendingNotifiedCount: 1, creationToTermination: { averageMinutes: 20, sampleCount: 3 }, creationToConversion: { averageMinutes: 15, sampleCount: 2 },
}

export function trendResult(): import('../../src/api/admin/online').TrendResult {
  return {
    kind:'TREND',trendVersion:'trend-v1',metadata:dashboard.metadata,filter:{...dashboard.filter,libraryName:'Fixture Library',floor:0,area:'QUIET'},metric:'ROOT_RESERVATIONS',
    period:structuredClone(dashboard.period),dateFrom:dashboard.period.dateFrom,dateTo:dashboard.period.dateTo,periodStatus:'COMPLETE',dataStatus:'HAS_RECORDS',quality:dashboard.period.quality,smallSampleThreshold:20,
    validSampleCount:1,excludedDates:[],reasonCodes:[],facts:[{id:'T_ROOT_RESERVATIONS_MAXIMUM',type:'MAXIMUM',value:1,dates:['2026-11-19'],spans:[],samples:[{date:'2026-11-19',value:1,numerator:null,denominator:null,smallSample:false}],text:'Maximum / 最高值: 1 · 2026-11-19 · Ties / 并列: 1'}],
  }
}
export function onlineReportV2(): AiReport {return structuredClone(currentReport) as unknown as AiReport}
