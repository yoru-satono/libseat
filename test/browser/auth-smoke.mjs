import assert from 'node:assert/strict';
import { setTimeout as sleep } from 'node:timers/promises';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const browser = await launchBrowser();

async function checkFrontend(name, baseUrl) {
  const context = await browser.newContext({ baseURL: baseUrl, locale: 'en-US' });
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=/profile');
    await page.locator('#userNo').fill('S202401001');
    await page.locator('#password').fill('password');
    const [, profile] = await Promise.all([
      waitForResult(page, 'POST', '/auth/login'),
      waitForResult(page, 'GET', '/users/me'),
      page.locator('button[type="submit"]').click(),
    ]);
    assert.equal((await profile.json()).data.userNo, 'S202401001');
    await page.waitForURL((url) => url.pathname === '/profile');

    const initialToken = await page.evaluate(() => localStorage.getItem('accessToken'));
    assert.ok(initialToken);
    const { exp } = JSON.parse(Buffer.from(initialToken.split('.')[1], 'base64url').toString());
    const wait = exp * 1000 - Date.now();
    assert.ok(wait < 15_000, 'Start the backend with the short JWT lifetimes in README.md');
    await sleep(Math.max(0, wait) + 150);
    const [, , retry] = await Promise.all([
      waitForResult(page, 'GET', '/users/me', 'A0201'),
      waitForResult(page, 'POST', '/auth/refresh'),
      waitForResult(page, 'GET', '/users/me'),
      page.reload(),
    ]);
    assert.equal((await retry.json()).data.userNo, 'S202401001');
    const refreshedToken = await page.evaluate(() => localStorage.getItem('accessToken'));
    assert.ok(refreshedToken && refreshedToken !== initialToken);

    await Promise.all([
      waitForResult(page, 'POST', '/auth/logout'),
      page.waitForURL((url) => url.pathname === '/login'),
      page.getByTitle(/^(Sign out|退出登录)$/).click(),
    ]);
    assert.equal(await page.evaluate(() => localStorage.getItem('accessToken')), null);
    assert.equal(await page.evaluate(() => localStorage.getItem('refreshToken')), null);
    console.log(`${name}: login, profile, automatic token refresh and logout passed`);
  } finally {
    await context.close();
  }
}

try {
  for (const [name, url] of frontends) await checkFrontend(name, url);
} finally {
  await browser.close();
}
