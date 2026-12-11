import type { Metrics } from '@/api/admin/analytics'
import type { OnlinePeriod } from '@/api/admin/online'
export const metricKeys = ['rootReservationCount','checkinRate','noShowRate','usageMinutes','waitlistConversionRate','checkedInUserCount','usageMinutesPerCheckedInUser','rootCancellationRate'] as const
export const metricEnums = ['ROOT_RESERVATIONS','CHECKIN_RATE','NO_SHOW_RATE','USAGE_MINUTES','WAITLIST_CONVERSION_RATE','CHECKED_IN_USERS','USAGE_MINUTES_PER_CHECKED_IN_USER','ROOT_CANCELLATION_RATE'] as const
export type Grain = 'DAY' | 'WEEK' | 'MONTH'
export const shiftDate = (date: string, days: number) => new Date(Date.parse(date + 'T12:00:00+08:00') + days * 86400000).toISOString().slice(0,10)
export function dateRange(today: string, preset: string): [string,string] {
  const weekday = new Date(today + 'T12:00:00+08:00').getUTCDay()
  return preset === 'today' ? [today,today] : preset === 'week' ? [shiftDate(today,-((weekday+6)%7)),today] : preset === 'month' ? [today.slice(0,8)+'01',today] : [shiftDate(today,-7),shiftDate(today,-1)]
}
export const grainFor = (from: string,to: string,grain: string): Grain => grain !== 'AUTO' ? grain as Grain : (Date.parse(to)-Date.parse(from))/86400000 < 31 ? 'DAY' : (Date.parse(to)-Date.parse(from))/86400000 < 180 ? 'WEEK' : 'MONTH'
export const points = (p: OnlinePeriod) => p.buckets || p.daily.map(d=>({dateFrom:d.businessDate,dateTo:d.businessDate,metrics:d.metrics,periodStatus:d.periodStatus,dataStatus:d.dataStatus}))
export function fraction(m: Metrics,key: string): [number | null | undefined,number | null | undefined] {
  return key === 'checkinRate' ? [m.checkinNumerator,m.checkinDenominator] : key === 'noShowRate' ? [m.noShowNumerator,m.noShowDenominator] : key === 'waitlistConversionRate' ? [m.waitlistNumerator,m.waitlistDenominator] : key === 'rootCancellationRate' ? [m.rootCancellationNumerator,m.rootCancellationDenominator] : [null,null]
}
// Text-only CSV cells are protected even when whitespace precedes spreadsheet formulas.
export function csv(rows: unknown[][]): Blob {
  if (rows.length > 5001) throw new Error('CSV_LIMIT')
  const encode = (value: unknown) => {
    let s = value == null ? '' : String(value)
    if (typeof value === 'string' && /^[\s\u0000-\u001f]*[=+\-@]/.test(s)) s = "'" + s
    return '"' + s.replaceAll('"','""') + '"'
  }
  const result = new Blob(['\uFEFF' + rows.map(row=>row.map(encode).join(',')).join('\r\n')], {type:'text/csv;charset=utf-8'})
  if(result.size > 5*1024*1024) throw new Error('CSV_LIMIT')
  return result
}
export function saveCsv(rows: unknown[][],name: string) {
  const url=URL.createObjectURL(csv(rows)), a=document.createElement('a');a.href=url;a.download=name;a.click();setTimeout(()=>URL.revokeObjectURL(url),0)
}
