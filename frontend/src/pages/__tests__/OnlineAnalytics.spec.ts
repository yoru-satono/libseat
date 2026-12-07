import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import OnlineAnalyticsPage from '@/components/analytics/OnlineAnalyticsPage.vue'
import AiAnalyticsCard from '@/components/ai/AiAnalyticsCard.vue'
import AiReportDocument from '@/components/ai/AiReportDocument.vue'
import { analyticsApi } from '@/api/admin/analytics'
import { applyLocale } from '@/i18n'
import { dashboard, payload, onlineReport } from '../../../e2e/fixtures/online-analytics'
import legacyReport from '../../../e2e/fixtures/ai5-report.json'
import type { AnalyticsResult } from '@/api/admin/ai'
import type { AiReport } from '@/api/admin/reports'
vi.mock('@/api/admin/analytics', () => ({ analyticsApi: { filters: vi.fn(), dashboard: vi.fn() } }))
const response = (data: unknown) => ({ data: { data } }) as any
describe('在线分析入口', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(analyticsApi.filters).mockResolvedValue(response({ libraries: [], locations: [] }))
    vi.mocked(analyticsApi.dashboard).mockResolvedValue(response(structuredClone(dashboard)))
  })
  it('显示在线截点与零分母，小时数据只在点击后查询', async () => {
    const page = mount(OnlineAnalyticsPage); await flushPromises()
    expect(page.text()).toContain('统计截止'); expect(page.text()).toContain('—'); expect(page.text()).not.toContain('发布批次')
    expect(analyticsApi.dashboard).toHaveBeenCalledTimes(1)
    expect(vi.mocked(analyticsApi.dashboard).mock.calls[0]![0].includeHours).toBe(false)
    await page.findAll('button').find(b => b.text().includes('小时'))!.trigger('click'); await flushPromises()
    expect(vi.mocked(analyticsApi.dashboard).mock.calls[1]![0].includeHours).toBe(true); page.unmount()
  })
  it('BUSY 保留旧结果且不自动重试，手动重试恢复', async () => {
    const page = mount(OnlineAnalyticsPage); await flushPromises()
    vi.mocked(analyticsApi.dashboard).mockRejectedValueOnce({ reason: 'ANALYTICS_BUSY', message: 'busy' })
    await page.get('form').trigger('submit'); await flushPromises()
    expect(page.get('[role="alert"]').text()).toContain('手动重试'); expect(page.text()).toContain('上次查询结果')
    expect(page.findAll('article')).toHaveLength(5); expect(analyticsApi.dashboard).toHaveBeenCalledTimes(2)
    await page.get('[role="alert"] button').trigger('click'); await flushPromises()
    expect(analyticsApi.dashboard).toHaveBeenCalledTimes(3); expect(page.find('[role="alert"]').exists()).toBe(false); page.unmount()
  })
  it('筛选读取失败也能手动恢复，离开页面取消请求', async () => {
    vi.mocked(analyticsApi.filters).mockRejectedValueOnce(new Error('filters unavailable'))
    const page = mount(OnlineAnalyticsPage); await flushPromises(); expect(analyticsApi.dashboard).not.toHaveBeenCalled()
    await page.get('[role="alert"] button').trigger('click'); await flushPromises(); expect(analyticsApi.filters).toHaveBeenCalledTimes(2)
    const signal = vi.mocked(analyticsApi.dashboard).mock.calls[0]![1]!; page.unmount(); expect(signal.aborted).toBe(true)
  })
  it('权限变化后清除先前显示的运营结果', async () => {
    const page = mount(OnlineAnalyticsPage); await flushPromises(); expect(page.findAll('article')).toHaveLength(5)
    vi.mocked(analyticsApi.dashboard).mockRejectedValueOnce({ code: 'A0301', message: 'Forbidden' })
    await page.get('form').trigger('submit'); await flushPromises()
    expect(page.findAll('article')).toHaveLength(0); expect(page.get('[role="alert"]').text()).not.toContain('上次查询结果'); page.unmount()
  })
  it('英文空结果区分零计数和不可计算比例', async () => {
    applyLocale('en-US'); const empty = structuredClone(dashboard); empty.period.dataStatus = 'EMPTY'; empty.period.summary.checkinRate = null
    vi.mocked(analyticsApi.dashboard).mockResolvedValue(response(empty))
    const page = mount(OnlineAnalyticsPage); await flushPromises(); expect(page.text()).toContain('No business records'); expect(page.text()).toContain('Live business data'); page.unmount()
  })
  it('在线 AI 卡片与状态不走旧发布分支，零基数不显示伪百分比', () => {
    const data = { ...structuredClone(payload), change: { delta: 1, percentagePoints: null, relativeChange: null, reasonCode: 'ZERO_BASELINE' } }
    const result = { id: 'fixture', type: 'queryMetrics', query: {}, queriedAt: dashboard.metadata.queriedAt, data } as AnalyticsResult
    const card = mount(AiAnalyticsCard, { props: { result } }); expect(card.text()).toContain('统计截止'); expect(card.text()).not.toContain('—%'); expect(card.text()).not.toContain('已发布'); card.unmount()
    const status = mount(AiAnalyticsCard, { props: { result: { ...result, type: 'getAnalyticsStatus', data: { kind: 'STATUS', mode: 'online', enabled: true, available: false, reason: 'ANALYTICS_BUSY' } } } })
    expect(status.text()).toContain('手动重试'); status.unmount()
  })
  it('新旧周报按模板展示证据，未知模板拒绝展示正文', () => {
    const old = mount(AiReportDocument, { props: { report: legacyReport as unknown as AiReport } }); expect(old.text()).toContain('批次'); old.unmount()
    const current = onlineReport(); const online = mount(AiReportDocument, { props: { report: current } }); expect(online.text()).toContain('统计截止'); expect(online.text()).not.toContain('批次'); online.unmount()
    const unknown = mount(AiReportDocument, { props: { report: { ...current, templateVersion: 'future-v9' } } }); expect(unknown.find('article').exists()).toBe(false); expect(unknown.find('[role="alert"]').exists()).toBe(true); unknown.unmount()
  })
  it('在线 AI 保留趋势、排除数量、小样本及逐馆前期变化', () => {
    const data = { ...structuredClone(payload), groupBy: 'LIBRARY', previous: structuredClone(payload.current), excludedLibraries: 2,
      ranking: [{ rank: 1, libraryId: 'fixture', libraryName: 'Fixture Library', value: 1, numerator: 1, denominator: 1, smallSample: true, previousValue: 0,
        change: { delta: 1, percentagePoints: null, relativeChange: null, reasonCode: 'ZERO_BASELINE' } }] }
    const card = mount(AiAnalyticsCard, { props: { result: { id: 'fixture', type: 'comparePeriods', query: {}, queriedAt: dashboard.metadata.queriedAt, data } as AnalyticsResult } })
    expect(card.find('svg rect').exists()).toBe(true); expect(card.get('table').text()).toContain('Fixture Library'); expect(card.get('table').text()).toContain('样本量较少')
    const cells = card.get('table').findAll('tbody td')
    expect(cells[3]!.text()).toBe('0'); expect(cells[4]!.text()).toBe('1'); card.unmount()
  })
})
