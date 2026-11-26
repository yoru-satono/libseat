<script setup lang="ts">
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
const statuses = { PENDING: '待你确认', SUCCEEDED: '执行成功', FAILED: '执行未成功', EXPIRED: '已过期', CANCELLED: '已关闭' }
const areas: Record<string, string> = { QUIET: '安静区', DISCUSSION: '讨论区', COMPUTER: '电脑区' }
const frame = computed(() => props.action.status === 'SUCCEEDED' ? 'border-success-200' : props.action.status === 'FAILED' ? 'border-danger-200' : props.action.status !== 'PENDING' || expired.value ? 'border-surface-200' : props.action.type === 'CANCEL' ? 'border-warning-200' : 'border-primary-200')
const header = computed(() => props.action.status === 'SUCCEEDED' ? 'bg-success-50 border-success-100' : props.action.status === 'FAILED' ? 'bg-danger-50 border-danger-100' : props.action.status !== 'PENDING' || expired.value ? 'bg-surface-50 border-surface-100' : props.action.type === 'CANCEL' ? 'bg-warning-50 border-warning-100' : 'bg-primary-50 border-primary-100')
</script>

<template>
  <section class="rounded-xl overflow-hidden border bg-white" :class="frame" aria-label="操作确认">
    <div class="px-4 py-3 flex flex-wrap justify-between items-center gap-2 border-b" :class="header">
      <h3 class="font-semibold text-sm text-surface-900">{{ action.type === 'CREATE' ? '预约座位' : '取消预约' }}</h3>
      <span class="text-xs font-medium" :class="action.status === 'SUCCEEDED' ? 'text-success-700' : 'text-surface-600'">{{ expired ? '已过期' : statuses[action.status] }}</span>
    </div>
    <div class="p-4 text-sm text-surface-700 space-y-3">
      <p class="font-semibold break-words">{{ action.target.seat.libraryName }} · {{ action.target.seat.seatNo }}</p>
      <p class="text-xs text-surface-500">{{ action.target.seat.floor }} 层 · {{ areas[action.target.seat.area] || action.target.seat.area }}{{ action.target.seat.hasPower ? ' · 电源' : '' }}{{ action.target.seat.hasComputer ? ' · 电脑' : '' }}{{ action.target.seat.hasWindow ? ' · 靠窗' : '' }}</p>
      <p class="font-medium tabular-nums">{{ action.target.date }} · {{ action.target.startTime.slice(0, 5) }}–{{ action.target.endTime.slice(0, 5) }}<span class="ml-2 text-xs font-normal text-surface-500">上海时间</span></p>
      <template v-if="action.status === 'PENDING' && !expired">
        <p class="text-xs leading-6 text-surface-500">{{ action.type === 'CREATE' ? '点击确认后提交预约。此卡片不预留座位，提交时会重新校验空位、账号和规则。' : '点击确认后取消这条预约，提交时会重新校验当前状态和取消截止时间。' }}</p>
        <div class="flex items-center justify-between gap-3 flex-wrap">
          <span class="text-xs tabular-nums text-surface-500">剩余 {{ remaining }}</span>
          <div class="flex gap-2">
            <AppButton variant="secondary" size="sm" :disabled="busy" @click="$emit('dismiss', action.id)">暂不操作</AppButton>
            <AppButton size="sm" :disabled="busy || !enabled" @click="$emit('confirm', action.id)">{{ action.type === 'CREATE' ? '确认预约' : '确认取消' }}</AppButton>
          </div>
        </div>
      </template>
      <p v-else-if="action.status === 'SUCCEEDED'" class="text-success-700 font-medium">{{ action.type === 'CREATE' ? '预约已成功创建' : '预约已取消' }}。这是本次操作的执行结果。</p>
      <p v-else class="text-xs leading-6 text-surface-500">{{ expired ? '确认已过期，请重新查询并生成。' : action.error?.message || '此确认项已关闭，没有执行新的预约操作。' }}</p>
      <p v-if="action.result" class="text-xs text-surface-500 break-all">预约编号：{{ action.result.id }}</p>
      <div class="flex flex-wrap gap-x-4 gap-y-2 text-xs">
        <button class="text-primary-700 underline underline-offset-4 disabled:opacity-50" :disabled="busy" @click="$emit('refresh', action.id)">读取状态</button>
        <RouterLink v-if="action.result" :to="`/reservations/${encodeURIComponent(action.result.id)}`" class="text-primary-700 underline underline-offset-4">查看预约详情</RouterLink>
        <button v-if="action.status === 'FAILED' || action.status === 'EXPIRED' || expired" class="text-primary-700 underline underline-offset-4 disabled:opacity-50" :disabled="busy || !enabled" @click="$emit('requery', action)">重新查询</button>
      </div>
    </div>
  </section>
</template>
