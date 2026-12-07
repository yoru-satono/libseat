<script setup lang="ts">
import { displayLabel } from '@/i18n/display'
import { appLocale } from '@/i18n'
import { formatList, t } from '@/i18n'
import { computed, onMounted, ref } from 'vue'
import { analyticsApi, type AnalyticsDashboard, type AnalyticsFilters, type Metrics } from '@/api/admin/analytics'

function shanghaiDate(offset: number) {
  const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date())
  return new Date(Date.parse(today + 'T12:00:00+08:00') + offset * 86400000).toISOString().slice(0, 10)
}
const dateFrom = ref(shanghaiDate(-7)), dateTo = ref(shanghaiDate(-1))
const libraryId = ref(''), floor = ref(''), area = ref('')
const filters = ref<AnalyticsFilters>({ libraries: [], locations: [] })
const data = ref<AnalyticsDashboard | null>(null), loading = ref(false), error = ref('')
const appliedQuery = ref<{ dateFrom: string; dateTo: string; libraryId?: string; floor?: number; area?: string } | null>(null)
const applied = computed(() => { const query = appliedQuery.value; return query ? `${query.dateFrom} — ${query.dateTo} · ${filters.value.libraries.find(l => l.id === query.libraryId)?.name ?? t('admin.AnalyticsPage.message11')}${query.floor != null ? ' · ' + t('common.display.floor', { value: query.floor }) : ''}${query.area ? ' · ' + areaNames.value[query.area] : ''}` : '' })
let queryVersion = 0
const areaNames = computed<Record<string, string>>(() => ({ QUIET: t('admin.AnalyticsPage.QUIET'), DISCUSSION: t('admin.AnalyticsPage.DISCUSSION'), COMPUTER: t('admin.AnalyticsPage.COMPUTER') }))
function phaseName(value: string | null) {
  return value ? ({ extract: t('admin.AnalyticsPage.extract'), reconcile: t('admin.AnalyticsPage.reconcile'), model: t('admin.AnalyticsPage.model'), finish: t('admin.AnalyticsPage.finish'), recovery: t('admin.AnalyticsPage.recovery') } as Record<string, string>)[value] ?? t('admin.AnalyticsPage.message') : '—'
}
function runRange(run: AnalyticsDashboard['recentRuns'][number]) {
  if (run.mode === 'all') return t('admin.AnalyticsPage.message2')
  if (run.mode === 'daily') return t('admin.AnalyticsPage.message3', { value1: run.dateFrom ?? '—' })
  return `${run.dateFrom ?? '—'} — ${run.dateTo ?? '—'}`
}
const metricChoices = computed(() => ([
  { key: 'rootReservationCount', label: t('admin.AnalyticsPage.label'), unit: t('admin.AnalyticsPage.unit'), rate: false },
  { key: 'checkinRate', label: t('admin.AnalyticsPage.label2'), unit: '%', rate: true },
  { key: 'noShowRate', label: t('admin.AnalyticsPage.label3'), unit: '%', rate: true },
  { key: 'usageMinutes', label: t('admin.AnalyticsPage.label4'), unit: t('admin.AnalyticsPage.unit2'), rate: false },
  { key: 'waitlistConversionRate', label: t('admin.AnalyticsPage.label5'), unit: '%', rate: true },
] as const))
type MetricKey = (typeof metricChoices.value)[number]['key']
const selected = ref<MetricKey>('rootReservationCount')
const choice = computed(() => metricChoices.value.find(m => m.key === selected.value)!)
const locations = computed(() => filters.value.locations.filter(l => !libraryId.value || l.libraryId === libraryId.value))
const floors = computed(() => [...new Set(locations.value.map(l => l.floor))].sort((a, b) => a - b))
const areas = computed(() => [...new Set(locations.value.filter(l => !floor.value || l.floor === Number(floor.value)).map(l => l.area))])
const latest = computed(() => data.value?.recentRuns[0])
const updated = computed(() => data.value?.partitions.map(p => p.generatedAt).sort().at(-1))
const cutoff = computed(() => {
  const dates = data.value?.partitions.map(p => p.asOf).sort() ?? []
  return dates.length ? `${time(dates[0])}${dates[0] === dates.at(-1) ? '' : t('admin.AnalyticsPage.message4') + time(dates.at(-1))}` : t('admin.AnalyticsPage.message5')
})
const maxHeat = computed(() => Math.max(1, ...(data.value?.hours.map(h => h.usageSeconds ?? 0) ?? [])))
const maxTrend = computed(() => Math.max(1, ...(data.value?.daily.map(d => d[selected.value] ?? 0) ?? [])))
const chart = computed(() => data.value?.daily.map((d, i, all) => ({
  day: d.businessDate, value: d[selected.value],
  x: 45 + (i + 0.5) * 900 / all.length,
  y: 170 - ((d[selected.value] ?? 0) / maxTrend.value) * 145,
  width: Math.max(1, Math.min(26, 650 / all.length)),
})) ?? [])
function time(value?: string) {
  return value ? new Intl.DateTimeFormat(appLocale.value, { timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'short' }).format(new Date(value)) : '—'
}
function format(value: number | null | undefined, rate = false, minutes = false) {
  return value == null ? '—' : (rate ? value * 100 : value).toLocaleString(appLocale.value, { minimumFractionDigits: minutes ? 2 : 0, maximumFractionDigits: 2 })
}
function note(key: MetricKey, m: Metrics) {
  if (key === 'checkinRate') return t('admin.AnalyticsPage.message6', { value1: m.checkinNumerator, value2: m.checkinDenominator })
  if (key === 'noShowRate') return t('admin.AnalyticsPage.message6', { value1: m.noShowNumerator, value2: m.noShowDenominator })
  if (key === 'waitlistConversionRate') return t('admin.AnalyticsPage.message7', { value1: m.waitlistNumerator, value2: m.waitlistDenominator })
  if (key === 'usageMinutes') return t('admin.AnalyticsPage.message8', { value1: m.usageSeconds.toLocaleString(appLocale.value) })
  return t('admin.AnalyticsPage.message9', { value1: m.cancelledRootCount })
}
async function load() {
  if (dateFrom.value > dateTo.value || !dateFrom.value || !dateTo.value || (Date.parse(dateTo.value) - Date.parse(dateFrom.value)) / 86400000 >= 366) {
    error.value = t('admin.AnalyticsPage.message10'); return
  }
  loading.value = true; error.value = ''
  const version = ++queryVersion
  const query = { dateFrom: dateFrom.value, dateTo: dateTo.value,
    libraryId: libraryId.value || undefined, floor: floor.value ? Number(floor.value) : undefined, area: area.value || undefined }
  try {
    const response = await analyticsApi.dashboard(query)
    if (version !== queryVersion) return
    if ('metadata' in response.data.data) throw new Error(t('admin.online.unavailable'))
    data.value = response.data.data
    appliedQuery.value = query
  } catch (e) { if (version === queryVersion) error.value = e instanceof Error ? e.message : t('admin.AnalyticsPage.message13') }
  finally { if (version === queryVersion) loading.value = false }
}
onMounted(async () => {
  try { filters.value = (await analyticsApi.filters()).data.data } catch { /* Dashboard reports service availability. */ }
  await load()
})
</script>

