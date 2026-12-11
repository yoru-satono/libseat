import assert from 'node:assert/strict';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

const path = '/ai/conversations';

async function checkFrontend(browser, label, baseURL) {
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=%2Fai');
    await page.locator('#userNo').fill('S202401001');
    await page.locator('#password').fill('password');
    await page.locator('button[type="submit"]').click();
    await page.getByRole('heading', { name: 'AI Assistant' }).waitFor();

    const message = page.locator('#ai-message');
    const send = page.getByRole('button', { name: 'Send', exact: true });
    const stop = page.getByRole('button', { name: 'Stop response' });
    const newChat = page.getByRole('button', { name: 'New conversation' });
    const answer = page.getByText('Verified answer.', { exact: true });
    const library = page.getByText('中心图书馆', { exact: true });
    const partial = page.getByText('Waiting.', { exact: true });
    const incomplete = page.getByText('Incomplete response. It will not be used in future turns.', { exact: true });

    await message.fill('list libraries');
    const [created] = await Promise.all([waitForResult(page, 'POST', path), send.click()]);
    const id = (await created.json()).data.id;
    await answer.waitFor();
    await library.waitFor();
    await stop.waitFor({ state: 'hidden' });
    assert.equal(await incomplete.count(), 0);

    await message.fill('hold stream');
    await send.click();
    await partial.waitFor();
    await Promise.all([waitForResult(page, 'POST', `${path}/${id}/cancel`), stop.click()]);
    await incomplete.waitFor();

    const [restored] = await Promise.all([waitForResult(page, 'GET', `${path}/${id}`), page.reload()]);
    assert.deepEqual((await restored.json()).data.messages.map(turn => turn.content), ['list libraries', 'Verified answer.']);
    await answer.waitFor();
    await library.waitFor();
    assert.equal(await partial.count(), 0);
    await Promise.all([waitForResult(page, 'DELETE', `${path}/${id}`), newChat.click()]);
    await page.getByRole('heading', { name: 'What can I help you with?' }).waitFor();
    assert.equal(await answer.count(), 0);
    console.log(`${label} AI chat, tool card, cancellation and restored history passed`);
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
