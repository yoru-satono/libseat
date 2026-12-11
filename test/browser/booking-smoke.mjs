import assert from 'node:assert/strict';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const browser = await launchBrowser();
const date = new Date(Date.now() + 2 * 86400_000).toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });
const startTime = '14:00';
const endTime = '15:00';

async function checkFrontend(name, baseURL) {
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=/seats');
    await page.locator('#userNo').fill('S202401001');
    await page.locator('#password').fill('password');
    await Promise.all([
      waitForResult(page, 'GET', '/libraries'),
      waitForResult(page, 'GET', '/seats'),
      page.locator('button[type="submit"]').click(),
    ]);
    await page.waitForURL(url => url.pathname === '/seats');

    await page.locator('#desktop-filter-floor').fill('1');
    await page.locator('#desktop-filter-date').fill(date);
    await page.locator('#desktop-filter-start').fill(startTime);
    await page.locator('#desktop-filter-end').fill(endTime);
    const [filtered] = await Promise.all([
      waitForResult(page, 'GET', '/seats'),
      page.getByRole('button', { name: 'Search', exact: true }).click(),
    ]);
    const { items } = (await filtered.json()).data;
    assert.ok(items.length > 0 && items.every(item => item.floor === 1 && item.availableForPeriod === true));

    const seat = items[0];
    const card = page.locator(`[data-seat-no="${seat.seatNo}"]`);
    await card.getByRole('button', { name: 'Reserve', exact: true }).click();
    const dialog = page.getByRole('dialog');
    assert.equal(await dialog.locator('input[type="date"]').inputValue(), date);
    const [created, refreshed] = await Promise.all([
      waitForResult(page, 'POST', '/reservations'),
      waitForResult(page, 'GET', '/seats'),
      dialog.getByRole('button', { name: 'Confirm reservation', exact: true }).click(),
    ]);
    const reservation = (await created.json()).data;
    assert.equal(reservation.seatId, seat.id);
    assert.equal(reservation.startTime.slice(0, 5), startTime);
    assert.equal(reservation.endTime.slice(0, 5), endTime);
    assert.equal(reservation.status, 'ACTIVE');
    assert.ok((await refreshed.json()).data.items.every(item => item.id !== seat.id));
    await page.getByText('Reservation confirmed', { exact: true }).waitFor({ state: 'visible' });
    await card.waitFor({ state: 'hidden' });
    console.log(`${name}: seat filters, reservation and availability refresh passed`);
  } finally {
    await context.close();
  }
}

try {
  for (const [name, url] of frontends) await checkFrontend(name, url);
} finally {
  await browser.close();
}
