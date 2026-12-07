import type { OnlineDashboard, OnlineAnalyticsPayload, OnlinePeriod, WaitlistProcess } from '../../src/api/admin/online'
import type { AiReport } from '../../src/api/admin/reports'
import legacy from './ai5-report.json' with { type: 'json' }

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
export function onlineReport(): AiReport {
  const report = structuredClone(legacy) as unknown as AiReport
  report.templateVersion = 'weekly-online-v1'
  const period = (dateFrom: string, dateTo: string): OnlinePeriod => {
    const result = { ...structuredClone(dashboard.period), dateFrom, dateTo }
    for (const metrics of [result.summary, ...result.daily.map(day => day.metrics)]) {
      delete metrics.checkedInUserCount; delete metrics.usageMinutesPerCheckedInUser
      delete metrics.rootCancellationNumerator; delete metrics.rootCancellationDenominator; delete metrics.rootCancellationRate
    }
    return result
  }
  report.document!.evidence = { metadata: { ...dashboard.metadata, metricVersion: '1.0' }, filter: dashboard.filter, comparable: true, queriedAt: dashboard.metadata.queriedAt,
    current: period('2026-11-16', '2026-11-22'), previous: period('2026-11-09', '2026-11-15') }
  report.document!.metrics = report.document!.metrics.map((row, i) => ({ ...row, current: ['1', '100%', '0%', '60', '—'][i]!,
    previous: ['1', '100%', '0%', '60', '—'][i]!, change: i === 4 ? '—' : '0',
    numeratorDenominator: i === 1 ? '1 / 1' : i === 2 ? '0 / 1' : i === 4 ? '0 / 0' : '',
    previousNumeratorDenominator: i === 1 ? '1 / 1' : i === 2 ? '0 / 1' : i === 4 ? '0 / 0' : '' }))
  report.document!.trends = []
  report.document!.facts = [{ id: 'M01', text: '根预约数 1 / Root reservations 1' }]
  report.summary = ['[M01] 根预约数 1 / Root reservations 1']; report.highlights = []; report.suggestions = []
  return report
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
export function onlineReportV2(): AiReport {
  const report=onlineReport();report.templateVersion='weekly-online-v2';report.promptVersion='weekly-select-v2'
  const evidence=report.document!.evidence;evidence.metadata={...dashboard.metadata};evidence.reportId=report.id
  evidence.current=structuredClone(dashboard.period);evidence.previous={...structuredClone(dashboard.period),dateFrom:'2026-11-12',dateTo:'2026-11-12'}
  evidence.currentTrends=[trendResult()];evidence.previousTrends=[trendResult()]
  evidence.currentWaitlist=structuredClone(process);evidence.previousWaitlist={...structuredClone(process),dateFrom:'2026-11-12',dateTo:'2026-11-12'}
  report.document!.metrics.push(...['CHECKED_IN_USERS','USAGE_MINUTES_PER_CHECKED_IN_USER','ROOT_CANCELLATION_RATE'].map(metric=>({metric,label:metric,current:'1',previous:'1',numeratorDenominator:'',previousNumeratorDenominator:'',change:'0'})))
  report.document!.facts.push({id:'T_current_ROOT_MAXIMUM_report',text:trendResult().facts[0]!.text})
  report.document!.trends=['Roots','No show','Checked-in users','Cancellation'].map(title=>({title,unit:'',current:[{date:'2026-11-19',value:1}],previous:[{date:'2026-11-12',value:null}]}))
  return report
}
