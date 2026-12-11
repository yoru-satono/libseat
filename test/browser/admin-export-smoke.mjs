import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const excelType = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';
const dateInShanghai = (offset = 0) => new Date(Date.now() + offset * 86400_000)
  .toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });
const date = dateInShanghai(4);

async function action(page, method, route, perform) {
  const [response] = await Promise.all([waitForResult(page, method, route), perform()]);
  return (await response.json()).data;
}

async function signIn(page, user, target) {
  await page.goto('/login?redirect=' + target);
  await page.locator('#userNo').fill(user);
  await page.locator('#password').fill('password');
  const credentials = await action(page, 'POST', '/auth/login', () => page.locator('button[type="submit"]').click());
  await page.waitForURL(url => url.pathname === target);
  return { Authorization: 'Bearer ' + credentials.accessToken };
}

async function download(page, route, button, prefix) {
  const [response, file] = await Promise.all([
    page.waitForResponse(res => new URL(res.url()).pathname === '/api/v1' + route && res.status() === 200),
    page.waitForEvent('download'),
    page.getByRole('button', { name: button, exact: true }).click(),
  ]);
  assert.equal(response.headers()['content-type'], excelType);
  assert.equal(file.suggestedFilename(), prefix + dateInShanghai() + '.xlsx');
  assert.equal((await readFile(await file.path())).subarray(0, 4).toString('hex'), '504b0304');
}

