<script setup lang="ts">
import { computed } from 'vue'
import type { AnalyticsResult, AnalyticsPayload, AnalyticsPeriod, AnalyticsMetric } from '@/api/admin/ai'
const props = defineProps<{ result: AnalyticsResult }>()
const data = computed(() => props.result.type === 'getAnalyticsFilters' ? null : props.result.data as AnalyticsPayload)
const libraries = computed(() => 'items' in props.result.data ? props.result.data.items : [])
const choices = {
  ROOT_RESERVATIONS: { label: '根预约数', key: 'rootReservationCount', unit: '次', rate: false },
  CHECKIN_RATE: { label: '签到率', key: 'checkinRate', unit: '%', rate: true },
  NO_SHOW_RATE: { label: '爽约率', key: 'noShowRate', unit: '%', rate: true },
  USAGE_MINUTES: { label: '记录使用时长', key: 'usageMinutes', unit: '分钟', rate: false },
  WAITLIST_CONVERSION_RATE: { label: '候补转化率', key: 'waitlistConversionRate', unit: '%', rate: true },
} as const
const choice = computed(() => choices[data.value?.metric || 'ROOT_RESERVATIONS'])
const periods = computed(() => data.value ? [data.value.current, data.value.previous].filter((p): p is AnalyticsPeriod => !!p) : [])
const max = computed(() => Math.max(1, ...(data.value?.current.daily || []).map(p => p.value || 0)))
const fmt = (n: number | null | undefined, rate = false) => n == null ? '—' : (n * (rate ? 100 : 1)).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
function denominator(period: AnalyticsPeriod) {
  const m = period.summary
  if (!m) return '未发布'
  switch (data.value?.metric) {
    case 'CHECKIN_RATE': return `${m.checkinNumerator} / ${m.checkinDenominator} 已判定预约`
    case 'NO_SHOW_RATE': return `${m.noShowNumerator} / ${m.noShowDenominator} 已判定预约`
    case 'WAITLIST_CONVERSION_RATE': return `${m.waitlistNumerator} / ${m.waitlistDenominator} 终态候补`
    case 'USAGE_MINUTES': return `${m.usageSeconds} 秒 · 同链合并`
    default: return `含 ${m.cancelledRootCount} 次取消 · 续约不重复计次`
  }
}
const signed = (n: number | null | undefined, rate = false) => n == null ? '—' : `${n > 0 ? '+' : ''}${fmt(n, rate)}`
const units = (metric: AnalyticsMetric) => choices[metric]
const areaNames: Record<string, string> = { QUIET: '安静区', DISCUSSION: '讨论区', COMPUTER: '电脑区' }
</script>
<template>
  <section class="border border-surface-200 rounded-xl bg-white overflow-hidden" aria-label="运营查询结果">
    <header class="px-4 py-3 bg-surface-50 border-b border-surface-100 flex justify-between flex-wrap gap-2 text-xs text-surface-500"><h3 class="font-semibold text-surface-800">{{ result.type === 'getAnalyticsFilters' ? '分析范围' : data?.kind === 'PUBLICATION' ? '发布检查' : data?.kind === 'COMPARISON' ? '周期比较' : '指标查询' }}</h3><span>查询于 {{ new Date(result.queriedAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' }) }}</span></header>
    <div class="p-4 space-y-4">
      <template v-if="result.type === 'getAnalyticsFilters'"><p v-for="l in libraries" :key="l.id" class="text-sm">{{ l.name }}</p><p v-if="!libraries.length" class="text-sm text-surface-500">没有匹配的分析图书馆。</p></template>
      <template v-else-if="data">
        <p v-if="data.filter" class="text-xs text-surface-500 break-words">{{ data.filter.libraryId ? data.filter.libraryName || '指定图书馆' : '全部图书馆' }}{{ data.filter.floor != null ? ` · ${data.filter.floor} 层` : '' }}{{ data.filter.area ? ` · ${areaNames[data.filter.area] || data.filter.area}` : '' }}</p>
        <div class="grid gap-4" :class="data.previous ? 'sm:grid-cols-2' : ''">
          <article v-for="(period, index) in periods" :key="index" class="min-w-0 border-l-2 pl-3" :class="index ? 'border-surface-300' : 'border-primary-500'">
            <p class="text-xs text-surface-500">{{ index ? '前期' : '本期' }} · {{ period.dateFrom }} — {{ period.dateTo }}</p>
            <template v-if="data.kind !== 'PUBLICATION'"><p class="text-xs mt-3 text-surface-500">{{ choice.label }}</p><p class="text-3xl font-semibold tabular-nums text-surface-900 mt-1 break-words">{{ fmt(period.summary?.[choice.key], choice.rate) }}<span v-if="period.summary?.[choice.key] != null" class="text-xs font-normal ml-1">{{ choice.unit }}</span></p><p class="text-xs text-surface-500 mt-2">{{ denominator(period) }}</p><p v-if="period.summary && period.summary[choice.key] == null" class="text-xs mt-1 text-warning-700">暂无可判定数据</p></template>
            <p class="text-xs mt-3" :class="period.coverage === 'COMPLETE' ? 'text-success-700' : 'text-warning-700'">{{ period.coverage === 'COMPLETE' ? '完整发布' : period.coverage === 'PARTIAL' ? '部分发布' : '尚未发布' }} · 已发布 {{ period.publishedDays }} 天{{ period.quality === 'WARN' ? ' · 存在质量告警' : '' }}</p>
            <p v-if="period.missingDates.length" class="mt-2 text-xs text-warning-700 break-words">缺失日期：{{ period.missingDates.join('、') }}。未发布不是零。</p>
            <p v-if="period.asOfFrom" class="text-xs mt-2 text-surface-400 break-words">数据截点：{{ period.asOfFrom }}{{ period.asOfTo !== period.asOfFrom ? ` 至 ${period.asOfTo}` : '' }}</p>
          </article>
        </div>
        <p v-if="data.comparisonReason" class="text-xs text-warning-700 bg-warning-50 rounded-lg px-3 py-2">{{ data.comparisonReason }}</p>
        <div v-if="data.change" class="flex flex-wrap gap-x-6 gap-y-2 text-sm border-t border-surface-100 pt-3"><p>变化 <strong>{{ signed(choice.rate ? data.change.percentagePoints : data.change.delta) }}</strong> {{ choice.rate ? '个百分点' : choice.unit }}</p><p>相对变化 <strong>{{ signed(data.change.relativeChange, true) }}</strong> %</p><p v-if="data.change.reason" class="text-xs text-surface-500 w-full">{{ data.change.reason }}</p></div>
        <div v-if="data.ranking?.length" class="overflow-x-auto"><table class="w-full text-sm min-w-[28rem]"><caption class="text-left text-xs text-surface-500 pb-2">{{ choice.label }} · {{ data.direction === 'ASC' ? '升序' : '降序' }}，最多十馆；空比例排除 {{ data.excludedLibraries }} 馆</caption><thead class="text-xs text-surface-500 text-left border-b border-surface-200"><tr><th class="py-2">名次</th><th>图书馆</th><th>本期</th><th>分子 / 分母</th><th v-if="data.previous">变化</th></tr></thead><tbody><tr v-for="row in data.ranking" :key="row.libraryId" class="border-b border-surface-100"><td class="py-3 tabular-nums">{{ row.rank }}</td><td class="pr-3">{{ row.libraryName }}</td><td class="pr-3 tabular-nums">{{ fmt(row.value, choice.rate) }} {{ choice.unit }}</td><td class="text-xs text-surface-500">{{ row.denominator == null ? '—' : `${row.numerator} / ${row.denominator}` }}</td><td v-if="data.previous" class="tabular-nums">{{ signed(choice.rate ? row.change?.percentagePoints : row.change?.delta) }} {{ choice.rate ? '百分点' : choice.unit }}</td></tr></tbody></table></div>
        <p v-else-if="data.groupBy === 'LIBRARY' && data.comparable" class="text-xs text-surface-500">暂无可参与排名的数据。</p>
        <figure v-if="data.current.daily?.length" class="border-t border-surface-100 pt-3"><figcaption class="text-xs text-surface-500 mb-2">本期每日 {{ choice.label }} · {{ choice.unit }} · 缺失或空分母显示“—”</figcaption><svg viewBox="0 0 800 110" preserveAspectRatio="none" role="img" :aria-label="choice.label + '每日趋势'" class="w-full h-28"><line x1="8" y1="100" x2="792" y2="100" stroke="currentColor" class="text-surface-200"/><template v-for="(point, i) in data.current.daily" :key="point.businessDate"><rect v-if="point.value != null" :x="8 + i * 784 / data.current.daily.length" :y="100 - point.value / max * 85" :width="Math.max(0.5, 784 / data.current.daily.length - 2)" :height="Math.max(1, point.value / max * 85)" rx="1" class="fill-primary-500"><title>{{ point.businessDate }}：{{ fmt(point.value, choice.rate) }} {{ choice.unit }}</title></rect><text v-else :x="8 + i * 784 / data.current.daily.length" y="94" class="fill-surface-400" font-size="10">—</text></template></svg><div class="flex justify-between text-xs text-surface-500 mt-1"><span>{{ data.current.dateFrom }}</span><span>{{ data.current.dateTo }}</span></div></figure>
        <details v-if="data.current.summary && !data.previous" class="text-xs"><summary class="cursor-pointer text-primary-700">查看五项指标</summary><dl class="grid grid-cols-2 gap-2 mt-3"><template v-for="(m, key) in choices" :key="key"><dt class="text-surface-500">{{ units(key).label }}</dt><dd class="tabular-nums text-right">{{ fmt(data.current.summary[m.key], m.rate) }} {{ m.unit }}</dd></template></dl></details>
        <details class="text-xs"><summary class="cursor-pointer text-primary-700">发布证据与批次</summary><div v-for="(period, i) in periods" :key="i" class="mt-3 space-y-2"><p class="font-semibold">{{ i ? '前期' : '本期' }}</p><p v-if="!period.partitions.length" class="text-surface-500">暂无发布记录</p><p v-for="p in period.partitions" :key="p.businessDate" class="text-surface-500 break-all leading-5">{{ p.businessDate }} · {{ p.quality }}<br>截点 {{ p.asOf }}<br>模型批次 {{ p.modelRunId }} · 输入批次 {{ p.inputRunId }}<br>发布于 {{ p.generatedAt }}</p></div></details>
        <p class="text-[11px] text-surface-400">离线发布快照。记录使用时长不代表物理占座；候补转化率不代表通知点击率。</p>
      </template>
    </div>
  </section>
</template>
