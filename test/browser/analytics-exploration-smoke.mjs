import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const analytics = '/admin/analytics';
const day = new Date(Date.now() - 2 * 86400_000).toLocaleDateString('sv-SE', { timeZone: 'Asia/Shanghai' });
const studentId = 'b0000000-0000-0000-0000-000000000011';

function fixture(backend) {
  const container = 'libseat-contract-' + backend + '-db';
  const compose = execFileSync('docker', ['inspect', '--format',
    '{{ index .Config.Labels "com.docker.compose.project" }}', container], { encoding: 'utf8' }).trim();
  assert.equal(compose, 'libseat-contract');
  const library = randomUUID(), seat = randomUUID(), root = randomUUID(), waitlist = randomUUID();
  const name = 'Analytics Browser ' + library.slice(0, 8);
  const sql = input => execFileSync('docker', ['exec', '-i', container, 'psql', '-U', 'libseat', '-d', 'libseat',
    '-XqAt', '-v', 'ON_ERROR_STOP=1'], { input, timeout: 5000 });
  sql(`
    BEGIN;
    INSERT INTO libraries (library_id,name) VALUES ('${library}','${name}');
    INSERT INTO seats (seat_id,library_id,seat_no,floor,area) VALUES ('${seat}','${library}','AN-01',2,'QUIET');
    INSERT INTO reservations (reservation_id,user_id,seat_id,date,start_time,end_time,status)
    VALUES ('${root}','${studentId}','${seat}','${day}','09:00','10:00','CANCELLED');
    INSERT INTO waitlists (waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at)
    VALUES ('${waitlist}','${studentId}','${seat}','${day}','09:00','10:00','CONVERTED',now());
    INSERT INTO waitlist_events (waitlist_id,occurred_at,to_status,event_type)
    VALUES ('${waitlist}','${day} 07:00+08','WAITING','CREATED');
    INSERT INTO waitlist_events (waitlist_id,occurred_at,from_status,to_status,event_type,offered_start_time,offered_end_time,notification_deadline)
    SELECT '${waitlist}','${day} 07:00+08'::timestamptz + n * interval '1 second',
        CASE WHEN n=1 THEN 'WAITING' ELSE 'NOTIFIED' END, 'NOTIFIED','NOTIFIED','09:00','10:00','${day} 07:10+08'
    FROM generate_series(1,100) n;
    INSERT INTO waitlist_events (waitlist_id,occurred_at,from_status,to_status,event_type,terminal_reason,conversion_source,reservation_id)
    VALUES ('${waitlist}','${day} 08:00+08','NOTIFIED','CONVERTED','TERMINATED','CONVERTED','WAITLIST_CONFIRM','${root}');
    COMMIT;
  `);
  return {
    library, name, root, waitlist,
    cleanup: () => sql(`
      BEGIN;
      DELETE FROM waitlists WHERE waitlist_id = '${waitlist}';
      DELETE FROM reservations WHERE reservation_id = '${root}';
      DELETE FROM seats WHERE seat_id = '${seat}';
      DELETE FROM libraries WHERE library_id = '${library}';
      COMMIT;
    `),
  };
}

async function action(page, route, trigger) {
  const [response] = await Promise.all([waitForResult(page, 'GET', route), trigger()]);
  return (await response.json()).data;
}

async function checkFrontend(browser, label, baseURL) {
  const data = fixture(label === 'Java' ? 'java' : 'dotnet');
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  try {
    const page = await context.newPage();
    const navigate = analytics + '?' + new URLSearchParams({ dateFrom: day, dateTo: day });
    await page.goto('/login?redirect=' + encodeURIComponent(navigate));
    await page.locator('#userNo').fill('A000001');
    await page.locator('#password').fill('password');
    await action(page, analytics + '/waitlist-process', () => page.locator('button[type="submit"]').click());
    await page.getByRole('heading', { name: 'Live operations analytics' }).waitFor();

    const form = page.locator('form').filter({ has: page.getByRole('button', { name: 'View reports' }) });
    await form.locator('select').filter({ has: page.getByRole('option', { name: data.name, exact: true }) }).selectOption(data.library);
    await form.locator('select').filter({ has: page.getByRole('option', { name: '2', exact: true }) }).selectOption('2');
    await page.getByRole('checkbox', { name: 'Compare periods' }).check();
    await page.getByRole('checkbox', { name: 'Library rankings' }).check();
    const [comparison] = await Promise.all([
      action(page, analytics + '/comparison', () => page.getByRole('button', { name: 'View reports' }).click()),
      waitForResult(page, 'GET', analytics + '/waitlist-process'),
    ]);
    assert.equal(comparison.filter.libraryId, data.library);
    assert.equal(comparison.filter.floor, 2);
    assert.equal(comparison.current.summary.rootReservationCount, 1);
    assert.equal(comparison.previous.summary.rootReservationCount, 0);
    assert.equal(comparison.ranking[0].libraryName, data.name);
    await page.getByRole('cell', { name: data.name, exact: true }).waitFor();

    for (const [button, type] of [['Export summary CSV', 'summary'], ['Export trend CSV', 'trend']]) {
      const [download] = await Promise.all([page.waitForEvent('download'), page.getByRole('button', { name: button }).click()]);
      assert.equal(download.suggestedFilename(), 'libseat-' + type + '-' + day + '-' + day + '.csv');
      const csv = await readFile(await download.path(), 'utf8');
      assert.ok(csv.includes('"BUSINESS_DB"') && csv.includes('"rootReservationCount"'));
      assert.ok(csv.includes(type === 'summary' ? '"collectionStartedAt"' : '"trend","current"'));
    }

    const roots = await action(page, analytics + '/reservation-records',
      () => page.getByRole('button', { name: 'Cancelled roots', exact: true }).click());
    assert.deepEqual(roots.items.map(item => item.id), [data.root]);
    await page.getByRole('cell', { name: data.root, exact: true }).waitFor();
    await action(page, analytics + '/waitlist-process', () => page.getByRole('link', { name: 'Back to analytics' }).click());
    assert.equal(new URL(page.url()).searchParams.get('compare'), 'true');
    assert.equal(new URL(page.url()).searchParams.get('libraryId'), data.library);
    assert.equal(new URL(page.url()).searchParams.get('floor'), '2');
    const waits = await action(page, analytics + '/waitlist-records', () => page.getByRole('button', { name: 'Waitlist records', exact: true }).click());
    assert.deepEqual(waits.items.map(item => item.id), [data.waitlist]);
    await page.getByRole('cell', { name: data.waitlist, exact: true }).waitFor();
    const path = analytics + '/waitlist-records/' + data.waitlist + '/events';
    const first = await action(page, path, () => page.getByRole('button', { name: 'Process timeline' }).click());
    const timeline = page.getByRole('region', { name: 'Process timeline' });
    assert.equal(first.items.length, 100);
    assert.equal(first.items[0].type, 'CREATED');
    assert.equal(first.total, 102);
    const second = await action(page, path, () => timeline.getByRole('button', { name: 'Next page' }).click());
    assert.equal(second.page, 2);
    assert.equal(second.items.at(-1).reservationId, data.root);
    await timeline.getByText('2 / 2', { exact: true }).waitFor();
    console.log(label + ': analytics filters, comparison, ranking, CSV, and drill-down timeline passed');
  } finally {
    await context.close();
    data.cleanup();
  }
}

const browser = await launchBrowser();
try {
  for (const [name, url] of frontends) await checkFrontend(browser, name, url);
} finally {
  await browser.close();
}
