<script setup lang="ts">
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
const conversationId = ref(''), requestId = ref(''), draft = ref(''), error = ref('')
const messages = ref<(AiMessage<AnalyticsResult> & { incomplete?: boolean })[]>([])
const transcript = ref<HTMLElement>()
let controller: AbortController | undefined
let disposed = false
const ready = computed(() => enabled.value && analyticsEnabled.value && !loading.value)
const canSend = computed(() => ready.value && !busy.value && !stopping.value && !!draft.value.trim() && draft.value.length <= 2000)
const starters = [
  { title: '看整体', text: '查询最近七个完整自然日的五项运营指标' },
  { title: '比周期', text: '比较上周和前一周的根预约数变化' },
  { title: '查排名', text: '上周哪个馆爽约率最高，比前一周变化多少？' },
  { title: '核发布', text: '检查最近七个完整自然日的数据发布是否完整' },
]
async function scroll() { await nextTick(); transcript.value?.scrollTo({ top: transcript.value.scrollHeight, behavior: 'smooth' }) }
async function initialize() {
  loading.value = true; error.value = ''
  try {
    const state = (await adminAiApi.status()).data.data
    enabled.value = state.enabled; analyticsEnabled.value = state.analyticsEnabled
    const saved = sessionStorage.getItem(storageKey)
    if (saved && enabled.value) {
      try {
        const conversation = (await adminAiApi.get(saved)).data.data
        conversationId.value = conversation.id; messages.value = conversation.messages
        if (conversation.generating) error.value = '上一条回答仍在生成，请稍后重新加载。'
      } catch (failure: any) { if (failure?.code !== 'A0410') throw failure; sessionStorage.removeItem(storageKey) }
    }
  } catch (failure: any) { error.value = failure?.message || '运营助手加载失败'; if (failure?.code === 'A0301') { messages.value = []; sessionStorage.removeItem(storageKey) } }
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
      error.value = failure?.message || '回答未完成，请稍后重试'; draft.value = text
      if (failure?.code === 'A0410') { conversationId.value = ''; sessionStorage.removeItem(storageKey) }
      if (failure?.code === 'A0301') { messages.value = []; sessionStorage.removeItem(storageKey) }
    }
  } finally { busy.value = false; requestId.value = ''; controller = undefined; scroll() }
}
async function stop() {
  if (stopping.value) return
  stopping.value = true; controller?.abort()
  try { if (conversationId.value && requestId.value) await adminAiApi.cancel(conversationId.value, requestId.value) }
  catch (failure: any) { if (!disposed) error.value = failure?.message || '停止请求未完成' }
  finally { stopping.value = false }
}
async function reset() {
  if (busy.value || stopping.value) return
  loading.value = true
  try { if (conversationId.value) { try { await adminAiApi.remove(conversationId.value) } catch (e: any) { if (e?.code !== 'A0410') throw e } }; messages.value = []; conversationId.value = ''; draft.value = ''; error.value = ''; sessionStorage.removeItem(storageKey) }
  catch (failure: any) { error.value = failure?.message || '新建对话失败' }
  finally { loading.value = false }
}
onMounted(initialize)
onUnmounted(() => { disposed = true; void stop() })
</script>
<template>
  <main class="max-w-6xl mx-auto">
    <header class="flex flex-wrap justify-between items-end gap-4 mb-6">
      <div><p class="text-xs tracking-widest font-semibold text-accent-600 mb-2">LIBSEAT / 运营研究</p><h1 class="page-heading">AI 运营助手</h1><p class="text-sm text-surface-500 mt-2">从已发布的数据中，理解变化。</p></div>
      <div class="flex items-center gap-4"><RouterLink to="/admin/analytics" class="text-sm text-primary-700 underline underline-offset-4">打开运营分析</RouterLink><AppButton variant="secondary" size="sm" :disabled="loading || busy || stopping || !enabled" @click="reset"><PlusIcon class="w-4 h-4"/>新对话</AppButton></div>
    </header>
    <p class="mb-5 text-sm"><RouterLink to="/admin/ai/reports" class="text-primary-700 underline underline-offset-4">生成和查看运营周报 →</RouterLink></p>
    <div class="grid xl:grid-cols-[14rem_minmax(0,1fr)] gap-6">
      <aside class="space-y-5">
        <div><h2 class="text-xs font-semibold text-surface-500 tracking-wider mb-3">从这里提问</h2><div class="grid grid-cols-2 sm:grid-cols-4 xl:grid-cols-1 gap-2"><button v-for="s in starters" :key="s.title" class="text-left border border-surface-200 rounded-lg bg-white p-3 hover:border-primary-300 hover:bg-primary-50 disabled:opacity-50 focus-visible:outline-2 focus-visible:outline-primary-500" :disabled="!ready || busy || stopping" @click="draft = s.text"><span class="text-xs font-semibold text-primary-700">{{ s.title }}</span><span class="block text-xs text-surface-600 leading-5 mt-1">{{ s.text }}</span></button></div></div>
        <p class="hidden xl:block text-xs leading-6 text-surface-400">五项指标沿用运营分析口径。跨馆比例按分子、分母汇总；缺失日期时暂停比较与排名。</p>
      </aside>
      <section class="min-w-0 bg-white rounded-xl border border-surface-200 overflow-hidden shadow-sm">
        <div class="flex justify-between gap-3 px-4 sm:px-6 py-3 border-b border-surface-100 text-xs text-surface-500"><span class="flex gap-2 items-center"><span class="w-1.5 h-1.5 rounded-full" :class="ready ? 'bg-success-500' : 'bg-surface-400'"/>{{ loading ? '正在连接' : !enabled ? 'AI 尚未启用' : !analyticsEnabled ? '分析尚未启用' : '只读运营分析' }}</span><span>上海时间 · 离线数据</span></div>
        <div ref="transcript" class="h-[clamp(20rem,calc(100dvh-26rem),42rem)] overflow-y-auto px-4 sm:px-6 py-6 space-y-6" aria-label="运营对话记录" aria-live="polite" :aria-busy="busy">
          <div v-if="!messages.length" class="min-h-64 flex flex-col items-center justify-center text-center max-w-md mx-auto"><ChatBubbleLeftRightIcon class="w-9 h-9 text-primary-500 mb-4"/><h2 class="font-display text-xl font-semibold text-surface-800">{{ ready ? '想先了解哪项变化？' : '准备好数据，再开始提问' }}</h2><p class="text-sm leading-6 text-surface-500 mt-3">{{ ready ? '可以查询指标、比较周期、查看各馆排名，也可以先检查数据是否完整发布。' : loading ? '正在读取服务状态。' : !enabled ? '启用 AI 后，可在这里解读已发布的运营指标。' : '请先启用现有分析连接并发布数据，运营分析页面也可查看当前状态。' }}</p></div>
          <article v-for="(message, i) in messages" :key="i" class="space-y-3">
            <p class="text-xs text-surface-400" :class="message.role === 'user' && 'text-right'">{{ message.role === 'user' ? '你' : '运营助手' }}</p>
            <div class="flex" :class="message.role === 'user' && 'justify-end'"><p class="text-sm leading-7 rounded-xl px-4 py-3 whitespace-pre-wrap break-words min-w-0 [overflow-wrap:anywhere]" :class="message.role === 'user' ? 'bg-primary-600 text-white max-w-[90%]' : 'bg-surface-50 text-surface-800 border border-surface-100 w-full'">{{ message.content || (busy && i === messages.length - 1 ? '正在查询与核对…' : '回答未完成') }}</p></div>
            <AiAnalyticsCard v-for="result in message.results || []" :key="result.id" :result="result"/>
            <KnowledgeSources v-if="message.knowledge" :evidence="message.knowledge"/>
            <p v-if="message.incomplete && !busy" class="text-xs text-warning-700">未完成 · 此回答不会用于后续对话，已有查询结果仅为当时快照。</p>
          </article>
        </div>
        <div v-if="error" role="alert" class="mx-4 sm:mx-6 mb-3 px-3 py-2 text-sm bg-danger-50 text-danger-700 rounded-lg break-words">{{ error }} <button v-if="!busy" class="underline ml-2" @click="initialize">重新连接</button></div>
        <form class="border-t border-surface-100 p-4 sm:p-5" @submit.prevent="send"><label for="analytics-message" class="sr-only">运营问题</label><textarea id="analytics-message" v-model="draft" rows="3" maxlength="2000" :disabled="!ready || busy" placeholder="例如：上周哪个馆爽约率最高，比前一周变化多少？" class="w-full resize-none rounded-lg border border-surface-200 px-3 py-2 text-sm leading-6 focus:outline-none focus:ring-2 focus:ring-primary-100 focus:border-primary-400 disabled:bg-surface-50"/><div class="flex justify-between items-center gap-3 mt-3"><span class="text-xs text-surface-400">{{ draft.length }} / 2000</span><AppButton v-if="busy || stopping" variant="secondary" size="sm" :disabled="stopping" @click="stop"><StopIcon class="w-4 h-4"/>停止生成</AppButton><AppButton v-else type="submit" size="sm" :disabled="!canSend"><PaperAirplaneIcon class="w-4 h-4"/>发送</AppButton></div></form>
      </section>
    </div>
    <p class="text-xs text-surface-400 mt-4 leading-5">结果以查询卡片和发布证据为准。变化原因需要进一步验证，请勿输入密码或密钥。</p>
  </main>
</template>
