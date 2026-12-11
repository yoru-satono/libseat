<script setup lang="ts">
import { appLocale } from '@/i18n'
import { formatList, t } from '@/i18n'
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import type { AiQueryResult } from '@/api/ai'

const props = defineProps<{ result: AiQueryResult; allowActions?: boolean }>()
defineEmits<{ prepare: [type: 'CREATE' | 'CANCEL', sourceResultId: string, targetId: string] }>()
const titles = computed(() => ({ listLibraries: t('ai.AiQueryCard.listLibraries'), searchAvailableSeats: t('ai.AiQueryCard.searchAvailableSeats'), getEffectiveRules: t('ai.AiQueryCard.getEffectiveRules'), listMyReservations: t('ai.AiQueryCard.listMyReservations'), getMyReservation: t('ai.AiQueryCard.getMyReservation'), listMyWaitlists: t('ai.AiQueryCard.listMyWaitlists') }))
const statuses = computed<Record<string, string>>(() => ({ ACTIVE: t('ai.AiQueryCard.ACTIVE'), CHECKED_IN: t('ai.AiQueryCard.CHECKEDIN'), IN_USE: t('ai.AiQueryCard.INUSE'), COMPLETED: t('ai.AiQueryCard.COMPLETED'), CANCELLED: t('ai.AiQueryCard.CANCELLED'), NO_SHOW: t('ai.AiQueryCard.NOSHOW'), WAITING: t('ai.AiQueryCard.WAITING'), NOTIFIED: t('ai.AiQueryCard.NOTIFIED'), EXPIRED: t('ai.AiQueryCard.EXPIRED'), CONVERTED: t('ai.AiQueryCard.CONVERTED') }))
const areas = computed<Record<string, string>>(() => ({ QUIET: t('ai.AiQueryCard.QUIET'), DISCUSSION: t('ai.AiQueryCard.DISCUSSION'), COMPUTER: t('ai.AiQueryCard.COMPUTER') }))
const reservations = computed(() => props.result.type === 'getMyReservation' ? [props.result.data] : props.result.type === 'listMyReservations' ? props.result.data.items : [])
const time = (value: string | number | boolean | null | undefined) => String(value || '').slice(0, 5)
const queriedAt = computed(() => new Intl.DateTimeFormat(appLocale.value, { timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }).format(new Date(props.result.queriedAt)))
</script>

