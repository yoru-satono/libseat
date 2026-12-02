<script setup lang="ts">
import { t } from '@/i18n'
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
onMounted(async () => { try { libraries.value = (await adminLibrariesApi.list()).data.data } catch (e: any) { toast.error(e?.message || t('admin.SystemRulesPage.message')) } })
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
    if (sequence === loadSequence) loadError.value = e?.message || t('admin.SystemRulesPage.message2')
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}
watch(scope, () => { void load() }, { immediate: true })
async function resetOverride() {
  if (!canWrite.value || !scope.value || !confirm(t('admin.SystemRulesPage.message3'))) return
  const target = scope.value
  saving.value = true
  try { await adminSystemApi.deleteLibraryRules(target); toast.success(t('admin.SystemRulesPage.message4')); await load() }
  catch (e: any) { toast.error(e?.message || t('admin.SystemRulesPage.message5')) }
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
    toast.success(t('admin.SystemRulesPage.message6'))
  } catch (e: any) {
    toast.error(e?.message || t('admin.SystemRulesPage.message7'))
  } finally {
    saving.value = false
  }
}

const fields = computed(() => ([
  { key: 'openTimeStart', label: t('admin.SystemRulesPage.label'), type: 'time', unit: '' },
  { key: 'openTimeEnd', label: t('admin.SystemRulesPage.label2'), type: 'time', unit: '' },
  { key: 'advanceDaysMax', label: t('admin.SystemRulesPage.label3'), type: 'number', unit: t('admin.SystemRulesPage.unit') },
  { key: 'singleMinMinutes', label: t('admin.SystemRulesPage.label4'), type: 'number', unit: t('admin.SystemRulesPage.unit2') },
  { key: 'singleMaxHours', label: t('admin.SystemRulesPage.label5'), type: 'number', unit: t('admin.SystemRulesPage.unit3') },
  { key: 'dailyMaxHours', label: t('admin.SystemRulesPage.label6'), type: 'number', unit: t('admin.SystemRulesPage.unit3') },
  { key: 'checkinEarlyMinutes', label: t('admin.SystemRulesPage.label7'), type: 'number', unit: t('admin.SystemRulesPage.unit2') },
  { key: 'checkinLateMinutes', label: t('admin.SystemRulesPage.label8'), type: 'number', unit: t('admin.SystemRulesPage.unit2') },
  { key: 'noShowThreshold', label: t('admin.SystemRulesPage.label9'), type: 'number', unit: t('admin.SystemRulesPage.unit4') },
  { key: 'suspendDays', label: t('admin.SystemRulesPage.label10'), type: 'number', unit: t('admin.SystemRulesPage.unit') },
] as const))
</script>

<template>

    <div class="mb-4 max-w-lg flex gap-3 items-center"><select v-model="scope" :aria-label="t('admin.SystemRulesPage.arialabel')" :disabled="saving" class="input-field"><option value="">{{ t('admin.SystemRulesPage.option') }}</option><option v-for="lib in libraries" :key="lib.id" :value="lib.id">{{ lib.name }}</option></select><AppButton v-if="scope && !inherited" :disabled="!canWrite" variant="secondary" @click="resetOverride">{{ t('admin.SystemRulesPage.AppButton') }}</AppButton></div>
    <p v-if="loadedScope === scope && inherited" class="mb-3 text-sm text-surface-500">{{ t('admin.SystemRulesPage.p') }}</p>
    <!-- 骨架加载 -->
    <div v-if="loading" class="skeleton h-96 rounded-2xl max-w-lg" />

    <div v-else-if="loadError" role="alert" class="max-w-lg text-danger-600">
      <p>{{ loadError }}</p><AppButton variant="secondary" @click="load">{{ t('admin.SystemRulesPage.AppButton2') }}</AppButton>
    </div>
    <div v-else-if="loadedScope === scope" class="max-w-lg animate-fade-in-up">
      <AppCard padding="lg">
        <h2 class="font-display text-lg font-semibold text-surface-900 mb-5">{{ scope ? t('admin.SystemRulesPage.text') : t('admin.SystemRulesPage.text2') }}</h2>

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
        <AppButton variant="primary" size="lg" :disabled="!canWrite" :loading="saving" @click="save">{{ t('admin.SystemRulesPage.AppButton3') }}</AppButton>
      </div>
    </div>
</template>
