<script setup lang="ts">
import { t } from '@/i18n'
import { ref, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AuthLayout from '@/layouts/AuthLayout.vue'
import { authApi } from '@/api/auth'

const route = useRoute()
const router = useRouter()
const state = ref<'loading' | 'success' | 'error'>('loading')
const message = ref('')

onMounted(async () => {
  const token = route.query.token as string
  if (!token) { state.value = 'error'; message.value = t('auth.EmailConfirmPage.message'); return }
  try {
    await authApi.confirmEmail(token)
    state.value = 'success'
    setTimeout(() => router.push('/profile'), 2000)
  } catch (e: any) {
    state.value = 'error'
    message.value = e?.message || t('auth.EmailConfirmPage.message2')
  }
})
</script>

<template>
  <AuthLayout>
    <div class="text-center py-6">
      <!-- 加载中 -->
      <div v-if="state === 'loading'" class="space-y-3">
        <div class="w-10 h-10 border-2 border-primary-200 border-t-primary-500 rounded-full animate-spin mx-auto" />
        <p class="text-surface-500 text-sm">{{ t('auth.EmailConfirmPage.p') }}</p>
      </div>

      <!-- 成功 -->
      <div v-else-if="state === 'success'" class="animate-scale-in">
        <div class="w-14 h-14 bg-success-50 rounded-full flex items-center justify-center mx-auto mb-4">
          <svg class="w-7 h-7 text-success-500" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24">
            <path stroke-linecap="round" stroke-linejoin="round" d="M4.5 12.75l6 6 9-13.5" />
          </svg>
        </div>
        <p class="font-semibold text-surface-900 text-lg font-display">{{ t('auth.EmailConfirmPage.p2') }}</p>
        <p class="text-sm text-surface-500 mt-1">{{ t('auth.EmailConfirmPage.p3') }}</p>
      </div>

      <!-- 失败 -->
      <div v-else class="animate-fade-in">
        <div class="w-14 h-14 bg-danger-50 rounded-full flex items-center justify-center mx-auto mb-4">
          <svg class="w-7 h-7 text-danger-500" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24">
            <path stroke-linecap="round" stroke-linejoin="round" d="M6 18L18 6M6 6l12 12" />
          </svg>
        </div>
        <p class="font-semibold text-surface-900 text-lg font-display">{{ t('auth.EmailConfirmPage.p4') }}</p>
        <p class="text-sm text-surface-500 mt-1">{{ message }}</p>
        <RouterLink to="/profile" class="mt-5 inline-block">
          <span class="px-5 py-2 text-sm font-medium bg-primary-600 text-white rounded-button hover:bg-primary-700 transition-colors">{{ t('auth.EmailConfirmPage.span') }}</span>
        </RouterLink>
      </div>
    </div>
  </AuthLayout>
</template>
