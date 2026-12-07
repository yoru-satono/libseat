<script setup lang="ts">
import WaitlistProcessCard from '../analytics/WaitlistProcessCard.vue'
import { displayLabel } from '@/i18n/display'
import { computed } from 'vue'
import { formatList, t } from '@/i18n'
import type { OnlinePeriod } from '@/api/admin/online'
import type { AnalyticsPeriod } from '@/api/admin/ai'
import type { AiReport, ReportPoint } from '@/api/admin/reports'
const props = defineProps<{ report: AiReport }>()
const supported = computed(() => ['weekly-v1', 'weekly-online-v1', 'weekly-online-v2'].includes(props.report.templateVersion))
const legacyPeriods = computed(() => props.report.document ? [props.report.document.evidence.current, props.report.document.evidence.previous].filter((p): p is AnalyticsPeriod => !('periodStatus' in p)) : [])
const quality = (p: AnalyticsPeriod | OnlinePeriod) => typeof p.quality === 'object' && p.quality ? p.quality.status : p.quality

const areas = computed<Record<string, string>>(() => ({ QUIET: t('ai.AiReportDocument.QUIET'), DISCUSSION: t('ai.AiReportDocument.DISCUSSION'), COMPUTER: t('ai.AiReportDocument.COMPUTER') }))
function maxValue(series: ReportPoint[][]) { return Math.max(1, ...series.flat().map(p => p.value ?? 0)) }
function segments(points: ReportPoint[], max: number) {
  const lines: string[] = []; let line: string[] = []
  for (let i = 0; i < points.length; i++) {
    const value = points[i]!.value
    if (value == null) { if (line.length) lines.push(line.join(' ')); line = [] }
    else line.push(`${36 + i * 72},${150 - value / max * 120}`)
  }
  if (line.length) lines.push(line.join(' '))
  return lines
}
</script>
<template>
  <article v-if="report.document && supported" class="report-paper" :aria-label="t('ai.AiReportDocument.arialabel')">
    <header class="report-masthead">
      <p class="text-xs tracking-widest text-primary-600 font-semibold">LIBSEAT / {{ t('common.display.weekly') }}</p>
      <h2 class="font-display text-2xl sm:text-3xl font-semibold mt-3">{{ t('ai.AiReportDocument.h2') }}</h2>
      <p class="mt-3 text-surface-600">{{ report.document.evidence.current.dateFrom }} — {{ report.document.evidence.current.dateTo }}</p>
      <p class="text-sm mt-2 text-surface-500">{{ report.document.evidence.filter.libraryName || t('admin.AnalyticsPage.message11') }}<template v-if="report.document.evidence.filter.floor != null"> · {{ report.document.evidence.filter.floor }}{{ t('ai.AiReportDocument.template') }}</template><template v-if="report.document.evidence.filter.area"> · {{ areas[report.document.evidence.filter.area] }}</template></p>
    </header>
    <section><h3><span>01</span>{{ t('ai.AiReportDocument.h3') }}</h3>
      <div v-if="!report.document.evidence.comparable" class="coverage-warning" role="status">{{ t('ai.AiReportDocument.div') }}</div>
      <div class="grid sm:grid-cols-2 gap-4 my-4">
        <div v-for="(period, i) in [report.document.evidence.current, report.document.evidence.previous]" :key="i" class="coverage-box">
          <p class="font-semibold">{{ i === 0 ? t('ai.AiReportDocument.text') : t('ai.AiReportDocument.text2') }} <span v-if="'publishedDays' in period" class="float-right font-mono">{{ period.publishedDays }} {{ t('ai.AiReportDocument.span') }}</span><span v-else class="float-right text-xs">{{ t('admin.online.complete') }}</span></p>
          <p class="text-xs text-surface-500 mt-2">{{ period.dateFrom }} — {{ period.dateTo }}</p>
          <p class="text-xs text-surface-600 mt-2">{{ t('ai.AiReportDocument.p') }}{{ displayLabel('quality', quality(period), t('ai.AiReportDocument.text3')) }}</p>
          <p v-if="'missingDates' in period && period.missingDates.length" class="text-xs mt-2 leading-5 text-amber-800">{{ t('ai.AiReportDocument.p2') }}{{ formatList(period.missingDates) }}</p>
        </div>
      </div>
      <p v-for="line in report.summary" :key="line" class="report-line">{{ line }}</p>
    </section>
    <section><h3><span>02</span>{{ t('ai.AiReportDocument.h32') }}</h3>
      <div class="overflow-x-auto"><table class="report-table"><thead><tr><th>{{ t('ai.AiReportDocument.th') }}</th><th>{{ t('ai.AiReportDocument.text') }}</th><th>{{ t('ai.AiReportDocument.text2') }}</th></tr></thead><tbody>
        <tr v-for="row in report.document.metrics" :key="row.metric"><th>{{ row.label }}</th><td><strong>{{ row.current }}</strong><small v-if="row.numeratorDenominator">{{ t('ai.AiReportDocument.small') }} {{ row.numeratorDenominator }}</small></td><td>{{ row.previous }}<small v-if="row.previousNumeratorDenominator">{{ t('ai.AiReportDocument.small') }} {{ row.previousNumeratorDenominator }}</small></td></tr>
      </tbody></table></div>
    </section>
    <section><h3><span>03</span>{{ t('ai.AiReportDocument.h33') }}</h3>
      <dl class="divide-y divide-surface-100"><div v-for="row in report.document.metrics" :key="row.metric" class="py-3 flex flex-wrap gap-x-5 gap-y-1 justify-between text-sm"><dt class="text-surface-500">{{ row.label }}</dt><dd class="font-medium">{{ row.change }}</dd></div></dl>
      <div class="grid xl:grid-cols-2 gap-5 mt-6">
        <figure v-for="trend in report.document.trends" :key="trend.title" class="min-w-0">
          <figcaption class="text-sm font-semibold">{{ trend.title }} <span class="font-normal text-surface-500">/ {{ trend.unit }}</span></figcaption>
          <svg viewBox="0 0 490 184" class="w-full mt-3" role="img" :aria-label="trend.title + t('ai.AiReportDocument.bind')">
            <g v-for="i in [0, 1, 2]" :key="i"><line x1="36" x2="468" :y1="150-i*60" :y2="150-i*60" stroke="#e2e8ea"/><text x="2" :y="154-i*60" font-size="10" fill="#64748b">{{ (maxValue([trend.current, trend.previous])*i/2).toFixed(1) }}</text></g>
            <polyline v-for="(line, i) in segments(trend.previous, maxValue([trend.current, trend.previous]))" :key="'p'+i" :points="line" fill="none" stroke="#89959d" stroke-dasharray="5 4" stroke-width="2"/>
            <polyline v-for="(line, i) in segments(trend.current, maxValue([trend.current, trend.previous]))" :key="'c'+i" :points="line" fill="none" stroke="#106c7d" stroke-width="2.5"/>
            <text v-for="(day,i) in [t('ai.AiReportDocument.for'),t('ai.AiReportDocument.for2'),t('ai.AiReportDocument.for3'),t('ai.AiReportDocument.for4'),t('ai.AiReportDocument.for5'),t('ai.AiReportDocument.for6'),t('ai.AiReportDocument.for7')]" :key="day" :x="29+i*72" y="175" font-size="10" fill="#64748b">{{ t('ai.AiReportDocument.text4') }}{{ day }}</text>
          </svg><p class="text-xs text-surface-500">{{ t('ai.AiReportDocument.p3') }}</p>
          <details class="mt-2 text-xs text-surface-500"><summary class="cursor-pointer">{{ t('ai.AiReportDocument.summary') }}</summary><ul class="mt-2 grid grid-cols-2 gap-1"><li v-for="(point,i) in trend.current" :key="point.date">{{ point.date }}：{{ point.value == null ? t('ai.AiReportDocument.text5') : point.value.toFixed(2) }} {{ t('ai.AiReportDocument.li') }} {{ trend.previous[i]?.value == null ? t('ai.AiReportDocument.text5') : trend.previous[i]!.value!.toFixed(2) }}</li></ul></details>
        </figure>
      </div>
    </section>
    <section><h3><span>04</span>{{ t('ai.AiReportDocument.h34') }}</h3><p v-if="!report.highlights.length" class="report-line">{{ report.document.evidence.comparable ? t('ai.AiReportDocument.text6') : t('ai.AiReportDocument.text7') }}</p><p v-for="line in report.highlights" :key="line" class="report-line">{{ line }}</p></section>
    <section v-if="report.templateVersion === 'weekly-online-v2'"><h3>{{ t('admin.trend.title') }}</h3><p v-for="fact in report.document.facts.filter(f=>f.id.startsWith('T_') || f.id.startsWith('D_T_'))" :key="fact.id" class="report-line">[{{ fact.id }}] {{ fact.text }}</p></section>
    <section v-if="report.templateVersion === 'weekly-online-v2'" class="space-y-4"><h3>{{ t('admin.online.processTitle') }}</h3><WaitlistProcessCard v-if="report.document.evidence.currentWaitlist" :data="report.document.evidence.currentWaitlist" /><WaitlistProcessCard v-if="report.document.evidence.previousWaitlist" :data="report.document.evidence.previousWaitlist" /></section>
    <section><h3><span>05</span>{{ t('ai.AiReportDocument.h35') }}</h3><p v-for="line in report.suggestions" :key="line" class="report-line">{{ line }}</p></section>
    <section><h3><span>06</span>{{ t('ai.AiReportDocument.h36') }}</h3>
      <p class="text-sm leading-6 text-surface-500">{{ report.templateVersion === 'weekly-online-v2' ? t('admin.trend.reportSource') : t('ai.AiReportDocument.p4') }}</p>
      <dl class="metadata-grid mt-4"><dt>{{ t('ai.AiReportDocument.dt') }}</dt><dd>{{ report.provider }} / {{ report.model }}</dd><dt>{{ t('ai.AiReportDocument.dt2') }}</dt><dd>{{ report.promptVersion }} / {{ report.templateVersion }}</dd><dt>{{ t('ai.AiReportDocument.dt3') }}</dt><dd>{{ report.inputTokens }} / {{ report.outputTokens }}{{ t('ai.AiReportDocument.dd') }}{{ report.usageKnown ? t('ai.AiReportDocument.text8') : t('ai.AiReportDocument.text9') }}）</dd><dt>{{ t('ai.AiReportDocument.dt4') }}</dt><dd>{{ (report.durationMs/1000).toFixed(2) }}s</dd><dt>{{ t('ai.AiReportDocument.dt5') }}</dt><dd>{{ report.id }}</dd></dl>
      <div v-if="report.templateVersion.startsWith('weekly-online-') && report.document.evidence.metadata" class="text-xs mt-4 text-surface-500 break-all">{{ t('admin.online.source') }} · {{ t('admin.online.cutoff') }} {{ report.document.evidence.metadata.asOf }} · {{ t('admin.online.queried') }} {{ report.document.evidence.metadata.queriedAt }}</div>
      <details v-for="(period,i) in legacyPeriods" :key="i" class="mt-5 border-t border-surface-100 pt-4">
        <summary class="text-sm font-medium cursor-pointer">{{ i === 0 ? t('ai.AiReportDocument.text') : t('ai.AiReportDocument.text2') }}{{ t('ai.AiReportDocument.summary2') }}</summary>
        <p class="text-xs text-surface-500 mt-3 break-all">{{ t('ai.AiReportDocument.p5') }}{{ period.asOfFrom || t('ai.AiReportDocument.text5') }} {{ t('ai.AiReportDocument.p6') }} {{ period.asOfTo || t('ai.AiReportDocument.text5') }}{{ t('ai.AiReportDocument.p7') }}</p>
        <ol class="space-y-3 mt-3"><li v-for="partition in period.partitions" :key="partition.businessDate" class="text-xs leading-5 break-all text-surface-500"><strong class="text-surface-700">{{ partition.businessDate }} · {{ displayLabel('quality', partition.quality) }}</strong><br>{{ t('ai.AiReportDocument.li2') }} {{ partition.modelRunId }}<br>{{ t('ai.AiReportDocument.li3') }} {{ partition.inputRunId }}<br>{{ t('ai.AiReportDocument.li4') }} {{ partition.asOf }} {{ t('ai.AiReportDocument.li5') }} {{ partition.generatedAt }}</li></ol>
      </details>
    </section>
  </article>
  <p v-else role="alert">{{ t('admin.online.unavailable') }}</p>
