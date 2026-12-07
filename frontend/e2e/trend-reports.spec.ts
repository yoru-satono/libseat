import { test,expect } from '@playwright/test'
import { dashboard,payload,trendResult,onlineReport,onlineReportV2 } from './fixtures/online-analytics'
import legacy from './fixtures/ai5-report.json' with { type:'json' }
import zh from '../src/i18n/zh-CN/admin.json' with { type:'json' }
import en from '../src/i18n/en-US/admin.json' with { type:'json' }

for(const locale of ['zh-CN','en-US'] as const)for(const width of [390,1440]){
  test(`trend facts, multiple results and report versions ${locale} ${width}`,async({page},info)=>{
    const labels=locale==='zh-CN'?zh:en,errors:string[]=[]
    page.on('pageerror',error=>errors.push(error.message));await page.setViewportSize({width,height:950})
    await page.addInitScript(()=>localStorage.setItem('accessToken','fixture'))
    const trend={id:'trend-result',type:'queryTrends',query:{},queriedAt:dashboard.metadata.queriedAt,data:trendResult()}
    const metric={id:'metric-result',type:'queryMetrics',query:{},queriedAt:dashboard.metadata.queriedAt,data:payload}
    await page.route('**/api/v1/**',async route=>{
      const path=new URL(route.request().url()).pathname.replace('/api/v1','');let data:unknown
      if(path==='/users/me')data={id:'admin',role:'ADMIN',status:'ACTIVE',realName:'Fixture',preferredLocale:locale}
      else if(path==='/admin/ai/status')data={enabled:true,analyticsEnabled:true,analyticsMode:'online'}
      else if(path==='/admin/ai/conversations')data={id:'chat',messages:[]}
      else if(path.endsWith('/messages')){
        await route.fulfill({contentType:'text/event-stream',body:`event:start\ndata:{"requestId":"fixture"}\n\nevent:tool_result\ndata:${JSON.stringify(metric)}\n\nevent:tool_result\ndata:${JSON.stringify(trend)}\n\nevent:delta\ndata:{"text":"[metric-result] Verified 1; [trend-result] Maximum 1"}\n\nevent:done\ndata:{}\n\n`});return
      }else if(path==='/admin/ai/reports/new')data=onlineReportV2()
      else if(path==='/admin/ai/reports/old-online')data=onlineReport()
      else if(path==='/admin/ai/reports/old-offline')data=legacy
      else data={items:[],total:0}
      await route.fulfill({json:{code:'00000',data}})
    })
    const noOverflow=async()=>expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+2)).toBeTruthy()
    await page.goto('/admin/ai');await page.getByRole('textbox').fill('metrics and trends')
    await page.getByRole('button',{name:labels.AiAnalyticsPage.AppButton3,exact:true}).click()
    await expect(page.getByRole('heading',{name:labels.trend.title+' · '+labels.AnalyticsPage.label,exact:true})).toBeVisible()
    await expect(page.getByText('[metric-result] Verified 1; [trend-result] Maximum 1', {exact:true})).toBeVisible()
    await expect(page.getByText('[T_ROOT_RESERVATIONS_MAXIMUM]',{exact:false})).toBeVisible()
    await page.locator('section[aria-label="'+labels.trend.title+'"] details').first().locator('summary').click()
    await expect(page.locator('section[aria-label="'+labels.trend.title+'"] li')).toHaveCount(1)
    await noOverflow();await page.screenshot({path:info.outputPath('trend-assistant.png'),fullPage:true})
    await page.goto('/admin/ai/reports/new')
    await expect(page.locator('.report-paper tbody tr')).toHaveCount(8);await expect(page.locator('.report-paper figure')).toHaveCount(4)
    await expect(page.locator('.report-paper').getByRole('heading',{name:labels.online.processTitle,exact:true})).toHaveCount(3)
    await expect(page.locator('.report-paper')).toContainText('T_current_ROOT_MAXIMUM_report');await expect(page.locator('.report-paper')).toContainText('weekly-online-v2')
    await noOverflow();await page.screenshot({path:info.outputPath('report-v2.png'),fullPage:true})
    for(const version of ['old-online','old-offline']){
      await page.goto('/admin/ai/reports/'+version);await expect(page.locator('.report-paper tbody tr')).toHaveCount(5)
      await expect(page.locator('.report-paper')).toContainText(version==='old-online'?'weekly-online-v1':'weekly-v1');await noOverflow()
    }
    expect(errors).toEqual([])
  })
}
