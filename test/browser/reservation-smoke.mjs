import assert from 'node:assert/strict';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const browser = await launchBrowser();
const date = new Date(Date.now() + 3 * 86400_000).toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });

async function checkFrontend(name, baseURL) {
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=/reservations');
    await page.locator('#userNo').fill('S202401001');
    await page.locator('#password').fill('password');
    const [signedIn] = await Promise.all([
      waitForResult(page, 'POST', '/auth/login'),
      waitForResult(page, 'GET', '/reservations'),
      page.locator('button[type="submit"]').click(),
    ]);
    const token = (await signedIn.json()).data.accessToken;
    await page.waitForURL(url => url.pathname === '/reservations');

    const seeded = await context.request.post('/api/v1/reservations', {
      headers: { Authorization: `Bearer ${token}` },
      data: { seatId: 'c0000000-0000-0000-0000-000000000001', date, startTime: '15:00', endTime: '16:00' },
    });
    const body = await seeded.json();
    assert.equal(body.code, '00000');
    const detailPath = `/reservations/${body.data.id}`;

    const [list] = await Promise.all([waitForResult(page, 'GET', '/reservations'), page.reload()]);
    assert.ok((await list.json()).data.items.some(item => item.id === body.data.id));
    await page.getByRole('heading', { name: 'My Reservations' }).waitFor();
    const [detail] = await Promise.all([waitForResult(page, 'GET', detailPath), page.goto(detailPath)]);
    assert.equal((await detail.json()).data.canCancel, true);
    await page.getByRole('button', { name: 'Cancel reservation', exact: true }).click();
    const dialog = page.getByRole('dialog');
    await dialog.locator('textarea').fill('Browser contract cancellation');
    const [, refreshed] = await Promise.all([
      waitForResult(page, 'DELETE', detailPath),
      waitForResult(page, 'GET', detailPath),
      dialog.getByRole('button', { name: 'Confirm cancellation' }).click(),
    ]);
    const data = (await refreshed.json()).data;
    assert.equal(data.status, 'CANCELLED');
    assert.equal(data.cancelReason, 'Browser contract cancellation');
    await page.getByText('Reservation canceled', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Cancel reservation', exact: true }).waitFor({ state: 'hidden' });
    console.log(`${name}: reservation list, detail, cancellation and refreshed status passed`);
  } finally {
    await context.close();
  }
}

try {
  for (const [name, url] of frontends) await checkFrontend(name, url);
} finally {
  await browser.close();
}
