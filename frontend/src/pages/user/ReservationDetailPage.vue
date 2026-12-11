<script setup lang="ts">
import { displayLabel } from '@/i18n/display'
import { computed } from 'vue'
import { t } from '@/i18n'
import { ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeftIcon, CalendarIcon, ClockIcon, MapPinIcon } from '@heroicons/vue/24/outline'
import UserLayout from '@/layouts/UserLayout.vue'
import AppBadge from '@/components/common/AppBadge.vue'
import AppModal from '@/components/common/AppModal.vue'
import AppButton from '@/components/common/AppButton.vue'
import { reservationsApi } from '@/api/reservations'
import { useToast } from 'vue-toastification'
import type { Reservation } from '@/types/api'

const route = useRoute()
const router = useRouter()
const toast = useToast()
const reservation = ref<Reservation | null>(null)
const loading = ref(true)
const checkoutModal = ref(false)
const checkoutLoading = ref(false)
const cancelModal = ref(false)
const cancelReason = ref('')
const renewModal = ref(false)
const renewTime = ref('')
const renewLoading = ref(false)

watch(() => route.params.id, async () => {
  loading.value = true
  try {
    const res = await reservationsApi.get(route.params.id as string)
    reservation.value = res.data.data
  } catch (e: any) {
    toast.error(e?.message || t('user.ReservationDetailPage.message'))
    router.back()
  } finally {
    loading.value = false
  }
}, { immediate: true })

async function doCheckout() {
  if (!reservation.value) return
  checkoutLoading.value = true
  try { const res = await reservationsApi.checkout(reservation.value.id); reservation.value = res.data.data; checkoutModal.value = false; toast.success(t('user.ReservationDetailPage.message2')) }
  catch (e: any) { toast.error(e?.message || t('user.ReservationDetailPage.message3')) }
  finally { checkoutLoading.value = false }
}

async function doCancel() {
  if (!reservation.value) return
  try {
    await reservationsApi.cancel(reservation.value.id, cancelReason.value || undefined)
    toast.success(t('user.ReservationDetailPage.message4'))
    const res = await reservationsApi.get(reservation.value.id)
    reservation.value = res.data.data
    cancelModal.value = false
  } catch (e: any) {
    toast.error(e?.message || t('user.ReservationDetailPage.message5'))
  }
}

async function doRenew() {
  if (!reservation.value || !renewTime.value) return
  renewLoading.value = true
  try {
    const res = await reservationsApi.renew(reservation.value.id, renewTime.value)
    toast.success(t('user.ReservationDetailPage.message6'))
    router.push(`/reservations/${res.data.data.id}`)
    renewModal.value = false
  } catch (e: any) {
    toast.error(e?.message || t('user.ReservationDetailPage.message7'))
  } finally {
    renewLoading.value = false
  }
}

const AREA_LABEL = computed<Record<string, string>>(() => ({ QUIET: t('user.ReservationDetailPage.QUIET'), DISCUSSION: t('user.ReservationDetailPage.DISCUSSION'), COMPUTER: t('user.ReservationDetailPage.COMPUTER') }))
</script>

