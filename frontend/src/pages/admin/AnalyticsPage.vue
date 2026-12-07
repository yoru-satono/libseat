<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { t } from '@/i18n'
import { adminAiApi } from '@/api/admin/ai'
import LegacyAnalyticsPage from '@/components/analytics/LegacyAnalyticsPage.vue'
import OnlineAnalyticsPage from '@/components/analytics/OnlineAnalyticsPage.vue'
const mode = ref<'online' | 'offline'>(), error = ref('')
async function initialize() {
  error.value = ''
  try { const result = await adminAiApi.status(); mode.value = result.data.data.analyticsMode || 'offline' }
  catch (failure) { error.value = failure instanceof Error ? failure.message : t('admin.online.unavailable') }
}
onMounted(initialize)
</script>
<template>
  <OnlineAnalyticsPage v-if="mode === 'online'" />
  <LegacyAnalyticsPage v-else-if="mode === 'offline'" />
  <div v-else role="status"><p>{{ error || t('admin.AnalyticsPage.text4') }}</p><button v-if="error" @click="initialize">{{ t('admin.online.retry') }}</button></div>
</template>
