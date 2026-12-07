<script setup lang="ts">
import { computed, onMounted, ref, onUnmounted } from 'vue'
import { appLocale, t } from '@/i18n'
import { analyticsApi, type AnalyticsFilters, type Metrics } from '@/api/admin/analytics'
import WaitlistProcessCard from './WaitlistProcessCard.vue'
import { isOnlineDashboard, type OnlineDashboard, type WaitlistProcess } from '@/api/admin/online'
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
const max = computed(() => Math.max(1, ...(data.value?.period.daily.map(d => d.metrics[selected.value] || 0) || [])))
const maxHeat = computed(() => Math.max(1, ...(data.value?.hours.map(h => h.usageSeconds) || [])))
const hoursByDay = computed(() => { const map = new Map<string, OnlineDashboard['hours']>(); for (const h of data.value?.hours || []) { if (!map.has(h.businessDate)) map.set(h.businessDate, []); map.get(h.businessDate)!.push(h) } return map })
async function load(hours = false) {
  if (loading.value) return
  if (!from.value || !to.value || from.value > to.value || to.value > today || (Date.parse(to.value) - Date.parse(from.value)) / 86400000 >= 366) { error.value = t('admin.online.invalid'); return }
  const token = ++revision; controller?.abort(); controller = new AbortController()
  const query = { dateFrom: from.value, dateTo: to.value, libraryId: library.value || undefined, floor: floor.value === '' ? undefined : Number(floor.value), area: area.value || undefined, includeHours: hours }
  loading.value = true; error.value = ''
  try {
    if (!filtersLoaded) {
      const values = await analyticsApi.filters(controller.signal)
      if (token !== revision || disposed) return
      filters.value = values.data.data; filtersLoaded = true
    }
    const response = await analyticsApi.dashboard(query, controller.signal)
    if (token !== revision || disposed) return
    if (!isOnlineDashboard(response.data.data)) throw new Error(t('admin.online.unavailable'))
    let nextProcess: WaitlistProcess | undefined
    if (response.data.data.metadata.metricVersion !== '1.0') {
      nextProcess = (await analyticsApi.waitlistProcess(query, controller.signal)).data.data
      if (token !== revision || disposed) return
    }
    data.value = response.data.data; process.value = nextProcess; hoursLoaded.value = hours
    applied.value = `${query.dateFrom} — ${query.dateTo} · ${filters.value.libraries.find(l => l.id === query.libraryId)?.name || t('admin.AnalyticsPage.message11')}${query.floor != null ? ' · ' + query.floor : ''}${query.area ? ' · ' + query.area : ''}`
  } catch (failure: any) {
    if (!disposed && token === revision && !controller?.signal.aborted) {
      if (['A0301', 'A0601', 'A0602', 'A0603'].includes(failure?.code)) { data.value = undefined; process.value = undefined }
      error.value = failure?.reason === 'ANALYTICS_BUSY' ? t('admin.online.busy') : failure?.message || t('admin.online.unavailable')
    }
  }
  finally { if (token === revision) loading.value = false }
}
onMounted(() => load())
onUnmounted(() => { disposed = true; revision++; controller?.abort() })
</script>
<template>
  <main class="max-w-7xl mx-auto min-w-0 space-y-6">
    <header><h1 class="page-heading">{{ t('admin.online.title') }}</h1><p class="text-sm text-surface-500 mt-2">{{ t('admin.online.source') }}</p></header>
    <form class="flex flex-wrap gap-3 items-end rounded-xl bg-white border border-surface-200 p-4" @submit.prevent="load(false)">
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label6') }}<input v-model="from" type="date" :max="today" required class="border rounded p-2"></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label7') }}<input v-model="to" type="date" :max="today" required class="border rounded p-2"></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label8') }}<select v-model="library" class="border rounded p-2" @change="floor='';area=''"><option value="">{{ t('admin.AnalyticsPage.message11') }}</option><option v-for="l in filters.libraries" :key="l.id" :value="l.id">{{ l.name }}</option></select></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label9') }}<select v-model="floor" class="border rounded p-2" @change="area=''"><option value="">{{ t('admin.AnalyticsPage.option') }}</option><option v-for="f in floors" :key="f" :value="String(f)">{{ f }}</option></select></label>
      <label class="flex flex-col text-sm gap-1">{{ t('admin.AnalyticsPage.label10') }}<select v-model="area" class="border rounded p-2"><option value="">{{ t('admin.AnalyticsPage.option3') }}</option><option v-for="a in areas" :key="a" :value="a">{{ t('admin.AnalyticsPage.' + a) }}</option></select></label>
      <button class="bg-primary-800 text-white rounded px-4 py-2 disabled:opacity-50" :disabled="loading">{{ loading ? t('admin.AnalyticsPage.text4') : t('admin.AnalyticsPage.text5') }}</button>
    </form>
    <p v-if="error" role="alert" class="bg-amber-50 p-3 rounded">{{ error }} <span v-if="data">{{ t('admin.online.stale') }}</span> <button :disabled="loading" class="underline" @click="load(false)">{{ t('admin.online.retry') }}</button></p>
    <template v-if="data">
      <div class="text-sm text-surface-500 flex flex-wrap gap-4"><span>{{ applied }}</span><span>{{ t('admin.online.cutoff') }} {{ time(data.metadata.asOf) }}</span><span>{{ t('admin.online.queried') }} {{ time(data.metadata.queriedAt) }}</span></div>
      <p v-if="data.period.periodStatus === 'IN_PROGRESS'" role="status" class="bg-amber-50 p-3">{{ t('admin.online.inProgress') }}</p>
      <p v-if="data.period.dataStatus === 'EMPTY'" class="text-sm">{{ t('admin.online.empty') }}</p>
      <p v-if="data.period.quality.status === 'WARN'" role="status" class="text-amber-800">{{ t('admin.online.quality') }} <span v-for="issue in data.period.quality.issues" :key="issue.code">{{ issue.code }} × {{ issue.count }} </span></p>
      <section class="grid grid-cols-2 lg:grid-cols-4 gap-3">
        <article v-for="m in choices" :key="m.key" class="bg-primary-900 text-white rounded-xl p-4 min-w-0"><h2 class="text-sm">{{ m.label }}</h2><p class="text-2xl my-3 break-words">{{ fmt(data.period.summary[m.key], m.rate) }}{{ m.rate && data.period.summary[m.key] != null ? '%' : '' }}</p><p v-if="m.rate" class="text-xs">{{ t('admin.online.population') }} {{ m.key === 'rootCancellationRate' ? `${fmt(data.period.summary.rootCancellationNumerator)}/${fmt(data.period.summary.rootCancellationDenominator)}` : m.key === 'waitlistConversionRate' ? `${data.period.summary.waitlistNumerator}/${data.period.summary.waitlistDenominator}` : `${m.key === 'checkinRate' ? data.period.summary.checkinNumerator : data.period.summary.noShowNumerator}/${m.key === 'checkinRate' ? data.period.summary.checkinDenominator : data.period.summary.noShowDenominator}` }}</p></article>
      </section>
      <p class="text-xs text-surface-500">{{ t('admin.online.distinctUsers') }}</p>
      <WaitlistProcessCard v-if="process" :data="process" />
      <p class="text-xs text-surface-500">{{ t('admin.online.pending') }} {{ data.period.summary.activeRootCount }} / {{ data.period.summary.pendingWaitlistCount }} · {{ t('admin.online.recorded') }}</p>
      <section class="border bg-white rounded-xl p-4 overflow-hidden">
        <label class="text-sm">{{ t('admin.AnalyticsPage.h2') }} <select v-model="selected" class="border rounded p-2 ml-2"><option v-for="m in choices" :key="m.key" :value="m.key">{{ m.label }}</option></select></label>
        <svg viewBox="0 0 1000 220" class="w-full max-h-64 mt-4" role="img" :aria-label="current.label"><line x1="40" y1="180" x2="980" y2="180" stroke="#cbd5e1"/><template v-for="(day,i) in data.period.daily" :key="day.businessDate"><rect v-if="day.metrics[selected] != null" :x="40+i*940/data.period.daily.length" :y="180-(day.metrics[selected] || 0)/max*150" :width="Math.max(1,900/data.period.daily.length)" :height="(day.metrics[selected] || 0)/max*150" fill="#176979"><title>{{ day.businessDate }} {{ fmt(day.metrics[selected], current.rate) }}</title></rect></template></svg>
        <details><summary class="text-sm cursor-pointer">{{ t('admin.AnalyticsPage.summary') }}</summary><div class="max-h-96 overflow-auto"><table class="w-full text-sm"><tbody><tr v-for="d in data.period.daily" :key="d.businessDate"><td class="p-2">{{ d.businessDate }}</td><td>{{ fmt(d.metrics[selected], current.rate) }}</td></tr></tbody></table></div></details>
      </section>
      <section class="border rounded-xl p-4 bg-white"><h2>{{ t('admin.AnalyticsPage.h22') }}</h2><p class="text-xs text-surface-500 mt-1">{{ t('admin.AnalyticsPage.p11') }}</p><button v-if="!hoursLoaded" :disabled="loading" class="mt-3 underline" @click="load(true)">{{ t('admin.online.loadHours') }}</button><div v-else class="overflow-auto max-h-96 mt-3"><div class="grid gap-1 min-w-[760px]" style="grid-template-columns:100px repeat(24,minmax(22px,1fr))"><span/><span v-for="h in 24" :key="h" class="text-xs text-center">{{ h-1 }}</span><template v-for="d in data.period.daily" :key="d.businessDate"><span class="text-xs">{{ d.businessDate }}</span><div v-for="h in hoursByDay.get(d.businessDate) || []" :key="h.hour" class="h-6 rounded" :style="{ background: h.usageSeconds ? '#176979' : '#f1f5f9', opacity: h.usageSeconds ? .3 + .7*h.usageSeconds/maxHeat : 1 }" :title="`${d.businessDate} ${h.hour}:00 ${fmt(h.usageSeconds/60)}`"/></template></div></div></section>
    </template>
  </main>
</template>
