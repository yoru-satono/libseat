<script setup lang="ts">
import { t } from '@/i18n'
import { ref, onMounted, onUnmounted } from 'vue'
import { CalendarIcon, ClockIcon } from '@heroicons/vue/24/outline'
import UserLayout from '@/layouts/UserLayout.vue'
import AppBadge from '@/components/common/AppBadge.vue'
import AppCard from '@/components/common/AppCard.vue'
import AppEmptyState from '@/components/common/AppEmptyState.vue'
import AppPagination from '@/components/common/AppPagination.vue'
import AppButton from '@/components/common/AppButton.vue'
import { waitlistsApi } from '@/api/waitlists'
import { useToast } from 'vue-toastification'
import type { Waitlist } from '@/types/api'

const toast = useToast()
const waitlists = ref<Waitlist[]>([])
const total = ref(0)
const totalPages = ref(1)
const loading = ref(false)
const page = ref(1)
const pageSize = 10

async function fetchWaitlists() {
  loading.value = true
  try {
    const res = await waitlistsApi.list(undefined, page.value, pageSize)
    waitlists.value = res.data.data.items
    total.value = res.data.data.total
    totalPages.value = res.data.data.totalPages
  } catch {}
  loading.value = false
}

let timer: ReturnType<typeof setInterval> | undefined
onMounted(() => { fetchWaitlists(); timer = setInterval(fetchWaitlists, 30_000) })
onUnmounted(() => clearInterval(timer))

const converting = ref<string | null>(null)
async function convertWait(id: string) {
  converting.value = id
  try { await waitlistsApi.convert(id); toast.success(t('user.WaitlistsPage.message')); await fetchWaitlists() }
  catch (e: any) { toast.error(e?.message || t('user.WaitlistsPage.message2')) }
  finally { converting.value = null }
}
async function cancelWait(id: string) {
  try {
    await waitlistsApi.cancel(id)
    toast.success(t('user.WaitlistsPage.message3'))
    fetchWaitlists()
  } catch (e: any) {
    toast.error(e?.message || t('user.WaitlistsPage.message4'))
  }
}
</script>

<template>
  <UserLayout>
    <h1 class="page-heading mb-4">{{ t('user.WaitlistsPage.h1') }}</h1>

    <!-- 骨架加载 -->
    <div v-if="loading" class="space-y-3">
      <div v-for="n in 3" :key="n" class="skeleton h-24 rounded-card" />
    </div>

    <!-- 空状态 -->
    <AppEmptyState v-else-if="waitlists.length === 0" type="seat" :title="t('user.WaitlistsPage.title')" :description="t('user.WaitlistsPage.description')" />

    <!-- 等待列表 -->
    <div v-else class="space-y-3">
      <AppCard
        v-for="(w, i) in waitlists"
        :key="w.id"
        :style="{ animationDelay: `${0.05 * i}s` }"
        class="animate-fade-in-up"
      >
        <div class="flex items-start justify-between mb-2">
          <div>
            <p class="font-semibold text-surface-900">{{ w.seatNo }}</p>
            <p class="text-xs text-surface-500">{{ w.libraryName }}</p>
          </div>
          <AppBadge :status="w.status" />
        </div>
        <div class="flex flex-wrap gap-3 text-sm text-surface-600 mb-3">
          <span class="inline-flex items-center gap-1.5">
            <CalendarIcon class="w-4 h-4 text-surface-400" />{{ w.date }}
          </span>
          <span class="inline-flex items-center gap-1.5">
            <ClockIcon class="w-4 h-4 text-surface-400" />{{ w.startTime }} – {{ w.endTime }}
          </span>
        </div>
        <p v-if="w.status === 'NOTIFIED'" class="text-sm text-primary-700 mb-2">{{ t('user.WaitlistsPage.p') }} {{ w.offeredStartTime }}–{{ w.offeredEndTime }}{{ t('user.WaitlistsPage.p2') }} {{ w.expiresAt }}{{ t('user.WaitlistsPage.p3') }}</p>
        <AppButton v-if="w.status === 'NOTIFIED'" :loading="converting === w.id" @click="convertWait(w.id)">{{ t('user.WaitlistsPage.AppButton') }}</AppButton>
        <AppButton
          v-if="w.status === 'WAITING' || w.status === 'NOTIFIED'"
          variant="ghost"
          size="sm"
          class="!text-danger-600 hover:!bg-danger-50"
          @click="cancelWait(w.id)"
        >{{ t('user.WaitlistsPage.AppButton2') }}</AppButton>
      </AppCard>
    </div>

    <AppPagination
      v-if="totalPages > 1"
      :page="page" :total-pages="totalPages" :total="total" :page-size="pageSize"
      @update:page="p => { page = p; fetchWaitlists() }"
    />
  </UserLayout>
</template>
