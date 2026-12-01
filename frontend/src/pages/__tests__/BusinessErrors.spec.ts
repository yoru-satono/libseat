import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ReserveModal from '@/components/reservations/ReserveModal.vue'
import SeatsPage from '@/pages/user/SeatsPage.vue'
import SystemRulesPage from '@/pages/admin/SystemRulesPage.vue'
import AuditLogsPage from '@/pages/admin/AuditLogsPage.vue'

const mocks = vi.hoisted(() => ({
  seats: vi.fn(), create: vi.fn(), join: vi.fn(), libraries: vi.fn(),
  getRules: vi.fn(), getLibraryRules: vi.fn(), updateRules: vi.fn(), updateLibraryRules: vi.fn(), deleteLibraryRules: vi.fn(),
  success: vi.fn(), error: vi.fn(),
  listAuditLogs: vi.fn(),
}))
vi.mock('@/api/seats', () => ({ seatsApi: { list: mocks.seats } }))
vi.mock('@/api/reservations', () => ({ reservationsApi: { create: mocks.create } }))
vi.mock('@/api/waitlists', () => ({ waitlistsApi: { join: mocks.join } }))
vi.mock('@/api/http', async importOriginal => ({
  ...await importOriginal<typeof import('@/api/http')>(),
  default: { get: async () => ({ data: { data: [] } }) },
}))
vi.mock('@/api/admin/libraries', () => ({ adminLibrariesApi: { list: mocks.libraries } }))
vi.mock('@/api/admin/system', () => ({ adminSystemApi: {
  getRules: mocks.getRules, getLibraryRules: mocks.getLibraryRules,
  updateRules: mocks.updateRules, updateLibraryRules: mocks.updateLibraryRules, deleteLibraryRules: mocks.deleteLibraryRules,
  listAuditLogs: mocks.listAuditLogs,
} }))
vi.mock('vue-toastification', () => ({ useToast: () => ({ success: mocks.success, error: mocks.error }) }))
vi.mock('@/layouts/UserLayout.vue', () => ({ default: { template: '<main><slot /></main>' } }))
vi.mock('@/components/seats/SeatCard.vue', () => ({ default: {
  props: ['seat'], emits: ['reserve'], template: '<button data-testid="reserve-seat" @click="$emit(\'reserve\', seat)">预约座位</button>',
} }))
vi.mock('@/components/common/AppModal.vue', () => ({ default: {
  props: ['open', 'title'], emits: ['close'],
  template: '<section v-if="open" :data-modal-title="title"><slot /><slot name="footer" /></section>',
} }))
vi.mock('@/components/common/AppButton.vue', () => ({ default: {
  props: ['loading', 'disabled'], template: '<button :disabled="loading || disabled"><slot /></button>',
} }))

const seat = {
  id: 'seat-1', libraryId: 'lib-A', libraryName: 'A', seatNo: '01', floor: 1, area: 'QUIET',
  hasComputer: false, hasPower: true, hasWindow: false, status: 'AVAILABLE', posX: 0, posY: 0,
  availableForPeriod: false,
} as const
const rules = (libraryId: string | null, singleMinMinutes: number) => ({
  libraryId, singleMinMinutes, openTimeStart: '07:00', openTimeEnd: '22:00',
  advanceDaysMax: 7, singleMaxHours: 4, dailyMaxHours: 8,
  checkinEarlyMinutes: 10, checkinLateMinutes: 15, noShowThreshold: 3, suspendDays: 7,
})
const response = (data: unknown) => ({ data: { data } })
function deferred<T = any>() {
  let resolve!: (value: T) => void
  let reject!: (reason: unknown) => void
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail })
  return { promise, resolve, reject }
}
const pageResult = (items: unknown[] = []) => response({ items, total: items.length, totalPages: 1 })

