<script setup lang="ts">
import { t } from '@/i18n'
import { ref, reactive, onMounted, onBeforeUnmount } from 'vue'
import { FunnelIcon } from '@heroicons/vue/24/outline'
import UserLayout from '@/layouts/UserLayout.vue'
import SeatCard from '@/components/seats/SeatCard.vue'
import ReserveModal from '@/components/reservations/ReserveModal.vue'
import AppPagination from '@/components/common/AppPagination.vue'
import AppEmptyState from '@/components/common/AppEmptyState.vue'
import SeatFilterFields from '@/components/seats/SeatFilterFields.vue'
import AppModal from '@/components/common/AppModal.vue'
import AppButton from '@/components/common/AppButton.vue'
import { seatsApi, type SeatFilter } from '@/api/seats'
import type { Seat, Library, SeatArea } from '@/types/api'
import http from '@/api/http'
import type { ApiResponse } from '@/types/api'

const seats = ref<Seat[]>([])
const total = ref(0)
const totalPages = ref(1)
const loading = ref(false)
const filterOpen = ref(false)
const reserveSeat = ref<Seat | null>(null)
const filterError = ref('')
const libraryError = ref('')
const appliedQuery = ref<SeatFilter>({ page: 1 })
const reservePeriod = ref({ date: '', startTime: '', endTime: '' })
let querySequence = 0
onBeforeUnmount(() => { querySequence++ })
function openReserve(seat: Seat) {
  reservePeriod.value = {
    date: appliedQuery.value.date || '', startTime: appliedQuery.value.startTime || '', endTime: appliedQuery.value.endTime || '',
  }
  reserveSeat.value = seat
}

const filter = reactive({
  availableOnly: true,
  libraryId: undefined as string | undefined,
  floor: undefined as number | undefined,
  area: undefined as SeatArea | undefined,
  hasComputer: undefined as boolean | undefined,
  hasPower: undefined as boolean | undefined,
  hasWindow: undefined as boolean | undefined,
  date: '',
  startTime: '',
  endTime: '',
  page: 1,
  pageSize: 12,
})

const libraries = ref<Library[]>([])

onMounted(async () => {
  try {
    const res = await http.get<ApiResponse<Library[]>>('/libraries')
    libraries.value = res.data.data
  } catch { libraryError.value = t('user.SeatsPage.message') }
  fetchSeats()
})

async function fetchSeats() {
  const sequence = ++querySequence
  filterError.value = ''
  const count = [filter.date, filter.startTime, filter.endTime].filter(Boolean).length
  if (count !== 0 && count !== 3) {
    filterError.value = t('user.SeatsPage.message2')
    loading.value = false
    return false
  }
  if (filter.startTime && filter.endTime && filter.startTime >= filter.endTime) {
    filterError.value = t('user.SeatsPage.message3')
    loading.value = false
    return false
  }
  // A cleared number input is an empty string at runtime; zero is a valid floor.
  const floorValue: unknown = filter.floor
  const floor = floorValue === '' || floorValue == null ? undefined : Number(floorValue)
  if (floor !== undefined && (!Number.isInteger(floor) || floor < -32768 || floor > 32767)) {
    filterError.value = t('user.SeatsPage.message4')
    loading.value = false
    return false
  }
  const params: SeatFilter = {
    availableOnly: filter.availableOnly, page: filter.page, pageSize: filter.pageSize,
    libraryId: filter.libraryId, floor, area: filter.area,
    hasComputer: filter.hasComputer || undefined, hasPower: filter.hasPower || undefined, hasWindow: filter.hasWindow || undefined,
    date: filter.date || undefined, startTime: filter.startTime || undefined, endTime: filter.endTime || undefined,
  }
  loading.value = true
  try {
    const res = await seatsApi.list(params)
    if (sequence !== querySequence) return false
    seats.value = res.data.data.items
    total.value = res.data.data.total
    totalPages.value = res.data.data.totalPages
    appliedQuery.value = params
    return true
  } catch (e: any) {
    if (sequence === querySequence) filterError.value = e?.message || t('user.SeatsPage.message5')
    return false
  } finally {
    if (sequence === querySequence) loading.value = false
  }
}

