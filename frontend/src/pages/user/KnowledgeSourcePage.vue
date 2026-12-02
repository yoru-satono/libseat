<script setup lang="ts">
import { t } from '@/i18n'
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, RouterLink } from 'vue-router'
import UserLayout from '@/layouts/UserLayout.vue'
import { aiApi, type KnowledgeSection } from '@/api/ai'

const route = useRoute()
const loading = ref(true), error = ref(''), source = ref<KnowledgeSection>()
const sourceLocale = computed(() => {
  const sourceId = source.value?.sourceId ?? String(route.params.source ?? '')
  return sourceId.startsWith('en-') ? 'en-US' : 'zh-CN'
})
let sequence = 0
async function load() {
  const current = ++sequence
  loading.value = true; error.value = ''; source.value = undefined
  try {
    const result = await aiApi.source(String(route.params.source), String(route.params.section), String(route.query.version || ''))
    if (current === sequence) source.value = result.data.data
  } catch (failure: any) {
    if (current === sequence) error.value = failure?.code === 'A0410' ? t('user.KnowledgeSourcePage.message') : failure?.message || t('user.KnowledgeSourcePage.message2')
  } finally { if (current === sequence) loading.value = false }
}
onMounted(load)
watch(() => route.fullPath, load)
</script>

<template>
  <UserLayout>
    <main class="max-w-3xl w-full mx-auto px-4 py-6 sm:py-10">
      <RouterLink to="/ai" class="text-sm text-primary-700 underline underline-offset-4">{{ t('user.KnowledgeSourcePage.RouterLink') }}</RouterLink>
      <p class="text-xs tracking-widest text-accent-600 mt-7 mb-2">{{ t('user.KnowledgeSourcePage.p') }}</p>
      <p v-if="loading" role="status" class="text-sm text-surface-500 py-8">{{ t('user.KnowledgeSourcePage.p2') }}</p>
      <div v-else-if="error" role="alert" class="mt-4 border border-warning-200 bg-warning-50 rounded-xl p-5 text-sm leading-7 text-warning-800">{{ error }}</div>
      <article v-else-if="source" class="bg-white rounded-card border border-surface-200 p-5 sm:p-8 shadow-sm">
        <p class="text-xs text-surface-500 mb-2"><span :lang="sourceLocale">{{ source.title }}</span></p>
        <h1 class="text-xl sm:text-2xl font-display font-semibold leading-snug text-surface-900 break-words"><span :lang="sourceLocale">{{ source.heading }}</span></h1>
        <p class="mt-3 text-[11px] text-surface-400">{{ t('user.KnowledgeSourcePage.p3') }} {{ source.version.slice(0, 12) }}</p>
        <div :lang="sourceLocale" class="mt-6 pt-5 border-t border-surface-100 text-sm leading-8 text-surface-700 whitespace-pre-wrap break-words [overflow-wrap:anywhere]">{{ source.body }}</div>
        <p class="mt-7 text-xs leading-6 text-surface-400">{{ t('user.KnowledgeSourcePage.p4') }}</p>
      </article>
    </main>
  </UserLayout>
</template>
