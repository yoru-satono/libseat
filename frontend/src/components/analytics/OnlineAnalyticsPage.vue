<script setup lang="ts">
import { computed, onMounted, ref, onUnmounted, inject, watch } from 'vue'
import { routeLocationKey, routerKey } from 'vue-router'
import OnlineAiAnalyticsCard from '@/components/ai/OnlineAiAnalyticsCard.vue'
import { dateRange, grainFor, points, fraction, metricKeys, metricEnums, saveCsv } from '@/utils/analyticsView'
import { appLocale, t } from '@/i18n'
import { analyticsApi, type AnalyticsFilters, type Metrics } from '@/api/admin/analytics'
import WaitlistProcessCard from './WaitlistProcessCard.vue'
import { isOnlineDashboard, type OnlineDashboard, type WaitlistProcess, type OnlineComparison, type OnlineAnalyticsPayload } from '@/api/admin/online'
const route = inject(routeLocationKey, undefined), router = inject(routerKey, undefined)
const compare = ref(false), ranking = ref(false), exclude = ref(false), previousFrom = ref(''), previousTo = ref(''), direction = ref<'ASC' | 'DESC'>('DESC'), granularity = ref('AUTO')
const comparison = ref<OnlineComparison>(), appliedQuery = ref<Record<string, any>>({}), appliedMetric = ref(0), heatPage = ref(1), hoursCutoff = ref('')
let lastUrl = ''
const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' }).format(new Date())
const offset = (n: number) => new Date(Date.parse(today + 'T12:00:00+08:00') + n * 86400000).toISOString().slice(0, 10)
const from = ref(offset(-7)), to = ref(offset(-1)), library = ref(''), floor = ref(''), area = ref('')
const filters = ref<AnalyticsFilters>({ libraries: [], locations: [] }), data = ref<OnlineDashboard>(), loading = ref(false), error = ref('')
const process = ref<WaitlistProcess>()
const applied = ref(''), selected = ref<keyof Metrics>('rootReservationCount'), hoursLoaded = ref(false)
let filtersLoaded = false
let revision = 0, controller: AbortController | undefined, disposed = false
const choices = computed(() => [
  { key: 'rootReservationCount', label: t('admin.AnalyticsPage.label'), rate: false },
  { key: 'checkinRate', label: t('admin.AnalyticsPage.label2'), rate: true },
  { key: 'noShowRate', label: t('admin.AnalyticsPage.label3'), rate: true },
  { key: 'usageMinutes', label: t('admin.AnalyticsPage.label4') + ' (' + t('admin.AnalyticsPage.unit2') + ')', rate: false },
  { key: 'waitlistConversionRate', label: t('admin.AnalyticsPage.label5'), rate: true },
  { key: 'checkedInUserCount', label: t('admin.online.checkedInUsers'), rate: false },
  { key: 'usageMinutesPerCheckedInUser', label: t('admin.online.usagePerUser'), rate: false },
  { key: 'rootCancellationRate', label: t('admin.online.cancellationRate'), rate: true },
] as const)
const locations = computed(() => filters.value.locations.filter(l => !library.value || l.libraryId === library.value))
const floors = computed(() => [...new Set(locations.value.map(l => l.floor))].sort((a,b) => a-b))
const areas = computed(() => [...new Set(locations.value.filter(l => !floor.value || l.floor === Number(floor.value)).map(l => l.area))])
const fmt = (n: number | null | undefined, rate = false) => n == null ? '—' : (n * (rate ? 100 : 1)).toLocaleString(appLocale.value, { maximumFractionDigits: 2 })
const time = (value: string) => new Date(value).toLocaleString(appLocale.value, { timeZone: 'Asia/Shanghai' })
const current = computed(() => choices.value.find(m => m.key === selected.value)!)
const trend = computed(() => data.value ? points(data.value.period) : [])
const heatDays = computed(() => data.value?.period.daily.slice((heatPage.value-1)*7, heatPage.value*7) || [])
const max = computed(() => Math.max(1, ...trend.value.map(d => d.metrics[selected.value] || 0)))
const maxHeat = computed(() => Math.max(1, ...(data.value?.hours.map(h => h.usageSeconds) || [])))
const hoursByDay = computed(() => { const map = new Map<string, OnlineDashboard['hours']>(); for (const h of data.value?.hours || []) { if (!map.has(h.businessDate)) map.set(h.businessDate, []); map.get(h.businessDate)!.push(h) } return map })
const signature = (q: Record<string, unknown>) => JSON.stringify(Object.entries(q).filter(([,v])=>v != null).sort(([a],[b])=>a.localeCompare(b)))
function restore() {
  const q = route?.query || {}
  const get = (key: string, fallback = '') => { const v=q[key]; if (v == null) return fallback; if(typeof v !== 'string') throw new Error(); return v }
  try {
    from.value=get('dateFrom',offset(-7));to.value=get('dateTo',offset(-1));library.value=get('libraryId');floor.value=get('floor');area.value=get('area')
    const metric=get('metric','ROOT_RESERVATIONS'), grain=get('granularity','AUTO'), order=get('direction','DESC')
    if(!metricEnums.includes(metric as any) || !['AUTO','DAY','WEEK','MONTH'].includes(grain) || !['ASC','DESC'].includes(order))throw new Error()
    for(const key of ['compare','ranking','excludeSmallSamples'])if(!['true','false'].includes(get(key,'false')))throw new Error()
    selected.value=metricKeys[metricEnums.indexOf(metric as any)]!;granularity.value=grain;direction.value=order as 'ASC' | 'DESC'
    compare.value=get('compare','false')==='true';ranking.value=get('ranking','false')==='true';exclude.value=get('excludeSmallSamples','false')==='true'
    previousFrom.value=get('previousFrom');previousTo.value=get('previousTo');return true
  } catch {revision++;controller?.abort();loading.value=false;error.value=t('admin.online.invalid');return false}
}
function preset(name: string) { [from.value,to.value]=dateRange(today,name);previousFrom.value='';previousTo.value='' }
const urlQuery = () => ({ dateFrom:from.value,dateTo:to.value,libraryId:library.value || undefined,floor:floor.value || undefined,area:area.value || undefined,
  metric:metricEnums[metricKeys.indexOf(selected.value as any)],granularity:granularity.value,direction:direction.value,compare:String(compare.value),ranking:String(ranking.value),excludeSmallSamples:String(exclude.value),previousFrom:previousFrom.value || undefined,previousTo:previousTo.value || undefined })