async function applyFilter() {
  filter.page = 1
  if (await fetchSeats()) filterOpen.value = false
}

function resetFilter() {
  Object.assign(filter, {
    libraryId: undefined, floor: undefined, area: undefined,
    hasComputer: undefined, hasPower: undefined, hasWindow: undefined,
    availableOnly: true, date: '', startTime: '', endTime: '', page: 1,
  })
  fetchSeats()
}

</script>

<template>
  <UserLayout>
    <p v-if="libraryError" role="alert" class="text-sm text-danger-600 mb-4">{{ libraryError }}</p>
    <div class="flex gap-6">
      <!-- 桌面端筛选侧栏 -->
      <aside class="hidden lg:block w-64 shrink-0">
        <div class="card p-5 sticky top-20">
          <h3 class="font-display text-sm font-semibold text-surface-800 mb-4">{{ t('user.SeatsPage.h3') }}</h3>
          <div class="space-y-4">
            <SeatFilterFields :filter="filter" :libraries="libraries" id-prefix="desktop-filter" />
            <div class="flex gap-2 pt-1">
              <AppButton variant="secondary" size="sm" class="flex-1" @click="resetFilter">{{ t('user.SeatsPage.AppButton') }}</AppButton>
              <AppButton variant="primary" size="sm" class="flex-1" @click="applyFilter">{{ t('user.SeatsPage.AppButton2') }}</AppButton>
            </div>
          </div>
        </div>
      </aside>

      <!-- 主内容区 -->
      <div class="flex-1 min-w-0">
        <p v-if="filterError" role="alert" class="text-sm text-danger-600 mb-4">{{ filterError }}</p>
        <!-- 移动端筛选按钮 -->
        <div class="lg:hidden flex items-center justify-between mb-4">
          <h1 class="page-heading">{{ t('user.SeatsPage.h1') }}</h1>
          <AppButton variant="secondary" size="sm" @click="filterOpen = true">
            <FunnelIcon class="w-4 h-4" /> {{ t('user.SeatsPage.AppButton3') }}
          </AppButton>
        </div>

        <!-- 骨架加载 -->
        <div v-if="loading" class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-3">
          <div v-for="n in 6" :key="n" class="skeleton h-36 rounded-card" />
        </div>

        <!-- 空状态 -->
        <AppEmptyState
          v-else-if="seats.length === 0"
          type="search"
          :title="t('user.SeatsPage.title')"
          :description="t('user.SeatsPage.description')"
        />

        <!-- 座位卡片网格 -->
        <div v-else class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-3">
          <SeatCard v-for="(s, i) in seats" :key="s.id" :seat="s" :style="{ animationDelay: `${0.05 * (i % 6)}s` }" class="animate-fade-in-up" @reserve="openReserve" />
        </div>

        <AppPagination
          v-if="totalPages > 1"
          :page="appliedQuery.page || 1"
          :total-pages="totalPages"
          :total="total"
          :page-size="filter.pageSize"
          @update:page="p => { filter.page = p; fetchSeats() }"
        />
      </div>
    </div>

    <!-- 移动端筛选弹窗 -->
    <AppModal :open="filterOpen" :title="t('user.SeatsPage.h3')" @close="filterOpen = false">
      <SeatFilterFields :filter="filter" :libraries="libraries" id-prefix="mobile-filter" />
      <p v-if="filterError" role="alert" class="text-sm text-danger-600 mt-3">{{ filterError }}</p>
      <template #footer>
        <div class="flex gap-3">
          <AppButton variant="secondary" class="flex-1" @click="resetFilter">{{ t('user.SeatsPage.AppButton') }}</AppButton>
          <AppButton variant="primary" class="flex-1" @click="applyFilter">{{ t('user.SeatsPage.AppButton2') }}</AppButton>
        </div>
      </template>
    </AppModal>

    <!-- 预约弹窗 -->
    <ReserveModal :initial-date="reservePeriod.date" :initial-start-time="reservePeriod.startTime" :initial-end-time="reservePeriod.endTime" :seat="reserveSeat" @close="reserveSeat = null" @success="fetchSeats" />
  </UserLayout>
</template>
