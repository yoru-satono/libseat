<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import type { AiQueryResult } from '@/api/ai'

const props = defineProps<{ result: AiQueryResult; allowActions?: boolean }>()
defineEmits<{ prepare: [type: 'CREATE' | 'CANCEL', sourceResultId: string, targetId: string] }>()
const titles = { listLibraries: '图书馆', searchAvailableSeats: '空位查询', getEffectiveRules: '有效规则', listMyReservations: '我的预约', getMyReservation: '预约详情', listMyWaitlists: '我的候补' }
const statuses: Record<string, string> = { ACTIVE: '待签到', CHECKED_IN: '已签到', IN_USE: '使用中', COMPLETED: '已完成', CANCELLED: '已取消', NO_SHOW: '爽约', WAITING: '等待中', NOTIFIED: '已通知', EXPIRED: '已过期', CONVERTED: '已转预约' }
const areas: Record<string, string> = { QUIET: '安静区', DISCUSSION: '讨论区', COMPUTER: '电脑区' }
const reservations = computed(() => props.result.type === 'getMyReservation' ? [props.result.data] : props.result.type === 'listMyReservations' ? props.result.data.items : [])
const time = (value: string | number | boolean | null | undefined) => String(value || '').slice(0, 5)
const queriedAt = computed(() => new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }).format(new Date(props.result.queriedAt)))
</script>

