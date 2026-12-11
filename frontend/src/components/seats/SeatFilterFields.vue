<script setup lang="ts">
import { t } from '@/i18n'
import { computed } from 'vue'
import AppSelect from '@/components/common/AppSelect.vue'
import type { SeatFilter } from '@/api/seats'
import type { Library, SeatArea } from '@/types/api'

const props = defineProps<{ filter: SeatFilter; libraries: Library[]; idPrefix: string }>()
const libraryOptions = computed(() => [
  { label: t('seats.SeatFilterFields.label'), value: undefined },
  ...props.libraries.map(lib => ({ label: lib.name, value: lib.id })),
])
const areaOptions = computed(() => ([
  { label: t('seats.SeatFilterFields.label2'), value: undefined }, { label: t('seats.SeatFilterFields.label3'), value: 'QUIET' },
  { label: t('seats.SeatFilterFields.label4'), value: 'DISCUSSION' }, { label: t('seats.SeatFilterFields.label5'), value: 'COMPUTER' },
]))
function setArea(value: string | number | undefined) {
  props.filter.area = areaOptions.value.some(option => option.value === value) ? value as SeatArea | undefined : undefined
}
</script>

<template>
  <div class="space-y-4">
    <div><p class="text-sm text-surface-600 mb-1.5">{{ t('seats.SeatFilterFields.p') }}</p><AppSelect :model-value="filter.libraryId" :options="libraryOptions" @update:model-value="filter.libraryId = typeof $event === 'string' ? $event : undefined" /></div>
    <div><p class="text-sm text-surface-600 mb-1.5">{{ t('seats.SeatFilterFields.p2') }}</p><AppSelect :model-value="filter.area" :options="areaOptions" @update:model-value="setArea" /></div>
    <div><label :for="`${idPrefix}-floor`" class="block text-sm text-surface-600 mb-1.5">{{ t('seats.SeatFilterFields.label6') }}</label><input :id="`${idPrefix}-floor`" v-model.number="filter.floor" type="number" min="-32768" max="32767" step="1" :placeholder="t('seats.SeatFilterFields.placeholder')" class="input-field" /></div>
    <div class="space-y-2">
      <label class="flex items-center gap-2 text-sm"><input v-model="filter.hasComputer" type="checkbox" />{{ t('seats.SeatFilterFields.label7') }}</label>
      <label class="flex items-center gap-2 text-sm"><input v-model="filter.hasPower" type="checkbox" />{{ t('seats.SeatFilterFields.label8') }}</label>
      <label class="flex items-center gap-2 text-sm"><input v-model="filter.hasWindow" type="checkbox" />{{ t('seats.SeatFilterFields.label9') }}</label>
      <label class="flex items-start gap-2 text-sm"><input v-model="filter.availableOnly" type="checkbox" class="mt-1" />{{ t('seats.SeatFilterFields.label10') }}</label>
    </div>
    <div><label :for="`${idPrefix}-date`" class="block text-sm text-surface-600 mb-1.5">{{ t('seats.SeatFilterFields.label11') }}</label><input :id="`${idPrefix}-date`" v-model="filter.date" type="date" :min="new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' })" class="input-field" /></div>
    <div class="grid grid-cols-2 gap-2">
      <div><label :for="`${idPrefix}-start`" class="block text-sm text-surface-600 mb-1.5">{{ t('seats.SeatFilterFields.label12') }}</label><input :id="`${idPrefix}-start`" v-model="filter.startTime" type="time" class="input-field" /></div>
      <div><label :for="`${idPrefix}-end`" class="block text-sm text-surface-600 mb-1.5">{{ t('seats.SeatFilterFields.label13') }}</label><input :id="`${idPrefix}-end`" v-model="filter.endTime" type="time" class="input-field" /></div>
    </div>
  </div>
</template>
