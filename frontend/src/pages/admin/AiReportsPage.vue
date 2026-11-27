<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowDownTrayIcon, ArrowLeftIcon, DocumentChartBarIcon } from '@heroicons/vue/24/outline'
import { reportsApi, previousWeek, type AiReport, type ReportRequest } from '@/api/admin/reports'
import { adminAiApi } from '@/api/admin/ai'
import { analyticsApi, type AnalyticsFilters } from '@/api/admin/analytics'
import { useAuthStore } from '@/stores/auth'
import AppButton from '@/components/common/AppButton.vue'
import AiReportDocument from '@/components/ai/AiReportDocument.vue'

const route = useRoute(), router = useRouter(), auth = useAuthStore()
const report = ref<AiReport | null>(null), items = ref<AiReport[]>([])
const weekStart = ref(previousWeek()), libraryId = ref(''), floor = ref(''), area = ref('')
const filters = ref<AnalyticsFilters>({ libraries: [], locations: [] }), enabled = ref(false)
const page = ref(1), totalPages = ref(0), error = ref(''), loading = ref(true), busy = ref(false), downloading = ref(false)
const detail = computed(() => typeof route.params.id === 'string' ? route.params.id : '')
const labels = { GENERATING: '生成中', READY: '已完成', FAILED: '生成失败' }
const storageKey = `libseat.ai.report.pending.${auth.currentUser?.id}`
let pending: ReportRequest | undefined, disposed = false, revision = 0, timer: ReturnType<typeof setTimeout> | undefined
try { const saved = sessionStorage.getItem(storageKey); if (saved) { pending = JSON.parse(saved); if (pending?.requestId && pending.weekStart) { weekStart.value = pending.weekStart; libraryId.value = pending.libraryId || ''; floor.value = pending.floor == null ? '' : String(pending.floor); area.value = pending.area || '' } else pending = undefined } } catch { sessionStorage.removeItem(storageKey) }
function failed(failure: any) {
  error.value = failure?.message || '周报暂时无法加载'
  if (failure?.code === 'A0301' || failure?.code === 'A0601' || failure?.code === 'A0602' || failure?.code === 'A0603') { report.value = null; items.value = []; clearTimeout(timer) }
}
async function load() {
  clearTimeout(timer); if (disposed || document.hidden) return
  const current = ++revision
  try {
    if (detail.value) { const value = (await reportsApi.get(detail.value)).data.data; if (current !== revision || disposed) return; report.value = value }
    else { const value = (await reportsApi.list(page.value)).data.data; if (current !== revision || disposed) return; items.value = value.items; totalPages.value = value.totalPages }
    error.value = ''
    if (report.value?.status === 'GENERATING' && detail.value || !detail.value && items.value.some(x => x.status === 'GENERATING')) timer = setTimeout(load, 2000)
  } catch (failure) { if (current === revision && !disposed) failed(failure) }
  finally { if (current === revision && !disposed) loading.value = false }
}
async function create(query?: ReportRequest) {
  if (busy.value) return
  const values = query ? { weekStart: query.weekStart, libraryId: query.libraryId ?? null, floor: query.floor ?? null, area: query.area ?? null } : { weekStart: weekStart.value, libraryId: libraryId.value || null, floor: floor.value === '' ? null : Number(floor.value), area: area.value || null }
  const same = !query && pending && pending.weekStart === values.weekStart && (pending.libraryId ?? null) === values.libraryId && (pending.floor ?? null) === values.floor && (pending.area ?? null) === values.area
  const request = { ...values, requestId: same ? pending!.requestId : crypto.randomUUID() }
  pending = request; sessionStorage.setItem(storageKey, JSON.stringify(request)); busy.value = true; error.value = ''
  try { const created = (await reportsApi.create(request)).data.data; pending = undefined; sessionStorage.removeItem(storageKey); if (!disposed) await router.push(`/admin/ai/reports/${created.id}`) }
  catch (failure) { failed(failure) }
  finally { busy.value = false }
}
async function download() {
  if (!report.value || downloading.value) return
  downloading.value = true
  try {
    const response = await reportsApi.pdf(report.value.id), url = URL.createObjectURL(response.data)
    const link = document.createElement('a'); link.href = url; link.download = `libseat-weekly-${report.value.query.weekStart}-${report.value.id}.pdf`; link.click(); setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (failure) { failed(failure) } finally { downloading.value = false }
}
async function remove() {
  if (!report.value || !window.confirm('删除这份周报？删除后无法恢复。')) return
  busy.value = true
  try { await reportsApi.remove(report.value.id); await router.push('/admin/ai/reports') } catch (failure) { failed(failure) } finally { busy.value = false }
}
function visibility() { if (!document.hidden) void load(); else clearTimeout(timer) }
watch(() => route.params.id, () => { revision++; report.value = null; loading.value = true; void load() })
onMounted(async () => {
  document.addEventListener('visibilitychange', visibility)
  await load()
  try { const state = (await adminAiApi.status()).data.data; enabled.value = state.enabled && state.analyticsEnabled; if (state.analyticsEnabled) filters.value = (await analyticsApi.filters()).data.data } catch { /* Saved reports remain available when generation services are unavailable. */ }
})
onUnmounted(() => { disposed = true; revision++; clearTimeout(timer); document.removeEventListener('visibilitychange', visibility) })
</script>
<template>
  <main class="max-w-6xl mx-auto min-w-0">
    <header class="flex flex-wrap items-end justify-between gap-4 mb-6">
      <div><p class="text-xs text-accent-600 tracking-widest font-semibold mb-2">LIBSEAT / 运营档案</p><h1 class="page-heading">运营周报</h1><p class="text-sm text-surface-500 mt-2">按周回顾变化，保留生成时的数据与来源。</p></div>
      <RouterLink v-if="detail" to="/admin/ai/reports" class="text-sm text-primary-700 flex items-center gap-2"><ArrowLeftIcon class="w-4 h-4"/>全部周报</RouterLink>
      <RouterLink v-else to="/admin/ai" class="text-sm text-primary-700 underline underline-offset-4">打开运营助手</RouterLink>
    </header>
    <p v-if="error" role="alert" class="mb-5 p-4 border border-red-200 rounded-lg bg-red-50 text-sm text-red-800">{{ error }} <button class="underline ml-3" @click="load">重新加载</button></p>
    <div v-if="loading" class="p-10 text-center text-surface-500" role="status">正在读取周报…</div>
    <template v-else-if="detail && report">
      <div class="flex flex-wrap gap-3 justify-between items-center mb-5"><span class="report-status" :class="report.status.toLowerCase()">{{ labels[report.status] }}</span><div class="flex flex-wrap gap-3"><AppButton v-if="report.status === 'READY'" size="sm" :disabled="downloading" @click="download"><ArrowDownTrayIcon class="w-4 h-4"/>{{ downloading ? '正在导出' : '下载 PDF' }}</AppButton><AppButton v-if="report.status === 'FAILED'" size="sm" :disabled="busy || !enabled" @click="create(report.query)">重新生成</AppButton><AppButton v-if="report.status !== 'GENERATING'" variant="secondary" size="sm" :disabled="busy" @click="remove">删除周报</AppButton></div></div>
      <div v-if="report.status === 'GENERATING'" class="state-panel" role="status"><DocumentChartBarIcon class="w-9 h-9 text-primary-500 mx-auto mb-4"/><h2 class="text-xl font-semibold">正在整理本周报告</h2><p class="text-sm text-surface-500 mt-3">正在核对发布快照并生成摘要。离开页面后仍会继续，可稍后回来看结果。</p><p class="text-xs text-surface-400 mt-4">{{ report.query.weekStart }} 起的一周</p></div>
      <div v-else-if="report.status === 'FAILED'" class="state-panel"><h2 class="text-xl font-semibold">这次报告未能完成</h2><p class="text-sm text-surface-500 mt-3">{{ report.failureMessage }}</p><p class="text-xs text-surface-400 mt-4">旧记录会保留，重新生成将创建一份新报告。</p></div>
      <AiReportDocument v-else :report="report"/>
    </template>
    <template v-else-if="!detail">
      <section class="bg-white border border-surface-200 rounded-xl p-5 sm:p-6 mb-8" aria-label="生成周报">
        <h2 class="font-semibold text-lg mb-4">生成一份周报</h2>
        <p v-if="!enabled" class="text-sm text-surface-500 mb-4">生成需要启用 AI 与分析连接；已保存的周报仍可查看和下载。</p>
        <form class="report-form" @submit.prevent="create()">
          <label>周一起始日期<input v-model="weekStart" type="date" required aria-label="周一起始日期"></label>
          <label>图书馆<select v-model="libraryId" aria-label="图书馆"><option value="">全部图书馆</option><option v-for="library in filters.libraries" :key="library.id" :value="library.id">{{ library.name }}</option></select></label>
          <label>楼层<input v-model="floor" type="number" min="-32768" max="32767" placeholder="全部楼层" aria-label="楼层"></label>
          <label>区域<select v-model="area" aria-label="区域"><option value="">全部区域</option><option value="QUIET">安静区</option><option value="DISCUSSION">讨论区</option><option value="COMPUTER">电脑区</option></select></label>
          <AppButton type="submit" :disabled="busy || !enabled">{{ busy ? '正在提交' : '生成周报' }}</AppButton>
        </form><p class="text-xs text-surface-400 mt-4 leading-5">选择已结束的周一至周日，与前一周比较。数据缺失会明确披露；报告仅本人可见。</p>
      </section>
      <div class="flex justify-between items-center mb-3"><h2 class="text-base font-semibold">我的周报</h2><button class="text-xs text-primary-700 underline" @click="load">刷新列表</button></div>
      <div v-if="!items.length" class="state-panel"><DocumentChartBarIcon class="w-9 h-9 text-surface-400 mx-auto mb-4"/><h3 class="text-lg font-semibold">还没有周报</h3><p class="text-sm text-surface-500 mt-2">选择一个已结束的自然周，开始整理第一份记录。</p></div>
      <ol v-else class="border border-surface-200 rounded-xl overflow-hidden bg-white divide-y divide-surface-100"><li v-for="item in items" :key="item.id"><RouterLink :to="`/admin/ai/reports/${item.id}`" class="flex flex-wrap items-center gap-4 px-5 py-5 hover:bg-primary-50 focus-visible:outline-2 focus-visible:outline-primary-500"><div class="flex-1 min-w-0"><p class="font-semibold text-surface-800">{{ item.query.weekStart }} 周报</p><p class="text-xs text-surface-500 mt-2">{{ item.provider }} · {{ new Date(item.createdAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' }) }}</p></div><span class="report-status" :class="item.status.toLowerCase()">{{ labels[item.status] }}</span><span class="text-surface-400" aria-hidden="true">→</span></RouterLink></li></ol>
      <div v-if="totalPages>1" class="flex justify-end gap-4 items-center mt-5 text-sm"><AppButton variant="secondary" size="sm" :disabled="page===1" @click="page--; load()">上一页</AppButton><span>{{ page }} / {{ totalPages }}</span><AppButton variant="secondary" size="sm" :disabled="page>=totalPages" @click="page++; load()">下一页</AppButton></div>
    </template>
  </main>
</template>
<style scoped>
@reference "../../assets/main.css";
.report-form { @apply flex flex-wrap items-end gap-4; }
.report-form label { @apply flex flex-col gap-2 text-xs text-surface-500 flex-1 min-w-32; }
.report-form input,.report-form select { @apply border border-surface-200 rounded-lg px-3 py-2.5 text-sm text-surface-800 w-full bg-white; }
.state-panel { @apply border border-surface-200 rounded-xl bg-white p-8 sm:p-14 text-center; }
.report-status { @apply inline-flex text-xs rounded-full px-3 py-1.5 bg-surface-100 text-surface-600 shrink-0; }
.report-status.ready { @apply bg-primary-50 text-primary-800; }
.report-status.failed { @apply bg-red-50 text-red-700; }
.report-status.generating { @apply bg-amber-50 text-amber-800; }
</style>