describe('Business error regressions', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    mocks.seats.mockResolvedValue(pageResult())
    mocks.libraries.mockResolvedValue(response([{ id: 'lib-A', name: 'A' }, { id: 'lib-B', name: 'B' }]))
    mocks.getRules.mockResolvedValue(response(rules(null, 15)))
    mocks.listAuditLogs.mockResolvedValue(pageResult())
  })

  it.each([0, -1, 1, -32768, 32767])('preserves floor %s when querying seats', async floor => {
    const wrapper = mount(SeatsPage); await flushPromises()
    await wrapper.get('#desktop-filter-floor').setValue(String(floor))
    await wrapper.findAll('button').find(button => button.text() === '查询')!.trigger('click')
    await flushPromises()
    expect(mocks.seats).toHaveBeenLastCalledWith(expect.objectContaining({ floor }))
    await wrapper.get('#desktop-filter-floor').setValue('')
    await wrapper.findAll('button').find(button => button.text() === '查询')!.trigger('click')
    await flushPromises()
    expect(mocks.seats).toHaveBeenLastCalledWith(expect.objectContaining({ floor: undefined }))
    wrapper.unmount()
  })

  it.each(['1.5', '-32769', '32768'])('rejects invalid floor %s before requesting seats', async floor => {
    const wrapper = mount(SeatsPage); await flushPromises()
    await wrapper.get('#desktop-filter-floor').setValue(floor)
    await wrapper.findAll('button').find(button => button.text() === '查询')!.trigger('click')
    await flushPromises()
    expect(mocks.seats).toHaveBeenCalledTimes(1)
    expect(wrapper.get('[role="alert"]').text()).toContain('楼层须为')
    wrapper.unmount()
  })

  it('queries reservation audit records from page one', async () => {
    const wrapper = mount(AuditLogsPage); await flushPromises()
    await wrapper.get('select').setValue('reservation')
    await wrapper.findAll('button').find(button => button.text() === '查询')!.trigger('click')
    await flushPromises()
    expect(mocks.listAuditLogs).toHaveBeenLastCalledWith(expect.objectContaining({ targetType: 'reservation', page: 1 }))
    wrapper.unmount()
  })

  it('E04 ignores an old library response and saves the current library rules', async () => {
    const a = deferred(), b = deferred()
    mocks.getLibraryRules.mockImplementation(id => id === 'lib-A' ? a.promise : b.promise)
    const writes: any[] = []
    mocks.updateLibraryRules.mockImplementation(async (id, payload) => { writes.push({ id, ...payload }) })
    const wrapper = mount(SystemRulesPage)
    await flushPromises()
    await wrapper.get('select').setValue('lib-A'); await wrapper.get('select').setValue('lib-B')
    b.resolve(response(rules('lib-B', 45))); await flushPromises()
    a.resolve(response(rules('lib-A', 30))); await flushPromises()
    expect((wrapper.get('#rule-singleMinMinutes').element as HTMLInputElement).value).toBe('45')
    await wrapper.findAll('button').find(button => button.text() === '保存规则')!.trigger('click')
    await flushPromises()
    expect(writes).toEqual([expect.objectContaining({ id: 'lib-B', singleMinMinutes: 45 })])
    wrapper.unmount()
  })

  it('E04 hides stale form data after a failed scope load and supports retry', async () => {
    const wrapper = mount(SystemRulesPage); await flushPromises()
    mocks.getLibraryRules.mockRejectedValueOnce(new Error('馆规则加载失败'))
    await wrapper.get('select').setValue('lib-A'); await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('馆规则加载失败')
    expect(wrapper.find('#rule-singleMinMinutes').exists()).toBe(false)
    expect(wrapper.findAll('button').some(button => button.text() === '保存规则')).toBe(false)
    expect(wrapper.findAll('button').find(button => button.text() === '恢复全局')!.attributes('disabled')).toBeDefined()
    mocks.getLibraryRules.mockResolvedValueOnce(response(rules('lib-A', 30)))
    await wrapper.findAll('button').find(button => button.text() === '重试')!.trigger('click'); await flushPromises()
    expect((wrapper.get('#rule-singleMinMinutes').element as HTMLInputElement).value).toBe('30')
    wrapper.unmount()
  })

  it('E04 prevents repeated writes and scope changes while saving a captured payload', async () => {
    mocks.getLibraryRules.mockResolvedValue(response(rules('lib-A', 30)))
    const save = deferred(); mocks.updateLibraryRules.mockReturnValue(save.promise)
    const wrapper = mount(SystemRulesPage); await flushPromises()
    await wrapper.get('select').setValue('lib-A'); await flushPromises()
    const button = wrapper.findAll('button').find(b => b.text() === '保存规则')!
    await button.trigger('click'); await button.trigger('click')
    expect(wrapper.get('select').attributes('disabled')).toBeDefined()
    expect(wrapper.get('#rule-singleMinMinutes').attributes('disabled')).toBeDefined()
    expect(mocks.updateLibraryRules).toHaveBeenCalledTimes(1)
    expect(mocks.updateLibraryRules).toHaveBeenCalledWith('lib-A', expect.objectContaining({ singleMinMinutes: 30 }))
    save.resolve(response({})); await flushPromises(); wrapper.unmount()
  })

  it('E05 mobile filters require a complete ordered period before sending a request', async () => {
    const wrapper = mount(SeatsPage); await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '筛选')!.trigger('click')
    const modal = wrapper.get('[data-modal-title="筛选条件"]')
    expect(modal.findAll('input[type="time"]')).toHaveLength(2)
    await modal.get('input[type="date"]').setValue('2030-01-02')
    const query = modal.findAll('button').find(button => button.text() === '查询')!
    await query.trigger('click'); await flushPromises()
    expect(mocks.seats).toHaveBeenCalledTimes(1)
    expect(modal.get('[role="alert"]').text()).toContain('请同时填写')
    await modal.findAll('input[type="time"]')[0]!.setValue('11:00')
    await modal.findAll('input[type="time"]')[1]!.setValue('10:00')
    await query.trigger('click'); await flushPromises()
    expect(mocks.seats).toHaveBeenCalledTimes(1)
    expect(modal.get('[role="alert"]').text()).toContain('开始时间必须早于结束时间')
    await modal.findAll('input[type="time"]')[1]!.setValue('12:00')
    await query.trigger('click'); await flushPromises()
    expect(mocks.seats).toHaveBeenLastCalledWith(expect.objectContaining({ date: '2030-01-02', startTime: '11:00', endTime: '12:00' }))
    expect(wrapper.find('[data-modal-title="筛选条件"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('E05 displays API errors and leaves the mobile filter available for correction', async () => {
    const wrapper = mount(SeatsPage); await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '筛选')!.trigger('click')
    mocks.seats.mockRejectedValueOnce(new Error('查询服务失败'))
    const modal = wrapper.get('[data-modal-title="筛选条件"]')
    await modal.findAll('button').find(button => button.text() === '查询')!.trigger('click'); await flushPromises()
    expect(modal.get('[role="alert"]').text()).toContain('查询服务失败')
    wrapper.unmount()
  })

  it('E05/E06 opens reservations using the applied query instead of unsent filter edits', async () => {
    mocks.seats.mockResolvedValue(pageResult([seat]))
    const wrapper = mount(SeatsPage); await flushPromises()
    await wrapper.get('#desktop-filter-date').setValue('2030-01-02')
    await wrapper.get('#desktop-filter-start').setValue('11:00'); await wrapper.get('#desktop-filter-end').setValue('12:00')
    await wrapper.findAll('button').find(button => button.text() === '查询')!.trigger('click'); await flushPromises()
    await wrapper.get('#desktop-filter-date').setValue('2030-01-03')
    await wrapper.get('[data-testid="reserve-seat"]').trigger('click')
    const modal = wrapper.get('[data-modal-title="预约座位"]')
    expect((modal.get('input[type="date"]').element as HTMLInputElement).value).toBe('2030-01-02')
    expect(modal.text()).toContain('加入候补')
    wrapper.unmount()
  })

  it('E06 allows booking after changing an occupied period', async () => {
    mocks.create.mockResolvedValue(response({}))
    const wrapper = mount(ReserveModal, { props: { seat, initialDate: '2030-01-02', initialStartTime: '09:00', initialEndTime: '11:00' } })
    await wrapper.get('input[type="date"]').setValue('2030-01-03')
    await wrapper.findAll('button').find(button => button.text() === '确认预约')!.trigger('click'); await flushPromises()
    expect(mocks.create).toHaveBeenCalledWith({ seatId: 'seat-1', date: '2030-01-03', startTime: '09:00', endTime: '11:00' })
    expect(mocks.join).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('E06 clears an old conflict and only offers waiting after the new period conflicts', async () => {
    mocks.create.mockRejectedValue(Object.assign(new Error('时段已占用'), { code: 'B0200' }))
    mocks.join.mockResolvedValue(response({}))
    const wrapper = mount(ReserveModal, { props: { seat: { ...seat, availableForPeriod: true }, initialDate: '2030-01-02' } })
    await wrapper.findAll('button').find(button => button.text() === '确认预约')!.trigger('click'); await flushPromises()
    expect(wrapper.text()).toContain('加入候补')
    await wrapper.findAll('input[type="time"]')[1]!.setValue('12:00')
    expect(wrapper.text()).not.toContain('加入候补')
    await wrapper.findAll('button').find(button => button.text() === '确认预约')!.trigger('click'); await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '加入候补')!.trigger('click'); await flushPromises()
    expect(mocks.join).toHaveBeenCalledWith(expect.objectContaining({ endTime: '12:00' }))
    wrapper.unmount()
  })

  it('E06 ignores a late booking error belonging to a previous modal context', async () => {
    const pending = deferred(); mocks.create.mockReturnValue(pending.promise)
    const wrapper = mount(ReserveModal, { props: { seat: { ...seat, availableForPeriod: true }, initialDate: '2030-01-02' } })
    await wrapper.findAll('button').find(button => button.text() === '确认预约')!.trigger('click')
    expect(wrapper.get('input[type="date"]').attributes('disabled')).toBeDefined()
    await wrapper.setProps({ seat: { ...seat, id: 'seat-2', availableForPeriod: true } })
    pending.reject(Object.assign(new Error('旧请求冲突'), { code: 'B0200' })); await flushPromises()
    expect(wrapper.text()).not.toContain('旧请求冲突')
    expect(wrapper.text()).not.toContain('加入候补')
    expect(wrapper.get('input[type="date"]').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })
})
