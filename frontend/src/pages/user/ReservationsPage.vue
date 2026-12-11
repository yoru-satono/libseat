<script setup lang="ts">
import { computed } from 'vue'
import { t } from '@/i18n'
import { ref, onMounted, onUnmounted } from 'vue'
import UserLayout from '@/layouts/UserLayout.vue'
import ReservationCard from '@/components/reservations/ReservationCard.vue'
import AppPagination from '@/components/common/AppPagination.vue'
import AppEmptyState from '@/components/common/AppEmptyState.vue'
import AppModal from '@/components/common/AppModal.vue'
import AppButton from '@/components/common/AppButton.vue'
import { reservationsApi } from '@/api/reservations'
import { useToast } from 'vue-toastification'
import type { Reservation, ReservationStatus } from '@/types/api'

const toast = useToast()
const reservations = ref<Reservation[]>([])
const total = ref(0)
const totalPages = ref(1)
const loading = ref(false)
const page = ref(1)
const pageSize = 10
const activeTab = ref<ReservationStatus | 'ALL'>('ALL')

const tabs = computed<{ label: string; value: ReservationStatus | 'ALL' }[]>(() => ([
  { label: t('user.ReservationsPage.label'), value: 'ALL' },
  { label: t('user.ReservationsPage.label2'), value: 'ACTIVE' },
  { label: t('user.ReservationsPage.label3'), value: 'CHECKED_IN' },
  { label: t('user.ReservationsPage.label4'), value: 'COMPLETED' },
  { label: t('user.ReservationsPage.label5'), value: 'CANCELLED' },
  { label: t('user.ReservationsPage.label6'), value: 'NO_SHOW' },
]))

const cancelModal = ref(false)
const cancelId = ref('')
const cancelReason = ref('')
const cancelLoading = ref(false)

const renewModal = ref(false)
const renewId = ref('')
const renewTime = ref('')
const renewLoading = ref(false)

async function fetchReservations() {
  loading.value = true
  try {
    const res = await reservationsApi.list({
      status: activeTab.value === 'ALL' ? undefined : activeTab.value,
      page: page.value,
      pageSize,
    })
    reservations.value = res.data.data.items
    total.value = res.data.data.total
    totalPages.value = res.data.data.totalPages
  } catch {}
  loading.value = false
}

let poll: ReturnType<typeof setInterval> | undefined
onMounted(() => { fetchReservations(); poll = setInterval(fetchReservations, 60_000) })
onUnmounted(() => clearInterval(poll))
const checkoutId = ref<string | null>(null)
const checkoutLoading = ref(false)
async function confirmCheckout() {
  if (!checkoutId.value) return
  checkoutLoading.value = true
  try { await reservationsApi.checkout(checkoutId.value); checkoutId.value = null; toast.success(t('user.ReservationsPage.message')); await fetchReservations() }
  catch (e: any) { toast.error(e?.message || t('user.ReservationsPage.message2')) }
  finally { checkoutLoading.value = false }
}

function switchTab(tab: ReservationStatus | 'ALL') {
  activeTab.value = tab
  page.value = 1
  fetchReservations()
}

function openCancel(id: string) {
  cancelId.value = id; cancelReason.value = ''; cancelModal.value = true
}
async function confirmCancel() {
  cancelLoading.value = true
  try {
    await reservationsApi.cancel(cancelId.value, cancelReason.value || undefined)
    toast.success(t('user.ReservationsPage.message3'))
    cancelModal.value = false
    fetchReservations()
  } catch (e: any) {
    toast.error(e?.message || t('user.ReservationsPage.message4'))
  } finally {
    cancelLoading.value = false
  }
}

function openRenew(id: string) {
  renewId.value = id; renewTime.value = ''; renewModal.value = true
}
async function confirmRenew() {
  if (!renewTime.value) return
  renewLoading.value = true
  try {
    await reservationsApi.renew(renewId.value, renewTime.value)
    toast.success(t('user.ReservationsPage.message5'))
    renewModal.value = false
    fetchReservations()
  } catch (e: any) {
    toast.error(e?.message || t('user.ReservationsPage.message6'))
  } finally {
    renewLoading.value = false
  }
}

async function handleCheckin(id: string) {
  const qrToken = prompt(t('user.ReservationsPage.message7'))
  if (!qrToken) return
  try {
    await reservationsApi.checkin(id, qrToken)
    toast.success(t('user.ReservationsPage.message8'))
    fetchReservations()
  } catch (e: any) {
    toast.error(e?.message || t('user.ReservationsPage.message9'))
  }
}
</script>