<template>
  <main class="analytics-page" :aria-busy="loading">
    <header class="flex flex-wrap items-end justify-between gap-3 mb-6">
      <div><p class="text-xs tracking-widest text-accent-600 font-semibold mb-1">{{ t('admin.AnalyticsPage.p') }}</p><h1 class="page-heading">{{ t('admin.AnalyticsPage.h1') }}</h1><p class="text-sm text-surface-500 mt-2">{{ t('admin.AnalyticsPage.p2') }}</p></div>
      <span class="status-label" :class="data?.quality === 'WARN' ? 'warn' : ''">{{ data?.quality === 'WARN' ? t('admin.AnalyticsPage.text') : data?.quality === 'PASS' ? t('admin.AnalyticsPage.text2') : t('admin.AnalyticsPage.text3') }}</span>
    </header>
    <form class="filter-bar" @submit.prevent="load">
      <label>{{ t('admin.AnalyticsPage.label6') }}<input v-model="dateFrom" type="date" required :aria-label="t('admin.AnalyticsPage.label6')"></label>
      <label>{{ t('admin.AnalyticsPage.label7') }}<input v-model="dateTo" type="date" required :aria-label="t('admin.AnalyticsPage.label7')"></label>
      <label>{{ t('admin.AnalyticsPage.label8') }}<select v-model="libraryId" @change="floor = ''; area = ''"><option value="">{{ t('admin.AnalyticsPage.message11') }}</option><option v-for="l in filters.libraries" :key="l.id" :value="l.id">{{ l.name }}</option></select></label>
      <label>{{ t('admin.AnalyticsPage.label9') }}<select v-model="floor" @change="area = ''"><option value="">{{ t('admin.AnalyticsPage.option') }}</option><option v-for="f in floors" :key="f" :value="String(f)">{{ f }} {{ t('admin.AnalyticsPage.option2') }}</option></select></label>
      <label>{{ t('admin.AnalyticsPage.label10') }}<select v-model="area"><option value="">{{ t('admin.AnalyticsPage.option3') }}</option><option v-for="a in areas" :key="a" :value="a">{{ areaNames[a] ?? a }}</option></select></label>
      <button class="query-button" type="submit" :disabled="loading">{{ loading ? t('admin.AnalyticsPage.text4') : t('admin.AnalyticsPage.text5') }}</button>
    </form>
    <p v-if="error" role="alert" class="notice error">{{ error }}<span v-if="data">{{ t('admin.AnalyticsPage.span') }}</span></p>
    <p v-if="latest?.status === 'FAILED' || latest?.status === 'ABORTED'" class="notice warn" role="status">{{ t('admin.AnalyticsPage.p3') }}{{ phaseName(latest.errorPhase) }}{{ t('admin.AnalyticsPage.p4') }}</p>
    <p v-else-if="latest?.status === 'RUNNING'" class="notice" role="status">{{ t('admin.AnalyticsPage.p5') }}</p>
    <template v-if="data">
      <div class="publication-line"><span>{{ applied }}</span><span>{{ t('admin.AnalyticsPage.span2') }} {{ time(updated) }}</span></div>
      <p v-if="data.coverage !== 'COMPLETE'" class="notice warn">{{ data.coverage === 'NONE' ? t('admin.AnalyticsPage.text6') : t('admin.AnalyticsPage.text7', { value1: formatList(data.missingDates) }) }} {{ t('admin.AnalyticsPage.p6') }}</p>
      <section class="metric-strip" :aria-label="t('admin.AnalyticsPage.arialabel')">
        <article v-for="m in metricChoices" :key="m.key" class="metric-item">
          <h2>{{ m.label }}</h2><p class="metric-value" :class="{ 'long-value': format(data.summary?.[m.key], m.rate, m.key === 'usageMinutes').length > 9 }">{{ format(data.summary?.[m.key], m.rate, m.key === 'usageMinutes') }}<span v-if="data.summary?.[m.key] != null">{{ m.unit }}</span></p>
          <p class="metric-note">{{ data.summary ? note(m.key, data.summary) : t('admin.AnalyticsPage.text3') }}</p>
          <p v-if="m.rate && data.summary?.[m.key] == null" class="metric-note">{{ t('admin.AnalyticsPage.p7') }}</p>
        </article>
      </section>
      <p v-if="data.summary" class="text-xs text-surface-500 mb-6">{{ t('admin.AnalyticsPage.p8') }} {{ data.summary.activeRootCount }} {{ t('admin.AnalyticsPage.p9') }} {{ data.summary.pendingWaitlistCount }} {{ t('admin.AnalyticsPage.p10') }}</p>
      <section class="analysis-panel mb-6" :aria-label="t('admin.AnalyticsPage.arialabel2')">
        <div class="panel-heading"><div><h2>{{ t('admin.AnalyticsPage.h2') }}</h2><p>{{ choice.label }} · {{ choice.unit }}</p></div><label class="sr-only" for="trend-metric">{{ t('admin.AnalyticsPage.label11') }}</label><select id="trend-metric" v-model="selected"><option v-for="m in metricChoices" :key="m.key" :value="m.key">{{ m.label }}</option></select></div>
        <svg viewBox="0 0 1000 220" role="img" :aria-label="choice.label + t('admin.AnalyticsPage.bind')" class="trend-chart">
          <line x1="45" y1="170" x2="955" y2="170" stroke="currentColor" opacity="0.15" />
          <line x1="45" y1="25" x2="955" y2="25" stroke="currentColor" opacity="0.07" />
          <text x="0" y="30">{{ format(maxTrend, choice.rate) }}</text><text x="25" y="175">0</text>
          <template v-for="point in chart" :key="point.day"><rect v-if="point.value != null" :x="point.x - point.width / 2" :y="point.y" :width="point.width" :height="Math.max(2, 170 - point.y)" rx="2" class="trend-bar"><title>{{ point.day }}：{{ format(point.value, choice.rate) }}{{ choice.unit }}</title></rect><text v-else :x="point.x" y="165" text-anchor="middle">—</text></template>
          <text x="45" y="205">{{ data.daily[0]?.businessDate }}</text><text x="955" y="205" text-anchor="end">{{ data.daily.at(-1)?.businessDate }}</text>
        </svg>
        <details class="trend-details"><summary>{{ t('admin.AnalyticsPage.summary') }}</summary><table><thead><tr><th>{{ t('admin.AnalyticsPage.th') }}</th><th>{{ choice.label }}</th></tr></thead><tbody><tr v-for="d in data.daily" :key="d.businessDate"><td>{{ d.businessDate }}</td><td>{{ format(d[selected], choice.rate) }}</td></tr></tbody></table></details>
      </section>
      <section class="analysis-panel mb-6" :aria-label="t('admin.AnalyticsPage.arialabel4')">
        <div class="panel-heading"><div><h2>{{ t('admin.AnalyticsPage.h22') }}</h2><p>{{ t('admin.AnalyticsPage.p11') }}</p></div><span class="heat-legend">{{ t('admin.AnalyticsPage.span3') }} <i /> {{ t('admin.AnalyticsPage.span4') }}</span></div>
        <div class="heat-scroll" tabindex="0" :aria-label="t('admin.AnalyticsPage.arialabel3')">
          <div class="heat-grid"><span /><span v-for="h in 24" :key="'head' + h" class="heat-heading">{{ String(h - 1).padStart(2, '0') }}</span>
            <template v-for="d in data.daily" :key="d.businessDate"><span class="heat-date">{{ d.businessDate }}</span><button v-for="cell in data.hours.filter(c => c.businessDate === d.businessDate)" :key="cell.hour" type="button" class="heat-cell" :class="{ missing: cell.usageSeconds == null }" :style="cell.usageSeconds ? { backgroundColor: `color-mix(in srgb, var(--color-accent-500) ${15 + cell.usageSeconds / maxHeat * 85}%, var(--color-surface-100))` } : {}" :title="`${d.businessDate} ${cell.hour}:00：${cell.usageSeconds == null ? t('admin.AnalyticsPage.bind2') : format(cell.usageSeconds / 60) + t('admin.AnalyticsPage.bind3')}`" :aria-label="`${d.businessDate} ${cell.hour}:00 ${cell.usageSeconds == null ? t('admin.AnalyticsPage.bind2') : format(cell.usageSeconds / 60) + t('admin.AnalyticsPage.bind3')}`">{{ cell.usageSeconds == null ? '—' : '' }}</button></template>
          </div>
        </div>
      </section>
      <section class="analysis-panel"><div class="panel-heading"><div><h2>{{ t('admin.AnalyticsPage.h23') }}</h2><p>{{ t('admin.AnalyticsPage.p12') }}</p></div></div>
        <p class="text-xs text-surface-600 mb-4">{{ t('admin.AnalyticsPage.p13') }}{{ cutoff }}</p>
        <div class="records-scroll"><table><thead><tr><th>{{ t('admin.AnalyticsPage.th2') }}</th><th>{{ t('admin.AnalyticsPage.th3') }}</th><th>{{ t('admin.AnalyticsPage.th') }}</th><th>{{ t('admin.AnalyticsPage.th4') }}</th><th>{{ t('admin.AnalyticsPage.th5') }}</th></tr></thead><tbody><tr v-for="r in data.recentRuns" :key="r.workflowId"><td>{{ time(r.startedAt) }}</td><td>{{ ({ daily: t('admin.AnalyticsPage.daily'), range: t('admin.AnalyticsPage.range'), all: t('admin.AnalyticsPage.all') } as Record<string, string>)[r.mode] ?? r.mode }}</td><td>{{ runRange(r) }}</td><td>{{ ({ SUCCEEDED: t('admin.AnalyticsPage.SUCCEEDED'), FAILED: t('admin.AnalyticsPage.FAILED'), RUNNING: t('admin.AnalyticsPage.RUNNING'), ABORTED: t('admin.AnalyticsPage.ABORTED') } as Record<string, string>)[r.status] ?? r.status }}</td><td>{{ phaseName(r.errorPhase) }}</td></tr><tr v-if="!data.recentRuns.length"><td colspan="5">{{ t('admin.AnalyticsPage.td') }}</td></tr></tbody></table></div>
        <details class="trend-details"><summary>{{ t('admin.AnalyticsPage.summary2') }}</summary><div class="records-scroll"><table><thead><tr><th>{{ t('admin.AnalyticsPage.th6') }}</th><th>{{ t('admin.AnalyticsPage.th7') }}</th><th>{{ t('admin.AnalyticsPage.th8') }}</th><th>{{ t('admin.AnalyticsPage.th9') }}</th></tr></thead><tbody><tr v-for="p in data.partitions" :key="p.businessDate"><td>{{ p.businessDate }}</td><td>{{ displayLabel('quality', p.quality) }}</td><td>{{ time(p.asOf) }}</td><td class="font-mono text-xs">{{ p.modelRunId }}</td></tr></tbody></table></div></details>
      </section>
    </template>
    <p v-else-if="loading" role="status" class="notice">{{ t('admin.AnalyticsPage.p14') }}</p>
    <button v-else-if="error" class="query-button mt-4" @click="load">{{ t('admin.AnalyticsPage.button') }}</button>
  </main>
