import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import AiAnalyticsPage from '@/pages/admin/AiAnalyticsPage.vue'
import { adminAiApi } from '@/api/admin/ai'
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ currentUser: { id: 'admin-1' } }) }))
vi.mock('@/api/admin/ai', () => ({ adminAiApi: { status: vi.fn(), create: vi.fn(), get: vi.fn(), remove: vi.fn(), cancel: vi.fn(), stream: vi.fn() } }))
const page = () => mount(AiAnalyticsPage, { global: { stubs: { RouterLink: { template: '<a><slot/></a>' }, AiAnalyticsCard: { template: '<div>结果卡片</div>' }, KnowledgeSources: true } } })
describe('管理员运营助手', () => {
  beforeEach(() => {
    vi.resetAllMocks(); sessionStorage.clear(); Object.defineProperty(HTMLElement.prototype, 'scrollTo', { value: vi.fn(), configurable: true })
    vi.mocked(adminAiApi.status).mockResolvedValue({ data: { data: { enabled: true, analyticsEnabled: true } } } as any)
    vi.mocked(adminAiApi.create).mockResolvedValue({ data: { data: { id: 'analytics-1' } } } as any)
  })
  it('只恢复运营用途的存储键，保留原个人会话', async () => {
    sessionStorage.setItem('libseat.ai.conversation.admin-1', 'personal'); sessionStorage.setItem('libseat.ai.analytics.admin-1', 'analytics-1')
    vi.mocked(adminAiApi.get).mockResolvedValue({ data: { data: { id: 'analytics-1', messages: [{ role: 'assistant', content: '已发布数据' }] } } } as any)
    const p = page(); await flushPromises(); expect(adminAiApi.get).toHaveBeenCalledWith('analytics-1'); expect(p.text()).toContain('已发布数据'); expect(sessionStorage.getItem('libseat.ai.conversation.admin-1')).toBe('personal'); p.unmount()
  })
  it('分析关闭时禁用发送并提供现有页面入口', async () => {
    vi.mocked(adminAiApi.status).mockResolvedValue({ data: { data: { enabled: true, analyticsEnabled: false } } } as any)
    const p = page(); await flushPromises(); expect(p.get('textarea').attributes('disabled')).toBeDefined(); expect(p.text()).toContain('分析尚未启用'); expect(p.text()).toContain('打开运营分析'); p.unmount()
  })
  it('接收运营结果和成功历史，并使用独立端点', async () => {
    vi.mocked(adminAiApi.stream).mockImplementation(async (_id, _text, _signal, emit) => { emit({ event: 'start', data: { requestId: 'req' } }); emit({ event: 'tool_result', data: { id: 'r' } }); emit({ event: 'delta', data: { text: '本期变化' } }); emit({ event: 'done', data: {} }) })
    const p = page(); await flushPromises(); await p.get('textarea').setValue('查询上周'); await p.get('form').trigger('submit'); await flushPromises()
    expect(adminAiApi.stream).toHaveBeenCalledTimes(1); expect(p.text()).toContain('结果卡片'); expect(p.text()).toContain('本期变化'); expect(p.text()).not.toContain('未完成 ·'); expect(sessionStorage.getItem('libseat.ai.analytics.admin-1')).toBe('analytics-1'); p.unmount()
  })
  it('断流不自动重试，保留输入和未完成标记', async () => {
    vi.mocked(adminAiApi.stream).mockRejectedValue(new Error('分析服务暂时不可用'))
    const p = page(); await flushPromises(); await p.get('textarea').setValue('比较两期'); await p.get('form').trigger('submit'); await flushPromises()
    expect(adminAiApi.stream).toHaveBeenCalledTimes(1); expect(p.text()).toContain('分析服务暂时不可用'); expect(p.text()).toContain('未完成 ·'); expect((p.get('textarea').element as HTMLTextAreaElement).value).toBe('比较两期'); p.unmount()
  })
  it('在线模式展示当前服务状态，BUSY 保留输入供手动发送', async () => {
    vi.mocked(adminAiApi.status).mockResolvedValue({ data: { data: { enabled: true, analyticsEnabled: true, analyticsMode: 'online' } } } as any)
    vi.mocked(adminAiApi.stream).mockRejectedValue({ reason: 'ANALYTICS_BUSY', message: 'busy' })
    const p = page(); await flushPromises(); expect(p.text()).toContain('在线业务数据'); expect(p.text()).not.toContain('离线数据')
    await p.get('textarea').setValue('查询指标'); await p.get('form').trigger('submit'); await flushPromises()
    expect(p.text()).toContain('手动重试'); expect((p.get('textarea').element as HTMLTextAreaElement).value).toBe('查询指标')
    expect(adminAiApi.stream).toHaveBeenCalledTimes(1); p.unmount()
  })
})