async function load(hours = false, fromUrl = false) {
  const token = ++revision; controller?.abort(); controller = new AbortController();loading.value=false
  const validDate = (v: string) => /^\d{4}-\d{2}-\d{2}$/.test(v) && !isNaN(Date.parse(v)) && new Date(v+'T12:00:00+08:00').toISOString().slice(0,10)===v
  if (!validDate(from.value) || !validDate(to.value) || from.value > to.value || to.value > today || (Date.parse(to.value)-Date.parse(from.value))/86400000 >= 366
    || (floor.value !== '' && (!/^-?\d+$/.test(floor.value) || Number(floor.value)<-32768 || Number(floor.value)>32767))
    || (library.value && !/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(library.value)) || (area.value && !['QUIET','DISCUSSION','COMPUTER'].includes(area.value))
    || (compare.value && (!!previousFrom.value !== !!previousTo.value || (previousFrom.value && (!validDate(previousFrom.value) || !validDate(previousTo.value) || previousTo.value>today || Date.parse(previousTo.value)-Date.parse(previousFrom.value)!==Date.parse(to.value)-Date.parse(from.value)))))) {
    error.value=t('admin.online.invalid');return
  }
  const view=urlQuery()
  const query = { dateFrom:view.dateFrom, dateTo:view.dateTo, libraryId:view.libraryId, floor:view.floor==null?undefined:Number(view.floor), area:view.area, includeHours:hours, granularity:grainFor(view.dateFrom,view.dateTo,view.granularity) }
  if(!fromUrl && router) { lastUrl=signature(view);await router.push({query:view}) }
  if(token!==revision || disposed)return
  loading.value = true; error.value = ''
  try {
    if (!filtersLoaded) {
      const values = await analyticsApi.filters(controller.signal)
      if (token !== revision || disposed) return
      filters.value = values.data.data; filtersLoaded = true
    }
    let nextComparison: OnlineComparison | undefined
    let nextHoursCutoff = ''
    let next: OnlineDashboard
    if(view.compare==='true' || view.ranking==='true') {
      const result=(await analyticsApi.comparison({...query,previousFrom:view.previousFrom,previousTo:view.previousTo,metric:view.metric,groupBy:view.ranking==='true'?'LIBRARY':'TOTAL',direction:view.direction,compare:view.compare==='true',excludeSmallSamples:view.excludeSmallSamples==='true'},controller.signal)).data.data
      if(!('metadata' in result))throw new Error(t('admin.online.unavailable'))
      nextComparison=result;next={metadata:result.metadata,filter:result.filter,period:result.current,hours:[]}
      if(hours) {const h=(await analyticsApi.dashboard(query,controller.signal)).data.data;if(!isOnlineDashboard(h))throw new Error(t('admin.online.unavailable'));next.hours=h.hours;nextHoursCutoff=h.metadata.asOf}
    } else {
      const result=(await analyticsApi.dashboard(query,controller.signal)).data.data
      if(!isOnlineDashboard(result))throw new Error(t('admin.online.unavailable'))
      next=result;nextHoursCutoff=result.metadata.asOf
    }
    const response={data:{data:next}}
    if (token !== revision || disposed) return
    if (!isOnlineDashboard(response.data.data)) throw new Error(t('admin.online.unavailable'))
    if(!response.data.data.period.buckets){
      if(view.excludeSmallSamples==='true' || (query.granularity!=='DAY' && view.granularity!=='AUTO'))throw new Error(t('admin.online.unavailable'))
      // Older servers only provide daily facts. Preserve them without inventing weekly/monthly users.
      query.granularity='DAY';granularity.value='DAY'
    }
    let nextProcess: WaitlistProcess | undefined
    if (response.data.data.metadata.metricVersion !== '1.0') {
      nextProcess = (await analyticsApi.waitlistProcess(query, controller.signal)).data.data
      if (token !== revision || disposed) return
    }
    data.value = response.data.data; comparison.value=nextComparison; appliedQuery.value={...query,ranking:view.ranking,direction:view.direction};appliedMetric.value=metricEnums.indexOf(view.metric!);process.value = nextProcess; hoursLoaded.value = hours;hoursCutoff.value=nextHoursCutoff;heatPage.value=1
    applied.value = `${query.dateFrom} — ${query.dateTo} · ${filters.value.libraries.find(l => l.id === query.libraryId)?.name || t('admin.AnalyticsPage.message11')}${query.floor != null ? ' · ' + query.floor : ''}${query.area ? ' · ' + query.area : ''}`
  } catch (failure: any) {
    if (!disposed && token === revision && !controller?.signal.aborted) {
      if (['A0301', 'A0601', 'A0602', 'A0603'].includes(failure?.code)) { data.value = undefined; process.value = undefined;comparison.value=undefined;appliedQuery.value={} }
      error.value = failure?.reason === 'ANALYTICS_BUSY' ? t('admin.online.busy') : failure?.message || t('admin.online.unavailable')
    }
  }
  finally { if (token === revision) loading.value = false }
}
function drill(kind: 'reservation' | 'waitlist',cohort: string,extra: Record<string,string> = {}) {
  if(!router || !data.value || !data.value.period.buckets)return
  const {includeHours,granularity,ranking,direction,...q}=appliedQuery.value
  void router.push({path:'/admin/analytics/records',query:{...q,kind,cohort,...extra,returnTo:router.currentRoute.value.fullPath}})
}
function exportData(kind: 'summary' | 'trend') {
  if(!data.value || loading.value || error.value)return
  const d=data.value,c=comparison.value
  const header=['section','period','dateFrom','dateTo','metric','value','numerator','denominator','delta','percentagePoints','relativeChange','reasonCode','library','asOf','queriedAt','source','metricVersion','contractVersion','filter','coverage','timezone','granularity']
  const rows: unknown[][]=[header]
  const add=(cells:unknown[],metadata=d.metadata,filter:unknown=d.filter,coverage:unknown=null)=>rows.push([...cells,...Array(Math.max(0,13-cells.length)).fill(null),metadata.asOf,metadata.queriedAt,metadata.source,metadata.metricVersion,metadata.contractVersion,JSON.stringify(filter),coverage==null?null:JSON.stringify(coverage),metadata.timezone,d.period.granularity || 'DAY'])
  for(const [name,p] of [['current',d.period],['previous',c?.previous]] as const)if(p){
    if(kind==='summary')for(let i=0;i<metricKeys.length;i++){const key=metricKeys[i]!,change=name==='current'?c?.changes[metricEnums[i]!]:null;add(['metric',name,p.dateFrom,p.dateTo,key,p.summary[key],...fraction(p.summary,key),change?.delta,change?.percentagePoints,change?.relativeChange,change?.reasonCode])}
    else for(const b of points(p))add(['trend',name,b.dateFrom,b.dateTo,selected.value,b.metrics[selected.value],...fraction(b.metrics,selected.value)])
  }
  if(kind==='summary') {
    for(const row of c?.ranking || [])add(['ranking','current',d.period.dateFrom,d.period.dateTo,metricKeys[appliedMetric.value],row.value,row.numerator,row.denominator,row.change?.delta,row.change?.percentagePoints,row.change?.relativeChange,row.change?.reasonCode,row.libraryName])
    if(process.value){const p=process.value;for(const [key,value] of Object.entries(p))if(!['metadata','filter','dateFrom','dateTo','kind'].includes(key))add(['waitlist','current',p.dateFrom,p.dateTo,key,typeof value==='object'?JSON.stringify(value):value],p.metadata,p.filter,p.coverage)}
  }
  try{saveCsv(rows,`libseat-${kind}-${d.period.dateFrom}-${d.period.dateTo}.csv`)}catch{error.value=t('admin.explore.exportLimit')}
}
const comparisonCard = computed<OnlineAnalyticsPayload | undefined>(() => comparison.value ? ({...comparison.value,kind:comparison.value.previous?'COMPARISON':'METRICS',metric:metricEnums[appliedMetric.value]!,groupBy:appliedQuery.value.ranking==='true'?'LIBRARY':'TOTAL',direction:appliedQuery.value.direction,change:comparison.value.changes[metricEnums[appliedMetric.value]!] || null}) : undefined)
if(route)watch(()=>route.query,()=>{if(signature(route.query)===lastUrl)return;lastUrl=signature(route.query);if(restore())void load(false,true)})
onMounted(() => {if(restore())void load(false,true)})
onUnmounted(() => { disposed = true; revision++; controller?.abort() })
</script>
<template>
  <main class="max-w-7xl mx-auto min-w-0 space-y-6">
    <header><h1 class="page-heading">{{ t('admin.online.title') }}</h1><p class="text-sm text-surface-500 mt-2">{{ t('admin.online.source') }}</p></header>
    <nav class="flex flex-wrap gap-3" :aria-label="t('admin.explore.shortcuts')"><button v-for="name in ['today','seven','week','month']" :key="name" class="border rounded px-3 py-2" @click="preset(name)">{{ t('admin.explore.'+name) }}</button></nav>
    <form class="flex flex-wrap gap-3 items-end rounded-xl bg-white border border-surface-200 p-4" @submit.prevent="load(false)">
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label6') }}<input v-model="from" type="date" :max="today" required class="border rounded p-2"></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label7') }}<input v-model="to" type="date" :max="today" required class="border rounded p-2"></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label8') }}<select v-model="library" class="border rounded p-2" @change="floor='';area=''"><option value="">{{ t('admin.AnalyticsPage.message11') }}</option><option v-for="l in filters.libraries" :key="l.id" :value="l.id">{{ l.name }}</option></select></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label9') }}<select v-model="floor" class="border rounded p-2" @change="area=''"><option value="">{{ t('admin.AnalyticsPage.option') }}</option><option v-for="f in floors" :key="f" :value="String(f)">{{ f }}</option></select></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label10') }}<select v-model="area" class="border rounded p-2"><option value="">{{ t('admin.AnalyticsPage.option3') }}</option><option v-for="a in areas" :key="a" :value="a">{{ t('admin.AnalyticsPage.' + a) }}</option></select></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.explore.grain') }}<select v-model="granularity" class="border rounded p-2" :disabled="!!data && !data.period.buckets"><option v-for="g in ['AUTO','DAY','WEEK','MONTH']" :key="g" :value="g">{{ t('admin.explore.'+g) }}</option></select></label>
      <label><input v-model="compare" type="checkbox" :disabled="data?.metadata.metricVersion==='1.0' && !compare"> {{ t('admin.explore.compare') }}</label>
      <label v-if="compare" class="text-sm">{{ t('admin.explore.previousFrom') }}<input v-model="previousFrom" type="date" :max="today" class="border rounded p-2"></label>
      <label v-if="compare" class="text-sm">{{ t('admin.explore.previousTo') }}<input v-model="previousTo" type="date" :max="today" class="border rounded p-2"></label>
      <label><input v-model="ranking" type="checkbox" :disabled="data?.metadata.metricVersion==='1.0' && !ranking"> {{ t('admin.explore.ranking') }}</label>
      <label v-if="ranking"><input v-model="exclude" type="checkbox" :disabled="!!data && !data.period.buckets && !exclude"> {{ t('admin.explore.exclude') }}</label>
      <select v-if="ranking" v-model="direction" :aria-label="t('admin.explore.order')" class="border rounded p-2"><option value="DESC">{{ t('admin.explore.DESC') }}</option><option value="ASC">{{ t('admin.explore.ASC') }}</option></select>
      <button class="bg-primary-800 text-white rounded px-4 py-2 disabled:opacity-50" :disabled="loading">{{ loading ? t('admin.AnalyticsPage.text4') : t('admin.AnalyticsPage.text5') }}</button>
    </form>
    <p v-if="error" role="alert" class="bg-amber-50 p-3 rounded">{{ error }} <span v-if="data">{{ t('admin.online.stale') }}</span> <button :disabled="loading" class="underline" @click="load(false)">{{ t('admin.online.retry') }}</button></p>
    <template v-if="data">
      <p class="text-xs">{{ t('admin.explore.exportApplied') }}</p><div class="flex flex-wrap gap-3"><button v-for="kind in ['summary','trend'] as const" :key="kind" class="underline" :disabled="loading || !!error" @click="exportData(kind)">{{ t('admin.explore.export'+kind) }}</button></div>
      <div class="text-sm text-surface-500 flex flex-wrap gap-4"><span>{{ applied }}</span><span>{{ t('admin.online.cutoff') }} {{ time(data.metadata.asOf) }}</span><span>{{ t('admin.online.queried') }} {{ time(data.metadata.queriedAt) }}</span></div>
      <p v-if="data.period.periodStatus === 'IN_PROGRESS'" role="status" class="bg-amber-50 p-3">{{ t('admin.online.inProgress') }}</p>
      <p v-if="data.period.dataStatus === 'EMPTY'" class="text-sm">{{ t('admin.online.empty') }}</p>
      <p v-if="data.period.quality.status === 'WARN'" role="status" class="text-amber-800">{{ t('admin.online.quality') }} <span v-for="issue in data.period.quality.issues" :key="issue.code">{{ issue.code }} × {{ issue.count }} </span></p>
      <section class="grid grid-cols-2 lg:grid-cols-4 gap-3">
        <article v-for="m in choices" :key="m.key" class="bg-primary-900 text-white rounded-xl p-4 min-w-0"><h2 class="text-sm">{{ m.label }}</h2><p class="text-2xl my-3 break-words">{{ fmt(data.period.summary[m.key], m.rate) }}{{ m.rate && data.period.summary[m.key] != null ? '%' : '' }}</p><p v-if="m.rate" class="text-xs">{{ t('admin.online.population') }} {{ m.key === 'rootCancellationRate' ? `${fmt(data.period.summary.rootCancellationNumerator)}/${fmt(data.period.summary.rootCancellationDenominator)}` : m.key === 'waitlistConversionRate' ? `${data.period.summary.waitlistNumerator}/${data.period.summary.waitlistDenominator}` : `${m.key === 'checkinRate' ? data.period.summary.checkinNumerator : data.period.summary.noShowNumerator}/${m.key === 'checkinRate' ? data.period.summary.checkinDenominator : data.period.summary.noShowDenominator}` }}</p><button v-if="m.key === 'rootReservationCount' || m.key === 'rootCancellationRate' || m.key === 'checkinRate' || m.key === 'noShowRate'" class="underline text-xs" :disabled="!data.period.buckets" @click="drill('reservation',m.key === 'rootCancellationRate' ? 'CANCELLED' : m.key === 'checkinRate' ? 'CHECKED' : m.key === 'noShowRate' ? 'NO_SHOW' : 'ALL')">{{ t('admin.explore.records') }}</button></article>
      </section>
      <p class="text-xs text-surface-500">{{ t('admin.online.distinctUsers') }}</p>
      <OnlineAiAnalyticsCard v-if="comparisonCard" :data="comparisonCard" />
      <nav v-if="data.period.buckets" class="flex flex-wrap gap-3 text-sm"><button v-for="c in ['ALL','CHECKED','DETERMINED','NO_SHOW','CANCELLED','ACTIVE']" :key="c" class="underline" @click="drill('reservation',c)">{{ t('admin.explore.'+c) }}</button><button class="underline" @click="drill('waitlist','ALL')">{{ t('admin.explore.waitlists') }}</button></nav>
      <WaitlistProcessCard v-if="process && data.period.buckets" :data="process" @drill="(cohort,extra)=>drill('waitlist',cohort,extra)" /><WaitlistProcessCard v-else-if="process" :data="process" />
      <p class="text-xs text-surface-500">{{ t('admin.online.pending') }} {{ data.period.summary.activeRootCount }} / {{ data.period.summary.pendingWaitlistCount }} · {{ t('admin.online.recorded') }}</p>
      <section class="border bg-white rounded-xl p-4 overflow-hidden">
        <label class="text-sm">{{ t('admin.AnalyticsPage.h2') }} <select v-model="selected" class="border rounded p-2 ml-2"><option v-for="m in choices" :key="m.key" :value="m.key">{{ m.label }}</option></select></label>
        <svg viewBox="0 0 1000 220" class="w-full max-h-64 mt-4" role="img" :aria-label="current.label"><line x1="40" y1="180" x2="980" y2="180" stroke="#cbd5e1"/><template v-for="(day,i) in trend" :key="day.dateFrom"><rect v-if="day.metrics[selected] != null" :x="40+i*940/trend.length" :y="180-(day.metrics[selected] || 0)/max*150" :width="Math.max(1,900/trend.length)" :height="(day.metrics[selected] || 0)/max*150" fill="#176979"><title>{{ day.dateFrom }} — {{ day.dateTo }} {{ fmt(day.metrics[selected], current.rate) }}</title></rect></template></svg>
        <details><summary class="text-sm cursor-pointer">{{ t('admin.AnalyticsPage.summary') }}</summary><div class="max-h-96 overflow-auto"><table class="w-full text-sm"><tbody><tr v-for="d in trend" :key="d.dateFrom"><td class="p-2">{{ d.dateFrom }} — {{ d.dateTo }}</td><td>{{ fmt(d.metrics[selected], current.rate) }}</td></tr></tbody></table></div></details>
      </section>
      <section class="border rounded-xl p-4 bg-white"><h2>{{ t('admin.AnalyticsPage.h22') }}</h2><p class="text-xs text-surface-500 mt-1">{{ t('admin.AnalyticsPage.p11') }}</p><button v-if="!hoursLoaded" :disabled="loading" class="mt-3 underline" @click="load(true)">{{ t('admin.online.loadHours') }}</button><div v-else class="overflow-auto max-h-96 mt-3"><div class="grid gap-1 min-w-[760px]" style="grid-template-columns:100px repeat(24,minmax(22px,1fr))"><span/><span v-for="h in 24" :key="h" class="text-xs text-center">{{ h-1 }}</span><template v-for="d in heatDays" :key="d.businessDate"><span class="text-xs">{{ d.businessDate }}</span><div v-for="h in hoursByDay.get(d.businessDate) || []" :key="h.hour" class="h-6 rounded" :style="{ background: h.usageSeconds ? '#176979' : '#f1f5f9', opacity: h.usageSeconds ? .3 + .7*h.usageSeconds/maxHeat : 1 }" :title="`${d.businessDate} ${h.hour}:00 ${fmt(h.usageSeconds/60)}`"/></template></div><div class="flex gap-3 mt-3"><button :disabled="heatPage===1" @click="heatPage--">{{ t('admin.explore.prev') }}</button><span>{{ heatPage }} / {{ Math.max(1,Math.ceil(data.period.daily.length/7)) }}</span><button :disabled="heatPage*7>=data.period.daily.length" @click="heatPage++">{{ t('admin.explore.next') }}</button></div><p class="text-xs">{{ t('admin.online.cutoff') }} {{ time(hoursCutoff) }}</p></div></section>
    </template>
  </main>
</template>
