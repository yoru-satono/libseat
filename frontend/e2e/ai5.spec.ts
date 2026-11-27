import { expect, test } from '@playwright/test'
import fixture from './fixtures/ai5-report.json' with { type: 'json' }

for (const width of [1440,768,390]) {
  test(`AI5 saved report recovery PDF incomplete data and failure at ${width}px`, async ({ page }, info) => {
    await page.setViewportSize({ width, height: 1000 }); const errors: string[] = []; page.on('pageerror', e => errors.push(e.message))
    let created = false, polls = 0, mode: 'complete' | 'partial' | 'failed' | 'denied' = 'complete'
    await page.addInitScript(() => { localStorage.setItem('accessToken','fixture'); localStorage.setItem('refreshToken','fixture') })
    await page.route('**/api/v1/**', async route => {
      const req=route.request(), path=new URL(req.url()).pathname; let data: any = null
      if(path.endsWith('/users/me')) data={ id:'admin-1', userNo:'A001', realName:'运营管理员', role:'ADMIN', status:'ACTIVE' }
      else if(path.endsWith('/admin/ai/status'))data={ enabled:true, analyticsEnabled:true }
      else if(path.endsWith('/admin/analytics/filters'))data={ libraries:[],locations:[] }
      else if(path.endsWith('/pdf')){ await route.fulfill({ contentType:'application/pdf', headers:{ 'Content-Disposition':'attachment; filename=weekly.pdf' }, body:'%PDF-1.4\n% synthetic browser download fixture' }); return }
      else if(path.endsWith('/reports') && req.method()==='POST'){ created=true;polls=0;data={...fixture,status:'GENERATING',document:null} }
      else if(path.endsWith('/reports'))data={ items:created?[fixture]:[],total:created?1:0,totalPages:created?1:0,page:1,pageSize:20 }
      else if(path.includes('/reports/')) {
        if(mode==='denied'){await route.fulfill({json:{code:'A0301',message:'无权限访问'}});return}
        polls++;data=structuredClone(fixture)
        if(mode==='failed'){data.status='FAILED';data.failureMessage='模型返回的事实引用无效，请重新生成'}
        else if(mode==='partial') {data.document.evidence.comparable=false;data.document.evidence.current.coverage='PARTIAL';data.document.evidence.current.publishedDays=6;data.document.evidence.current.missingDates=['2026-11-16'];data.highlights=[];data.document.metrics.forEach((m:any)=>m.change='数据不完整，暂不比较')}
        else if(polls===1){data.status='GENERATING';data.document=null}
      }
      await route.fulfill({json:{code:'00000',data}})
    })
    await page.goto('/admin/ai/reports');await expect(page.getByText('还没有周报',{exact:true})).toBeVisible()
    await page.getByLabel('周一起始日期').fill('2026-11-16');await page.getByLabel('楼层',{exact:true}).fill('0');await page.getByRole('button',{name:'生成周报',exact:true}).click()
    await expect(page.getByText('正在整理本周报告',{exact:true})).toBeVisible();await expect(page.getByRole('heading',{name:/核心指标/})).toBeVisible({timeout:10000})
    await expect(page.getByText('16.67%',{exact:true})).toBeVisible()
    const download=page.waitForEvent('download');await page.getByRole('button',{name:'下载 PDF'}).click();expect((await download).suggestedFilename()).toContain('libseat-weekly-')
    await page.getByText('本期发布证据与批次',{exact:true}).click();await expect(page.getByText(/模型批次/).first()).toBeVisible()
    await page.screenshot({path:info.outputPath(`ai5-complete-${width}.png`),fullPage:true});await page.reload();await expect(page.getByText('16.67%',{exact:true})).toBeVisible()
    mode='partial';await page.reload();await expect(page.getByText('数据不完整：仅展示已发布汇总，暂停差值与排名。')).toBeVisible();expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
    await page.screenshot({path:info.outputPath(`ai5-partial-${width}.png`),fullPage:true})
    mode='failed';await page.reload();await expect(page.getByRole('button',{name:'重新生成',exact:true})).toBeVisible();await expect(page.getByText('这次报告未能完成',{exact:true})).toBeVisible()
    mode='denied';await page.reload();await expect(page.getByText('无权限访问',{exact:false})).toBeVisible();await expect(page.getByRole('article')).toHaveCount(0);expect(errors).toEqual([])
  })
}
