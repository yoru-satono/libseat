import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import OnlineAnalyticsPage from '@/components/analytics/OnlineAnalyticsPage.vue'
import AnalyticsRecordsPage from '@/pages/admin/AnalyticsRecordsPage.vue'
import { analyticsApi } from '@/api/admin/analytics'
import { csv, dateRange, grainFor } from '@/utils/analyticsView'
import { dashboard, payload, process } from '../../../e2e/fixtures/online-analytics'
vi.mock('@/api/admin/analytics',()=>({analyticsApi:{filters:vi.fn(),dashboard:vi.fn(),comparison:vi.fn(),waitlistProcess:vi.fn(),records:vi.fn(),events:vi.fn()}}))
const response=(data:unknown)=>({data:{data}}) as any
const current=()=>{const d=structuredClone(dashboard);d.period.granularity='DAY';d.period.buckets=d.period.daily.map(day=>({dateFrom:day.businessDate,dateTo:day.businessDate,metrics:day.metrics,periodStatus:day.periodStatus,dataStatus:day.dataStatus}));return d}
async function navigation(url:string){const router=createRouter({history:createMemoryHistory(),routes:[{path:'/admin/analytics',component:{}},{path:'/admin/analytics/records',component:{}}]});await router.push(url);await router.isReady();return router}
async function read(blob:Blob):Promise<string>{return new Promise((resolve,reject)=>{const reader=new FileReader();reader.onload=()=>resolve(String(reader.result));reader.onerror=reject;reader.readAsText(blob)})}
beforeEach(()=>{
  vi.resetAllMocks();vi.mocked(analyticsApi.filters).mockResolvedValue(response({libraries:[],locations:[]}));vi.mocked(analyticsApi.dashboard).mockResolvedValue(response(current()));vi.mocked(analyticsApi.waitlistProcess).mockResolvedValue(response(process));
  vi.mocked(analyticsApi.comparison).mockResolvedValue(response({...structuredClone(payload),current:current().period,previous:current().period}))
  vi.mocked(analyticsApi.records).mockResolvedValue(response({metadata:dashboard.metadata,filter:dashboard.filter,dateFrom:'2026-11-19',dateTo:'2026-11-19',items:[{id:'waiting',seatNo:'01',libraryName:'Library',date:'2026-11-19',startTime:'09:00',endTime:'10:00',floor:1,area:'QUIET',status:'CONVERTED',complete:false}],total:21,page:1,pageSize:20}))
  vi.mocked(analyticsApi.events).mockResolvedValue(response({metadata:dashboard.metadata,waitlistId:'waiting',complete:false,items:[],total:0,page:1,pageSize:100}))
})
describe('exploration',()=>{
  it('calendar presets and automatic grain have explicit boundaries',()=>{
    expect(dateRange('2026-12-06','week')).toEqual(['2026-11-30','2026-12-06']);expect(dateRange('2026-12-01','month')).toEqual(['2026-12-01','2026-12-01']);expect(dateRange('2026-12-07','seven')).toEqual(['2026-11-30','2026-12-06'])
    expect(grainFor('2026-01-01','2026-01-31','AUTO')).toBe('DAY');expect(grainFor('2026-01-01','2026-02-01','AUTO')).toBe('WEEK');expect(grainFor('2026-01-01','2026-12-01','AUTO')).toBe('MONTH')
  })
  it('CSV preserves nulls, quotes and numeric negatives and prevents spreadsheet formulas',async()=>{
    const text=await read(csv([['metric','value'],['=SUM(1,2)',null],[' \t@unsafe',-1],['a"b\nc',3]]))
    expect(text).toContain('"\'=SUM(1,2)",""');expect(text).toContain('"\' \t@unsafe","-1"');expect(text).toContain('"a""b\nc"')
    expect(()=>csv(Array.from({length:5002},()=>['x']))).toThrow('CSV_LIMIT');expect(()=>csv([['x'.repeat(5*1024*1024)]])).toThrow('CSV_LIMIT')
  })
  it('URL restores comparison, rank filters and history without duplicate requests',async()=>{
    const router=await navigation('/admin/analytics?dateFrom=2026-11-19&dateTo=2026-11-19&compare=true&ranking=true&metric=ROOT_CANCELLATION_RATE&excludeSmallSamples=true')
    const page=mount(OnlineAnalyticsPage,{global:{plugins:[router]}});await flushPromises()
    expect(analyticsApi.comparison).toHaveBeenCalledTimes(1);expect(vi.mocked(analyticsApi.comparison).mock.calls[0]![0]).toMatchObject({compare:true,excludeSmallSamples:true,metric:'ROOT_CANCELLATION_RATE',groupBy:'LIBRARY'})
    await page.get('form').trigger('submit');await flushPromises();expect(analyticsApi.comparison).toHaveBeenCalledTimes(2)
    expect(router.currentRoute.value.query.metric).toBe('ROOT_CANCELLATION_RATE')
    await router.push('/admin/analytics?dateFrom=2026-11-18&dateTo=2026-11-18');await flushPromises();expect(analyticsApi.dashboard).toHaveBeenCalledTimes(1)
    router.back();await new Promise(resolve=>setTimeout(resolve,0));await flushPromises();expect(analyticsApi.comparison).toHaveBeenCalledTimes(3);page.unmount()
  })
  it('invalid navigation aborts an unfinished request; its late response cannot render',async()=>{
    let resolve!:(v:any)=>void;vi.mocked(analyticsApi.dashboard).mockReturnValueOnce(new Promise(r=>resolve=r))
    const router=await navigation('/admin/analytics');const page=mount(OnlineAnalyticsPage,{global:{plugins:[router]}});await flushPromises()
    const signal=vi.mocked(analyticsApi.dashboard).mock.calls[0]![1]!
    await router.push('/admin/analytics?dateFrom=bad&dateTo=2026-11-19');await flushPromises();expect(signal.aborted).toBe(true)
    resolve(response(current()));await flushPromises();expect(page.findAll('article')).toHaveLength(0);expect(page.get('[role="alert"]').text()).toContain('日期');page.unmount()
  })
  it('drill-down preserves scope and a safe return URL and exposes incomplete history',async()=>{
    const router=await navigation('/admin/analytics/records?kind=waitlist&cohort=INCOMPLETE&dateFrom=2026-11-19&dateTo=2026-11-19&returnTo=%2Fadmin%2Fanalytics%3Fmetric%3DCHECKED_IN_USERS')
    const page=mount(AnalyticsRecordsPage,{global:{plugins:[router]}});await flushPromises();expect(vi.mocked(analyticsApi.records).mock.calls[0]![0]).toBe('waitlist');expect(page.text()).toContain('不完整过程')
    await page.findAll('button').find(b=>b.text()==='过程时间线')!.trigger('click');await flushPromises();expect(analyticsApi.events).toHaveBeenCalledWith('waiting',1,expect.anything());expect(page.text()).toContain('覆盖不足')
    expect(page.get('a').attributes('href')).toContain('metric=CHECKED_IN_USERS')
    vi.mocked(analyticsApi.records).mockRejectedValueOnce({code:'A0301',message:'Forbidden'});await page.get('form').trigger('submit');await flushPromises();expect(page.find('table').exists()).toBe(false);expect(page.find('ol').exists()).toBe(false);page.unmount()
  })
  it('identical drill queries refresh and a cancelled timeline does not leave controls busy',async()=>{
    const router=await navigation('/admin/analytics/records?kind=waitlist&dateFrom=2026-11-19&dateTo=2026-11-19')
    const page=mount(AnalyticsRecordsPage,{global:{plugins:[router]}});await flushPromises()
    await page.get('form').trigger('submit');await flushPromises();const count=vi.mocked(analyticsApi.records).mock.calls.length
    await page.get('form').trigger('submit');await flushPromises();expect(analyticsApi.records).toHaveBeenCalledTimes(count+1)
    vi.mocked(analyticsApi.events).mockReturnValueOnce(new Promise(()=>{}))
    await page.findAll('button').find(b=>b.text()==='过程时间线')!.trigger('click');await flushPromises()
    const signal=vi.mocked(analyticsApi.events).mock.calls[0]![2]!
    await page.get('form').trigger('submit');await flushPromises();expect(signal.aborted).toBe(true)
    expect(page.findAll('button').find(b=>b.text()==='过程时间线')!.attributes('disabled')).toBeUndefined();page.unmount()
  })
  it('unsubmitted cohort edits cannot replace the applied filter of an in-flight result',async()=>{
    const saved=await analyticsApi.records('reservation',{dateFrom:'2026-11-19',dateTo:'2026-11-19'})
    vi.mocked(analyticsApi.records).mockClear()
    let resolve!:(value:any)=>void;vi.mocked(analyticsApi.records).mockReturnValueOnce(new Promise(r=>resolve=r))
    const router=await navigation('/admin/analytics/records?kind=reservation&cohort=ALL&dateFrom=2026-11-19&dateTo=2026-11-19')
    const page=mount(AnalyticsRecordsPage,{global:{plugins:[router]}});await flushPromises()
    const select=page.findAll('select').find(s=>s.find('option[value="CHECKED"]').exists())!
    await select.setValue('CANCELLED');resolve(saved);await flushPromises()
    expect(vi.mocked(analyticsApi.records).mock.calls[0]![1].cohort).toBe('ALL')
    expect(page.text()).toContain('全部 · 本次总数');expect(select.element.value).toBe('CANCELLED');page.unmount()
  })
  it('older online responses keep daily facts for automatic long ranges',async()=>{
    const old=structuredClone(dashboard);old.metadata.metricVersion='1.0'
    vi.mocked(analyticsApi.dashboard).mockResolvedValue(response(old))
    const router=await navigation('/admin/analytics?dateFrom=2026-01-01&dateTo=2026-11-19')
    const page=mount(OnlineAnalyticsPage,{global:{plugins:[router]}});await flushPromises()
    expect(page.find('[role="alert"]').exists()).toBe(false);expect(page.find('svg rect').exists()).toBe(true)
    expect(analyticsApi.waitlistProcess).not.toHaveBeenCalled()
    expect(page.findAll('select').find(s=>s.find('option[value="MONTH"]').exists())!.element.value).toBe('DAY');page.unmount()
  })

})
