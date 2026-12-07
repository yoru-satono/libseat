<script setup lang="ts">
import { displayLabel } from '@/i18n/display'
import { appLocale } from '@/i18n'
import { formatList, t } from '@/i18n'
import { computed } from 'vue'
import type { AnalyticsResult, AnalyticsPayload, AnalyticsPeriod, AnalyticsMetric } from '@/api/admin/ai'
const props = defineProps<{ result: AnalyticsResult }>()
const data = computed(() => props.result.type === 'getAnalyticsFilters' ? null : props.result.data as AnalyticsPayload)
const libraries = computed(() => 'items' in props.result.data ? props.result.data.items : [])
const choices = computed(() => ({
  ROOT_RESERVATIONS: { label: t('ai.AiAnalyticsCard.label'), key: 'rootReservationCount', unit: t('ai.AiAnalyticsCard.unit'), rate: false },
  CHECKIN_RATE: { label: t('ai.AiAnalyticsCard.label2'), key: 'checkinRate', unit: '%', rate: true },
  NO_SHOW_RATE: { label: t('ai.AiAnalyticsCard.label3'), key: 'noShowRate', unit: '%', rate: true },
  USAGE_MINUTES: { label: t('ai.AiAnalyticsCard.label4'), key: 'usageMinutes', unit: t('ai.AiAnalyticsCard.unit2'), rate: false },
  WAITLIST_CONVERSION_RATE: { label: t('ai.AiAnalyticsCard.label5'), key: 'waitlistConversionRate', unit: '%', rate: true },
} as const))
const choice = computed(() => units(data.value?.metric || 'ROOT_RESERVATIONS'))
const periods = computed(() => data.value ? [data.value.current, data.value.previous].filter((p): p is AnalyticsPeriod => !!p) : [])
const max = computed(() => Math.max(1, ...(data.value?.current.daily || []).map(p => p.value || 0)))
const fmt = (n: number | null | undefined, rate = false) => n == null ? '—' : (n * (rate ? 100 : 1)).toLocaleString(appLocale.value, { maximumFractionDigits: 2 })
function denominator(period: AnalyticsPeriod) {
  const m = period.summary
  if (!m) return t('ai.AiAnalyticsCard.message')
  switch (data.value?.metric) {
    case 'CHECKIN_RATE': return t('ai.AiAnalyticsCard.message2', { value1: m.checkinNumerator, value2: m.checkinDenominator })
    case 'NO_SHOW_RATE': return t('ai.AiAnalyticsCard.message2', { value1: m.noShowNumerator, value2: m.noShowDenominator })
    case 'WAITLIST_CONVERSION_RATE': return t('ai.AiAnalyticsCard.message3', { value1: m.waitlistNumerator, value2: m.waitlistDenominator })
    case 'USAGE_MINUTES': return t('ai.AiAnalyticsCard.message4', { value1: m.usageSeconds })
    default: return t('ai.AiAnalyticsCard.message5', { value1: m.cancelledRootCount })
  }
}
const signed = (n: number | null | undefined, rate = false) => n == null ? '—' : `${n > 0 ? '+' : ''}${fmt(n, rate)}`
const units = (metric: AnalyticsMetric) => choices.value[metric as keyof typeof choices.value] || choices.value.ROOT_RESERVATIONS
const areaNames = computed<Record<string, string>>(() => ({ QUIET: t('ai.AiAnalyticsCard.QUIET'), DISCUSSION: t('ai.AiAnalyticsCard.DISCUSSION'), COMPUTER: t('ai.AiAnalyticsCard.COMPUTER') }))
</script>
<template>
  <section class="border border-surface-200 rounded-xl bg-white overflow-hidden" :aria-label="t('ai.AiAnalyticsCard.arialabel')">
    <header class="px-4 py-3 bg-surface-50 border-b border-surface-100 flex justify-between flex-wrap gap-2 text-xs text-surface-500"><h3 class="font-semibold text-surface-800">{{ result.type === 'getAnalyticsFilters' ? t('ai.AiAnalyticsCard.text') : data?.kind === 'PUBLICATION' ? t('ai.AiAnalyticsCard.text2') : data?.kind === 'COMPARISON' ? t('ai.AiAnalyticsCard.text3') : t('ai.AiAnalyticsCard.text4') }}</h3><span>{{ t('ai.AiAnalyticsCard.span') }} {{ new Date(result.queriedAt).toLocaleString(appLocale, { timeZone: 'Asia/Shanghai' }) }}</span></header>
    <div class="p-4 space-y-4">
      <template v-if="result.type === 'getAnalyticsFilters'"><p v-for="l in libraries" :key="l.id" class="text-sm">{{ l.name }}</p><p v-if="!libraries.length" class="text-sm text-surface-500">{{ t('ai.AiAnalyticsCard.p') }}</p></template>
      <template v-else-if="data">
        <p v-if="data.filter" class="text-xs text-surface-500 break-words">{{ data.filter.libraryId ? data.filter.libraryName || t('ai.AiAnalyticsCard.text5') : t('ai.AiAnalyticsCard.text6') }}{{ data.filter.floor != null ? t('ai.AiAnalyticsCard.text7', { value1: data.filter.floor }) : '' }}{{ data.filter.area ? ` · ${areaNames[data.filter.area] || data.filter.area}` : '' }}</p>
        <div class="grid gap-4" :class="data.previous ? 'sm:grid-cols-2' : ''">
          <article v-for="(period, index) in periods" :key="index" class="min-w-0 border-l-2 pl-3" :class="index ? 'border-surface-300' : 'border-primary-500'">
            <p class="text-xs text-surface-500">{{ index ? t('ai.AiAnalyticsCard.text8') : t('ai.AiAnalyticsCard.text9') }} · {{ period.dateFrom }} — {{ period.dateTo }}</p>
            <template v-if="data.kind !== 'PUBLICATION'"><p class="text-xs mt-3 text-surface-500">{{ choice.label }}</p><p class="text-3xl font-semibold tabular-nums text-surface-900 mt-1 break-words">{{ fmt(period.summary?.[choice.key], choice.rate) }}<span v-if="period.summary?.[choice.key] != null" class="text-xs font-normal ml-1">{{ choice.unit }}</span></p><p class="text-xs text-surface-500 mt-2">{{ denominator(period) }}</p><p v-if="period.summary && period.summary[choice.key] == null" class="text-xs mt-1 text-warning-700">{{ t('ai.AiAnalyticsCard.p2') }}</p></template>
            <p class="text-xs mt-3" :class="period.coverage === 'COMPLETE' ? 'text-success-700' : 'text-warning-700'">{{ period.coverage === 'COMPLETE' ? t('ai.AiAnalyticsCard.text10') : period.coverage === 'PARTIAL' ? t('ai.AiAnalyticsCard.text11') : t('ai.AiAnalyticsCard.text12') }} {{ t('ai.AiAnalyticsCard.p3') }} {{ period.publishedDays }} {{ t('ai.AiAnalyticsCard.p4') }}{{ period.quality === 'WARN' ? t('ai.AiAnalyticsCard.text13') : '' }}</p>
            <p v-if="period.missingDates.length" class="mt-2 text-xs text-warning-700 break-words">{{ t('ai.AiAnalyticsCard.p5') }}{{ formatList(period.missingDates) }}{{ t('ai.AiAnalyticsCard.p6') }}</p>
            <p v-if="period.asOfFrom" class="text-xs mt-2 text-surface-400 break-words">{{ t('ai.AiAnalyticsCard.p7') }}{{ period.asOfFrom }}{{ period.asOfTo !== period.asOfFrom ? t('ai.AiAnalyticsCard.text14', { value1: period.asOfTo }) : '' }}</p>
          </article>
        </div>
        <p v-if="data.comparisonReason" class="text-xs text-warning-700 bg-warning-50 rounded-lg px-3 py-2">{{ data.comparable === false ? displayLabel('reason', 'INCOMPLETE_PUBLICATION') : data.comparisonReason }}</p>
        <div v-if="data.change" class="flex flex-wrap gap-x-6 gap-y-2 text-sm border-t border-surface-100 pt-3"><p>{{ t('ai.AiAnalyticsCard.p8') }} <strong>{{ signed(choice.rate ? data.change.percentagePoints : data.change.delta) }}</strong> {{ choice.rate ? t('ai.AiAnalyticsCard.text15') : choice.unit }}</p><p>{{ t('ai.AiAnalyticsCard.p9') }} <strong>{{ signed(data.change.relativeChange, true) }}</strong> %</p><p v-if="data.change.reason" :data-reason="data.change.reasonCode" class="text-xs text-surface-500 w-full">{{ displayLabel('reason', data.change.reasonCode, data.change.reason) }}</p></div>
        <div v-if="data.ranking?.length" class="overflow-x-auto"><table class="w-full text-sm min-w-[28rem]"><caption class="text-left text-xs text-surface-500 pb-2">{{ choice.label }} · {{ data.direction === 'ASC' ? t('ai.AiAnalyticsCard.text16') : t('ai.AiAnalyticsCard.text17') }}{{ t('ai.AiAnalyticsCard.caption') }} {{ data.excludedLibraries }} {{ t('ai.AiAnalyticsCard.caption2') }}</caption><thead class="text-xs text-surface-500 text-left border-b border-surface-200"><tr><th class="py-2">{{ t('ai.AiAnalyticsCard.th') }}</th><th>{{ t('ai.AiAnalyticsCard.th2') }}</th><th>{{ t('ai.AiAnalyticsCard.text9') }}</th><th>{{ t('ai.AiAnalyticsCard.th3') }}</th><th v-if="data.previous">{{ t('ai.AiAnalyticsCard.p8') }}</th></tr></thead><tbody><tr v-for="row in data.ranking" :key="row.libraryId" class="border-b border-surface-100"><td class="py-3 tabular-nums">{{ row.rank }}</td><td class="pr-3">{{ row.libraryName }}</td><td class="pr-3 tabular-nums">{{ fmt(row.value, choice.rate) }} {{ choice.unit }}</td><td class="text-xs text-surface-500">{{ row.denominator == null ? '—' : `${row.numerator} / ${row.denominator}` }}</td><td v-if="data.previous" class="tabular-nums">{{ signed(choice.rate ? row.change?.percentagePoints : row.change?.delta) }} {{ choice.rate ? t('ai.AiAnalyticsCard.text18') : choice.unit }}</td></tr></tbody></table></div>
        <p v-else-if="data.groupBy === 'LIBRARY' && data.comparable" class="text-xs text-surface-500">{{ t('ai.AiAnalyticsCard.p10') }}</p>
        <figure v-if="data.current.daily?.length" class="border-t border-surface-100 pt-3"><figcaption class="text-xs text-surface-500 mb-2">{{ t('ai.AiAnalyticsCard.figcaption') }} {{ choice.label }} · {{ choice.unit }} {{ t('ai.AiAnalyticsCard.figcaption2') }}</figcaption><svg viewBox="0 0 800 110" preserveAspectRatio="none" role="img" :aria-label="choice.label + t('ai.AiAnalyticsCard.bind')" class="w-full h-28"><line x1="8" y1="100" x2="792" y2="100" stroke="currentColor" class="text-surface-200"/><template v-for="(point, i) in data.current.daily" :key="point.businessDate"><rect v-if="point.value != null" :x="8 + i * 784 / data.current.daily.length" :y="100 - point.value / max * 85" :width="Math.max(0.5, 784 / data.current.daily.length - 2)" :height="Math.max(1, point.value / max * 85)" rx="1" class="fill-primary-500"><title>{{ point.businessDate }}：{{ fmt(point.value, choice.rate) }} {{ choice.unit }}</title></rect><text v-else :x="8 + i * 784 / data.current.daily.length" y="94" class="fill-surface-400" font-size="10">—</text></template></svg><div class="flex justify-between text-xs text-surface-500 mt-1"><span>{{ data.current.dateFrom }}</span><span>{{ data.current.dateTo }}</span></div></figure>
        <details v-if="data.current.summary && !data.previous" class="text-xs"><summary class="cursor-pointer text-primary-700">{{ t('ai.AiAnalyticsCard.summary') }}</summary><dl class="grid grid-cols-2 gap-2 mt-3"><template v-for="(m, key) in choices" :key="key"><dt class="text-surface-500">{{ units(key).label }}</dt><dd class="tabular-nums text-right">{{ fmt(data.current.summary[m.key], m.rate) }} {{ m.unit }}</dd></template></dl></details>
        <details class="text-xs"><summary class="cursor-pointer text-primary-700">{{ t('ai.AiAnalyticsCard.summary2') }}</summary><div v-for="(period, i) in periods" :key="i" class="mt-3 space-y-2"><p class="font-semibold">{{ i ? t('ai.AiAnalyticsCard.text8') : t('ai.AiAnalyticsCard.text9') }}</p><p v-if="!period.partitions.length" class="text-surface-500">{{ t('ai.AiAnalyticsCard.p11') }}</p><p v-for="p in period.partitions" :key="p.businessDate" class="text-surface-500 break-all leading-5">{{ p.businessDate }} · {{ displayLabel('quality', p.quality) }}<br>{{ t('ai.AiAnalyticsCard.p12') }} {{ p.asOf }}<br>{{ t('ai.AiAnalyticsCard.p13') }} {{ p.modelRunId }} {{ t('ai.AiAnalyticsCard.p14') }} {{ p.inputRunId }}<br>{{ t('ai.AiAnalyticsCard.p15') }} {{ p.generatedAt }}</p></div></details>
        <p class="text-[11px] text-surface-400">{{ t('ai.AiAnalyticsCard.p16') }}</p>
      </template>
    </div>
  </section>
</template>
