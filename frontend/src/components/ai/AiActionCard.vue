<script setup lang="ts">
import { t } from '@/i18n'
import { computed, onUnmounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import AppButton from '@/components/common/AppButton.vue'
import type { AiAction } from '@/api/ai'
const props = defineProps<{ action: AiAction; busy?: boolean; enabled?: boolean }>()
defineEmits<{ confirm: [id: string]; dismiss: [id: string]; refresh: [id: string]; requery: [action: AiAction] }>()
const now = ref(Date.now())
const timer = setInterval(() => { now.value = Date.now() }, 1000)
onUnmounted(() => clearInterval(timer))
const expired = computed(() => props.action.status === 'PENDING' && now.value >= Date.parse(props.action.expiresAt))
const remaining = computed(() => { const seconds = Math.max(0, Math.ceil((Date.parse(props.action.expiresAt) - now.value) / 1000)); return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, '0')}` })
const statuses = computed(() => ({ PENDING: t('ai.AiActionCard.PENDING'), SUCCEEDED: t('ai.AiActionCard.SUCCEEDED'), FAILED: t('ai.AiActionCard.FAILED'), EXPIRED: t('ai.AiActionCard.EXPIRED'), CANCELLED: t('ai.AiActionCard.CANCELLED') }))
const areas = computed<Record<string, string>>(() => ({ QUIET: t('ai.AiActionCard.QUIET'), DISCUSSION: t('ai.AiActionCard.DISCUSSION'), COMPUTER: t('ai.AiActionCard.COMPUTER') }))
const frame = computed(() => props.action.status === 'SUCCEEDED' ? 'border-success-200' : props.action.status === 'FAILED' ? 'border-danger-200' : props.action.status !== 'PENDING' || expired.value ? 'border-surface-200' : props.action.type === 'CANCEL' ? 'border-warning-200' : 'border-primary-200')
const header = computed(() => props.action.status === 'SUCCEEDED' ? 'bg-success-50 border-success-100' : props.action.status === 'FAILED' ? 'bg-danger-50 border-danger-100' : props.action.status !== 'PENDING' || expired.value ? 'bg-surface-50 border-surface-100' : props.action.type === 'CANCEL' ? 'bg-warning-50 border-warning-100' : 'bg-primary-50 border-primary-100')
</script>

<template>
  <section class="rounded-xl overflow-hidden border bg-white" :class="frame" :aria-label="t('ai.AiActionCard.arialabel')">
    <div class="px-4 py-3 flex flex-wrap justify-between items-center gap-2 border-b" :class="header">
      <h3 class="font-semibold text-sm text-surface-900">{{ action.type === 'CREATE' ? t('ai.AiActionCard.text') : t('ai.AiActionCard.text2') }}</h3>
      <span class="text-xs font-medium" :class="action.status === 'SUCCEEDED' ? 'text-success-700' : 'text-surface-600'">{{ expired ? t('ai.AiActionCard.EXPIRED') : statuses[action.status] }}</span>
    </div>
    <div class="p-4 text-sm text-surface-700 space-y-3">
      <p class="font-semibold break-words">{{ action.target.seat.libraryName }} · {{ action.target.seat.seatNo }}</p>
      <p class="text-xs text-surface-500">{{ action.target.seat.floor }} {{ t('ai.AiActionCard.p') }} {{ areas[action.target.seat.area] || action.target.seat.area }}{{ action.target.seat.hasPower ? t('ai.AiActionCard.text3') : '' }}{{ action.target.seat.hasComputer ? t('ai.AiActionCard.text4') : '' }}{{ action.target.seat.hasWindow ? t('ai.AiActionCard.text5') : '' }}</p>
      <p class="font-medium tabular-nums">{{ action.target.date }} · {{ action.target.startTime.slice(0, 5) }}–{{ action.target.endTime.slice(0, 5) }}<span class="ml-2 text-xs font-normal text-surface-500">{{ t('ai.AiActionCard.span') }}</span></p>
      <template v-if="action.status === 'PENDING' && !expired">
        <p class="text-xs leading-6 text-surface-500">{{ action.type === 'CREATE' ? t('ai.AiActionCard.text6') : t('ai.AiActionCard.text7') }}</p>
        <div class="flex items-center justify-between gap-3 flex-wrap">
          <span class="text-xs tabular-nums text-surface-500">{{ t('ai.AiActionCard.span2') }} {{ remaining }}</span>
          <div class="flex gap-2">
            <AppButton variant="secondary" size="sm" :disabled="busy" @click="$emit('dismiss', action.id)">{{ t('ai.AiActionCard.AppButton') }}</AppButton>
            <AppButton size="sm" :disabled="busy || !enabled" @click="$emit('confirm', action.id)">{{ action.type === 'CREATE' ? t('ai.AiActionCard.text8') : t('ai.AiActionCard.text9') }}</AppButton>
          </div>
        </div>
      </template>
      <p v-else-if="action.status === 'SUCCEEDED'" class="text-success-700 font-medium">{{ action.type === 'CREATE' ? t('ai.AiActionCard.text10') : t('ai.AiActionCard.text11') }}{{ t('ai.AiActionCard.p2') }}</p>
      <p v-else class="text-xs leading-6 text-surface-500">{{ expired ? t('ai.AiActionCard.text12') : action.error?.message || t('ai.AiActionCard.text13') }}</p>
      <p v-if="action.result" class="text-xs text-surface-500 break-all">{{ t('ai.AiActionCard.p3') }}{{ action.result.id }}</p>
      <div class="flex flex-wrap gap-x-4 gap-y-2 text-xs">
        <button class="text-primary-700 underline underline-offset-4 disabled:opacity-50" :disabled="busy" @click="$emit('refresh', action.id)">{{ t('ai.AiActionCard.button') }}</button>
        <RouterLink v-if="action.result" :to="`/reservations/${encodeURIComponent(action.result.id)}`" class="text-primary-700 underline underline-offset-4">{{ t('ai.AiActionCard.RouterLink') }}</RouterLink>
        <button v-if="action.status === 'FAILED' || action.status === 'EXPIRED' || expired" class="text-primary-700 underline underline-offset-4 disabled:opacity-50" :disabled="busy || !enabled" @click="$emit('requery', action)">{{ t('ai.AiActionCard.button2') }}</button>
      </div>
    </div>
  </section>
</template>
