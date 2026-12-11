<script setup lang="ts">
import { t } from '@/i18n'
import { computed } from 'vue'
import { MapPinIcon, CalendarIcon, ClockIcon } from '@heroicons/vue/24/outline'
import AppBadge from '@/components/common/AppBadge.vue'
import AppButton from '@/components/common/AppButton.vue'
import type { Reservation } from '@/types/api'

const props = defineProps<{ reservation: Reservation }>()
const emit = defineEmits<{ cancel: [id: string]; checkin: [id: string]; renew: [id: string]; checkout: [id: string] }>()

const canCancel = computed(() => props.reservation.canCancel ?? props.reservation.status === 'ACTIVE')
const canCheckin = computed(() => props.reservation.canCheckin ?? props.reservation.status === 'ACTIVE')
const canRenew = computed(() => props.reservation.canRenew ?? false)
const canCheckout = computed(() => props.reservation.canCheckout ?? ['CHECKED_IN', 'IN_USE'].includes(props.reservation.status))

const AREA_LABEL = computed<Record<string, string>>(() => ({
  QUIET: t('reservations.ReservationCard.QUIET'), DISCUSSION: t('reservations.ReservationCard.DISCUSSION'), COMPUTER: t('reservations.ReservationCard.COMPUTER'),
}))

// 状态左侧颜色条
const statusColor = computed(() => {
  switch (props.reservation.status) {
    case 'ACTIVE': return 'bg-primary-500'
    case 'CHECKED_IN': case 'IN_USE': return 'bg-success-500'
    case 'COMPLETED': return 'bg-surface-400'
    case 'CANCELLED': return 'bg-danger-400'
    case 'NO_SHOW': return 'bg-warning-400'
    default: return 'bg-surface-300'
  }
})
</script>

<template>
  <div class="bg-white rounded-card border border-surface-200 p-4 hover:shadow-card-hover transition-all duration-200 relative overflow-hidden">
    <!-- 左侧状态彩色条 -->
    <div class="absolute left-0 top-3 bottom-3 w-1 rounded-r-full" :class="statusColor" />

    <div class="pl-2">
      <!-- 头部 -->
      <div class="flex items-start justify-between gap-2 mb-3">
        <div>
          <p class="font-semibold text-surface-900">{{ reservation.seatNo }}</p>
          <p class="text-xs text-surface-500">{{ reservation.libraryName }} · {{ t('common.display.floor', { value: reservation.floor }) }} · {{ AREA_LABEL[reservation.area] }}</p>
        </div>
        <AppBadge :status="reservation.status" />
      </div>

      <!-- 日期 + 时间 -->
      <div class="flex flex-wrap gap-3 text-sm text-surface-600 mb-3">
        <span class="inline-flex items-center gap-1.5">
          <CalendarIcon class="w-4 h-4 text-surface-400" />{{ reservation.date }}
        </span>
        <span class="inline-flex items-center gap-1.5">
          <ClockIcon class="w-4 h-4 text-surface-400" />{{ reservation.startTime }} – {{ reservation.endTime }}
        </span>
      </div>

      <!-- 操作按钮 -->
      <div v-if="canCancel || canCheckin || canRenew || canCheckout" class="flex gap-2 pt-3 border-t border-surface-100">
        <AppButton
          v-if="canCheckin"
          variant="primary"
          size="sm"
          class="flex-1"
          @click="emit('checkin', reservation.id)"
        >{{ t('reservations.ReservationCard.AppButton') }}</AppButton>
        <AppButton
          v-if="canRenew"
          variant="accent"
          size="sm"
          class="flex-1"
          @click="emit('renew', reservation.id)"
        >{{ t('reservations.ReservationCard.AppButton2') }}</AppButton>
        <AppButton v-if="canCheckout" variant="secondary" size="sm" class="flex-1" @click="emit('checkout', reservation.id)">{{ t('reservations.ReservationCard.AppButton3') }}</AppButton>
        <AppButton
          v-if="canCancel"
          variant="ghost"
          size="sm"
          class="flex-1 !text-danger-600 hover:!bg-danger-50"
          @click="emit('cancel', reservation.id)"
        >{{ t('reservations.ReservationCard.AppButton4') }}</AppButton>
      </div>
    </div>
  </div>
</template>
