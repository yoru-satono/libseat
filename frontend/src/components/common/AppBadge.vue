<script setup lang="ts">
import { t } from '@/i18n'
import { computed } from 'vue'
import type { ReservationStatus, SeatStatus, WaitlistStatus } from '@/types/api'

type UserStatus = 'INACTIVE' | 'ACTIVE' | 'LOCKED' | 'SUSPENDED'
type Status = ReservationStatus | SeatStatus | WaitlistStatus | UserStatus | 'PENDING' | 'APPROVED' | 'REJECTED'

const props = defineProps<{
  status: Status
  domain?: 'account'
  variant?: 'default' | 'dot' | 'outline' | 'pill'
  dotColor?: string
}>()

const badges = computed<Record<string, { label: string; cls: string }>>(() => ({
  ACTIVE:      { label: t('common.AppBadge.reservation.ACTIVE'), cls: 'bg-primary-50 text-primary-700' },
  CHECKED_IN:  { label: t('common.AppBadge.reservation.CHECKED_IN'), cls: 'bg-success-50 text-success-700' },
  IN_USE:      { label: t('common.AppBadge.reservation.IN_USE'), cls: 'bg-accent-50 text-accent-700' },
  COMPLETED:   { label: t('common.AppBadge.reservation.COMPLETED'), cls: 'bg-surface-100 text-surface-600' },
  CANCELLED:   { label: t('common.AppBadge.reservation.CANCELLED'), cls: 'bg-danger-50 text-danger-600' },
  NO_SHOW:     { label: t('common.AppBadge.reservation.NO_SHOW'),   cls: 'bg-warning-50 text-warning-700' },
  AVAILABLE:   { label: t('common.AppBadge.seat.AVAILABLE'), cls: 'bg-success-50 text-success-700' },
  UNAVAILABLE: { label: t('common.AppBadge.seat.UNAVAILABLE'), cls: 'bg-surface-100 text-surface-500' },
  WAITING:     { label: t('common.AppBadge.waitlist.WAITING'), cls: 'bg-warning-50 text-warning-700' },
  NOTIFIED:    { label: t('common.AppBadge.waitlist.NOTIFIED'), cls: 'bg-primary-50 text-primary-600' },
  EXPIRED:     { label: t('common.AppBadge.waitlist.EXPIRED'), cls: 'bg-surface-100 text-surface-500' },
  CONVERTED:   { label: t('common.AppBadge.waitlist.CONVERTED'), cls: 'bg-success-50 text-success-700' },
  PENDING:     { label: t('common.AppBadge.request.PENDING'),  cls: 'bg-warning-50 text-warning-700' },
  APPROVED:    { label: t('common.AppBadge.request.APPROVED'),  cls: 'bg-success-50 text-success-700' },
  REJECTED:    { label: t('common.AppBadge.request.REJECTED'),  cls: 'bg-danger-50 text-danger-600' },
  INACTIVE:    { label: t('common.AppBadge.account.INACTIVE'),  cls: 'bg-surface-100 text-surface-500' },
  LOCKED:      { label: t('common.AppBadge.account.LOCKED'),  cls: 'bg-danger-50 text-danger-600' },
  SUSPENDED:   { label: t('common.AppBadge.account.SUSPENDED'),  cls: 'bg-warning-50 text-warning-700' },
}))

const info = computed(() => {
  if (props.domain === 'account' && props.status === 'ACTIVE') {
    return { label: t('common.AppBadge.account.ACTIVE'), cls: 'bg-success-50 text-success-700' }
  }
  return badges.value[props.status] ?? { label: props.status, cls: 'bg-surface-100 text-surface-600' }
})
</script>

<template>
  <!-- 默认：实心标签 -->
  <span
    v-if="!variant || variant === 'default'"
    class="inline-flex items-center px-2 py-0.5 rounded-md text-xs font-medium"
    :class="info.cls"
  >
    {{ info.label }}
  </span>

  <!-- 圆点指示器 -->
  <span
    v-else-if="variant === 'dot'"
    class="inline-flex items-center gap-1.5 text-xs font-medium text-surface-600"
  >
    <span class="w-2 h-2 rounded-full inline-block" :class="dotColor ?? 'bg-primary-500'" />
    {{ info.label }}
  </span>

  <!-- 描边标签 -->
  <span
    v-else-if="variant === 'outline'"
    class="inline-flex items-center px-2 py-0.5 rounded-md text-xs font-medium border"
    :class="info.cls.replace(/bg-\w+-\d+/, 'bg-transparent').replace(/text-/, 'border-current text-')"
  >
    {{ info.label }}
  </span>

  <!-- 药丸标签 -->
  <span
    v-else-if="variant === 'pill'"
    class="inline-flex items-center px-3 py-1 rounded-full text-xs font-medium"
    :class="info.cls"
  >
    {{ info.label }}
  </span>
</template>
