<script setup lang="ts">
import { t } from '@/i18n'
import { ref, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AuthLayout from '@/layouts/AuthLayout.vue'
import { authApi } from '@/api/auth'
import { useToast } from 'vue-toastification'
import AppButton from '@/components/common/AppButton.vue'

const route = useRoute()
const router = useRouter()
const toast = useToast()
const token = ref('')
const newPassword = ref('')
const loading = ref(false)
const error = ref('')

onMounted(() => { token.value = route.query.token as string || '' })

async function submit() {
  error.value = ''
  loading.value = true
  try {
    await authApi.resetPassword(token.value, newPassword.value)
    toast.success(t('auth.ResetPasswordPage.message'))
    router.push('/login')
  } catch (e: any) {
    error.value = e?.message || t('auth.ResetPasswordPage.message2')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <AuthLayout>
    <h2 class="font-display text-xl font-semibold text-surface-900 mb-6">{{ t('auth.ResetPasswordPage.h2') }}</h2>
    <form @submit.prevent="submit" class="space-y-4">
      <div>
        <label class="block text-sm font-medium text-surface-700 mb-1.5">{{ t('auth.ResetPasswordPage.label') }}</label>
        <input v-model="newPassword" type="password" minlength="8" :placeholder="t('auth.ResetPasswordPage.placeholder')"
          class="input-field" required />
      </div>
      <div v-if="error" class="flex items-center gap-2 bg-danger-50 border border-danger-200 rounded-lg px-3 py-2.5 text-sm text-danger-600">
        <svg class="w-4 h-4 shrink-0" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24">
          <path stroke-linecap="round" stroke-linejoin="round" d="M12 9v3.75m9-.75a9 9 0 11-18 0 9 9 0 0118 0zm-9 3.75h.008v.008H12v-.008z" />
        </svg>
        <span>{{ error }}</span>
      </div>
      <AppButton type="submit" variant="primary" :loading="loading" :disabled="!token" full-width>
        {{ t('auth.ResetPasswordPage.AppButton') }}
      </AppButton>
    </form>
  </AuthLayout>
</template>