<template>
  <UserLayout>
    <div class="max-w-lg mx-auto">
      <!-- 返回按钮 -->
      <button @click="router.back()" class="inline-flex items-center gap-1.5 text-sm text-surface-500 hover:text-surface-700 mb-4 transition-colors">
        <ArrowLeftIcon class="w-4 h-4" /> {{ t('user.ReservationDetailPage.button') }}
      </button>

      <!-- 骨架加载 -->
      <div v-if="loading" class="skeleton h-64 rounded-2xl" />

      <!-- 详情卡片 -->
      <div v-else-if="reservation" class="card overflow-hidden animate-fade-in-up">
        <!-- 头部 -->
        <div class="bg-gradient-to-br from-primary-50 to-surface-50 p-5 border-b border-surface-100">
          <div class="flex items-start justify-between">
            <div>
              <h2 class="font-display text-lg font-bold text-surface-900">{{ reservation.seatNo }}</h2>
              <p class="text-sm text-surface-600">{{ reservation.libraryName }} · {{ t('common.display.floor', { value: reservation.floor }) }} · {{ AREA_LABEL[reservation.area] }}</p>
            </div>
            <AppBadge :status="reservation.status" />
          </div>
        </div>

        <!-- 详情区 -->
        <div class="p-5 space-y-3.5">
          <div class="flex items-center gap-3 text-sm">
            <div class="w-8 h-8 rounded-lg bg-primary-50 flex items-center justify-center shrink-0">
              <CalendarIcon class="w-4 h-4 text-primary-500" />
            </div>
            <span class="text-surface-700 font-medium">{{ reservation.date }}</span>
          </div>
          <div class="flex items-center gap-3 text-sm">
            <div class="w-8 h-8 rounded-lg bg-accent-50 flex items-center justify-center shrink-0">
              <ClockIcon class="w-4 h-4 text-accent-500" />
            </div>
            <span class="text-surface-700 font-medium">{{ reservation.startTime }} – {{ reservation.endTime }}</span>
          </div>

          <!-- 签到时间 -->
          <div v-if="reservation.checkinAt" class="flex items-center gap-3 text-sm ml-11">
            <span class="text-surface-500">{{ t('user.ReservationDetailPage.span') }}</span>
            <span class="text-success-600 font-medium">{{ reservation.checkinAt }}</span>
          </div>

          <!-- 取消原因 -->
          <div v-if="reservation.cancelReason" class="bg-surface-50 rounded-lg px-3 py-2.5 text-sm text-surface-600 ml-11">
            {{ t('user.ReservationDetailPage.div') }}{{ reservation.cancelReasonType === 'USER' ? reservation.cancelReason : displayLabel('cancel', reservation.cancelReasonType, reservation.cancelReason) }}
          </div>

          <div class="text-xs text-surface-400 pt-2 border-t border-surface-100">
            {{ t('user.ReservationDetailPage.div2') }}{{ reservation.id }}
          </div>
        </div>

        <p v-if="reservation.completedAt" class="px-5 pb-3 text-sm">{{ t('user.ReservationDetailPage.p') }}{{ reservation.completedAt }}</p>
        <!-- 操作按钮 -->
        <div v-if="reservation.canCancel || reservation.canRenew || reservation.canCheckout" class="px-5 pb-5 flex gap-2 border-t border-surface-100 pt-4">
          <AppButton v-if="reservation.canCheckout" variant="secondary" class="flex-1" @click="checkoutModal = true">{{ t('user.ReservationDetailPage.AppButton') }}</AppButton>
          <AppButton v-if="reservation.canRenew" variant="accent" class="flex-1" @click="renewModal = true">{{ t('user.ReservationDetailPage.AppButton2') }}</AppButton>
          <AppButton v-if="reservation.canCancel" variant="danger" class="flex-1" @click="cancelModal = true">{{ t('user.ReservationDetailPage.AppButton3') }}</AppButton>
        </div>
      </div>
    </div>

    <AppModal :open="checkoutModal" :title="t('user.ReservationDetailPage.AppButton4')" @close="checkoutModal = false">
      <p>{{ t('user.ReservationDetailPage.p2') }}</p>
      <template #footer><AppButton :loading="checkoutLoading" @click="doCheckout">{{ t('user.ReservationDetailPage.AppButton4') }}</AppButton></template>
    </AppModal>
    <!-- 取消弹窗 -->
    <AppModal :open="cancelModal" :title="t('user.ReservationDetailPage.AppButton3')" @close="cancelModal = false">
      <div class="space-y-3">
        <p class="text-sm text-surface-600">{{ t('user.ReservationDetailPage.p3') }}</p>
        <textarea v-model="cancelReason" rows="2" :placeholder="t('user.ReservationDetailPage.placeholder')" class="input-field resize-none" />
      </div>
      <template #footer>
        <div class="flex gap-3">
          <AppButton variant="secondary" class="flex-1" @click="cancelModal = false">{{ t('user.ReservationDetailPage.button') }}</AppButton>
          <AppButton variant="danger" class="flex-1" @click="doCancel">{{ t('user.ReservationDetailPage.AppButton5') }}</AppButton>
        </div>
      </template>
    </AppModal>

    <!-- 续约弹窗 -->
    <AppModal :open="renewModal" :title="t('user.ReservationDetailPage.AppButton2')" @close="renewModal = false">
      <div class="space-y-3">
        <p class="text-sm text-surface-600">{{ t('user.ReservationDetailPage.p4') }}</p>
        <input v-model="renewTime" type="time" class="input-field" />
      </div>
      <template #footer>
        <div class="flex gap-3">
          <AppButton variant="secondary" class="flex-1" @click="renewModal = false">{{ t('user.ReservationDetailPage.button') }}</AppButton>
          <AppButton variant="accent" class="flex-1" :loading="renewLoading" :disabled="!renewTime" @click="doRenew">{{ t('user.ReservationDetailPage.AppButton6') }}</AppButton>
        </div>
      </template>
    </AppModal>
  </UserLayout>
</template>