async function checkFrontend(browser, name, baseURL) {
  const adminContext = await browser.newContext({ baseURL, locale: 'en-US' });
  const studentContext = await browser.newContext({ baseURL, locale: 'en-US' });
  const suffix = randomUUID().slice(0, 8);
  const libraryName = 'Browser Library ' + suffix;
  const seatNo = 'B-' + suffix;
  try {
    const page = await adminContext.newPage();
    page.on('dialog', dialog => dialog.accept());
    await Promise.all([
      waitForResult(page, 'GET', '/admin/users'),
      waitForResult(page, 'GET', '/admin/reservations'),
      waitForResult(page, 'GET', '/admin/change-requests'),
      signIn(page, 'A000001', '/admin'),
    ]);
    await page.getByRole('heading', { name: 'Dashboard' }).waitFor();

    await action(page, 'GET', '/admin/users', () => page.goto('/admin/users'));
    await page.getByPlaceholder('Search by ID or name').fill('S202401001');
    const users = await action(page, 'GET', '/admin/users', () => page.getByRole('button', { name: 'Search', exact: true }).click());
    assert.equal(users.total, 1);
    const userPath = '/admin/users/' + users.items[0].id;
    const userRow = page.getByRole('row').filter({ hasText: 'S202401001' });
    await action(page, 'PATCH', userPath, async () => {
      await userRow.getByRole('button', { name: 'Edit', exact: true }).click();
      const dialog = page.getByRole('dialog');
      await dialog.getByRole('checkbox', { name: 'Reset no-show count' }).check();
      await dialog.getByRole('button', { name: 'Save', exact: true }).click();
    });
    const detail = await action(page, 'GET', userPath, () => userRow.getByRole('link', { name: 'Details' }).click());
    await page.getByRole('heading', { name: detail.realName }).waitFor();

    await action(page, 'GET', '/admin/libraries', () => page.goto('/admin/libraries'));
    await page.getByRole('button', { name: 'Add library' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.locator('#lib-name').fill(libraryName);
    const library = await action(page, 'POST', '/admin/libraries', () => dialog.getByRole('button', { name: 'Save' }).click());
    await page.getByRole('heading', { name: libraryName, exact: true }).waitFor();

    await action(page, 'GET', '/admin/seats', () => page.goto('/admin/seats'));
    await page.getByRole('button', { name: 'Add seat' }).click();
    await dialog.locator('select').filter({ has: page.getByRole('option', { name: 'Select a library' }) }).selectOption(library.id);
    await dialog.getByLabel('Seat number').fill(seatNo);
    const seat = await action(page, 'POST', '/seats', () => dialog.getByRole('button', { name: 'Save' }).click());
    await action(page, 'GET', '/admin/seats', () => page.locator('select').filter({ has: page.getByRole('option', { name: 'All libraries' }) }).selectOption(library.id));
    const seatCard = page.locator('.card').filter({ hasText: seatNo });
    const token = await action(page, 'GET', '/admin/seats/' + seat.id + '/qr-token',
      () => seatCard.getByRole('button', { name: 'View check-in token' }).click());
    assert.match(token.qrToken, /^[0-9a-f]{64}$/);
    assert.equal(await dialog.locator('code').textContent(), token.qrToken);

    const ruleRoute = '/admin/libraries/' + library.id + '/system-rules';
    await action(page, 'GET', '/admin/system-rules', () => page.goto('/admin/system-rules'));
    const scope = page.getByRole('combobox', { name: 'Rule scope' });
    assert.equal((await action(page, 'GET', ruleRoute, () => scope.selectOption(library.id))).libraryId, null);
    await page.getByText('This library inherits global rules.', { exact: false }).waitFor();
    await page.getByLabel('Minimum reservation duration').fill('35');
    const rules = await action(page, 'PUT', ruleRoute, () => page.getByRole('button', { name: 'Save rules' }).click());
    assert.equal(rules.singleMinMinutes, 35);
    await action(page, 'DELETE', ruleRoute, () => page.getByRole('button', { name: 'Restore global rules' }).click());
    await page.getByText('This library inherits global rules.', { exact: false }).waitFor();

    const student = await studentContext.newPage();
    const auth = await signIn(student, 'S202401001', '/profile');
    const newValue = 'Review ' + suffix;
    const request = await studentContext.request.post('/api/v1/users/me/change-requests',
      { headers: auth, data: { fieldName: 'realName', newValue } });
    const changeRequest = await request.json();
    assert.equal(changeRequest.code, '00000', changeRequest.message);
    const reservation = await studentContext.request.post('/api/v1/reservations',
      { headers: auth, data: { seatId: seat.id, date, startTime: '17:00', endTime: '18:00' } });
    const booking = await reservation.json();
    assert.equal(booking.code, '00000', booking.message);
    await download(student, '/reservations/export', 'Export reservation history (Excel)', 'reservations-');

    await action(page, 'GET', '/admin/change-requests', () => page.goto('/admin/change-requests'));
    await page.locator('.card').filter({ hasText: newValue }).getByRole('button', { name: 'Reject', exact: true }).click();
    await dialog.locator('textarea').fill('Browser contract rejection');
    const review = await action(page, 'PATCH', '/admin/change-requests/' + changeRequest.data.id,
      () => dialog.getByRole('button', { name: 'Confirm rejection' }).click());
    assert.equal(review.status, 'REJECTED');

    await action(page, 'GET', '/admin/reservations', () => page.goto('/admin/reservations'));
    const bookingRow = page.getByRole('row').filter({ hasText: seatNo });
    await action(page, 'DELETE', '/admin/reservations/' + booking.data.id,
      () => bookingRow.getByRole('button', { name: 'Cancel', exact: true }).click());
    await page.locator('input[type="date"]').first().fill(date);
    await page.locator('input[type="date"]').last().fill(date);
    await download(page, '/admin/reservations/export', 'Export Excel', 'admin-reservations-');

    await action(page, 'GET', '/admin/audit-logs', () => page.goto('/admin/audit-logs'));
    await page.getByRole('main').getByRole('combobox').selectOption('change_request');
    const audit = await action(page, 'GET', '/admin/audit-logs', () => page.getByRole('button', { name: 'Search' }).click());
    assert.ok(audit.items.some(log => log.targetId === review.id && log.actionType === 'HANDLE_CHANGE_REQUEST'));
    await page.getByRole('cell', { name: 'Review change request', exact: true }).first().waitFor();
    console.log(name + ': admin pages, management writes, and both Excel downloads passed');
  } finally {
    await studentContext.close();
    await adminContext.close();
  }
}

const browser = await launchBrowser();
try {
  for (const [name, url] of frontends) await checkFrontend(browser, name, url);
} finally {
  await browser.close();
}