<template>
  <section class="mt-3 rounded-xl border border-primary-100 bg-white overflow-hidden text-sm" :aria-label="titles[result.type]">
    <div class="px-4 py-3 border-b border-primary-100 bg-primary-50/60 flex flex-wrap items-center justify-between gap-1">
      <h3 class="font-semibold text-primary-800">{{ titles[result.type] }}</h3>
      <span class="text-[11px] text-surface-500">{{ queriedAt }} {{ t('ai.AiQueryCard.span') }}</span>
    </div>
    <div class="px-4 py-3 space-y-3 text-surface-700">
      <template v-if="result.type === 'searchAvailableSeats'">
        <p class="font-medium tabular-nums">{{ result.query.date }} · {{ time(result.query.startTime) }}–{{ time(result.query.endTime) }}</p>
        <ol class="divide-y divide-surface-100">
          <li v-for="(seat, index) in result.data.items" :key="seat.id" class="py-3 first:pt-0 last:pb-0">
            <p class="font-semibold break-words">{{ (result.data.page - 1) * result.data.pageSize + index + 1 }}. {{ seat.libraryName }} · {{ seat.seatNo }}</p>
            <p class="text-xs mt-1 text-surface-500">{{ seat.floor }} {{ t('ai.AiQueryCard.p') }} {{ areas[seat.area] }}{{ seat.hasPower ? t('ai.AiQueryCard.text') : '' }}{{ seat.hasComputer ? t('ai.AiQueryCard.text2') : '' }}{{ seat.hasWindow ? t('ai.AiQueryCard.text3') : '' }}</p>
            <button v-if="allowActions" class="mt-2 text-xs text-primary-700 underline underline-offset-4" @click="$emit('prepare', 'CREATE', result.id, seat.id)">{{ t('ai.AiQueryCard.button') }}</button>
          </li>
        </ol>
        <p class="text-xs text-surface-500">{{ result.data.total ? t('ai.AiQueryCard.text4', { value1: result.data.total, value2: result.data.page, value3: result.data.totalPages }) : t('ai.AiQueryCard.text5') }}{{ t('ai.AiQueryCard.p2') }}</p>
        <RouterLink to="/seats" class="inline-block text-primary-700 underline underline-offset-4">{{ t('ai.AiQueryCard.RouterLink') }}</RouterLink>
      </template>
      <template v-else-if="result.type === 'listLibraries'">
        <p v-for="library in result.data.items" :key="library.id"><span class="font-semibold">{{ library.name }}</span><span class="block text-xs text-surface-500 mt-1">{{ library.address }}</span></p>
        <p class="text-xs text-surface-500">{{ result.data.total ? t('ai.AiQueryCard.text4', { value1: result.data.total, value2: result.data.page, value3: result.data.totalPages }) : t('ai.AiQueryCard.text6') }}</p>
      </template>
      <template v-else-if="result.type === 'getEffectiveRules'">
        <p class="font-semibold">{{ result.data.requestedLibraryName || t('ai.AiQueryCard.text7') }} <span class="font-normal text-xs text-surface-500">· {{ result.data.source === 'LIBRARY' ? t('ai.AiQueryCard.text8') : result.data.requestedLibraryName ? t('ai.AiQueryCard.text9') : t('ai.AiQueryCard.text10') }}</span></p>
        <dl class="grid grid-cols-[5rem_minmax(0,1fr)] gap-x-4 gap-y-2 text-xs">
          <dt>{{ t('ai.AiQueryCard.dt') }}</dt><dd class="text-right tabular-nums">{{ time(result.data.rules.openTimeStart) }}–{{ time(result.data.rules.openTimeEnd) }}</dd>
          <dt>{{ t('ai.AiQueryCard.dt2') }}</dt><dd class="text-right">{{ result.data.rules.advanceDaysMax }} {{ t('ai.AiQueryCard.dd') }}</dd>
          <dt>{{ t('ai.AiQueryCard.dt3') }}</dt><dd class="text-right">{{ result.data.rules.singleMinMinutes }} {{ t('ai.AiQueryCard.dd2') }}{{ result.data.rules.singleMaxHours }} {{ t('ai.AiQueryCard.dd3') }}</dd>
          <dt>{{ t('ai.AiQueryCard.dt4') }}</dt><dd class="text-right">{{ result.data.rules.dailyMaxHours }} {{ t('ai.AiQueryCard.dd3') }}</dd>
          <dt>{{ t('ai.AiQueryCard.dt5') }}</dt><dd class="text-right">{{ t('ai.AiQueryCard.dd4') }} {{ result.data.rules.checkinEarlyMinutes }} {{ t('ai.AiQueryCard.dd5') }} {{ result.data.rules.checkinLateMinutes }} {{ t('ai.AiQueryCard.dd6') }}</dd>
          <dt>{{ t('ai.AiQueryCard.dt6') }}</dt><dd class="text-right">{{ t('ai.AiQueryCard.dd4') }} {{ result.data.cancelBeforeMinutes }} {{ t('ai.AiQueryCard.dd6') }}</dd>
          <dt>{{ t('ai.AiQueryCard.dt7') }}</dt><dd class="text-right">{{ t('ai.AiQueryCard.dd7') }} {{ result.data.renewBeforeMinutes }} {{ t('ai.AiQueryCard.dd8') }}</dd>
          <dt>{{ t('ai.AiQueryCard.dt8') }}</dt><dd class="text-right">{{ t('ai.AiQueryCard.dd9') }} {{ result.data.rules.noShowThreshold }} {{ t('ai.AiQueryCard.dd10') }} {{ result.data.rules.suspendDays }} {{ t('ai.AiQueryCard.dd') }}</dd>
        </dl>
        <p v-if="result.data.rules.updatedAt" class="text-xs text-surface-500 break-words">{{ t('ai.AiQueryCard.p3') }}{{ result.data.rules.updatedAt }}</p>
      </template>
      <template v-else-if="result.type === 'listMyReservations' || result.type === 'getMyReservation'">
        <article v-for="reservation in reservations" :key="reservation.id" class="border-b border-surface-100 pb-3 last:border-0 last:pb-0">
          <p class="font-semibold break-words">{{ reservation.libraryName }} · {{ reservation.seatNo }} <span class="text-xs font-normal text-primary-700">{{ statuses[reservation.status] }}</span></p>
          <p class="text-xs mt-1 tabular-nums">{{ reservation.date }} · {{ time(reservation.startTime) }}–{{ time(reservation.endTime) }}</p>
          <p class="text-xs text-surface-500 mt-1">{{ t('ai.AiQueryCard.p4') }}{{ formatList([reservation.canCancel && t('ai.AiQueryCard.text11'), reservation.canCheckin && t('ai.AiQueryCard.text12'), reservation.canRenew && t('ai.AiQueryCard.text13'), reservation.canCheckout && t('ai.AiQueryCard.text14')].filter((label): label is string => typeof label === 'string')) || t('ai.AiQueryCard.text15') }}</p>
          <RouterLink :to="`/reservations/${encodeURIComponent(reservation.id)}`" class="inline-block mt-2 text-xs text-primary-700 underline underline-offset-4">{{ t('ai.AiQueryCard.RouterLink2') }}</RouterLink>
          <button v-if="allowActions && reservation.canCancel" class="ml-4 mt-2 text-xs text-primary-700 underline underline-offset-4" @click="$emit('prepare', 'CANCEL', result.id, reservation.id)">{{ t('ai.AiQueryCard.button2') }}</button>
        </article>
        <p v-if="result.type === 'listMyReservations'" class="text-xs text-surface-500">{{ result.data.total ? t('ai.AiQueryCard.text16', { value1: result.data.total, value2: result.data.page, value3: result.data.totalPages }) : t('ai.AiQueryCard.text17') }}</p>
      </template>
      <template v-else-if="result.type === 'listMyWaitlists'">
        <article v-for="waitlist in result.data.items" :key="waitlist.id" class="border-b border-surface-100 pb-3 last:border-0 last:pb-0">
          <p class="font-semibold break-words">{{ waitlist.libraryName }} · {{ waitlist.seatNo }} <span class="text-xs font-normal text-primary-700">{{ statuses[waitlist.status] }}</span></p>
          <p class="text-xs mt-1">{{ waitlist.date }} · {{ time(waitlist.startTime) }}–{{ time(waitlist.endTime) }}</p>
          <p v-if="waitlist.offeredStartTime" class="text-xs mt-1">{{ t('ai.AiQueryCard.p5') }}{{ time(waitlist.offeredStartTime) }}–{{ time(waitlist.offeredEndTime) }}</p>
          <p class="text-xs mt-1 text-surface-500 break-words">{{ t('ai.AiQueryCard.p6') }}{{ waitlist.expiresAt }}</p>
        </article>
        <p class="text-xs text-surface-500">{{ result.data.total ? t('ai.AiQueryCard.text16', { value1: result.data.total, value2: result.data.page, value3: result.data.totalPages }) : t('ai.AiQueryCard.text18') }}</p>
        <RouterLink to="/waitlists" class="inline-block text-primary-700 underline underline-offset-4">{{ t('ai.AiQueryCard.RouterLink3') }}</RouterLink>
      </template>
      <p class="text-[11px] text-surface-400">{{ t('ai.AiQueryCard.p7') }}</p>
    </div>
  </section>
</template>
