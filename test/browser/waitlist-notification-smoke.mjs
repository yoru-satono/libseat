import assert from 'node:assert/strict';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const browser = await launchBrowser();
const date = new Date(Date.now() + 2 * 86400_000).toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });

async function data(response) {
  const body = await response.json();
  assert.equal(response.status(), 200, response.url());
  assert.equal(body.code, '00000', `${response.url()}: ${body.message}`);
  return body.data;
}

async function checkFrontend(name, baseURL) {
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  const request = context.request;
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=/waitlists', { waitUntil: 'domcontentloaded' });
    await page.locator('#userNo').fill('S202401002');
    await page.locator('#password').fill('password');
    const [login] = await Promise.all([
      waitForResult(page, 'POST', '/auth/login'),
      page.locator('button[type="submit"]').click(),
    ]);
    await page.waitForURL(url => url.pathname === '/waitlists');
    const waiter = { Authorization: `Bearer ${(await data(login)).accessToken}` };
    const holderToken = await data(await request.post('/api/v1/auth/login', { data: { userNo: 'S202401001', password: 'password' } }));
    const holder = { Authorization: `Bearer ${holderToken.accessToken}` };
    const period = { date, startTime: '11:00', endTime: '12:00' };
    const seats = await data(await request.get('/api/v1/seats', { params: { ...period, floor: '1' } }));
    assert.ok(seats.items.length > 0, 'Expected a free seed seat');
    const seat = seats.items[0];
    const selection = { ...period, seatId: seat.id };
    const booking = await data(await request.post('/api/v1/reservations', { data: selection, headers: holder }));
    const row = await data(await request.post('/api/v1/waitlists', { data: selection, headers: waiter }));
    await data(await request.delete(`/api/v1/reservations/${booking.id}`, { headers: holder }));

    const [offers] = await Promise.all([waitForResult(page, 'GET', '/waitlists'), page.reload({ waitUntil: 'domcontentloaded' })]);
    assert.equal((await data(offers)).items.find(item => item.id === row.id).status, 'NOTIFIED');
    const [confirmed, refreshed] = await Promise.all([
      waitForResult(page, 'POST', `/waitlists/${row.id}/convert`),
      waitForResult(page, 'GET', '/waitlists'),
      page.getByRole('button', { name: 'Reserve the remaining time', exact: true }).click(),
    ]);
    const reservation = await data(confirmed);
    assert.equal(reservation.seatId, seat.id);
    assert.equal((await data(refreshed)).items.find(item => item.id === row.id).status, 'CONVERTED');
    await page.getByText('Reservation confirmed from the waitlist', { exact: true }).waitFor();

    const [notifications] = await Promise.all([
      waitForResult(page, 'GET', '/notifications'),
      page.goto('/notifications', { waitUntil: 'domcontentloaded' }),
    ]);
    const note = (await data(notifications)).items.find(item => item.relatedId === reservation.id);
    assert.ok(note && !note.isRead);
    const accessToken = await page.evaluate(() => localStorage.getItem('accessToken'));
    const before = await data(await request.get('/api/v1/notifications/unread-count', { headers: { Authorization: `Bearer ${accessToken}` } }));
    const unreadItem = page.getByTestId('unread-item').filter({ hasText: note.content });
    await Promise.all([
      waitForResult(page, 'PATCH', `/notifications/${note.id}/read`),
      page.waitForResponse(async response => new URL(response.url()).pathname === '/api/v1/notifications/unread-count'
        && response.status() === 200 && (await response.json()).data?.count === before.count - 1),
      unreadItem.click(),
    ]);
    await unreadItem.waitFor({ state: 'hidden' });
    console.log(`${name}: waitlist offer, confirmation, notification and unread count passed`);
  } finally {
    await context.close();
  }
}

try {
  for (const [name, url] of frontends) await checkFrontend(name, url);
} finally {
  await browser.close();
}
