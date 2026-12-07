import { mount, flushPromises } from '@vue/test-utils'
import { describe, it, expect, vi } from 'vitest'
import AnalyticsPage from '../admin/AnalyticsPage.vue'

const mocks = vi.hoisted(() => ({ filters: vi.fn(), dashboard: vi.fn() }))
vi.mock('@/api/admin/analytics', () => ({ analyticsApi: mocks }))
vi.mock('@/api/admin/ai', () => ({ adminAiApi: { status: async () => ({ data: { data: { analyticsMode: 'offline' } } }) } }))

describe('运营分析', () => {
  it('未发布数据不显示虚构的零指标，查询失败仍保留旧响应', async () => {
    mocks.filters.mockResolvedValue({ data: { data: { libraries: [], locations: [] } } })
    mocks.dashboard.mockResolvedValueOnce({ data: { data: { summary: null, daily: [], hours: [], partitions: [], missingDates: ['2026-11-21'], coverage: 'NONE', quality: null, recentRuns: [] } } })
    const wrapper = mount(AnalyticsPage)
    await flushPromises()
    expect(wrapper.text()).toContain('所选日期尚未发布')
    expect(wrapper.findAll('.metric-value').map(x => x.text())).toEqual(['—', '—', '—', '—', '—'])
    mocks.dashboard.mockRejectedValueOnce(new Error('服务不可用'))
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('下方保留上次查询结果')
    wrapper.unmount()
  })
  it('等待响应时编辑筛选，不会将旧数据标为新范围', async () => {
    mocks.filters.mockResolvedValue({ data: { data: { libraries: [], locations: [] } } })
    let complete!: (value: unknown) => void
    mocks.dashboard.mockImplementationOnce(() => new Promise(resolve => { complete = resolve }))
    const wrapper = mount(AnalyticsPage)
    await flushPromises()
    const query = mocks.dashboard.mock.calls.at(-1)![0]
    await wrapper.get('input[aria-label="开始日期"]').setValue('2030-01-01')
    await wrapper.get('input[aria-label="结束日期"]').setValue('2030-01-02')
    complete({ data: { data: { summary: null, daily: [], hours: [], partitions: [], missingDates: [], coverage: 'NONE', quality: null, recentRuns: [] } } })
    await flushPromises()
    expect(wrapper.get('.publication-line').text()).toContain(query.dateFrom)
    expect(wrapper.get('.publication-line').text()).not.toContain('2030-01-01')
    wrapper.unmount()
  })
})
