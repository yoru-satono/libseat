<script setup lang="ts">
import { points } from '@/utils/analyticsView'
import { computed } from 'vue'
import { appLocale, t } from '@/i18n'
import { displayLabel } from '@/i18n/display'
import type { OnlineAnalyticsPayload, OnlinePeriod } from '@/api/admin/online'
const props = defineProps<{ data: OnlineAnalyticsPayload }>()
const periods = computed(() => [props.data.current, props.data.previous].filter(p => !!p))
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
const metricIndex = { ROOT_RESERVATIONS: 0, CHECKIN_RATE: 1, NO_SHOW_RATE: 2, USAGE_MINUTES: 3, WAITLIST_CONVERSION_RATE: 4, CHECKED_IN_USERS: 5, USAGE_MINUTES_PER_CHECKED_IN_USER: 6, ROOT_CANCELLATION_RATE: 7 } as const
const choice = computed(() => choices.value[metricIndex[props.data.metric]])
const max = computed(() => Math.max(1, ...periods.value.flatMap(p=>points(p)).map(p => p.metrics[choice.value.key] ?? 0)))
const fmt = (n: number | null | undefined, rate = false) => n == null ? '—' : (n * (rate ? 100 : 1)).toLocaleString(appLocale.value, { maximumFractionDigits: 2 })
function fraction(period: OnlinePeriod, key: string) {
  const m = period.summary
  return key === 'rootCancellationRate' ? `${fmt(m.rootCancellationNumerator)}/${fmt(m.rootCancellationDenominator)}` : key === 'checkinRate' ? `${m.checkinNumerator}/${m.checkinDenominator}` : key === 'noShowRate' ? `${m.noShowNumerator}/${m.noShowDenominator}` : `${m.waitlistNumerator}/${m.waitlistDenominator}`
}
</script>
<template>
  <section class="border rounded-xl p-4 bg-white space-y-3 min-w-0" :aria-label="t('admin.online.title')">
    <h3 class="font-semibold">{{ t('admin.online.source') }}</h3>
    <p class="text-sm">{{ data.filter.libraryName || t('admin.AnalyticsPage.message11') }}<template v-if="data.filter.floor != null"> · {{ data.filter.floor }}</template><template v-if="data.filter.area"> · {{ t('admin.AnalyticsPage.' + data.filter.area) }}</template></p>
    <p class="text-xs text-surface-500 break-words">{{ t('admin.online.cutoff') }} {{ new Date(data.metadata.asOf).toLocaleString(appLocale, { timeZone: 'Asia/Shanghai' }) }}</p>
    <p class="text-xs text-surface-500">{{ t('admin.online.queried') }} {{ new Date(data.metadata.queriedAt).toLocaleString(appLocale, { timeZone: 'Asia/Shanghai' }) }}</p>
    <div v-for="(period,i) in periods" :key="i" class="border-l-2 pl-3 space-y-2">
      <p class="text-sm">{{ period.dateFrom }} — {{ period.dateTo }} · {{ period.periodStatus === 'IN_PROGRESS' ? t('admin.online.inProgress') : t('admin.online.complete') }}</p>
      <p v-if="period.dataStatus === 'EMPTY'" class="text-xs text-surface-500">{{ t('admin.online.empty') }}</p>
      <dl class="grid grid-cols-2 gap-2 text-sm"><div v-for="m in choices" :key="m.key"><dt class="text-surface-500">{{ m.label }}</dt><dd class="font-semibold">{{ fmt(period.summary[m.key], m.rate) }}{{ m.rate && period.summary[m.key] != null ? '%' : '' }}<small v-if="m.rate" class="block font-normal text-surface-500">{{ t('admin.online.population') }} {{ fraction(period, m.key) }}</small></dd></div></dl>
      <p v-if="period.quality.status === 'WARN'" class="text-amber-800 text-sm">{{ t('admin.online.quality') }}</p>
    </div>
    <p v-if="data.previous && !data.comparable" class="text-amber-800 text-sm">{{ t('admin.online.notComparable') }}</p>
    <p v-if="data.change" class="text-sm">{{ t('admin.online.change') }} {{ fmt(data.change.percentagePoints ?? data.change.delta) }}{{ data.change.percentagePoints != null ? t('admin.online.points') : '' }} · {{ t('admin.online.relative') }} {{ fmt(data.change.relativeChange, true) }}{{ data.change.relativeChange == null ? '' : '%' }}</p>
    <p v-if="data.change?.reasonCode" class="text-xs text-surface-500">{{ displayLabel('reason', data.change.reasonCode) }}</p>
    <div v-if="data.groupBy === 'LIBRARY'" class="text-sm overflow-auto">
      <p class="text-xs text-surface-500 mb-2">{{ choice.label }} · {{ data.direction === 'ASC' ? t('ai.AiAnalyticsCard.text16') : t('ai.AiAnalyticsCard.text17') }} · {{ t('ai.AiAnalyticsCard.caption') }} {{ data.excludedLibraries }} {{ t('ai.AiAnalyticsCard.caption2') }}</p>
      <table v-if="data.ranking.length" class="w-full min-w-[28rem] text-left"><thead class="text-xs text-surface-500"><tr><th>{{ t('ai.AiAnalyticsCard.th') }}</th><th>{{ t('ai.AiAnalyticsCard.th2') }}</th><th>{{ t('ai.AiAnalyticsCard.text9') }}</th><th v-if="data.previous">{{ t('ai.AiAnalyticsCard.text8') }}</th><th v-if="data.previous">{{ t('admin.online.change') }}</th></tr></thead><tbody><tr v-for="r in data.ranking" :key="r.libraryId" class="border-t border-surface-100"><td class="py-3">{{ r.rank }}</td><td class="pr-3">{{ r.libraryName }}<small v-if="r.smallSample" class="block text-amber-800">{{ t('admin.online.smallSample') }}</small></td><td>{{ fmt(r.value, choice.rate) }}{{ choice.rate ? '%' : '' }}<small v-if="r.numerator != null && r.denominator != null" class="block text-surface-500">{{ r.numerator }}/{{ r.denominator }}</small><small v-else-if="r.denominator != null" class="block text-surface-500">{{ t('admin.online.samples') }} {{ r.denominator }}</small></td><td v-if="data.previous">{{ fmt(r.previousValue, choice.rate) }}{{ choice.rate && r.previousValue != null ? '%' : '' }}</td><td v-if="data.previous">{{ fmt(choice.rate ? r.change?.percentagePoints : r.change?.delta) }}{{ choice.rate && r.change?.percentagePoints != null ? t('admin.online.points') : '' }}</td></tr></tbody></table>
      <p v-else-if="data.comparable" class="text-xs text-surface-500">{{ t('ai.AiAnalyticsCard.p10') }}</p>
    </div>
    <figure v-for="(period,periodIndex) in periods" :key="periodIndex" class="border-t border-surface-100 pt-3">
      <figcaption class="text-xs text-surface-500">{{ t(periodIndex ? 'ai.AiAnalyticsCard.text8' : 'ai.AiAnalyticsCard.text9') }} · {{ choice.label }}</figcaption>
      <svg viewBox="0 0 800 110" class="w-full h-28" role="img" :aria-label="choice.label + t('ai.AiAnalyticsCard.bind')">
        <line x1="8" y1="100" x2="792" y2="100" stroke="#cbd5e1"/>
        <template v-for="(point,i) in points(period)" :key="point.dateFrom">
          <rect v-if="point.metrics[choice.key] != null" :x="8+i*784/points(period).length" :y="100-point.metrics[choice.key]!/max*85" :width="Math.max(.5,784/points(period).length-2)" :height="Math.max(1,point.metrics[choice.key]!/max*85)" fill="#176979"><title>{{ point.dateFrom }} {{ fmt(point.metrics[choice.key], choice.rate) }}{{ choice.rate ? '%' : '' }}</title></rect>
          <text v-else :x="8+i*784/points(period).length" y="94" font-size="10">—</text>
        </template>
      </svg>
      <div class="flex justify-between text-xs text-surface-500"><span>{{ period.dateFrom }}</span><span>{{ period.dateTo }}</span></div>
    </figure>
    <p class="text-xs text-surface-500">{{ t('admin.online.distinctUsers') }}</p>
    <p class="text-xs text-surface-500">{{ t('admin.online.recorded') }}</p>
  </section>
</template>
