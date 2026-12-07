<script setup lang="ts">
import { computed } from 'vue'
import { t } from '@/i18n'
import WaitlistProcessCard from '../analytics/WaitlistProcessCard.vue'
import TrendFactsCard from './TrendFactsCard.vue'
import { isTrend, isWaitlistProcess, isOnline, type OnlineStatus } from '@/api/admin/online'
import type { AnalyticsResult } from '@/api/admin/ai'
import LegacyAiAnalyticsCard from './LegacyAiAnalyticsCard.vue'
import OnlineAiAnalyticsCard from './OnlineAiAnalyticsCard.vue'
const props = defineProps<{ result: AnalyticsResult }>()
const online = computed(() => isOnline(props.result.data) ? props.result.data : null)
const process = computed(() => isWaitlistProcess(props.result.data) ? props.result.data : null)
const trend = computed(() => isTrend(props.result.data) ? props.result.data : null)
const status = computed(() => props.result.type === 'getAnalyticsStatus' ? props.result.data as OnlineStatus : null)
</script>
<template>
  <TrendFactsCard v-if="trend" :data="trend" />
  <WaitlistProcessCard v-else-if="process" :data="process" />
  <OnlineAiAnalyticsCard v-else-if="online" :data="online" />
  <section v-else-if="status" class="border rounded-xl p-4"><h3>{{ t('admin.online.title') }}</h3><p>{{ status.available ? t('admin.online.available') : status.reason === 'ANALYTICS_BUSY' ? t('admin.online.busy') : t('admin.online.unavailable') }}</p></section>
  <LegacyAiAnalyticsCard v-else :result="result" />
</template>
