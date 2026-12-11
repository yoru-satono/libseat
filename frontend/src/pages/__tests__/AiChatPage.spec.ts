import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import AiChatPage from '@/pages/user/AiChatPage.vue'

vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ currentUser: { id: 'user-1' } }) }))
vi.mock('@/api/ai', () => ({
  aiApi: { status: vi.fn(), create: vi.fn(), get: vi.fn(), remove: vi.fn(), cancel: vi.fn(), prepareAction: vi.fn(), getAction: vi.fn(), confirmAction: vi.fn(), dismissAction: vi.fn() }, streamAiMessage: vi.fn(),
}))
const { aiApi, streamAiMessage } = await import('@/api/ai')
const mountPage = () => mount(AiChatPage, { global: { stubs: { UserLayout: { template: '<div><slot /></div>' }, RouterLink: { props: ['to'], template: '<a :href="to"><slot /></a>' } } } })

describe('AI 助手页面', () => {
  const pendingAction = () => ({ id: 'action-1', conversationId: 'conversation', type: 'CREATE', status: 'PENDING', target: { seat: { id: 'seat', libraryName: '中心馆', seatNo: 'A01', floor: 0, hasPower: true }, reservationId: null, date: '2026-11-27', startTime: '14:00', endTime: '16:00' }, createdAt: new Date().toISOString(), expiresAt: new Date(Date.now() + 300000).toISOString(), result: null, error: null })
  it('恢复会话时同时显示知识来源', async () => {
    sessionStorage.setItem('libseat.ai.conversation.user-1', 'conversation')
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.get).mockResolvedValue({ data: { data: { id: 'conversation', messages: [{ role: 'assistant', content: '资料说明[1]', knowledge: { status: 'available', indexVersion: 'index', sources: [{ number: 1, sourceId: 'user-guide', sectionId: 'cancel-booking', title: '用户说明', heading: '取消规则', version: 'v1' }] } }] } } } as any)
    const page = mountPage(); await flushPromises()
    expect(page.text()).toContain('取消规则')
    expect(page.text()).toContain('知识依据')
    page.unmount()
  })
  const result = { id: 'result', type: 'listLibraries', query: {}, queriedAt: '2026-11-26T10:00:00+08:00', data: { items: [{ id: 'library', name: '中心馆', address: '东区' }], total: 1, page: 1, totalPages: 1, pageSize: 20 } }
  beforeEach(() => {
    vi.resetAllMocks(); sessionStorage.clear()
    Object.defineProperty(HTMLElement.prototype, 'scrollTo', { value: vi.fn(), configurable: true })
  })

  it('模型中断后完整卡片仍可明确确认，确认前不执行业务', async () => {
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.create).mockResolvedValue({ data: { data: { id: 'conversation' } } } as any)
    const pending = pendingAction()
    vi.mocked(streamAiMessage).mockImplementation(async (_id, _message, _signal, event) => {
      event({ event: 'action_proposed', data: pending })
      throw new Error('模型中断')
    })
    vi.mocked(aiApi.confirmAction).mockResolvedValue({ data: { data: { ...pending, status: 'SUCCEEDED', result: { id: 'reservation-1' } } } } as any)
    const page = mountPage(); await flushPromises(); await page.get('textarea').setValue('订第二个')
    await page.get('form').trigger('submit'); await flushPromises()
    expect(aiApi.confirmAction).not.toHaveBeenCalled()
    expect(page.text()).toContain('模型中断')
    await page.findAll('button').find(button => button.text() === '确认预约')!.trigger('click'); await flushPromises()
    expect(aiApi.confirmAction).toHaveBeenCalledWith('action-1')
    expect(page.text()).toContain('预约已成功创建'); page.unmount()
  })
  it('确认响应丢失后读取原结果，不重复发起或误报失败', async () => {
    sessionStorage.setItem('libseat.ai.conversation.user-1.action', 'action-1')
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    const pending = pendingAction()
    vi.mocked(aiApi.getAction).mockResolvedValueOnce({ data: { data: pending } } as any)
      .mockResolvedValueOnce({ data: { data: { ...pending, status: 'SUCCEEDED', result: { id: 'reservation-1' } } } } as any)
    vi.mocked(aiApi.confirmAction).mockRejectedValue(new Error('network lost'))
    const page = mountPage(); await flushPromises()
    await page.findAll('button').find(button => button.text() === '确认预约')!.trigger('click'); await flushPromises()
    expect(aiApi.confirmAction).toHaveBeenCalledTimes(1)
    expect(aiApi.getAction).toHaveBeenLastCalledWith('action-1')
    expect(page.text()).toContain('预约已成功创建'); expect(page.text()).not.toContain('执行未成功'); page.unmount()
  })
  it('聊天丢失后仍能凭保存的操作编号恢复结果', async () => {
    sessionStorage.setItem('libseat.ai.conversation.user-1', 'expired')
    sessionStorage.setItem('libseat.ai.conversation.user-1.action', 'action-1')
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.get).mockRejectedValue({ code: 'A0410' })
    vi.mocked(aiApi.getAction).mockResolvedValue({ data: { data: { ...pendingAction(), status: 'SUCCEEDED', result: { id: 'reservation-1' } } } } as any)
    const page = mountPage(); await flushPromises()
    expect(page.text()).toContain('预约已成功创建')
    expect(sessionStorage.getItem('libseat.ai.conversation.user-1')).toBeNull()
    expect(aiApi.confirmAction).not.toHaveBeenCalled(); page.unmount()
  })
  it('确认后到达的重复待确认事件不会覆盖成功结果', async () => {
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.create).mockResolvedValue({ data: { data: { id: 'conversation' } } } as any)
    const pending = pendingAction()
    let emit: Parameters<typeof streamAiMessage>[3]
    vi.mocked(streamAiMessage).mockImplementation((_id, _message, signal, event) => {
      emit = event; event({ event: 'action_proposed', data: pending })
      return new Promise((_resolve, reject) => signal.addEventListener('abort', () => reject(new DOMException('Stopped', 'AbortError'))))
    })
    vi.mocked(aiApi.confirmAction).mockResolvedValue({ data: { data: { ...pending, status: 'SUCCEEDED', result: { id: 'reservation-1' } } } } as any)
    const page = mountPage(); await flushPromises(); await page.get('textarea').setValue('订这个')
    await page.get('form').trigger('submit'); await flushPromises()
    await page.findAll('button').find(button => button.text() === '确认预约')!.trigger('click'); await flushPromises()
    emit!({ event: 'action_proposed', data: pending }); await flushPromises()
    expect(page.text()).toContain('预约已成功创建')
    expect(page.findAll('button').some(button => button.text() === '确认预约')).toBe(false)
    page.unmount()
  })

  it('流式结果显示卡片，成功后保留完整状态', async () => {
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.create).mockResolvedValue({ data: { data: { id: 'conversation' } } } as any)
    vi.mocked(streamAiMessage).mockImplementation(async (_id, _message, _signal, event) => {
      event({ event: 'tool_result', data: result })
      event({ event: 'delta', data: { text: '找到一个馆' } })
      event({ event: 'done', data: {} })
    })
    const wrapper = mountPage(); await flushPromises()
    await wrapper.get('textarea').setValue('查图书馆'); await wrapper.get('form').trigger('submit'); await flushPromises()
    expect(wrapper.text()).toContain('中心馆')
    expect(wrapper.text()).toContain('查询快照')
    expect(wrapper.text()).not.toContain('未完成 ·')
    wrapper.unmount()
  })

  it('重新加载会话恢复服务端保存的卡片', async () => {
    sessionStorage.setItem('libseat.ai.conversation.user-1', 'conversation')
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.get).mockResolvedValue({ data: { data: { id: 'conversation', messages: [{ role: 'assistant', content: '查询完成', results: [result] }] } } } as any)
    const wrapper = mountPage(); await flushPromises()
    expect(wrapper.text()).toContain('中心馆')
    expect(streamAiMessage).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('服务关闭时显示明确状态并禁用输入', async () => {
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: false } } } as any)
    const wrapper = mountPage(); await flushPromises()
    expect(wrapper.text()).toContain('AI 助手尚未启用')
    expect(wrapper.get('textarea').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })

  it('展示逐步回答，成功后允许继续发送', async () => {
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.create).mockResolvedValue({ data: { data: { id: 'conversation', messages: [] } } } as any)
    vi.mocked(streamAiMessage).mockImplementation(async (_id, _message, _signal, event) => {
      event({ event: 'start', data: { requestId: 'request' } })
      event({ event: 'delta', data: { text: '阅读计划' } })
      event({ event: 'done', data: {} })
    })
    const wrapper = mountPage(); await flushPromises()
    await wrapper.get('textarea').setValue('帮我安排阅读')
    await wrapper.get('form').trigger('submit'); await flushPromises()
    expect(wrapper.text()).toContain('阅读计划')
    expect(wrapper.text()).not.toContain('未完成 ·')
    expect(wrapper.get('textarea').attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('失败回答标记未完成，输入恢复以便重试', async () => {
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.create).mockResolvedValue({ data: { data: { id: 'conversation' } } } as any)
    vi.mocked(streamAiMessage).mockRejectedValue(new Error('回答超时'))
    const wrapper = mountPage(); await flushPromises()
    await wrapper.get('textarea').setValue('hello')
    await wrapper.get('form').trigger('submit'); await flushPromises()
    expect(wrapper.text()).toContain('回答超时')
    expect(wrapper.text()).toContain('未完成 ·')
    expect((wrapper.get('textarea').element as HTMLTextAreaElement).value).toBe('hello')
    wrapper.unmount()
  })

  it('过期会话会被清除，不携带旧会话继续提交', async () => {
    sessionStorage.setItem('libseat.ai.conversation.user-1', 'expired')
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.get).mockRejectedValue({ code: 'A0410' })
    const wrapper = mountPage(); await flushPromises()
    expect(sessionStorage.getItem('libseat.ai.conversation.user-1')).toBeNull()
    expect(wrapper.text()).toContain('今天想聊些什么')
    wrapper.unmount()
  })

  it('停止按钮终止本地流，并按请求 ID 取消后端生成', async () => {
    vi.mocked(aiApi.status).mockResolvedValue({ data: { data: { enabled: true } } } as any)
    vi.mocked(aiApi.create).mockResolvedValue({ data: { data: { id: 'conversation' } } } as any)
    vi.mocked(aiApi.cancel).mockResolvedValue({} as any)
    vi.mocked(streamAiMessage).mockImplementation((_id, _message, signal, event) => {
      event({ event: 'start', data: { requestId: 'request' } })
      return new Promise((_resolve, reject) => signal.addEventListener('abort', () => reject(new DOMException('Stopped', 'AbortError'))))
    })
    const wrapper = mountPage(); await flushPromises()
    await wrapper.get('textarea').setValue('hello')
    await wrapper.get('form').trigger('submit'); await flushPromises()
    const stop = wrapper.findAll('button').find(button => button.text().includes('停止生成'))!
    await stop.trigger('click'); await flushPromises()
    expect(aiApi.cancel).toHaveBeenCalledWith('conversation', 'request')
    expect(wrapper.text()).toContain('未完成 ·')
    expect(wrapper.findAll('button').some(button => button.text() === '发送')).toBe(true)
    wrapper.unmount()
  })
})
