import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { setTimeout as sleep } from 'node:timers/promises';

const require = createRequire(new URL('../../../libseat/frontend/package.json', import.meta.url));
const { chromium } = require('@playwright/test');
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE_PATH });

function waitForResult(page, method, route, code = '00000') {
  return page.waitForResponse(async (response) => {
    if (new URL(response.url()).pathname !== `/api/v1${route}` || response.request().method() !== method) {
      return false;
    }
    return response.status() === 200 && (await response.json()).code === code;
  });
}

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
  await checkFrontend('Java', process.env.LIBSEAT_JAVA_FRONTEND_URL ?? 'http://localhost:15171');
  await checkFrontend('.NET', process.env.LIBSEAT_DOTNET_FRONTEND_URL ?? 'http://localhost:15172');
} finally {
  await browser.close();
}
