<script setup lang="ts">
import { displayLabel } from '@/i18n/display'
import { t } from '@/i18n'
import { ref, onMounted } from 'vue'
import AppModal from '@/components/common/AppModal.vue'
import AppButton from '@/components/common/AppButton.vue'
import AppPagination from '@/components/common/AppPagination.vue'
import AppBadge from '@/components/common/AppBadge.vue'
import { seatsApi } from '@/api/seats'
import { adminLibrariesApi } from '@/api/admin/libraries'
import type { Seat, Library, SeatArea } from '@/types/api'
import { useToast } from 'vue-toastification'
const toast = useToast()
const seats = ref<Seat[]>([]), libraries = ref<Library[]>([])
const page = ref(1), total = ref(0), totalPages = ref(1), status = ref(''), libraryId = ref('')
const loading = ref(false), saving = ref(false), modal = ref(false), editing = ref<Seat | null>(null)
const blank = () => ({ libraryId: '', seatNo: '', floor: 1, area: 'QUIET' as SeatArea, hasComputer: false, hasPower: false, hasWindow: false })
const form = ref(blank())
async function fetchSeats() {
  loading.value = true
  try { const res = await seatsApi.adminList({ page: page.value, pageSize: 20, status: status.value || undefined, libraryId: libraryId.value || undefined }); seats.value = res.data.data.items; total.value = res.data.data.total; totalPages.value = res.data.data.totalPages }
  catch (e: any) { toast.error(e?.message || t('admin.SeatsPage.message')) }
  finally { loading.value = false }
}
onMounted(async () => { try { libraries.value = (await adminLibrariesApi.list()).data.data } catch (e: any) { toast.error(e?.message || t('admin.SeatsPage.message2')) }; fetchSeats() })
function open(seat?: Seat) { editing.value = seat || null; form.value = seat ? { ...blank(), ...seat } : blank(); modal.value = true }
async function save() {
  saving.value = true
  try { if (editing.value) await seatsApi.update(editing.value.id, form.value); else await seatsApi.create(form.value); modal.value = false; toast.success(t('admin.SeatsPage.message3')); await fetchSeats() }
  catch (e: any) { toast.error(e?.message || t('admin.SeatsPage.message4')) }
  finally { saving.value = false }
}
async function toggle(seat: Seat) { try { await seatsApi.update(seat.id, { status: seat.status === 'AVAILABLE' ? 'UNAVAILABLE' : 'AVAILABLE' }); await fetchSeats() } catch (e: any) { toast.error(e?.message || t('admin.SeatsPage.message5')) } }
async function remove(seat: Seat) { if (!confirm(t('admin.SeatsPage.message6', { value1: seat.seatNo }))) return; try { await seatsApi.remove(seat.id); await fetchSeats() } catch (e: any) { toast.error(e?.message || t('admin.SeatsPage.message7')) } }
const token = ref('')
async function showToken(seat: Seat) { try { token.value = (await seatsApi.qrToken(seat.id)).data.data.qrToken } catch (e: any) { toast.error(e?.message || t('admin.SeatsPage.message8')) } }
async function copyToken() { try { await navigator.clipboard.writeText(token.value); toast.success(t('admin.SeatsPage.message9')) } catch { toast.error(t('admin.SeatsPage.message10')) } }
</script>
<template>
  <div class="flex flex-wrap gap-3 mb-4">
    <select v-model="libraryId" class="input-field w-48" @change="page = 1; fetchSeats()"><option value="">{{ t('admin.SeatsPage.option') }}</option><option v-for="lib in libraries" :key="lib.id" :value="lib.id">{{ lib.name }}</option></select>
    <select v-model="status" class="input-field w-36" @change="page = 1; fetchSeats()"><option value="">{{ t('admin.SeatsPage.option2') }}</option><option value="AVAILABLE">{{ t('admin.SeatsPage.option3') }}</option><option value="UNAVAILABLE">{{ t('admin.SeatsPage.option4') }}</option></select>
    <AppButton @click="open()">{{ t('admin.SeatsPage.AppButton') }}</AppButton>
  </div>
  <p v-if="loading" class="text-surface-500">{{ t('admin.SeatsPage.p') }}</p>
  <div v-else class="grid grid-cols-1 md:grid-cols-2 gap-3">
    <div v-for="seat in seats" :key="seat.id" class="card p-4">
      <div class="flex justify-between"><div><strong>{{ seat.seatNo }}</strong><p class="text-sm text-surface-500">{{ seat.libraryName }} · {{ t('common.display.floor', { value: seat.floor }) }} · {{ displayLabel('area', seat.area) }}</p></div><AppBadge :status="seat.status" /></div>
      <div class="flex flex-wrap gap-2 mt-4"><AppButton size="sm" @click="open(seat)">{{ t('admin.SeatsPage.AppButton2') }}</AppButton><AppButton size="sm" variant="secondary" @click="toggle(seat)">{{ seat.status === 'AVAILABLE' ? t('admin.SeatsPage.option4') : t('admin.SeatsPage.option3') }}</AppButton><AppButton size="sm" variant="secondary" @click="showToken(seat)">{{ t('admin.SeatsPage.AppButton3') }}</AppButton><AppButton size="sm" variant="danger" @click="remove(seat)">{{ t('admin.SeatsPage.AppButton4') }}</AppButton></div>
    </div>
  </div>
  <AppPagination v-if="totalPages > 1" :page="page" :page-size="20" :total="total" :total-pages="totalPages" @update:page="page = $event; fetchSeats()" />
  <AppModal :open="modal" :title="editing ? t('admin.SeatsPage.bind') : t('admin.SeatsPage.AppButton')" @close="modal = false">
    <div class="space-y-3">
      <label class="block">{{ t('admin.SeatsPage.label') }}<select v-model="form.libraryId" :disabled="!!editing" class="input-field"><option disabled value="">{{ t('admin.SeatsPage.option5') }}</option><option v-for="lib in libraries" :key="lib.id" :value="lib.id">{{ lib.name }}</option></select></label>
      <label class="block">{{ t('admin.SeatsPage.label2') }}<input v-model="form.seatNo" maxlength="20" class="input-field" /></label>
      <label class="block">{{ t('admin.SeatsPage.label3') }}<input v-model.number="form.floor" type="number" class="input-field" /></label>
      <label class="block">{{ t('admin.SeatsPage.label4') }}<select v-model="form.area" class="input-field"><option value="QUIET">{{ t('admin.SeatsPage.option6') }}</option><option value="DISCUSSION">{{ t('admin.SeatsPage.option7') }}</option><option value="COMPUTER">{{ t('admin.SeatsPage.option8') }}</option></select></label>
      <div class="flex gap-4"><label><input v-model="form.hasComputer" type="checkbox" />{{ t('admin.SeatsPage.label5') }}</label><label><input v-model="form.hasPower" type="checkbox" />{{ t('admin.SeatsPage.label6') }}</label><label><input v-model="form.hasWindow" type="checkbox" />{{ t('admin.SeatsPage.label7') }}</label></div>
    </div>
    <template #footer><AppButton :loading="saving" :disabled="!form.seatNo || !form.libraryId" @click="save">{{ t('admin.SeatsPage.AppButton5') }}</AppButton></template>
  </AppModal>
  <AppModal :open="!!token" :title="t('admin.SeatsPage.title')" @close="token = ''"><p class="text-sm mb-3">{{ t('admin.SeatsPage.p2') }}</p><code class="block break-all select-all">{{ token }}</code><template #footer><AppButton @click="copyToken">{{ t('admin.SeatsPage.AppButton6') }}</AppButton></template></AppModal>
</template>
