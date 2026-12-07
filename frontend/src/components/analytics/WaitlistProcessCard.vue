<script setup lang="ts">
import { getCurrentInstance } from 'vue'
import { appLocale, t } from '@/i18n'
import type { WaitlistProcess } from '@/api/admin/online'
defineProps<{ data: WaitlistProcess }>()
const emit=defineEmits<{drill:[cohort:string,extra?:Record<string,string>]}>()
const attrs=getCurrentInstance()?.vnode.props || {}
const fmt = (n: number | null | undefined, rate = false) => n == null ? '—' : (n * (rate ? 100 : 1)).toLocaleString(appLocale.value, { maximumFractionDigits: 2 })
const time = (s: string) => new Date(s).toLocaleString(appLocale.value, { timeZone: 'Asia/Shanghai' })
</script>
<template>
  <section class="border rounded-xl bg-white p-4 space-y-3 min-w-0" :aria-label="t('admin.online.processTitle')">
    <h2 class="font-semibold">{{ t('admin.online.processTitle') }}</h2>
    <p class="text-xs text-surface-500 break-words">{{ data.dateFrom }} — {{ data.dateTo }} · {{ data.filter.libraryName || t('admin.AnalyticsPage.message11') }}<template v-if="data.filter.floor != null"> · {{ data.filter.floor }}</template><template v-if="data.filter.area"> · {{ t('admin.AnalyticsPage.' + data.filter.area) }}</template> · {{ t('admin.online.cutoff') }} {{ time(data.metadata.asOf) }}</p>
    <p v-if="data.periodStatus === 'IN_PROGRESS'" class="text-sm text-amber-800">{{ t('admin.online.inProgress') }}</p>
    <p class="text-sm">{{ t('admin.online.coverage') }} · {{ t('admin.online.collectionStart') }} {{ data.coverage.collectionStartedAt ? time(data.coverage.collectionStartedAt) : '—' }} · {{ t('admin.online.completeProcesses') }} {{ fmt(data.coverage.completeCount) }} / {{ t('admin.online.incompleteProcesses') }} {{ fmt(data.coverage.incompleteCount) }}</p>
    <p v-if="data.coverage.status === 'INSUFFICIENT'" role="status" class="text-sm text-amber-800">{{ t('admin.online.insufficient') }}</p>
    <p v-if="!data.coverage.completeCount" class="text-sm">{{ t('admin.online.noComplete') }}</p>
    <p class="text-xs text-surface-500">{{ t('admin.online.notifiedDefinition') }}</p>
    <dl class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4 text-sm">
      <div><dt>{{ t('admin.online.notifiedConversion') }}</dt><dd class="font-semibold">{{ fmt(data.notifiedConversion.rate, true) }}{{ data.notifiedConversion.rate == null ? '' : '%' }} <small>{{ data.notifiedConversion.numerator }}/{{ data.notifiedConversion.denominator }}</small></dd></div>
      <div><dt>{{ t('admin.online.confirmSource') }} / {{ t('admin.online.matchSource') }}</dt><dd>{{ data.notifiedConversion.sources.waitlistConfirm }} / {{ data.notifiedConversion.sources.reservationMatch }}</dd></div>
      <div><dt>{{ t('admin.online.pendingNotified') }}</dt><dd>{{ data.pendingNotifiedCount }}</dd></div>
      <div><dt>{{ t('admin.online.terminationWait') }}</dt><dd>{{ fmt(data.creationToTermination.averageMinutes) }} · {{ t('admin.online.samples') }} {{ data.creationToTermination.sampleCount }}</dd></div>
      <div><dt>{{ t('admin.online.conversionWait') }}</dt><dd>{{ fmt(data.creationToConversion.averageMinutes) }} · {{ t('admin.online.samples') }} {{ data.creationToConversion.sampleCount }}</dd></div>
    </dl>
    <nav v-if="attrs.onDrill" class="flex flex-wrap gap-3 text-sm"><button v-for="c in ['COMPLETE','INCOMPLETE','TERMINATED','NOTIFIED_TERMINATED','NOTIFIED_CONVERTED','PENDING_NOTIFIED']" :key="c" class="underline" @click="emit('drill',c)">{{ t('admin.explore.'+c) }}</button><button class="underline" @click="emit('drill','NOTIFIED_CONVERTED',{conversionSource:'WAITLIST_CONFIRM'})">{{ t('admin.online.confirmSource') }}</button><button class="underline" @click="emit('drill','NOTIFIED_CONVERTED',{conversionSource:'RESERVATION_MATCH'})">{{ t('admin.online.matchSource') }}</button></nav>
    <details v-if="data.terminalReasons.length" open><summary class="text-sm">{{ t('admin.online.terminalReasons') }}</summary><ul class="flex flex-wrap gap-4 mt-2 text-sm"><li v-for="reason in data.terminalReasons" :key="reason.reason"><button v-if="attrs.onDrill" class="underline" @click="emit('drill','TERMINATED',{reason:reason.reason})">{{ t('admin.online.' + reason.reason) }}: {{ reason.count }}</button><span v-else>{{ t('admin.online.' + reason.reason) }}: {{ reason.count }}</span></li></ul></details>
  </section>
</template>