</template>

<style scoped>
.metric-value.long-value{font-size:24px}
@media(max-width:640px){.metric-value.long-value{font-size:20px}}
.analytics-page{max-width:1440px;margin:auto;min-width:0}.filter-bar{display:flex;flex-wrap:wrap;align-items:end;gap:12px;padding:18px;background:white;border:1px solid var(--color-surface-200);border-radius:10px;margin-bottom:20px}.filter-bar label{display:flex;flex-direction:column;gap:6px;font-size:12px;color:var(--color-surface-600);flex:1;min-width:130px}.filter-bar input,select{border:1px solid var(--color-surface-300);background:white;border-radius:6px;padding:8px 10px;min-height:38px;font-size:13px;color:var(--color-surface-800);max-width:100%}.query-button{background:var(--color-primary-800);color:white;padding:10px 18px;border-radius:6px;font-size:13px;font-weight:600;min-height:40px;cursor:pointer}.query-button:disabled{opacity:.6;cursor:wait}input:focus-visible,select:focus-visible,button:focus-visible,summary:focus-visible,.heat-scroll:focus-visible{outline:2px solid var(--color-accent-500);outline-offset:3px}.status-label{font-size:12px;background:var(--color-success-50);color:var(--color-success-700);padding:7px 11px;border-radius:6px}.notice{padding:12px 16px;border-left:3px solid var(--color-primary-500);background:var(--color-primary-50);font-size:13px;line-height:1.7;margin-bottom:16px;overflow-wrap:anywhere}.warn{color:var(--color-warning-700);background:var(--color-warning-50)}.notice.warn{border-color:var(--color-warning-500)}.notice.error{color:var(--color-danger-700);background:var(--color-danger-50);border-color:var(--color-danger-500)}.publication-line{display:flex;justify-content:space-between;flex-wrap:wrap;gap:8px;font-size:12px;color:var(--color-surface-500);margin:18px 0}.metric-strip{display:grid;grid-template-columns:repeat(5,minmax(0,1fr));background:var(--color-primary-900);color:white;border-radius:10px;margin-bottom:12px;padding:22px 8px}.metric-item{padding:0 16px;border-right:1px solid #ffffff20;min-width:0}.metric-item:last-child{border:0}.metric-item h2{font-size:12px;color:var(--color-surface-300)}.metric-value{font-size:clamp(22px,2.3vw,32px);font-weight:650;font-variant-numeric:tabular-nums;margin:10px 0;overflow-wrap:anywhere}.metric-value span{font-size:11px;font-weight:400;margin-left:5px;color:var(--color-surface-400)}.metric-note{font-size:11px;color:var(--color-surface-400);line-height:1.7}.analysis-panel{border:1px solid var(--color-surface-200);border-radius:10px;background:white;padding:20px;min-width:0}.panel-heading{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:18px;flex-wrap:wrap}.panel-heading h2{font-weight:650;font-size:15px;color:var(--color-primary-900)}.panel-heading p{font-size:12px;color:var(--color-surface-500);margin-top:5px}.trend-chart{width:100%;max-height:260px;color:var(--color-surface-500)}.trend-chart text{font-size:12px;fill:currentColor}.trend-bar{fill:var(--color-primary-600)}.trend-bar:hover{fill:var(--color-accent-500)}.trend-details{font-size:12px;color:var(--color-surface-600);margin-top:14px}.trend-details summary{cursor:pointer;padding:5px 0}.heat-scroll,.records-scroll{overflow:auto;max-width:100%;max-height:520px}.heat-grid{display:grid;grid-template-columns:90px repeat(24,minmax(20px,1fr));gap:4px;min-width:740px}.heat-heading,.heat-date{font-size:10px;color:var(--color-surface-500);align-self:center}.heat-heading{text-align:center}.heat-cell{height:23px;min-width:0;border-radius:3px;background:var(--color-surface-100);font-size:10px;color:var(--color-surface-500);cursor:default}.heat-cell.missing{background:repeating-linear-gradient(135deg,white,white 3px,var(--color-surface-100) 3px,var(--color-surface-100) 5px)}.heat-legend{font-size:11px;color:var(--color-surface-500);display:flex;gap:8px;align-items:center}.heat-legend i{display:inline-block;width:72px;height:8px;background:linear-gradient(to right,var(--color-surface-100),var(--color-accent-500))}table{width:100%;border-collapse:collapse;text-align:left;font-size:12px}th{font-weight:500;color:var(--color-surface-500);white-space:nowrap}td,th{padding:10px 12px;border-bottom:1px solid var(--color-surface-100)}td{color:var(--color-surface-700);white-space:nowrap}@media(max-width:1100px){.metric-strip{grid-template-columns:repeat(3,minmax(0,1fr));gap:22px 0}.metric-item{border:0}}@media(max-width:640px){.metric-strip{grid-template-columns:repeat(2,minmax(0,1fr));padding:18px 4px}.metric-value{font-size:25px}.analysis-panel{padding:14px}.filter-bar{padding:12px}.query-button{width:100%}.publication-line{font-size:11px}}
</style>
