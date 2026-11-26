import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import AiChatPage from '@/pages/user/AiChatPage.vue'

vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ currentUser: { id: 'user-1' } }) }))
vi.mock('@/api/ai', () => ({
  aiApi: { status: vi.fn(), create: vi.fn(), get: vi.fn(), remove: vi.fn(), cancel: vi.fn() }, streamAiMessage: vi.fn(),
}))
const { aiApi, streamAiMessage } = await import('@/api/ai')
const mountPage = () => mount(AiChatPage, { global: { stubs: { UserLayout: { template: '<div><slot /></div>' } } } })

describe('AI 助手页面', () => {
  beforeEach(() => {
    vi.resetAllMocks(); sessionStorage.clear()
    Object.defineProperty(HTMLElement.prototype, 'scrollTo', { value: vi.fn(), configurable: true })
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