<template>
  <UserLayout>
    <h1 class="page-heading mb-4">{{ t('user.ReservationsPage.h1') }}</h1>

    <!-- 状态标签栏 - 下划线风格 -->
    <div class="flex gap-0 overflow-x-auto border-b border-surface-200 mb-4">
      <button
        v-for="tab in tabs"
        :key="tab.value"
        @click="switchTab(tab.value)"
        class="relative shrink-0 px-4 py-2.5 text-sm font-medium transition-all duration-200"
        :class="activeTab === tab.value
          ? 'text-primary-600'
          : 'text-surface-500 hover:text-surface-700'"
      >
        {{ tab.label }}
        <span
          class="absolute bottom-0 left-1/2 -translate-x-1/2 h-0.5 bg-primary-500 rounded-full transition-all duration-300"
          :class="activeTab === tab.value ? 'w-full' : 'w-0'"
        />
      </button>
    </div>

    <!-- 骨架加载 -->
    <div v-if="loading" class="space-y-3">
      <div v-for="n in 3" :key="n" class="skeleton h-28 rounded-card" />
    </div>

    <!-- 空状态 -->
    <AppEmptyState v-else-if="reservations.length === 0" type="calendar" :title="t('user.ReservationsPage.title')" />

    <!-- 卡片列表 -->
    <div v-else class="grid grid-cols-1 md:grid-cols-2 gap-3">
      <ReservationCard
        v-for="(r, i) in reservations"
        :key="r.id"
        :reservation="r"
        :style="{ animationDelay: `${0.05 * (i % 6)}s` }"
        class="animate-fade-in-up"
        @cancel="openCancel"
        @checkin="handleCheckin"
        @renew="openRenew"
        @checkout="checkoutId = $event"
      />
    </div>

    <AppPagination
      v-if="totalPages > 1"
      :page="page"
      :total-pages="totalPages"
      :total="total"
      :page-size="pageSize"
      @update:page="p => { page = p; fetchReservations() }"
    />

    <AppModal :open="!!checkoutId" :title="t('user.ReservationsPage.AppButton')" @close="checkoutId = null">
      <p>{{ t('user.ReservationsPage.p') }}</p>
      <template #footer><AppButton :loading="checkoutLoading" @click="confirmCheckout">{{ t('user.ReservationsPage.AppButton') }}</AppButton></template>
    </AppModal>
    <!-- 取消弹窗 -->
    <AppModal :open="cancelModal" :title="t('user.ReservationsPage.title2')" @close="cancelModal = false">
      <div class="space-y-3">
        <p class="text-sm text-surface-600">{{ t('user.ReservationsPage.p2') }}</p>
        <div>
          <label class="block text-sm font-medium text-surface-700 mb-1">{{ t('user.ReservationsPage.label7') }}</label>
          <textarea v-model="cancelReason" rows="2" :placeholder="t('user.ReservationsPage.placeholder')" class="input-field resize-none" />
        </div>
      </div>
      <template #footer>
        <div class="flex gap-3">
          <AppButton variant="secondary" class="flex-1" @click="cancelModal = false">{{ t('user.ReservationsPage.AppButton2') }}</AppButton>
          <AppButton variant="danger" class="flex-1" :loading="cancelLoading" @click="confirmCancel">{{ t('user.ReservationsPage.AppButton3') }}</AppButton>
        </div>
      </template>
    </AppModal>

    <!-- 续约弹窗 -->
    <AppModal :open="renewModal" :title="t('user.ReservationsPage.title3')" @close="renewModal = false">
      <div class="space-y-3">
        <p class="text-sm text-surface-600">{{ t('user.ReservationsPage.p3') }}</p>
        <div>
          <label class="block text-sm font-medium text-surface-700 mb-1">{{ t('user.ReservationsPage.label8') }}</label>
          <input v-model="renewTime" type="time" class="input-field" />
        </div>
      </div>
      <template #footer>
        <div class="flex gap-3">
          <AppButton variant="secondary" class="flex-1" @click="renewModal = false">{{ t('user.ReservationsPage.AppButton2') }}</AppButton>
          <AppButton variant="accent" class="flex-1" :loading="renewLoading" :disabled="!renewTime" @click="confirmRenew">{{ t('user.ReservationsPage.AppButton4') }}</AppButton>
        </div>
      </template>
    </AppModal>
  </UserLayout>
</template>
