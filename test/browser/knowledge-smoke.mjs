import assert from 'node:assert/strict';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

async function checkFrontend(browser, label, baseURL) {
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=%2Fai');
    await page.locator('#userNo').fill('S202401001');
    await page.locator('#password').fill('password');
    await page.locator('button[type="submit"]').click();
    await page.getByRole('heading', { name: 'AI Assistant' }).waitFor();
    await page.locator('#ai-message').fill('list libraries');
    const [created] = await Promise.all([
      waitForResult(page, 'POST', '/ai/conversations'),
      page.getByRole('button', { name: 'Send', exact: true }).click(),
    ]);
    const conversation = (await created.json()).data.id;
    await page.getByText('Verified answer.', { exact: true }).waitFor();
    const citation = page.locator('a[href^="/ai/knowledge/en-user-guide/"]').first();
    await citation.waitFor();
    const url = new URL(await citation.getAttribute('href'), baseURL);
    const [, , , source, section] = url.pathname.split('/');
    const endpoint = `/ai/knowledge/sources/${source}/sections/${section}`;
    const [loaded] = await Promise.all([waitForResult(page, 'GET', endpoint), citation.click()]);
    const body = (await loaded.json()).data;
    assert.equal(url.searchParams.get('version'), body.version);
    await page.getByRole('heading', { name: body.heading, exact: true }).waitFor();
    assert.equal(await page.locator('main article div[lang="en-US"]').textContent(), body.body);

    url.searchParams.set('version', 'retired');
    await Promise.all([waitForResult(page, 'GET', endpoint, 'A0410'), page.goto(url.href)]);
    await page.getByRole('alert').waitFor();
    await page.goto('/ai');
    await Promise.all([
      waitForResult(page, 'DELETE', `/ai/conversations/${conversation}`),
      page.getByRole('button', { name: 'New conversation' }).click(),
    ]);
    console.log(`${label} knowledge citation, source body and retired version passed`);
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