</template>
<style scoped>
@reference "../../assets/main.css";
.report-paper { @apply bg-white border border-surface-200 rounded-xl px-5 py-7 sm:px-10 sm:py-10 shadow-sm text-surface-800 break-words; }
.report-masthead { @apply border-b-2 border-primary-800 pb-7; }
section { @apply mt-8; }
h3 { @apply flex items-center gap-3 text-base font-semibold mb-4; }
h3 span { @apply font-mono text-xs text-primary-500; }
.report-line { @apply text-sm leading-7 mb-3; }
.coverage-box { @apply border border-surface-200 rounded-lg p-4; }
.coverage-warning { @apply bg-amber-50 border-l-2 border-amber-500 text-amber-900 p-3 text-sm leading-6; }
.report-table { @apply w-full text-sm text-left table-fixed; }
.report-table th,.report-table td { @apply border-b border-surface-100 px-2 py-4 align-top; }
.report-table thead { @apply text-xs text-surface-500; }
.report-table tbody th { @apply font-medium; }
.report-table th,.report-table td { @apply w-1/3 break-words; }
.report-table strong { @apply text-primary-800 font-semibold; }
.report-table small { @apply block text-xs text-surface-500 mt-1; }
.metadata-grid { @apply grid grid-cols-[7rem_minmax(0,1fr)] gap-x-3 gap-y-2 text-xs; }
.metadata-grid dt { @apply text-surface-500; }
.metadata-grid dd { @apply break-all; }
</style>
