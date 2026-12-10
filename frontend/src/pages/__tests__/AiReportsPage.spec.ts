import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import AiReportsPage from '@/pages/admin/AiReportsPage.vue'
import { reportsApi, previousWeek } from '@/api/admin/reports'
import { adminAiApi } from '@/api/admin/ai'
import { onlineReportV2 } from '../../../e2e/fixtures/online-analytics'
const fixture = onlineReportV2()
const state = vi.hoisted(() => ({ route: { params: {} as Record<string,string> }, push: vi.fn() }))
vi.mock('vue-router', () => ({ useRoute: () => state.route, useRouter: () => ({ push: state.push }) }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ currentUser: { id: 'admin-1' } }) }))
vi.mock('@/api/admin/reports', async importOriginal => ({ ...await importOriginal<object>(), reportsApi: { list: vi.fn(), get: vi.fn(), create: vi.fn(), remove: vi.fn(), pdf: vi.fn() } }))
vi.mock('@/api/admin/ai', () => ({ adminAiApi: { status: vi.fn() } }))
vi.mock('@/api/admin/analytics', () => ({ analyticsApi: { filters: vi.fn(async () => ({ data: { data: { libraries: [], locations: [] } } })) } }))
const response = (data: any) => ({ data: { data } }) as any
const mountPage = () => mount(AiReportsPage, { global: { stubs: { RouterLink: { template: '<a><slot/></a>' } } } })
describe('AI5 周报', () => {
  beforeEach(() => {
    vi.resetAllMocks(); sessionStorage.clear(); state.route.params = {}; state.push.mockResolvedValue(undefined)
    Object.defineProperty(document, 'hidden', { configurable: true, value: false })
    vi.mocked(reportsApi.list).mockResolvedValue(response({ items: [], totalPages: 0 }))
    vi.mocked(adminAiApi.status).mockResolvedValue(response({ enabled: true, analyticsEnabled: true }))
  })
  afterEach(() => { vi.useRealTimers() })
  it('上海跨日和周日仍默认上一个已结束的自然周', () => {
    expect(previousWeek(new Date('2026-11-22T15:59:59Z'))).toBe('2026-11-09')
    expect(previousWeek(new Date('2026-11-22T16:00:00Z'))).toBe('2026-11-16')
  })
  it('创建失败后手动重试复用请求标识和楼层0', async () => {
    vi.mocked(reportsApi.create).mockRejectedValueOnce(new Error('网络中断')).mockResolvedValueOnce(response(fixture))
    const p = mountPage(); await flushPromises(); await p.get('[aria-label="楼层"]').setValue('0'); await p.get('form').trigger('submit'); await flushPromises()
    expect(reportsApi.create).toHaveBeenCalledTimes(1); expect(p.text()).toContain('网络中断')
    const first = vi.mocked(reportsApi.create).mock.calls[0]![0]
    expect(first.floor).toBe(0); await p.get('form').trigger('submit'); await flushPromises()
    expect(vi.mocked(reportsApi.create).mock.calls[1]![0]).toEqual(first); expect(state.push).toHaveBeenCalledWith(`/admin/ai/reports/${fixture.id}`); p.unmount()
  })
  it('生成中轮询恢复完成，离开页面仅停止读取', async () => {
    vi.useFakeTimers(); state.route.params = { id: fixture.id }
    vi.mocked(reportsApi.get).mockResolvedValueOnce(response({ ...fixture, status: 'GENERATING', document: null })).mockResolvedValueOnce(response(fixture))
    const p = mountPage(); await flushPromises(); expect(p.text()).toContain('正在整理本周报告')
    await vi.advanceTimersByTimeAsync(2000); await flushPromises(); expect(p.text()).toContain('核心指标'); expect(p.text()).toContain('weekly-online-v2')
    p.unmount(); await vi.advanceTimersByTimeAsync(4000); expect(reportsApi.get).toHaveBeenCalledTimes(2)
  })
  it('离开表单后到达的创建响应不抢回导航', async () => {
    let finish!: (value: any) => void
    vi.mocked(reportsApi.create).mockReturnValue(new Promise(resolve => { finish = resolve }))
    const p = mountPage(); await flushPromises(); await p.get('form').trigger('submit'); p.unmount(); finish(response(fixture)); await flushPromises()
    expect(state.push).not.toHaveBeenCalled()
  })
  it('AI关闭仍能读取并下载保存的PDF', async () => {
    state.route.params = { id: fixture.id }; vi.mocked(reportsApi.get).mockResolvedValue(response(fixture)); vi.mocked(adminAiApi.status).mockResolvedValue(response({ enabled: false, analyticsEnabled: false }))
    vi.mocked(reportsApi.pdf).mockResolvedValue({ data: new Blob(['%PDF-fixture'], { type: 'application/pdf' }) } as any)
    URL.createObjectURL = vi.fn(() => 'blob:report'); URL.revokeObjectURL = vi.fn(); vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    const p = mountPage(); await flushPromises(); await p.findAll('button').find(b => b.text().includes('下载 PDF'))!.trigger('click'); await flushPromises()
    expect(reportsApi.pdf).toHaveBeenCalledWith(fixture.id); expect(URL.createObjectURL).toHaveBeenCalled(); p.unmount()
  })
  it('失败后重新生成使用新请求标识，权限拒绝清除正文', async () => {
    sessionStorage.setItem('libseat.ai.report.pending.admin-1', JSON.stringify(fixture.query))
    state.route.params = { id: fixture.id }; vi.mocked(reportsApi.get).mockResolvedValue(response({ ...fixture, status: 'FAILED', failureMessage: '模型暂不可用' })); vi.mocked(reportsApi.create).mockResolvedValue(response(fixture))
    const p = mountPage(); await flushPromises(); await p.findAll('button').find(b => b.text() === '重新生成')!.trigger('click'); await flushPromises()
    expect(vi.mocked(reportsApi.create).mock.calls[0]![0].requestId).not.toBe(fixture.query.requestId)
    p.unmount(); vi.mocked(reportsApi.get).mockRejectedValue({ code: 'A0301', message: '无权限' }); const denied = mountPage(); await flushPromises(); expect(denied.text()).not.toContain('核心指标'); expect(denied.text()).toContain('无权限'); denied.unmount()
  })
})
