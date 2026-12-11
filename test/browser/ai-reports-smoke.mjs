import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const route = '/admin/ai/reports';

async function checkFrontend(browser, label, baseURL) {
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=' + encodeURIComponent(route));
    await page.locator('#userNo').fill('A000001');
    await page.locator('#password').fill('password');
    await page.locator('button[type="submit"]').click();
    await page.getByRole('heading', { name: 'Operations Weekly Reports' }).waitFor();
    const [created] = await Promise.all([
      waitForResult(page, 'POST', route),
      page.getByRole('button', { name: 'Generate report', exact: true }).click(),
    ]);
    const report = (await created.json()).data;
    await page.waitForURL('**' + route + '/' + report.id);
    const downloadButton = page.getByRole('button', { name: 'Download PDF' });
    await downloadButton.waitFor();
    await page.reload();
    const [download] = await Promise.all([page.waitForEvent('download'), downloadButton.click()]);
    assert.equal(download.suggestedFilename(), `libseat-weekly-${report.query.weekStart}-${report.id}.pdf`);
    assert.equal((await readFile(await download.path())).subarray(0, 5).toString(), '%PDF-');
    page.once('dialog', dialog => dialog.accept());
    await Promise.all([waitForResult(page, 'DELETE', route + '/' + report.id),
      page.getByRole('button', { name: 'Delete report' }).click()]);
    console.log(`${label} weekly report creation, polling, restored PDF and deletion passed`);
  } finally {
    await context.close();
  }
}

const browser = await launchBrowser();
try {
  for (const [label, baseURL] of frontends) await checkFrontend(browser, label, baseURL);
} finally {
  await browser.close();
}
