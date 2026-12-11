<script setup lang="ts">
import { ApiError } from '@/api/http'
import { t } from '@/i18n'
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import AuthLayout from '@/layouts/AuthLayout.vue'
import { authApi } from '@/api/auth'
import { useToast } from 'vue-toastification'
import AppButton from '@/components/common/AppButton.vue'

const router = useRouter()
const toast = useToast()

const form = ref({
  userNo: '', realName: '', email: '', password: '', phone: '', department: '',
})
const loading = ref(false)
const error = ref('')
const invalidFields = ref<string[]>([])

const ERROR_MSG = computed<Record<string, string>>(() => ({
  A0500: t('auth.RegisterPage.A0500'),
  A0501: t('auth.RegisterPage.A0501'),
  A0400: t('auth.RegisterPage.A0400'),
}))

// 密码强度指示器
const passwordStrength = computed(() => {
  const pw = form.value.password
  if (!pw) return null
  let score = 0
  if (pw.length >= 8) score++
  if (pw.length >= 12) score++
  if (/[a-zA-Z]/.test(pw) && /\d/.test(pw)) score++
  if (/[^a-zA-Z0-9]/.test(pw)) score++
  if (score <= 1) return { level: t('auth.RegisterPage.level'), color: 'bg-danger-400', width: 'w-1/4' }
  if (score === 2) return { level: t('auth.RegisterPage.level2'), color: 'bg-warning-400', width: 'w-2/4' }
  if (score === 3) return { level: t('auth.RegisterPage.level3'), color: 'bg-accent-400', width: 'w-3/4' }
  return { level: t('auth.RegisterPage.level4'), color: 'bg-success-400', width: 'w-full' }
})

async function submit() {
  error.value = ''
  invalidFields.value = []
  loading.value = true
  try {
    await authApi.register({
      userNo: form.value.userNo.trim(),
      realName: form.value.realName.trim(),
      email: form.value.email.trim(),
      password: form.value.password,
      phone: form.value.phone || undefined,
      department: form.value.department || undefined,
    })
    toast.success(t('auth.RegisterPage.message'))
    router.push('/login')
  } catch (e: any) {
    invalidFields.value = e instanceof ApiError ? (e.fieldErrors ?? []).map(issue => issue.field) : []
    error.value = ERROR_MSG.value[e?.code] || e?.message || t('auth.RegisterPage.message2')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <AuthLayout>
    <h2 class="font-display text-xl font-semibold text-surface-900 mb-6">{{ t('auth.RegisterPage.h2') }}</h2>

    <form @submit.prevent="submit" class="space-y-3">
      <div class="grid grid-cols-2 gap-3">
        <div>
          <label class="block text-sm font-medium text-surface-700 mb-1">{{ t('auth.RegisterPage.label') }} <span class="text-danger-500">*</span></label>
          <input v-model="form.userNo" :aria-invalid="invalidFields.includes('userNo') || undefined" @input="invalidFields = invalidFields.filter(field => field !== 'userNo')" type="text" placeholder="S20240001" class="input-field" required />
        </div>
        <div>
          <label class="block text-sm font-medium text-surface-700 mb-1">{{ t('auth.RegisterPage.label2') }} <span class="text-danger-500">*</span></label>
          <input v-model="form.realName" :aria-invalid="invalidFields.includes('realName') || undefined" @input="invalidFields = invalidFields.filter(field => field !== 'realName')" type="text" class="input-field" required />
        </div>
      </div>
      <div>
        <label class="block text-sm font-medium text-surface-700 mb-1">{{ t('auth.RegisterPage.label3') }} <span class="text-danger-500">*</span></label>
        <input v-model="form.email" :aria-invalid="invalidFields.includes('email') || undefined" @input="invalidFields = invalidFields.filter(field => field !== 'email')" type="email" class="input-field" required />
      </div>
      <div>
        <label class="block text-sm font-medium text-surface-700 mb-1">{{ t('auth.RegisterPage.label4') }} <span class="text-danger-500">*</span></label>
        <input v-model="form.password" :aria-invalid="invalidFields.includes('password') || undefined" @input="invalidFields = invalidFields.filter(field => field !== 'password')" type="password" :placeholder="t('auth.RegisterPage.placeholder')"
          class="input-field" minlength="8" required />
        <!-- 密码强度指示器 -->
        <div v-if="passwordStrength && form.password" class="mt-1.5 flex items-center gap-2">
          <div class="flex-1 h-1 bg-surface-200 rounded-full overflow-hidden">
            <div class="h-full rounded-full transition-all duration-300" :class="[passwordStrength.color, passwordStrength.width]" />
          </div>
          <span class="text-xs text-surface-500">{{ passwordStrength.level }}</span>
        </div>
      </div>
      <div class="grid grid-cols-2 gap-3">
        <div>
          <label class="block text-sm font-medium text-surface-700 mb-1">{{ t('auth.RegisterPage.label5') }}</label>
          <input v-model="form.phone" :aria-invalid="invalidFields.includes('phone') || undefined" @input="invalidFields = invalidFields.filter(field => field !== 'phone')" type="tel" class="input-field" />
        </div>
        <div>
          <label class="block text-sm font-medium text-surface-700 mb-1">{{ t('auth.RegisterPage.label6') }}</label>
          <input v-model="form.department" :aria-invalid="invalidFields.includes('department') || undefined" @input="invalidFields = invalidFields.filter(field => field !== 'department')" type="text" class="input-field" />
        </div>
      </div>

      <!-- 错误提示 -->
      <div v-if="error" class="flex items-center gap-2 bg-danger-50 border border-danger-200 rounded-lg px-3 py-2.5 text-sm text-danger-600">
        <svg class="w-4 h-4 shrink-0" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24">
          <path stroke-linecap="round" stroke-linejoin="round" d="M12 9v3.75m9-.75a9 9 0 11-18 0 9 9 0 0118 0zm-9 3.75h.008v.008H12v-.008z" />
        </svg>
        <span>{{ error }}</span>
      </div>

      <AppButton type="submit" variant="primary" :loading="loading" full-width size="lg">
        {{ t('auth.RegisterPage.AppButton') }}
      </AppButton>
    </form>

    <p class="mt-4 text-center text-sm text-surface-500">
      {{ t('auth.RegisterPage.p') }}<RouterLink to="/login" class="text-primary-600 hover:text-primary-700 font-medium transition-colors">{{ t('auth.RegisterPage.RouterLink') }}</RouterLink>
    </p>
  </AuthLayout>
</template>
