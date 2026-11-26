import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import AiAnalyticsCard from './AiAnalyticsCard.vue'
import type { AnalyticsResult } from '@/api/admin/ai'
const period = () => ({ dateFrom: '2026-11-03', dateTo: '2026-11-04', coverage: 'COMPLETE', publishedDays: 2, missingDates: [], quality: 'PASS', summary: { rootReservationCount: 4, cancelledRootCount: 0, noShowRate: 0.5, noShowNumerator: 2, noShowDenominator: 4 }, daily: [{ businessDate: '2026-11-03', value: 0.5, published: true }], partitions: [{ businessDate: '2026-11-03', modelRunId: 'model-1', inputRunId: 'input-1', asOf: '2026-11-05T00:00:00Z', quality: 'PASS', generatedAt: '2026-11-05T01:00:00Z' }] })
const result = () => ({ id: 'r1', type: 'comparePeriods', query: {}, queriedAt: '2026-11-26T00:00:00Z', data: { kind: 'COMPARISON', metric: 'NO_SHOW_RATE', filter: { libraryId: 'a', libraryName: '甲馆', floor: 0, area: 'QUIET' }, current: period(), previous: { ...period(), summary: { ...period().summary, noShowRate: 0.1 } }, comparable: true, change: { delta: 0.4, percentagePoints: 40, relativeChange: 4, reason: null }, ranking: [] } }) as unknown as AnalyticsResult
describe('运营结果卡片', () => {
  it('展示分子分母与后端百分点、相对变化，不自行计算', () => {
    const card = mount(AiAnalyticsCard, { props: { result: result() } })
    expect(card.text()).toContain('甲馆 · 0 层 · 安静区'); expect(card.text()).toContain('2 / 4 已判定预约')
    expect(card.text()).toContain('+40 个百分点'); expect(card.text()).toContain('+400 %'); expect(card.find('svg').attributes('aria-label')).toContain('爽约率')
  })
  it('缺失日期明确暂停比较和排名，汇总仍可见', () => {
    const r: any = result(); r.data.comparable = false; r.data.change = null; r.data.comparisonReason = '未完整发布，不计算差值或排名'; r.data.current.coverage = 'PARTIAL'; r.data.current.missingDates = ['2026-11-04']
    const card = mount(AiAnalyticsCard, { props: { result: r } }); expect(card.text()).toContain('未完整发布'); expect(card.text()).toContain('缺失日期：2026-11-04'); expect(card.find('table').exists()).toBe(false); expect(card.text()).not.toContain('个百分点')
  })
  it('空分母为暂无可判定，发布证据可展开', () => {
    const r: any = result(); r.data.current.summary.noShowRate = null; r.data.change = { delta: null, percentagePoints: null, relativeChange: null, reason: '比例分母为零' }
    const card = mount(AiAnalyticsCard, { props: { result: r } }); expect(card.text()).toContain('暂无可判定数据'); expect(card.text()).toContain('模型批次 model-1'); expect(card.text()).not.toContain('NaN')
  })
  it('排名使用后端名次和数值，保留排除数', () => {
    const r: any = result(); r.data.groupBy = 'LIBRARY'; r.data.excludedLibraries = 1; r.data.ranking = [{ rank: 1, libraryId: 'a', libraryName: '甲馆', value: 0.5, numerator: 2, denominator: 4, change: r.data.change }]
    const card = mount(AiAnalyticsCard, { props: { result: r } }); expect(card.findAll('tbody tr')).toHaveLength(1); expect(card.text()).toContain('空比例排除 1 馆'); expect(card.text()).toContain('50 %')
  })
})
