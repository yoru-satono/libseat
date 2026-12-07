<script setup lang="ts">
import { appLocale, t } from '@/i18n'
import type { TrendResult } from '@/api/admin/online'
import { metricEnums, metricKeys } from '@/utils/analyticsView'
const props=defineProps<{data:TrendResult}>()
const fmt=(value:number|null|undefined)=>value==null?'—':value.toLocaleString(appLocale.value,{maximumFractionDigits:8})
const metricValue=(value:number|null|undefined)=>value==null?'—':props.data.metric.endsWith('RATE')?fmt(value*100)+'%':fmt(value)
const metricLabel=()=>t(['admin.AnalyticsPage.label','admin.AnalyticsPage.label2','admin.AnalyticsPage.label3','admin.AnalyticsPage.label4','admin.AnalyticsPage.label5','admin.online.checkedInUsers','admin.online.usagePerUser','admin.online.cancellationRate'][metricEnums.indexOf(props.data.metric)]!)
const key=()=>metricKeys[metricEnums.indexOf(props.data.metric)]!
</script>
<template>
  <section class="border rounded-xl bg-white p-4 space-y-3 min-w-0" :aria-label="t('admin.trend.title')">
    <h3 class="font-semibold">{{ t('admin.trend.title') }} · {{ metricLabel() }}</h3>
    <p class="text-sm break-words">{{ data.period.dateFrom }} — {{ data.period.dateTo }} · {{ data.filter.libraryName || t('admin.AnalyticsPage.message11') }} · {{ data.filter.floor ?? '—' }} · {{ data.filter.area ? t('admin.AnalyticsPage.'+data.filter.area) : '—' }} · {{ t('admin.online.cutoff') }} {{ data.metadata.asOf }}</p>
    <p>{{ t('admin.trend.samples') }} {{ data.validSampleCount }} · {{ data.trendVersion }}</p>
    <p v-if="data.period.periodStatus === 'IN_PROGRESS'">{{ t('admin.online.inProgress') }}</p>
    <p v-if="data.excludedDates.length" class="text-sm">{{ data.excludedDates.join(', ') }}</p>
    <p v-for="reason in data.reasonCodes" :key="reason" role="status">{{ t('admin.trend.'+reason) }}</p>
    <p v-if="data.period.quality.status==='WARN'" class="text-amber-800">{{ t('admin.online.quality') }}</p>
    <article v-for="fact in data.facts" :key="fact.id" class="border-t py-3 text-sm space-y-2">
      <p class="break-words">[{{ fact.id }}] {{ fact.text }}</p>
      <details><summary>{{ t('admin.AnalyticsPage.summary') }}</summary><ul><li v-for="sample in fact.samples" :key="sample.date">{{ sample.date }} · {{ metricValue(sample.value) }} <span v-if="sample.denominator!=null">(<template v-if="sample.numerator!=null">{{ fmt(sample.numerator) }} / </template>{{ sample.denominator }})</span> <span v-if="sample.smallSample">{{ t('admin.online.smallSample') }}</span></li><li v-for="span in fact.spans" :key="span.start.date+'-'+span.end.date">{{ span.start.date }} — {{ span.end.date }} · {{ metricValue(span.start.value) }} → {{ metricValue(span.end.value) }} · {{ t('admin.online.change') }} {{ fmt(span.percentagePoints ?? span.delta) }}{{ span.percentagePoints==null?'':t('admin.online.points') }} · {{ t('admin.online.relative') }} {{ span.relativeChange==null?'—':fmt(span.relativeChange*100)+'%' }} <span v-if="span.start.smallSample || span.end.smallSample">{{ t('admin.online.smallSample') }}</span></li></ul></details>
    </article>
    <details><summary>{{ t('admin.AnalyticsPage.h2') }}</summary><div class="overflow-auto max-h-80"><table class="w-full text-sm"><tbody><tr v-for="day in data.period.daily" :key="day.businessDate"><td>{{ day.businessDate }}</td><td>{{ metricValue(day.metrics[key()]) }}</td><td>{{ t(day.periodStatus==='IN_PROGRESS'?'admin.online.inProgress':'admin.online.complete') }}</td></tr></tbody></table></div></details>
    <p class="text-xs text-surface-500">{{ t('admin.trend.note') }}</p>
  </section>
</template>
