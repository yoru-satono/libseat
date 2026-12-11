import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const day = new Date(Date.now() + 86400_000).toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });

function fixture(label) {
  const target = 'libseat-contract-' + (label === 'Java' ? 'java' : 'dotnet') + '-db';
  assert.equal(execFileSync('docker', ['inspect', '--format', '{{ index .Config.Labels "com.docker.compose.project" }}', target],
    { encoding: 'utf8' }).trim(), 'libseat-contract');
  const library = randomUUID(), seat = randomUUID();
  const sql = input => execFileSync('docker', ['exec', '-i', target, 'psql', '-U', 'libseat', '-d', 'libseat',
    '-XqAt', '-v', 'ON_ERROR_STOP=1'], { input, timeout: 5000 });
  sql(`INSERT INTO libraries(library_id,name) VALUES ('${library}','AI Browser ${library.slice(0, 8)}');
    INSERT INTO seats(seat_id,library_id,seat_no,floor,area) VALUES ('${seat}','${library}','AI-01',1,'QUIET');`);
  return { library, cleanup: () => sql(`
    DELETE FROM notifications WHERE related_id IN (SELECT reservation_id FROM reservations WHERE seat_id='${seat}');
    DELETE FROM reservations WHERE seat_id='${seat}';
    DELETE FROM seats WHERE seat_id='${seat}';
    DELETE FROM libraries WHERE library_id='${library}';`) };
}

async function checkFrontend(browser, label, baseURL) {
  const data = fixture(label);
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=%2Fai');
    await page.locator('#userNo').fill('S202401001');
    await page.locator('#password').fill('password');
    await page.locator('button[type="submit"]').click();
    await page.getByRole('heading', { name: 'AI Assistant' }).waitFor();
    const query = { libraryId: data.library, date: day, startTime: '09:00', endTime: '10:00' };
    await page.locator('#ai-message').fill('tools:' + JSON.stringify([['searchAvailableSeats', query]]));
    const [create] = await Promise.all([
      waitForResult(page, 'POST', '/ai/conversations'), page.getByRole('button', { name: 'Send', exact: true }).click(),
    ]);
    const conversation = (await create.json()).data.id;
    const [prepared] = await Promise.all([
      waitForResult(page, 'POST', `/ai/conversations/${conversation}/actions`),
      page.getByRole('button', { name: 'Reserve this seat' }).click(),
    ]);
    const action = (await prepared.json()).data;
    assert.equal(action.status, 'PENDING');
    await page.getByText('Awaiting confirmation', { exact: true }).waitFor();
    const path = `/ai/actions/${action.id}`;
    const [confirmed] = await Promise.all([
      waitForResult(page, 'POST', path + '/confirm'), page.getByRole('button', { name: 'Confirm reservation' }).click(),
    ]);
    const receipt = (await confirmed.json()).data;
    assert.equal(receipt.status, 'SUCCEEDED');
    const reservation = page.getByRole('link', { name: 'View reservation' });
    await reservation.waitFor();
    await page.reload();
    await reservation.waitFor();
    assert.match(await reservation.getAttribute('href'), new RegExp(receipt.result.id));
    console.log(`${label} AI reservation preparation, confirmation and restored receipt passed`);
  } finally {
    await context.close();
    data.cleanup();
  }
}

const browser = await launchBrowser();
try {
  for (const [label, baseURL] of frontends) await checkFrontend(browser, label, baseURL);
} finally {
  await browser.close();
}
