import { test,expect } from '@playwright/test'
import { readFile,writeFile,mkdir } from 'node:fs/promises'
import { resolve,dirname } from 'node:path'
import zh from '../src/i18n/zh-CN/admin.json' with {type:'json'}
import en from '../src/i18n/en-US/admin.json' with {type:'json'}

// Real 100k-row HTTP snapshots produced by OnlineAcceptanceBenchmarkTest. Never fabricates a smaller annual series.
const evidence=process.env.LIBSEAT_ONLINE_RENDER_EVIDENCE
test.skip(!evidence,'Explicit acceptance snapshot directory required')
for(const locale of ['zh-CN','en-US'] as const)for(const width of [390,1440])test(`render acceptance ${locale} ${width}`,async({page},info)=>{
  test.setTimeout(120000)
  const labels=locale==='zh-CN'?zh:en,errors:string[]=[],samples:Record<string,number[]>={seven:[],annual:[]}
  const load=async(name:string)=>JSON.parse(await readFile(resolve(evidence!,name+'.json'),'utf8'))
  const snapshots={seven:await load('seven'),annual:await load('annualWEEK')},filters=await load('filters'),processData=await load('process'),processSeven=await load('processSeven')
  expect(snapshots.annual.period.daily).toHaveLength(365)
  page.on('pageerror',e=>errors.push(e.message));await page.setViewportSize({width,height:950})
  await page.addInitScript(()=>localStorage.setItem('accessToken','render-fixture'))
  await page.route('**/api/v1/**',async route=>{
    const url=new URL(route.request().url()),path=url.pathname.replace('/api/v1','');let data:unknown
    if(path==='/users/me')data={id:'render-admin',realName:'Fixture',role:'ADMIN',status:'ACTIVE',preferredLocale:locale}
    else if(path==='/admin/ai/status')data={enabled:true,analyticsEnabled:true,analyticsMode:'online'}
    else if(path==='/admin/analytics/filters')data=filters
    else if(path==='/admin/analytics/waitlist-process')data=url.searchParams.get('dateFrom')==='2025-12-07'?processData:processSeven
    else if(path==='/admin/analytics/dashboard'){
      expect(url.searchParams.get('includeHours')).not.toBe('true')
      data=url.searchParams.get('dateFrom')==='2025-12-07'?snapshots.annual:snapshots.seven
    }else data={items:[],total:0}
    await route.fulfill({json:{code:'00000',data}})
  })
  for(const kind of ['seven','annual'] as const)for(let n=0;n<20;n++){
    const from=kind==='annual'?'2025-12-07':'2026-11-30'
    await page.goto('/admin/analytics?dateFrom='+from+'&dateTo=2026-12-06')
    await expect(page.locator('svg[role="img"] rect')).toHaveCount(snapshots[kind].period.buckets.length)
    const exportButton=page.getByRole('button',{name:labels.explore.exportsummary,exact:true});await expect(exportButton).toBeEnabled()
    // Include browser/driver assertion scheduling in the upper bound, measured from actual resource responseEnd.
    const ms=await page.evaluate(async()=>{await new Promise<void>(r=>requestAnimationFrame(()=>requestAnimationFrame(()=>r())));const entry=performance.getEntriesByType('resource').filter(e=>e.name.includes('/admin/analytics/dashboard?')).at(-1) as PerformanceResourceTiming;return performance.now()-entry.responseEnd})
    samples[kind].push(ms)
    expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+2)).toBeTruthy()
  }
  const p95=(v:number[])=>[...v].sort((a,b)=>a-b)[Math.ceil(v.length*.95)-1]!
  const result={locale,width,samples,p95Ms:{seven:p95(samples.seven),annual:p95(samples.annual)},note:'Real HTTP snapshots, browser responseEnd to charts and enabled export plus two animation frames; driver scheduling included.'}
  const output=info.outputPath('render-evidence.json');await mkdir(dirname(output),{recursive:true});await writeFile(output,JSON.stringify(result,null,2))
  await info.attach('render-evidence.json',{path:output,contentType:'application/json'})
  console.log('ONLINE_RENDER_ACCEPTANCE '+JSON.stringify({locale,width,p95Ms:result.p95Ms}))
  expect(p95(samples.seven)).toBeLessThanOrEqual(1000);expect(p95(samples.annual)).toBeLessThanOrEqual(1000);expect(errors).toEqual([])
})
