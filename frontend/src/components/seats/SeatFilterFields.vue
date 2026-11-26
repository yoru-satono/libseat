<script setup lang="ts">
import { computed } from 'vue'
import AppSelect from '@/components/common/AppSelect.vue'
import type { SeatFilter } from '@/api/seats'
import type { Library, SeatArea } from '@/types/api'

const props = defineProps<{ filter: SeatFilter; libraries: Library[]; idPrefix: string }>()
const libraryOptions = computed(() => [
  { label: '全部图书馆', value: undefined },
  ...props.libraries.map(lib => ({ label: lib.name, value: lib.id })),
])
const areaOptions = [
  { label: '全部区域', value: undefined }, { label: '安静区', value: 'QUIET' },
  { label: '讨论区', value: 'DISCUSSION' }, { label: '电脑区', value: 'COMPUTER' },
]
function setArea(value: string | number | undefined) {
  props.filter.area = areaOptions.some(option => option.value === value) ? value as SeatArea | undefined : undefined
}
</script>

<template>
  <div class="space-y-4">
    <div><p class="text-sm text-surface-600 mb-1.5">图书馆</p><AppSelect :model-value="filter.libraryId" :options="libraryOptions" @update:model-value="filter.libraryId = typeof $event === 'string' ? $event : undefined" /></div>
    <div><p class="text-sm text-surface-600 mb-1.5">区域类型</p><AppSelect :model-value="filter.area" :options="areaOptions" @update:model-value="setArea" /></div>
    <div><label :for="`${idPrefix}-floor`" class="block text-sm text-surface-600 mb-1.5">楼层</label><input :id="`${idPrefix}-floor`" v-model.number="filter.floor" type="number" min="-32768" max="32767" step="1" placeholder="不限" class="input-field" /></div>
    <div class="space-y-2">
      <label class="flex items-center gap-2 text-sm"><input v-model="filter.hasComputer" type="checkbox" />有电脑</label>
      <label class="flex items-center gap-2 text-sm"><input v-model="filter.hasPower" type="checkbox" />有电源</label>
      <label class="flex items-center gap-2 text-sm"><input v-model="filter.hasWindow" type="checkbox" />靠窗</label>
      <label class="flex items-start gap-2 text-sm"><input v-model="filter.availableOnly" type="checkbox" class="mt-1" />仅显示可预约座位（关闭可加入候补）</label>
    </div>
    <div><label :for="`${idPrefix}-date`" class="block text-sm text-surface-600 mb-1.5">预约日期</label><input :id="`${idPrefix}-date`" v-model="filter.date" type="date" :min="new Date().toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' })" class="input-field" /></div>
    <div class="grid grid-cols-2 gap-2">
      <div><label :for="`${idPrefix}-start`" class="block text-sm text-surface-600 mb-1.5">开始时间</label><input :id="`${idPrefix}-start`" v-model="filter.startTime" type="time" class="input-field" /></div>
      <div><label :for="`${idPrefix}-end`" class="block text-sm text-surface-600 mb-1.5">结束时间</label><input :id="`${idPrefix}-end`" v-model="filter.endTime" type="time" class="input-field" /></div>
    </div>
  </div>
</template>
