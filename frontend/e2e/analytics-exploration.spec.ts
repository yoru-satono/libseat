import { test, expect } from '@playwright/test'
import { readFile } from 'node:fs/promises'
import { dashboard, payload, process } from './fixtures/online-analytics'
import zh from '../src/i18n/zh-CN/admin.json' with {type:'json'}
import en from '../src/i18n/en-US/admin.json' with {type:'json'}
for(const locale of ['zh-CN','en-US'] as const)for(const width of [390,1440])test(`exploration ${locale} ${width}`,async({page},info)=>{
  const labels=locale==='zh-CN'?zh:en,errors:string[]=[],counts={dashboard:0,comparison:0,records:0},renderMs:number[]=[]
  page.on('pageerror',e=>errors.push(e.message));await page.setViewportSize({width,height:950});await page.clock.setFixedTime(new Date('2026-12-07T02:00:00Z'))
  await page.addInitScript(()=>localStorage.setItem('accessToken','fixture'))
  await page.route('**/api/v1/**',async route=>{
    const url=new URL(route.request().url()),path=url.pathname.replace('/api/v1','')
    const from=url.searchParams.get('dateFrom')||'2026-11-19',to=url.searchParams.get('dateTo')||from
    const period={...dashboard.period,dateFrom:from,dateTo:to,granularity:url.searchParams.get('granularity')||'DAY',buckets:[{dateFrom:from,dateTo:to,metrics:dashboard.period.summary,periodStatus:'COMPLETE',dataStatus:'HAS_RECORDS'}]}
    let data:unknown
    if(path==='/users/me')data={id:'admin',realName:'Fixture',userNo:'fixture',role:'ADMIN',status:'ACTIVE',preferredLocale:locale}
    else if(path==='/admin/ai/status')data={enabled:true,analyticsEnabled:true,analyticsMode:'online'}
    else if(path==='/admin/analytics/filters')data={libraries:[],locations:[]}
    else if(path==='/admin/analytics/dashboard'){counts.dashboard++;data={...dashboard,period,hours:[]};await page.evaluate(()=>{(window as any).analyticsResponseAt=performance.now()})}
    else if(path==='/admin/analytics/comparison'){
      counts.comparison++;data={...payload,current:period,previous:{...period,dateFrom:'2026-10-01',dateTo:'2026-10-31'},ranking:[{rank:1,libraryId:'library',libraryName:'Fixture library',value:1,numerator:1,denominator:1,smallSample:true,previousValue:0,change:{delta:1,percentagePoints:100,relativeChange:null,reasonCode:'ZERO_BASELINE'}}]}
    }else if(path==='/admin/analytics/waitlist-process')data={...process,dateFrom:from,dateTo:to}
    else if(path.endsWith('/events'))data={metadata:dashboard.metadata,waitlistId:'wait-fixture',complete:false,total:101,page:Number(url.searchParams.get('page')||1),pageSize:100,items:[{id:'event',occurredAt:dashboard.metadata.asOf,type:'NOTIFIED',fromStatus:'WAITING',toStatus:'NOTIFIED',reason:null,source:null,offeredStartTime:'10:00',offeredEndTime:'11:00',notificationDeadline:dashboard.metadata.asOf,reservationId:null}]}
    else if(path.endsWith('-records')){
      counts.records++;data={metadata:dashboard.metadata,filter:dashboard.filter,dateFrom:from,dateTo:to,total:1,page:1,pageSize:20,items:[{id:path.includes('waitlist')?'wait-fixture':'root-fixture',seatNo:'01',libraryName:'Fixture library',floor:1,area:'QUIET',date:from,startTime:'09:00',endTime:'10:00',status:'COMPLETED',complete:false}]}
    }else data={items:[],total:0}
    await route.fulfill({json:{code:'00000',data}})
  })
  await page.goto('/admin/analytics?dateFrom=2026-11-30&dateTo=2026-12-06')
  await expect(page.getByRole('heading',{name:labels.online.title,exact:true})).toBeVisible();await expect(page.getByText(labels.explore.exportApplied,{exact:true})).toBeVisible()
  renderMs.push(await page.evaluate(()=>performance.now()-(window as any).analyticsResponseAt))
  await page.getByRole('checkbox',{name:labels.explore.compare,exact:true}).check();await page.getByRole('checkbox',{name:labels.explore.ranking,exact:true}).check()
  await page.getByRole('button',{name:labels.AnalyticsPage.text5,exact:true}).click();await expect(page.getByRole('cell',{name:/Fixture library/})).toBeVisible();expect(counts.comparison).toBe(1)
  expect(new URL(page.url()).searchParams.get('compare')).toBe('true');await page.reload();await expect(page.getByRole('cell',{name:/Fixture library/})).toBeVisible();expect(counts.comparison).toBe(2)
  const download=page.waitForEvent('download');await page.getByRole('button',{name:labels.explore.exportsummary,exact:true}).click();const file=await download;const text=await readFile((await file.path())!,'utf8');expect(text).toContain('BUSINESS_DB');expect(text).toContain('rootCancellationRate');expect(text).toContain('collectionStartedAt')
  await page.getByRole('button',{name:labels.explore.CANCELLED,exact:true}).click();await expect(page).toHaveURL(/analytics\/records/);await expect(page.getByText('root-fixture',{exact:true})).toBeVisible();expect(new URL(page.url()).searchParams.get('cohort')).toBe('CANCELLED')
  await page.getByRole('link',{name:labels.explore.back,exact:true}).click();await expect(page.getByRole('cell',{name:/Fixture library/})).toBeVisible();expect(new URL(page.url()).searchParams.get('compare')).toBe('true')
  await page.getByRole('button',{name:labels.explore.INCOMPLETE,exact:true}).click();await expect(page.getByText('wait-fixture',{exact:true})).toBeVisible();await page.getByRole('button',{name:labels.explore.timeline,exact:true}).click();await expect(page.getByRole('region',{name:labels.explore.timeline,exact:true})).toContainText(labels.online.insufficient)
  const timeline=page.getByRole('region',{name:labels.explore.timeline,exact:true});await timeline.getByRole('button',{name:labels.explore.next,exact:true}).click();await expect(timeline).toContainText('2 / 2')
  await page.screenshot({path:info.outputPath('drill.png'),fullPage:true})
  await page.goto('/admin/analytics?dateFrom=2026-01-01&dateTo=2026-12-06');await expect(page.getByText(labels.explore.exportApplied,{exact:true})).toBeVisible();renderMs.push(await page.evaluate(()=>performance.now()-(window as any).analyticsResponseAt));
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+2)).toBe(true);expect(errors).toEqual([])
  await info.attach('render-times.json',{body:JSON.stringify({range:['sevenDay','annual'],renderMs,note:'Fixed API facts; browser rendering only, includes assertion scheduling.'}),contentType:'application/json'})
  await page.screenshot({path:info.outputPath('dashboard.png'),fullPage:true})
})
