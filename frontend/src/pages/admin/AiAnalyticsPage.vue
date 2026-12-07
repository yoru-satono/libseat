<script setup lang="ts">
import { t } from '@/i18n'
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { ChatBubbleLeftRightIcon, PlusIcon, StopIcon, PaperAirplaneIcon } from '@heroicons/vue/24/outline'
import { adminAiApi, type AnalyticsResult } from '@/api/admin/ai'
import type { AiMessage, KnowledgeEvidence } from '@/api/ai'
import AppButton from '@/components/common/AppButton.vue'
import AiAnalyticsCard from '@/components/ai/AiAnalyticsCard.vue'
import KnowledgeSources from '@/components/ai/KnowledgeSources.vue'
import { useAuthStore } from '@/stores/auth'
const auth = useAuthStore()
const storageKey = `libseat.ai.analytics.${auth.currentUser?.id}`
const enabled = ref(false), analyticsEnabled = ref(false), loading = ref(true), busy = ref(false), stopping = ref(false)
const online = ref(false)
const conversationId = ref(''), requestId = ref(''), draft = ref(''), error = ref('')
const messages = ref<(AiMessage<AnalyticsResult> & { incomplete?: boolean })[]>([])
const transcript = ref<HTMLElement>()
let controller: AbortController | undefined
let disposed = false
const ready = computed(() => enabled.value && analyticsEnabled.value && !loading.value)
const canSend = computed(() => ready.value && !busy.value && !stopping.value && !!draft.value.trim() && draft.value.length <= 2000)
const starters = computed(() => ([
  { title: t('admin.AiAnalyticsPage.title'), text: t(online.value ? 'admin.online.metricsQuestion' : 'admin.AiAnalyticsPage.text') },
  { title: t('admin.AiAnalyticsPage.title2'), text: t('admin.AiAnalyticsPage.text2') },
  { title: t('admin.AiAnalyticsPage.title3'), text: t('admin.AiAnalyticsPage.text3') },
  ...(online.value ? [{ title: t('admin.trend.title'), text: t('admin.trend.question') }] : []),
  ...(online.value ? [{ title: t('admin.online.processTitle'), text: t('admin.online.processQuestion') }] : []),
  { title: t(online.value ? 'admin.online.statusTitle' : 'admin.AiAnalyticsPage.title4'), text: t(online.value ? 'admin.online.statusQuestion' : 'admin.AiAnalyticsPage.text4') },
]))
async function scroll() { await nextTick(); transcript.value?.scrollTo({ top: transcript.value.scrollHeight, behavior: 'smooth' }) }
async function initialize() {
  loading.value = true; error.value = ''
  try {
    const state = (await adminAiApi.status()).data.data
    enabled.value = state.enabled; analyticsEnabled.value = state.analyticsEnabled; online.value = state.analyticsMode === 'online'
    const saved = sessionStorage.getItem(storageKey)
    if (saved && enabled.value) {
      try {
        const conversation = (await adminAiApi.get(saved)).data.data
        conversationId.value = conversation.id; messages.value = conversation.messages
        if (conversation.generating) error.value = t('admin.AiAnalyticsPage.message')
      } catch (failure: any) { if (failure?.code !== 'A0410') throw failure; sessionStorage.removeItem(storageKey) }
    }
  } catch (failure: any) { error.value = failure?.message || t('admin.AiAnalyticsPage.message2'); if (failure?.code === 'A0301') { messages.value = []; sessionStorage.removeItem(storageKey) } }
  finally { loading.value = false; scroll() }
}
async function send() {
  if (!canSend.value) return
  const text = draft.value.trim(); busy.value = true; error.value = ''; requestId.value = ''
  controller = new AbortController(); const signal = controller.signal
  try {
    if (!conversationId.value) {
      const created = (await adminAiApi.create()).data.data
      if (disposed || signal.aborted) { await adminAiApi.remove(created.id); return }
      conversationId.value = created.id; sessionStorage.setItem(storageKey, created.id)
    }
    messages.value.push({ role: 'user', content: text }, { role: 'assistant', content: '', incomplete: true })
    const reply = messages.value[messages.value.length - 1]!
    draft.value = ''; scroll()
    await adminAiApi.stream(conversationId.value, text, signal, event => {
      if (event.event === 'start') requestId.value = String(event.data.requestId)
      if (event.event === 'delta') reply.content += String(event.data.text || '')
      if (event.event === 'tool_result') (reply.results ||= []).push(event.data as unknown as AnalyticsResult)
      if (event.event === 'knowledge_sources') reply.knowledge = event.data as unknown as KnowledgeEvidence
      if (event.event === 'done') reply.incomplete = false
      scroll()
    })
  } catch (failure: any) {
    if (!signal.aborted) {
      error.value = failure?.reason === 'ANALYTICS_BUSY' ? t('admin.online.busy') : failure?.message || t('admin.AiAnalyticsPage.message3'); draft.value = text
      if (failure?.code === 'A0410') { conversationId.value = ''; sessionStorage.removeItem(storageKey) }
      if (failure?.code === 'A0301') { messages.value = []; sessionStorage.removeItem(storageKey) }
    }
  } finally { busy.value = false; requestId.value = ''; controller = undefined; scroll() }
}
async function stop() {
  if (stopping.value) return
  stopping.value = true; controller?.abort()
  try { if (conversationId.value && requestId.value) await adminAiApi.cancel(conversationId.value, requestId.value) }
  catch (failure: any) { if (!disposed) error.value = failure?.message || t('admin.AiAnalyticsPage.message4') }
  finally { stopping.value = false }
}
async function reset() {
  if (busy.value || stopping.value) return
  loading.value = true
  try { if (conversationId.value) { try { await adminAiApi.remove(conversationId.value) } catch (e: any) { if (e?.code !== 'A0410') throw e } }; messages.value = []; conversationId.value = ''; draft.value = ''; error.value = ''; sessionStorage.removeItem(storageKey) }
  catch (failure: any) { error.value = failure?.message || t('admin.AiAnalyticsPage.message5') }
  finally { loading.value = false }
}
onMounted(initialize)
onUnmounted(() => { disposed = true; void stop() })
</script>
<template>
  <main class="max-w-6xl mx-auto">
    <header class="flex flex-wrap justify-between items-end gap-4 mb-6">
      <div><p class="text-xs tracking-widest font-semibold text-accent-600 mb-2">{{ t('admin.AiAnalyticsPage.p') }}</p><h1 class="page-heading">{{ t('admin.AiAnalyticsPage.h1') }}</h1><p class="text-sm text-surface-500 mt-2">{{ t('admin.AiAnalyticsPage.p2') }}</p></div>
      <div class="flex items-center gap-4"><RouterLink to="/admin/analytics" class="text-sm text-primary-700 underline underline-offset-4">{{ t('admin.AiAnalyticsPage.RouterLink') }}</RouterLink><AppButton variant="secondary" size="sm" :disabled="loading || busy || stopping || !enabled" @click="reset"><PlusIcon class="w-4 h-4"/>{{ t('admin.AiAnalyticsPage.AppButton') }}</AppButton></div>
    </header>
    <p class="mb-5 text-sm"><RouterLink to="/admin/ai/reports" class="text-primary-700 underline underline-offset-4">{{ t('admin.AiAnalyticsPage.RouterLink2') }}</RouterLink></p>
    <div class="grid xl:grid-cols-[14rem_minmax(0,1fr)] gap-6">
      <aside class="space-y-5">
        <div><h2 class="text-xs font-semibold text-surface-500 tracking-wider mb-3">{{ t('admin.AiAnalyticsPage.h2') }}</h2><div class="grid grid-cols-2 sm:grid-cols-4 xl:grid-cols-1 gap-2"><button v-for="s in starters" :key="s.title" class="text-left border border-surface-200 rounded-lg bg-white p-3 hover:border-primary-300 hover:bg-primary-50 disabled:opacity-50 focus-visible:outline-2 focus-visible:outline-primary-500" :disabled="!ready || busy || stopping" @click="draft = s.text"><span class="text-xs font-semibold text-primary-700">{{ s.title }}</span><span class="block text-xs text-surface-600 leading-5 mt-1">{{ s.text }}</span></button></div></div>
        <p class="hidden xl:block text-xs leading-6 text-surface-400">{{ t(online ? 'admin.online.assistantMetrics' : 'admin.AiAnalyticsPage.p3') }}</p>
      </aside>
      <section class="min-w-0 bg-white rounded-xl border border-surface-200 overflow-hidden shadow-sm">
        <div class="flex justify-between gap-3 px-4 sm:px-6 py-3 border-b border-surface-100 text-xs text-surface-500"><span class="flex gap-2 items-center"><span class="w-1.5 h-1.5 rounded-full" :class="ready ? 'bg-success-500' : 'bg-surface-400'"/>{{ loading ? t('admin.AiAnalyticsPage.text5') : !enabled ? t('admin.AiAnalyticsPage.text6') : !analyticsEnabled ? t('admin.AiAnalyticsPage.text7') : t('admin.AiAnalyticsPage.text8') }}</span><span>{{ t(online ? 'admin.online.assistantScope' : 'admin.AiAnalyticsPage.span') }}</span></div>
        <div ref="transcript" class="h-[clamp(20rem,calc(100dvh-26rem),42rem)] overflow-y-auto px-4 sm:px-6 py-6 space-y-6" :aria-label="t('admin.AiAnalyticsPage.arialabel')" aria-live="polite" :aria-busy="busy">
          <div v-if="!messages.length" class="min-h-64 flex flex-col items-center justify-center text-center max-w-md mx-auto"><ChatBubbleLeftRightIcon class="w-9 h-9 text-primary-500 mb-4"/><h2 class="font-display text-xl font-semibold text-surface-800">{{ ready ? t('admin.AiAnalyticsPage.text9') : t('admin.AiAnalyticsPage.text10') }}</h2><p class="text-sm leading-6 text-surface-500 mt-3">{{ ready ? t('admin.AiAnalyticsPage.text11') : loading ? t('admin.AiAnalyticsPage.text12') : !enabled ? t('admin.AiAnalyticsPage.text13') : t('admin.AiAnalyticsPage.text14') }}</p></div>
          <article v-for="(message, i) in messages" :key="i" class="space-y-3">
            <p class="text-xs text-surface-400" :class="message.role === 'user' && 'text-right'">{{ message.role === 'user' ? t('admin.AiAnalyticsPage.text15') : t('admin.AiAnalyticsPage.text16') }}</p>
            <div class="flex" :class="message.role === 'user' && 'justify-end'"><p class="text-sm leading-7 rounded-xl px-4 py-3 whitespace-pre-wrap break-words min-w-0 [overflow-wrap:anywhere]" :class="message.role === 'user' ? 'bg-primary-600 text-white max-w-[90%]' : 'bg-surface-50 text-surface-800 border border-surface-100 w-full'">{{ message.content || (busy && i === messages.length - 1 ? t('admin.AiAnalyticsPage.text17') : t('admin.AiAnalyticsPage.text18')) }}</p></div>
            <AiAnalyticsCard v-for="result in message.results || []" :key="result.id" :result="result"/>
            <KnowledgeSources v-if="message.knowledge" :evidence="message.knowledge"/>
            <p v-if="message.incomplete && !busy" class="text-xs text-warning-700">{{ t('admin.AiAnalyticsPage.p4') }}</p>
          </article>
        </div>
        <div v-if="error" role="alert" class="mx-4 sm:mx-6 mb-3 px-3 py-2 text-sm bg-danger-50 text-danger-700 rounded-lg break-words">{{ error }} <button v-if="!busy" class="underline ml-2" @click="initialize">{{ t('admin.AiAnalyticsPage.button') }}</button></div>
        <form class="border-t border-surface-100 p-4 sm:p-5" @submit.prevent="send"><label for="analytics-message" class="sr-only">{{ t('admin.AiAnalyticsPage.label') }}</label><textarea id="analytics-message" v-model="draft" rows="3" maxlength="2000" :disabled="!ready || busy" :placeholder="t('admin.AiAnalyticsPage.placeholder')" class="w-full resize-none rounded-lg border border-surface-200 px-3 py-2 text-sm leading-6 focus:outline-none focus:ring-2 focus:ring-primary-100 focus:border-primary-400 disabled:bg-surface-50"/><div class="flex justify-between items-center gap-3 mt-3"><span class="text-xs text-surface-400">{{ draft.length }} / 2000</span><AppButton v-if="busy || stopping" variant="secondary" size="sm" :disabled="stopping" @click="stop"><StopIcon class="w-4 h-4"/>{{ t('admin.AiAnalyticsPage.AppButton2') }}</AppButton><AppButton v-else type="submit" size="sm" :disabled="!canSend"><PaperAirplaneIcon class="w-4 h-4"/>{{ t('admin.AiAnalyticsPage.AppButton3') }}</AppButton></div></form>
      </section>
    </div>
    <p class="text-xs text-surface-400 mt-4 leading-5">{{ t('admin.AiAnalyticsPage.p5') }}</p>
  </main>
</template>
