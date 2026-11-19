<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, reactive, watch, computed } from 'vue'
import AppCard from '@/components/common/AppCard.vue'
import AppButton from '@/components/common/AppButton.vue'
import { adminLibrariesApi } from '@/api/admin/libraries'
import type { Library } from '@/types/api'
import { adminSystemApi } from '@/api/admin/system'
import { useToast } from 'vue-toastification'

const toast = useToast()
const loading = ref(true)
const saving = ref(false)
const loadError = ref('')
const loadedScope = ref<string | null>(null)
let loadSequence = 0
onBeforeUnmount(() => { loadSequence++ })
const rules = reactive({
  openTimeStart: '', openTimeEnd: '',
  advanceDaysMax: 7, singleMinMinutes: 30, singleMaxHours: 4, dailyMaxHours: 8,
  checkinEarlyMinutes: 10, checkinLateMinutes: 15,
  noShowThreshold: 3, suspendDays: 7,
})

const scope = ref('')
const canWrite = computed(() => !loading.value && !saving.value && loadedScope.value === scope.value && !loadError.value)
const inherited = ref(false)
const libraries = ref<Library[]>([])
onMounted(async () => { try { libraries.value = (await adminLibrariesApi.list()).data.data } catch (e: any) { toast.error(e?.message || '图书馆加载失败') } })
async function load() {
  const requestedScope = scope.value
  const sequence = ++loadSequence
  loadedScope.value = null
  loadError.value = ''
  loading.value = true
  try {
    const res = requestedScope ? await adminSystemApi.getLibraryRules(requestedScope) : await adminSystemApi.getRules()
    if (sequence !== loadSequence || requestedScope !== scope.value) return
    const d = res.data.data
    inherited.value = !!requestedScope && !d.libraryId
    Object.assign(rules, {
      openTimeStart: d.openTimeStart,
      openTimeEnd: d.openTimeEnd,
      advanceDaysMax: d.advanceDaysMax,
      singleMinMinutes: d.singleMinMinutes,
      singleMaxHours: d.singleMaxHours,
      dailyMaxHours: d.dailyMaxHours,
      checkinEarlyMinutes: d.checkinEarlyMinutes,
      checkinLateMinutes: d.checkinLateMinutes,
      noShowThreshold: d.noShowThreshold,
      suspendDays: d.suspendDays,
    })
    loadedScope.value = requestedScope
  } catch (e: any) {
    if (sequence === loadSequence) loadError.value = e?.message || '加载失败'
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}
watch(scope, () => { void load() }, { immediate: true })
async function resetOverride() {
  if (!canWrite.value || !scope.value || !confirm('删除该馆独立规则，恢复使用全局规则？')) return
  const target = scope.value
  saving.value = true
  try { await adminSystemApi.deleteLibraryRules(target); toast.success('已恢复全局规则'); await load() }
  catch (e: any) { toast.error(e?.message || '操作失败') }
  finally { saving.value = false }
}

async function save() {
  if (!canWrite.value) return
  const target = scope.value
  const payload = { ...rules }
  saving.value = true
  try {
    if (target) await adminSystemApi.updateLibraryRules(target, payload)
    else await adminSystemApi.updateRules(payload)
    await load()
    toast.success('规则已保存')
  } catch (e: any) {
    toast.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

const fields = [
  { key: 'openTimeStart', label: '开馆时间', type: 'time', unit: '' },
  { key: 'openTimeEnd', label: '闭馆时间', type: 'time', unit: '' },
  { key: 'advanceDaysMax', label: '最大提前预约天数', type: 'number', unit: '天' },
  { key: 'singleMinMinutes', label: '单次最短时长', type: 'number', unit: '分钟' },
  { key: 'singleMaxHours', label: '单次最长时长', type: 'number', unit: '小时' },
  { key: 'dailyMaxHours', label: '每日最长累计时长', type: 'number', unit: '小时' },
  { key: 'checkinEarlyMinutes', label: '签到可提前', type: 'number', unit: '分钟' },
  { key: 'checkinLateMinutes', label: '签到可延迟', type: 'number', unit: '分钟' },
  { key: 'noShowThreshold', label: '爽约阈值', type: 'number', unit: '次' },
  { key: 'suspendDays', label: '爽约暂停天数', type: 'number', unit: '天' },
] as const
</script>

<template>

    <div class="mb-4 max-w-lg flex gap-3 items-center"><select v-model="scope" aria-label="规则范围" :disabled="saving" class="input-field"><option value="">全局默认规则</option><option v-for="lib in libraries" :key="lib.id" :value="lib.id">{{ lib.name }}</option></select><AppButton v-if="scope && !inherited" :disabled="!canWrite" variant="secondary" @click="resetOverride">恢复全局</AppButton></div>
    <p v-if="loadedScope === scope && inherited" class="mb-3 text-sm text-surface-500">当前继承全局规则，保存后为该馆创建独立规则。</p>
    <!-- 骨架加载 -->
    <div v-if="loading" class="skeleton h-96 rounded-2xl max-w-lg" />

    <div v-else-if="loadError" role="alert" class="max-w-lg text-danger-600">
      <p>{{ loadError }}</p><AppButton variant="secondary" @click="load">重试</AppButton>
    </div>
    <div v-else-if="loadedScope === scope" class="max-w-lg animate-fade-in-up">
      <AppCard padding="lg">
        <h2 class="font-display text-lg font-semibold text-surface-900 mb-5">{{ scope ? '图书馆规则配置' : '全局规则配置' }}</h2>

        <div class="space-y-4">
          <div v-for="f in fields" :key="f.key" class="flex items-center gap-3">
            <label :for="`rule-${f.key}`" class="w-48 text-sm text-surface-700 shrink-0">{{ f.label }}</label>
            <div class="flex items-center gap-2 flex-1">
              <input
                :id="`rule-${f.key}`"
                v-model="(rules as any)[f.key]"
                :disabled="saving"
                :type="f.type"
                :min="f.type === 'number' ? 0 : undefined"
                class="input-field py-2 flex-1"
              />
              <span v-if="f.unit" class="text-sm text-surface-400 shrink-0 w-10">{{ f.unit }}</span>
            </div>
          </div>
        </div>
      </AppCard>

      <div class="mt-4 flex justify-end">
        <AppButton variant="primary" size="lg" :disabled="!canWrite" :loading="saving" @click="save">保存规则</AppButton>
      </div>
    </div>
</template>
