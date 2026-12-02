<script setup lang="ts">
import { appLocale, t } from '@/i18n'
import { watch, computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { ChatBubbleLeftRightIcon, PaperAirplaneIcon, PlusIcon, StopIcon } from '@heroicons/vue/24/outline'
import UserLayout from '@/layouts/UserLayout.vue'
import AppButton from '@/components/common/AppButton.vue'
import { aiApi, streamAiMessage, type AiMessage, type AiQueryResult, type KnowledgeEvidence, type AiAction } from '@/api/ai'
import AiQueryCard from '@/components/ai/AiQueryCard.vue'
import KnowledgeSources from '@/components/ai/KnowledgeSources.vue'
import AiActionCard from '@/components/ai/AiActionCard.vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const storageKey = `libseat.ai.conversation.${auth.currentUser?.id}`
const actionStorageKey = `${storageKey}.action`
const actions = ref<AiAction[]>([]), actionBusy = ref(false)
const loading = ref(true), enabled = ref(false), busy = ref(false)
const stopping = ref(false)
const error = ref(''), draft = ref(''), conversationId = ref(''), requestId = ref('')
const messages = ref<(AiMessage & { incomplete?: boolean })[]>([])
const transcript = ref<HTMLElement>()
let controller: AbortController | undefined
let disposed = false
const canSend = computed(() => enabled.value && !loading.value && !busy.value && !stopping.value && !actionBusy.value && !!draft.value.trim() && draft.value.length <= 2000)

function rememberAction(action: AiAction) {
  if (disposed) return
  const known = actions.value.find(previous => previous.id === action.id)
  if (known && known.status !== 'PENDING' && action.status === 'PENDING') return
  if (action.status === 'PENDING') actions.value.forEach(previous => {
    if (previous.id !== action.id && previous.conversationId === action.conversationId && previous.status === 'PENDING') previous.status = 'CANCELLED'
  })
  const index = actions.value.findIndex(previous => previous.id === action.id)
  if (index < 0) actions.value.push(action); else actions.value[index] = action
  actions.value = actions.value.slice(-10)
  sessionStorage.setItem(actionStorageKey, action.id)
  scrollDown()
}
async function prepareAction(type: 'CREATE' | 'CANCEL', source: string, target: string) {
  if (actionBusy.value || busy.value || !conversationId.value) return
  actionBusy.value = true; error.value = ''
  try { rememberAction((await aiApi.prepareAction(conversationId.value, type, source, target)).data.data) }
  catch (failure: any) { error.value = failure?.message || t('user.AiChatPage.message') }
  finally { actionBusy.value = false }
}
async function updateAction(id: string, operation: 'confirm' | 'dismiss' | 'refresh') {
  if (actionBusy.value) return
  actionBusy.value = true; error.value = ''
  try {
    const result = operation === 'confirm' ? await aiApi.confirmAction(id) : operation === 'dismiss' ? await aiApi.dismissAction(id) : await aiApi.getAction(id)
    rememberAction(result.data.data)
  } catch (failure: any) {
    if (operation === 'confirm') {
      try {
        const result = (await aiApi.getAction(id)).data.data; rememberAction(result)
        if (result.status === 'PENDING') error.value = t('user.AiChatPage.message2')
      } catch { error.value = t('user.AiChatPage.message3') }
    } else error.value = failure?.message || t('user.AiChatPage.message4')
  } finally { actionBusy.value = false }
}
function requery(action: AiAction) {
  draft.value = action.type === 'CREATE'
    ? t('user.AiChatPage.message5', { value1: action.target.seat.libraryName, value2: action.target.date, value3: action.target.startTime.slice(0, 5), value4: action.target.endTime.slice(0, 5) })
    : t('user.AiChatPage.message6', { value1: action.target.reservationId })
}

async function scrollDown() { await nextTick(); transcript.value?.scrollTo({ top: transcript.value.scrollHeight, behavior: 'smooth' }) }

async function initialize() {
  loading.value = true; error.value = ''
  try {
    enabled.value = (await aiApi.status()).data.data.enabled
    const saved = sessionStorage.getItem(storageKey)
    if (enabled.value && saved) {
      try {
        const conversation = (await aiApi.get(saved)).data.data
        conversationId.value = conversation.id
        messages.value = conversation.messages
        actions.value = conversation.actions || []
        if (conversation.generating) error.value = t('user.AiChatPage.message7')
      } catch (failure: any) {
        if (failure?.code !== 'A0410') throw failure
        sessionStorage.removeItem(storageKey)
      }
    }
    const savedAction = sessionStorage.getItem(actionStorageKey)
    if (savedAction) {
      try { rememberAction((await aiApi.getAction(savedAction)).data.data) }
      catch (failure: any) { if (failure?.code === 'A0410') sessionStorage.removeItem(actionStorageKey); else throw failure }
    }
  } catch (failure: any) { error.value = failure?.message || t('user.AiChatPage.message8') }
  finally { loading.value = false; scrollDown() }
}

async function send() {
  if (!canSend.value) return
  const text = draft.value.trim()
  busy.value = true; error.value = ''; requestId.value = ''
  controller = new AbortController()
  const signal = controller.signal
  let reply: (typeof messages.value)[number] | undefined
  try {
    if (!conversationId.value) {
      const conversation = (await aiApi.create()).data.data
      if (disposed || signal.aborted) { await aiApi.remove(conversation.id); return }
      conversationId.value = conversation.id
      sessionStorage.setItem(storageKey, conversation.id)
    }
    messages.value.push({ role: 'user', content: text })
    messages.value.push({ role: 'assistant', content: '', incomplete: true })
    reply = messages.value[messages.value.length - 1]!
    draft.value = ''; scrollDown()
    await streamAiMessage(conversationId.value, text, signal, event => {
      if (event.event === 'start') requestId.value = String(event.data.requestId)
      if (event.event === 'delta') { reply!.content += String(event.data.text || ''); scrollDown() }
      if (event.event === 'tool_result') { (reply!.results ||= []).push(event.data as unknown as AiQueryResult); scrollDown() }
      if (event.event === 'knowledge_sources') { reply!.knowledge = event.data as unknown as KnowledgeEvidence; scrollDown() }
      if (event.event === 'action_proposed') rememberAction(event.data as unknown as AiAction)
      if (event.event === 'done') reply!.incomplete = false
    })
  } catch (failure: any) {
    if (!signal.aborted) {
      error.value = failure?.message || t('user.AiChatPage.message9')
      draft.value = text
      if (failure?.code === 'A0410') {
        conversationId.value = ''; sessionStorage.removeItem(storageKey)
      }
    }
  } finally {
    busy.value = false; controller = undefined; requestId.value = ''; scrollDown()
  }
}

async function stop() {
  if (stopping.value) return
  stopping.value = true
  const id = conversationId.value, pending = requestId.value
  controller?.abort()
  try { if (id && pending) await aiApi.cancel(id, pending) }
  catch (failure: any) { if (!disposed) error.value = failure?.message || t('user.AiChatPage.message10') }
  finally { stopping.value = false }
}

async function newConversation() {
  if (busy.value || stopping.value || actionBusy.value) return
  loading.value = true; error.value = ''
  try {
    for (const action of actions.value.filter(action => action.status === 'PENDING')) await aiApi.dismissAction(action.id)
    if (conversationId.value) {
      try { await aiApi.remove(conversationId.value) }
      catch (failure: any) { if (failure?.code !== 'A0410') throw failure }
    }
    conversationId.value = ''; messages.value = []; draft.value = ''; actions.value = []
    sessionStorage.removeItem(storageKey)
    sessionStorage.removeItem(actionStorageKey)
  } catch (failure: any) { error.value = failure?.message || t('user.AiChatPage.message11') }
  finally { loading.value = false }
}

let localeRevision = 0
watch([appLocale, actionBusy], async () => {
  const version = ++localeRevision
  if (actionBusy.value) return
  const snapshot = actions.value
  const refreshed = await Promise.all(snapshot.map(async action => {
    try { return (await aiApi.getAction(action.id)).data.data } catch { return action }
  }))
  if (disposed || version !== localeRevision || actionBusy.value) return
  refreshed.forEach((action, i) => {
    if (actions.value.find(a => a.id === action.id) === snapshot[i]) rememberAction(action)
  })
})

onMounted(initialize)
onUnmounted(() => { disposed = true; void stop() })
</script>

<template>
  <UserLayout>
    <main class="max-w-5xl mx-auto w-full px-4 pb-6 sm:py-4">
      <div class="flex items-start justify-between gap-3 mb-5">
        <div>
          <p class="text-xs font-medium tracking-widest text-accent-600 mb-1">LIBSEAT</p>
          <h1 class="font-display text-2xl sm:text-3xl font-bold text-surface-900">{{ t('user.AiChatPage.h1') }}</h1>
          <p class="text-sm text-surface-500 mt-2">{{ t('user.AiChatPage.p') }}</p>
        </div>
        <AppButton variant="secondary" size="sm" :disabled="busy || stopping || loading || actionBusy || !enabled" @click="newConversation">
          <PlusIcon class="w-4 h-4" /><span class="whitespace-nowrap">{{ t('user.AiChatPage.span') }}</span>
        </AppButton>
      </div>

      <section class="bg-white border border-surface-200 rounded-card shadow-sm overflow-hidden">
        <div class="px-4 sm:px-6 py-3 border-b border-surface-100 flex items-center gap-2 text-xs text-surface-500">
          <span class="w-1.5 h-1.5 rounded-full" :class="enabled ? 'bg-success-500' : 'bg-surface-400'" />
          {{ enabled ? t('user.AiChatPage.text') : loading ? t('user.AiChatPage.text2') : t('user.AiChatPage.text3') }}
          <span class="ml-auto">{{ t('user.AiChatPage.span2') }}</span>
        </div>

        <div ref="transcript" class="h-[clamp(16rem,calc(100dvh-30rem),35rem)] overflow-y-auto px-4 sm:px-6 py-6 space-y-6" :aria-label="t('user.AiChatPage.arialabel')" aria-live="polite" :aria-busy="busy">
          <div v-if="!messages.length" class="h-full flex flex-col items-center justify-center text-center max-w-md mx-auto">
            <div class="w-12 h-12 rounded-xl bg-primary-50 text-primary-600 flex items-center justify-center mb-4"><ChatBubbleLeftRightIcon class="w-6 h-6" /></div>
            <h2 class="font-display text-lg font-semibold text-surface-800">{{ loading ? t('user.AiChatPage.text4') : enabled ? t('user.AiChatPage.text5') : t('user.AiChatPage.text6') }}</h2>
            <p class="text-sm text-surface-500 leading-6 mt-2">{{ enabled ? t('user.AiChatPage.text7') : t('user.AiChatPage.text8') }}</p>
            <button v-if="enabled" class="mt-5 text-sm border border-surface-200 rounded-button px-3 py-2 text-primary-700 hover:bg-primary-50 focus-visible:outline-2 focus-visible:outline-primary-500" @click="draft = t('user.AiChatPage.on')">{{ t('user.AiChatPage.button') }}</button>
          </div>
          <article v-for="(message, index) in messages" :key="index" class="flex" :class="message.role === 'user' ? 'justify-end' : 'justify-start'">
            <div class="max-w-[90%] sm:max-w-[80%] min-w-0">
              <p class="text-xs mb-2 text-surface-400" :class="message.role === 'user' && 'text-right'">{{ message.role === 'user' ? t('user.AiChatPage.text9') : t('user.AiChatPage.text10') }}</p>
              <div class="rounded-xl px-4 py-3 text-sm leading-7 whitespace-pre-wrap break-words [overflow-wrap:anywhere]" :class="message.role === 'user' ? 'bg-primary-600 text-white' : 'bg-surface-50 text-surface-800 border border-surface-100'">{{ message.content || (busy && index === messages.length - 1 ? t('user.AiChatPage.text11') : t('user.AiChatPage.text12')) }}</div>
              <AiQueryCard v-for="result in message.results || []" :key="result.id" :result="result" :allow-actions="enabled && !busy && !stopping && !loading && !actionBusy && !message.incomplete" @prepare="prepareAction" />
              <KnowledgeSources v-if="message.knowledge" :evidence="message.knowledge" />
              <p v-if="message.incomplete && !busy" class="text-xs text-warning-700 mt-2">{{ t('user.AiChatPage.p2') }}</p>
            </div>
          </article>
          <AiActionCard v-for="action in actions" :key="action.id" :action="action" :busy="actionBusy" :enabled="enabled" @confirm="id => updateAction(id, 'confirm')" @dismiss="id => updateAction(id, 'dismiss')" @refresh="id => updateAction(id, 'refresh')" @requery="requery" />
        </div>

        <div v-if="error" role="alert" class="mx-4 sm:mx-6 mb-3 px-3 py-2 bg-danger-50 text-danger-700 text-sm rounded-lg flex gap-3 items-start">
          <span class="flex-1 break-words">{{ error }}</span>
          <button v-if="!enabled && !loading" class="underline shrink-0" @click="initialize">{{ t('user.AiChatPage.button2') }}</button>
        </div>
        <form class="border-t border-surface-100 p-4 sm:p-5" @submit.prevent="send">
          <label for="ai-message" class="sr-only">{{ t('user.AiChatPage.label') }}</label>
          <textarea id="ai-message" v-model="draft" rows="3" maxlength="2000" :disabled="!enabled || loading || busy || actionBusy" :placeholder="t('user.AiChatPage.placeholder')" class="w-full resize-none rounded-input border border-surface-200 px-3 py-2 text-sm leading-6 outline-none focus:border-primary-400 focus:ring-2 focus:ring-primary-100 disabled:bg-surface-50 disabled:cursor-not-allowed" />
          <div class="flex items-center justify-between gap-3 mt-3">
            <p class="text-xs text-surface-400">{{ draft.length }} / 2000</p>
            <AppButton v-if="busy || stopping" variant="secondary" size="sm" :disabled="stopping" @click="stop"><StopIcon class="w-4 h-4" />{{ t('user.AiChatPage.AppButton') }}</AppButton>
            <AppButton v-else type="submit" size="sm" :disabled="!canSend"><PaperAirplaneIcon class="w-4 h-4" />{{ t('user.AiChatPage.AppButton2') }}</AppButton>
          </div>
        </form>
      </section>
      <p class="text-xs text-surface-400 mt-3 leading-5">{{ t('user.AiChatPage.p3') }}</p>
    </main>
  </UserLayout>
</template>