<template>
  <section class="mt-3 rounded-xl border border-primary-100 bg-white overflow-hidden text-sm" :aria-label="titles[result.type]">
    <div class="px-4 py-3 border-b border-primary-100 bg-primary-50/60 flex flex-wrap items-center justify-between gap-1">
      <h3 class="font-semibold text-primary-800">{{ titles[result.type] }}</h3>
      <span class="text-[11px] text-surface-500">{{ queriedAt }} 查询 · 上海时间</span>
    </div>
    <div class="px-4 py-3 space-y-3 text-surface-700">
      <template v-if="result.type === 'searchAvailableSeats'">
        <p class="font-medium tabular-nums">{{ result.query.date }} · {{ time(result.query.startTime) }}–{{ time(result.query.endTime) }}</p>
        <ol class="divide-y divide-surface-100">
          <li v-for="(seat, index) in result.data.items" :key="seat.id" class="py-3 first:pt-0 last:pb-0">
            <p class="font-semibold break-words">{{ (result.data.page - 1) * result.data.pageSize + index + 1 }}. {{ seat.libraryName }} · {{ seat.seatNo }}</p>
            <p class="text-xs mt-1 text-surface-500">{{ seat.floor }} 层 · {{ areas[seat.area] }}{{ seat.hasPower ? ' · 电源' : '' }}{{ seat.hasComputer ? ' · 电脑' : '' }}{{ seat.hasWindow ? ' · 靠窗' : '' }}</p>
            <button v-if="allowActions" class="mt-2 text-xs text-primary-700 underline underline-offset-4" @click="$emit('prepare', 'CREATE', result.id, seat.id)">预约此座位</button>
          </li>
        </ol>
        <p class="text-xs text-surface-500">{{ result.data.total ? `共 ${result.data.total} 个匹配，第 ${result.data.page} / ${result.data.totalPages} 页` : '该时段没有匹配的空位' }}。仅表示查询时无占用，预约资格和规则以提交时校验为准。</p>
        <RouterLink to="/seats" class="inline-block text-primary-700 underline underline-offset-4">前往座位页面</RouterLink>
      </template>
      <template v-else-if="result.type === 'listLibraries'">
        <p v-for="library in result.data.items" :key="library.id"><span class="font-semibold">{{ library.name }}</span><span class="block text-xs text-surface-500 mt-1">{{ library.address }}</span></p>
        <p class="text-xs text-surface-500">{{ result.data.total ? `共 ${result.data.total} 个匹配，第 ${result.data.page} / ${result.data.totalPages} 页` : '没有匹配的图书馆' }}</p>
      </template>
      <template v-else-if="result.type === 'getEffectiveRules'">
        <p class="font-semibold">{{ result.data.requestedLibraryName || '全局规则' }} <span class="font-normal text-xs text-surface-500">· {{ result.data.source === 'LIBRARY' ? '馆级配置' : result.data.requestedLibraryName ? '使用全局回退规则' : '全局配置' }}</span></p>
        <dl class="grid grid-cols-[5rem_minmax(0,1fr)] gap-x-4 gap-y-2 text-xs">
          <dt>开放时间</dt><dd class="text-right tabular-nums">{{ time(result.data.rules.openTimeStart) }}–{{ time(result.data.rules.openTimeEnd) }}</dd>
          <dt>最多提前</dt><dd class="text-right">{{ result.data.rules.advanceDaysMax }} 天</dd>
          <dt>单次时长</dt><dd class="text-right">{{ result.data.rules.singleMinMinutes }} 分钟–{{ result.data.rules.singleMaxHours }} 小时</dd>
          <dt>每日累计上限</dt><dd class="text-right">{{ result.data.rules.dailyMaxHours }} 小时</dd>
          <dt>签到窗口</dt><dd class="text-right">开始前 {{ result.data.rules.checkinEarlyMinutes }} 分钟至开始后 {{ result.data.rules.checkinLateMinutes }} 分钟</dd>
          <dt>取消截止</dt><dd class="text-right">开始前 {{ result.data.cancelBeforeMinutes }} 分钟</dd>
          <dt>续约窗口</dt><dd class="text-right">结束前 {{ result.data.renewBeforeMinutes }} 分钟内</dd>
          <dt>爽约处理</dt><dd class="text-right">累计 {{ result.data.rules.noShowThreshold }} 次，暂停 {{ result.data.rules.suspendDays }} 天</dd>
        </dl>
        <p v-if="result.data.rules.updatedAt" class="text-xs text-surface-500 break-words">规则更新：{{ result.data.rules.updatedAt }}</p>
      </template>
      <template v-else-if="result.type === 'listMyReservations' || result.type === 'getMyReservation'">
        <article v-for="reservation in reservations" :key="reservation.id" class="border-b border-surface-100 pb-3 last:border-0 last:pb-0">
          <p class="font-semibold break-words">{{ reservation.libraryName }} · {{ reservation.seatNo }} <span class="text-xs font-normal text-primary-700">{{ statuses[reservation.status] }}</span></p>
          <p class="text-xs mt-1 tabular-nums">{{ reservation.date }} · {{ time(reservation.startTime) }}–{{ time(reservation.endTime) }}</p>
          <p class="text-xs text-surface-500 mt-1">当前可用：{{ [reservation.canCancel && '取消', reservation.canCheckin && '签到', reservation.canRenew && '续约', reservation.canCheckout && '签退'].filter(Boolean).join('、') || '暂无可用操作' }}</p>
          <RouterLink :to="`/reservations/${encodeURIComponent(reservation.id)}`" class="inline-block mt-2 text-xs text-primary-700 underline underline-offset-4">查看预约详情</RouterLink>
          <button v-if="allowActions && reservation.canCancel" class="ml-4 mt-2 text-xs text-primary-700 underline underline-offset-4" @click="$emit('prepare', 'CANCEL', result.id, reservation.id)">取消此预约</button>
        </article>
        <p v-if="result.type === 'listMyReservations'" class="text-xs text-surface-500">{{ result.data.total ? `共 ${result.data.total} 条，第 ${result.data.page} / ${result.data.totalPages} 页` : '没有匹配的预约' }}</p>
      </template>
      <template v-else-if="result.type === 'listMyWaitlists'">
        <article v-for="waitlist in result.data.items" :key="waitlist.id" class="border-b border-surface-100 pb-3 last:border-0 last:pb-0">
          <p class="font-semibold break-words">{{ waitlist.libraryName }} · {{ waitlist.seatNo }} <span class="text-xs font-normal text-primary-700">{{ statuses[waitlist.status] }}</span></p>
          <p class="text-xs mt-1">{{ waitlist.date }} · {{ time(waitlist.startTime) }}–{{ time(waitlist.endTime) }}</p>
          <p v-if="waitlist.offeredStartTime" class="text-xs mt-1">通知时段：{{ time(waitlist.offeredStartTime) }}–{{ time(waitlist.offeredEndTime) }}</p>
          <p class="text-xs mt-1 text-surface-500 break-words">到期：{{ waitlist.expiresAt }}</p>
        </article>
        <p class="text-xs text-surface-500">{{ result.data.total ? `共 ${result.data.total} 条，第 ${result.data.page} / ${result.data.totalPages} 页` : '没有匹配的候补' }}</p>
        <RouterLink to="/waitlists" class="inline-block text-primary-700 underline underline-offset-4">前往候补页面</RouterLink>
      </template>
      <p class="text-[11px] text-surface-400">查询快照，当前状态可能变化；可继续提问重新查询。</p>
    </div>
  </section>
</template>
