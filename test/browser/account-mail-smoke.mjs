import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const inbox = process.env.MAILPIT_BASE_URL ?? 'http://127.0.0.1:18025';
const browser = await launchBrowser();

async function mailLink(email, subject, name, baseUrl, path) {
  const search = new URL('/api/v1/search', inbox);
  search.searchParams.set('query', `to:${email}`);
  const response = await fetch(search);
  assert.ok(response.ok);
  const { messages } = await response.json();
  const summary = messages?.find((item) => item.Subject === subject);
  assert.ok(summary, `Expected an email with subject "${subject}"`);
  const message = await fetch(new URL(`/api/v1/message/${summary.ID}`, inbox));
  assert.ok(message.ok);
  const { Text: text } = await message.json();
  assert.ok(text.includes(`Hello ${name},`));
  const link = new URL(text.match(/https?:\/\/\S+\?token=[A-Za-z0-9_-]{64}/)[0]);
  assert.equal(link.origin, new URL(baseUrl).origin);
  assert.equal(link.pathname, path);
  return link.href;
}

async function checkFrontend(name, baseUrl) {
  const context = await browser.newContext({ baseURL: baseUrl, locale: 'en-US' });
  const userNo = `WEB${randomUUID().replaceAll('-', '').slice(0, 15)}`;
  const realName = '浏览器验收';
  const email = `${userNo.toLowerCase()}@example.test`;
  const changedEmail = `new-${email}`;

  try {
    const page = await context.newPage();
    await page.goto('/register');
    await page.getByPlaceholder('S20240001').fill(userNo);
    await page.locator('form input[type="text"]').nth(1).fill(realName);
    await page.locator('form input[type="email"]').fill(email);
    await page.locator('form input[type="password"]').fill('InitialPassword123');
    await Promise.all([
      waitForResult(page, 'POST', '/auth/register'),
      page.waitForURL((url) => url.pathname === '/login'),
      page.locator('form button[type="submit"]').click(),
    ]);

    const activation = await mailLink(email, 'Activate your LibSeat account', realName, baseUrl, '/activate');
    await Promise.all([waitForResult(page, 'POST', '/auth/activate'), page.goto(activation)]);
    await Promise.all([waitForResult(page, 'POST', '/auth/activate', 'A0202'), page.goto(activation)]);

    await page.goto('/forgot-password');
    await page.locator('form input[type="email"]').fill(email);
    await Promise.all([
      waitForResult(page, 'POST', '/auth/password/reset-request'),
      page.locator('form button[type="submit"]').click(),
    ]);

    const reset = await mailLink(email, 'Reset your LibSeat password', realName, baseUrl, '/reset-password');
    await page.goto(reset);
    await page.locator('form input[type="password"]').fill('ResetPassword456');
    await Promise.all([
      waitForResult(page, 'POST', '/auth/password/reset'),
      page.waitForURL((url) => url.pathname === '/login'),
      page.locator('form button[type="submit"]').click(),
    ]);

    await page.goto('/login?redirect=/profile');
    await page.locator('#userNo').fill(userNo);
    await page.locator('#password').fill('ResetPassword456');
    await Promise.all([
      waitForResult(page, 'POST', '/auth/login'),
      page.waitForURL((url) => url.pathname === '/profile'),
      page.locator('form button[type="submit"]').click(),
    ]);

    await page.getByRole('button', { name: 'Edit contact details or password' }).click();
    await page.getByLabel('New email address (optional)').fill(changedEmail);
    const [patched] = await Promise.all([
      waitForResult(page, 'PATCH', '/users/me'),
      page.getByRole('button', { name: 'Save', exact: true }).click(),
    ]);
    assert.equal((await patched.json()).data.email, email);

    const confirm = await mailLink(changedEmail, 'Confirm your new LibSeat email address', realName, baseUrl, '/email/confirm');
    await Promise.all([waitForResult(page, 'POST', '/auth/email/confirm'), page.goto(confirm)]);
    const [profile] = await Promise.all([waitForResult(page, 'GET', '/users/me'), page.goto('/profile')]);
    assert.equal((await profile.json()).data.email, changedEmail);
    console.log(`${name}: registration, activation, password reset and email change through Mailpit passed`);
  } finally {
    await context.close();
  }
}

try {
  for (const [name, url] of frontends) await checkFrontend(name, url);
} finally {
  await browser.close();
}
