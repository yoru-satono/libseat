<script setup lang="ts">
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
  catch (e: any) { toast.error(e?.message || '查询失败') }
  finally { loading.value = false }
}
onMounted(async () => { try { libraries.value = (await adminLibrariesApi.list()).data.data } catch (e: any) { toast.error(e?.message || '图书馆加载失败') }; fetchSeats() })
function open(seat?: Seat) { editing.value = seat || null; form.value = seat ? { ...blank(), ...seat } : blank(); modal.value = true }
async function save() {
  saving.value = true
  try { if (editing.value) await seatsApi.update(editing.value.id, form.value); else await seatsApi.create(form.value); modal.value = false; toast.success('已保存'); await fetchSeats() }
  catch (e: any) { toast.error(e?.message || '保存失败') }
  finally { saving.value = false }
}
async function toggle(seat: Seat) { try { await seatsApi.update(seat.id, { status: seat.status === 'AVAILABLE' ? 'UNAVAILABLE' : 'AVAILABLE' }); await fetchSeats() } catch (e: any) { toast.error(e?.message || '操作失败') } }
async function remove(seat: Seat) { if (!confirm(`删除座位 ${seat.seatNo}？存在历史记录时请停用。`)) return; try { await seatsApi.remove(seat.id); await fetchSeats() } catch (e: any) { toast.error(e?.message || '删除失败') } }
const token = ref('')
async function showToken(seat: Seat) { try { token.value = (await seatsApi.qrToken(seat.id)).data.data.qrToken } catch (e: any) { toast.error(e?.message || '获取失败') } }
async function copyToken() { try { await navigator.clipboard.writeText(token.value); toast.success('已复制') } catch { toast.error('复制失败，请手动选择令牌') } }
</script>
<template>
  <div class="flex flex-wrap gap-3 mb-4">
    <select v-model="libraryId" class="input-field w-48" @change="page = 1; fetchSeats()"><option value="">全部图书馆</option><option v-for="lib in libraries" :key="lib.id" :value="lib.id">{{ lib.name }}</option></select>
    <select v-model="status" class="input-field w-36" @change="page = 1; fetchSeats()"><option value="">全部状态</option><option value="AVAILABLE">启用</option><option value="UNAVAILABLE">停用</option></select>
    <AppButton @click="open()">新增座位</AppButton>
  </div>
  <p v-if="loading" class="text-surface-500">正在加载…</p>
  <div v-else class="grid grid-cols-1 md:grid-cols-2 gap-3">
    <div v-for="seat in seats" :key="seat.id" class="card p-4">
      <div class="flex justify-between"><div><strong>{{ seat.seatNo }}</strong><p class="text-sm text-surface-500">{{ seat.libraryName }} · {{ seat.floor }}F · {{ seat.area }}</p></div><AppBadge :status="seat.status" /></div>
      <div class="flex flex-wrap gap-2 mt-4"><AppButton size="sm" @click="open(seat)">编辑</AppButton><AppButton size="sm" variant="secondary" @click="toggle(seat)">{{ seat.status === 'AVAILABLE' ? '停用' : '启用' }}</AppButton><AppButton size="sm" variant="secondary" @click="showToken(seat)">查看签到码</AppButton><AppButton size="sm" variant="danger" @click="remove(seat)">删除</AppButton></div>
    </div>
  </div>
  <AppPagination v-if="totalPages > 1" :page="page" :page-size="20" :total="total" :total-pages="totalPages" @update:page="page = $event; fetchSeats()" />
  <AppModal :open="modal" :title="editing ? '编辑座位' : '新增座位'" @close="modal = false">
    <div class="space-y-3">
      <label class="block">图书馆<select v-model="form.libraryId" :disabled="!!editing" class="input-field"><option disabled value="">请选择</option><option v-for="lib in libraries" :key="lib.id" :value="lib.id">{{ lib.name }}</option></select></label>
      <label class="block">座位编号<input v-model="form.seatNo" maxlength="20" class="input-field" /></label>
      <label class="block">楼层<input v-model.number="form.floor" type="number" class="input-field" /></label>
      <label class="block">区域<select v-model="form.area" class="input-field"><option value="QUIET">安静区</option><option value="DISCUSSION">讨论区</option><option value="COMPUTER">电脑区</option></select></label>
      <div class="flex gap-4"><label><input v-model="form.hasComputer" type="checkbox" />电脑</label><label><input v-model="form.hasPower" type="checkbox" />电源</label><label><input v-model="form.hasWindow" type="checkbox" />靠窗</label></div>
    </div>
    <template #footer><AppButton :loading="saving" :disabled="!form.seatNo || !form.libraryId" @click="save">保存</AppButton></template>
  </AppModal>
  <AppModal :open="!!token" title="座位签到令牌" @close="token = ''"><p class="text-sm mb-3">仅管理员可查看，可用于制作座位二维码。</p><code class="block break-all select-all">{{ token }}</code><template #footer><AppButton @click="copyToken">复制令牌</AppButton></template></AppModal>
</template>
