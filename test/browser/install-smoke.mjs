import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { launchBrowser, waitForResult } from './frontend-contract.mjs';

const state = JSON.parse(await readFile(process.argv[2], 'utf8'));
const browser = await launchBrowser();
try {
  const context = await browser.newContext({ baseURL: process.env.LIBSEAT_FRONTEND_URL, locale: 'en-US' });
  const page = await context.newPage();
  const report = '/admin/ai/reports/' + state.report;
  await page.goto('/login?redirect=' + encodeURIComponent(report));
  await page.locator('#userNo').fill(state.userNo);
  await page.locator('#password').fill(state.password);
  await Promise.all([
    waitForResult(page, 'GET', report),
    page.locator('button[type="submit"]').click(),
  ]);
  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.getByRole('button', { name: 'Download PDF' }).click(),
  ]);
  assert.match(download.suggestedFilename(), /^libseat-weekly-.*\.pdf$/);
  assert.equal((await readFile(await download.path())).subarray(0, 5).toString(), '%PDF-');
  console.log('Installed Vue login and PDF download passed');
} finally {
  await browser.close();
}
