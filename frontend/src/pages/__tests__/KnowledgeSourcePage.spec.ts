import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import KnowledgeSourcePage from '@/pages/user/KnowledgeSourcePage.vue'

vi.mock('vue-router', () => ({ useRoute: () => ({ params: { source: 'user-guide', section: 'cancel-booking' }, query: { version: 'v1' }, fullPath: '/ai/knowledge/user-guide/cancel-booking?version=v1' }), RouterLink: { template: '<a><slot /></a>' } }))
vi.mock('@/api/ai', () => ({ aiApi: { source: vi.fn() } }))
const { aiApi } = await import('@/api/ai')
const mountPage = () => mount(KnowledgeSourcePage, { global: { stubs: { UserLayout: { template: '<div><slot /></div>' } } } })
describe('来源阅读页', () => {
  beforeEach(() => vi.resetAllMocks())
  it('读取指定版本并纯文本展示章节正文', async () => {
    vi.mocked(aiApi.source).mockResolvedValue({ data: { data: { title: '用户说明', heading: '取消规则', version: 'v1', body: '<img src=x onerror=alert(1)>提前30分钟' } } } as any)
    const page = mountPage(); await flushPromises()
    expect(aiApi.source).toHaveBeenCalledWith('user-guide', 'cancel-booking', 'v1')
    expect(page.text()).toContain('提前30分钟')
    expect(page.find('img').exists()).toBe(false)
    page.unmount()
  })
  it('已更新或无权限时不显示旧正文', async () => {
    vi.mocked(aiApi.source).mockRejectedValue({ code: 'A0410' })
    const page = mountPage(); await flushPromises()
    expect(page.get('[role=alert]').text()).toContain('来源已更新、不可用或无权访问')
    expect(page.find('article').exists()).toBe(false)
    page.unmount()
  })
})
