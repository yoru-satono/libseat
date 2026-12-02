<script setup lang="ts">
import { ref } from 'vue'
import { useToast } from 'vue-toastification'
import { appLocale, t } from '@/i18n'
import { supportedLocales, type AppLocale } from '@/i18n/locale'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const toast = useToast()
const saving = ref(false)
const names: Record<AppLocale, string> = { 'zh-CN': '简体中文', 'en-US': 'English' }

async function changeLanguage(event: Event) {
  const select = event.target as HTMLSelectElement
  const requested = supportedLocales.find(locale => locale === select.value)
  if (!requested || saving.value) return
  saving.value = true
  try {
    await auth.setPreferredLocale(requested)
  } catch {
    toast.error(t('common.LanguageSelector.failure'))
  } finally {
    select.value = appLocale.value
    saving.value = false
  }
}
</script>

<template>
  <select :value="appLocale" :disabled="saving" :aria-label="t('common.LanguageSelector.label')"
    class="rounded-md border border-surface-200 bg-white px-1.5 py-1 text-xs text-surface-700"
    @change="changeLanguage">
    <option v-for="locale in supportedLocales" :key="locale" :value="locale" :lang="locale">{{ names[locale] }}</option>
  </select>
</template>
