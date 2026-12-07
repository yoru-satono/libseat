import { describe,it,expect,afterEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { applyLocale } from '@/i18n'
import AiAnalyticsCard from './AiAnalyticsCard.vue'
import AiReportDocument from './AiReportDocument.vue'
import { dashboard,trendResult,onlineReportV2,onlineReport } from '../../../e2e/fixtures/online-analytics'

const card=(data=trendResult())=>mount(AiAnalyticsCard,{props:{result:{id:'trend',type:'queryTrends',query:{},queriedAt:dashboard.metadata.queriedAt,data}}})
afterEach(()=>applyLocale('zh-CN'))
describe('verified trend evidence',()=>{
  it('keeps server fact text, all tied samples and scope in both languages',()=>{
    for(const locale of ['zh-CN','en-US'] as const){applyLocale(locale);const data=trendResult();data.facts[0]!.samples=Array.from({length:12},(_,i)=>({...data.facts[0]!.samples[0]!,date:'2026-11-'+String(i+1).padStart(2,'0')}))
      const view=card(data);expect(view.text()).toContain(data.facts[0]!.text);expect(view.text()).toContain(data.facts[0]!.id);expect(view.text()).toContain('Fixture Library');expect(view.findAll('details li')).toHaveLength(12);view.unmount()}
  })
  it('shows excluded dates and empty evidence without inventing extrema',()=>{
    const data=trendResult();data.reasonCodes=['NO_BUSINESS_RECORDS','IN_PROGRESS_POINTS_EXCLUDED'];data.facts=[];data.validSampleCount=0;data.excludedDates=['2026-11-23'];data.period.periodStatus='IN_PROGRESS'
    const view=card(data);expect(view.text()).toContain('2026-11-23');expect(view.text()).toContain('无业务记录');expect(view.findAll('article')).toHaveLength(0);expect(view.text()).not.toContain('NaN');view.unmount()
  })
  it('retains rate denominators, small samples, percentage points and null relative changes',()=>{
    const data=trendResult();data.metric='NO_SHOW_RATE';const sample={date:'2026-11-19',value:0.5,numerator:1,denominator:2,smallSample:true};data.facts[0]!.samples=[sample];data.facts[0]!.spans=[{start:{...sample,value:0},end:sample,pointCount:2,delta:0.5,percentagePoints:50,relativeChange:null,reasonCode:'ZERO_BASELINE'}]
    const view=card(data);expect(view.text()).toContain('50%');expect(view.text()).toContain('1 / 2');expect(view.text()).toContain('50 个百分点');expect(view.text()).toContain('样本量较少');expect(view.text()).not.toContain('—%');view.unmount()
  })
  it('renders eight saved rows, four charts, facts and both waitlist periods only for v2',()=>{
    for(const locale of ['zh-CN','en-US'] as const){applyLocale(locale);const view=mount(AiReportDocument,{props:{report:onlineReportV2()}});expect(view.findAll('tbody tr')).toHaveLength(8);expect(view.findAll('figure')).toHaveLength(4);expect(view.text()).toContain('T_current_ROOT_MAXIMUM_report');expect(view.findAll('h2')).toHaveLength(3);expect(view.text()).toContain('2026-11-12');view.unmount()}
    const old=mount(AiReportDocument,{props:{report:onlineReport()}});expect(old.findAll('tbody tr')).toHaveLength(5);expect(old.text()).not.toContain('T_current_ROOT');old.unmount()
  })
})
