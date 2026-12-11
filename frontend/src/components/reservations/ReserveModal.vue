<script setup lang="ts">
import { ApiError } from '@/api/http'
import { t } from '@/i18n'
import { ref, watch, computed } from 'vue'
import AppModal from '@/components/common/AppModal.vue'
import AppButton from '@/components/common/AppButton.vue'
import { waitlistsApi } from '@/api/waitlists'
import { reservationsApi } from '@/api/reservations'
import { useToast } from 'vue-toastification'
import type { Seat } from '@/types/api'

const props = defineProps<{ seat: Seat | null; initialDate?: string; initialStartTime?: string; initialEndTime?: string }>()
const emit = defineEmits<{ close: []; success: [] }>()
const toast = useToast()

const date = ref('')
const startTime = ref('09:00')
const endTime = ref('11:00')
const loading = ref(false)
const error = ref('')
const invalidDuration = ref(false)
const conflictPeriod = ref<string | null>(null)
let contextVersion = 0
const periodKey = (d: string, start: string, end: string) => JSON.stringify([d, start.slice(0, 5), end.slice(0, 5)])
const currentPeriod = computed(() => periodKey(date.value, startTime.value, endTime.value))
const initiallyOccupied = computed(() => props.seat?.availableForPeriod === false
  && !!props.initialDate && !!props.initialStartTime && !!props.initialEndTime
  && currentPeriod.value === periodKey(props.initialDate, props.initialStartTime, props.initialEndTime))
const mustWait = computed(() => initiallyOccupied.value || conflictPeriod.value === currentPeriod.value)
watch([date, startTime, endTime], () => { error.value = ''; invalidDuration.value = false; conflictPeriod.value = null })
watch(() => props.seat, () => {
  contextVersion++
  loading.value = false
  date.value = props.initialDate || ''
  startTime.value = props.initialStartTime || '09:00'
  endTime.value = props.initialEndTime || '11:00'
  error.value = ''; invalidDuration.value = false; conflictPeriod.value = null
}, { immediate: true })
function close() { if (!loading.value) emit('close') }
async function joinQueue() {
  if (!props.seat || loading.value) return
  const version = contextVersion
  loading.value = true
  try { await waitlistsApi.join({ seatId: props.seat.id, date: date.value, startTime: startTime.value, endTime: endTime.value }); toast.success(t('reservations.ReserveModal.message')); if (version === contextVersion) emit('close') }
  catch (e: any) { if (version === contextVersion) error.value = e?.message || t('reservations.ReserveModal.message2') }
  finally { if (version === contextVersion) loading.value = false }
}

async function submit() {
  if (!props.seat || !date.value || loading.value) return
  const version = contextVersion
  const submittedPeriod = currentPeriod.value
  error.value = ''
  loading.value = true
  try {
    conflictPeriod.value = null
    await reservationsApi.create({
      seatId: props.seat.id,
      date: date.value,
      startTime: startTime.value,
      endTime: endTime.value,
    })
    toast.success(t('reservations.ReserveModal.message3'))
    emit('success')
    if (version === contextVersion) emit('close')
  } catch (e: any) {
    if (version === contextVersion) {
      conflictPeriod.value = e?.code === 'B0200' ? submittedPeriod : null
      invalidDuration.value = e instanceof ApiError &&
        (e.reason === 'RESERVATION_TOO_SHORT' || e.reason === 'RESERVATION_TOO_LONG')
      error.value = e?.message || t('reservations.ReserveModal.message4')
    }
  } finally {
    if (version === contextVersion) loading.value = false
  }
}
</script>

<template>
  <AppModal :open="!!seat" :title="t('reservations.ReserveModal.title')" @close="close">
    <div v-if="seat">
      <!-- 座位信息预览 -->
      <div class="bg-surface-50 rounded-card border border-surface-100 p-4 mb-4">
        <p class="font-semibold text-surface-900 text-sm">{{ seat.seatNo }}</p>
        <p class="text-surface-500 text-xs mt-0.5">{{ seat.libraryName }} · {{ t('common.display.floor', { value: seat.floor }) }}</p>
      </div>

      <div class="space-y-4">
        <div>
          <label class="block text-sm font-medium text-surface-700 mb-1.5">{{ t('reservations.ReserveModal.label') }} <span class="text-danger-500">*</span></label>
          <input
            v-model="date"
            :disabled="loading"
            type="date"
            :min="new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' })"
            class="input-field"
          />
        </div>
        <div class="grid grid-cols-2 gap-3">
          <div>
            <label class="block text-sm font-medium text-surface-700 mb-1.5">{{ t('reservations.ReserveModal.label2') }}</label>
            <input v-model="startTime" :disabled="loading" type="time" class="input-field" />
          </div>
          <div>
            <label class="block text-sm font-medium text-surface-700 mb-1.5">{{ t('reservations.ReserveModal.label3') }}</label>
            <input v-model="endTime" :aria-invalid="invalidDuration || undefined" :disabled="loading" type="time" class="input-field" />
          </div>
        </div>
        <p v-if="error" class="text-sm text-danger-500 flex items-center gap-1.5">
          <svg class="w-4 h-4" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24">
            <path stroke-linecap="round" stroke-linejoin="round" d="M12 9v3.75m9-.75a9 9 0 11-18 0 9 9 0 0118 0zm-9 3.75h.008v.008H12v-.008z" />
          </svg>
          {{ error }}
        </p>
      </div>
    </div>

    <template #footer>
      <div class="flex gap-3">
        <AppButton variant="secondary" class="flex-1" :disabled="loading" @click="close">{{ t('reservations.ReserveModal.AppButton') }}</AppButton>
        <AppButton v-if="mustWait" variant="accent" :loading="loading" :disabled="!date" @click="joinQueue">{{ t('reservations.ReserveModal.AppButton2') }}</AppButton>
        <AppButton v-else variant="primary" class="flex-1" :loading="loading" :disabled="!date" @click="submit">{{ t('reservations.ReserveModal.AppButton3') }}</AppButton>
      </div>
    </template>
  </AppModal>
</template>
