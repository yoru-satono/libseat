import assert from 'node:assert/strict';
import { frontends, launchBrowser, waitForResult } from './frontend-contract.mjs';

async function checkFrontend(browser, label, baseURL) {
  const context = await browser.newContext({ baseURL, locale: 'en-US' });
  try {
    const page = await context.newPage();
    await page.goto('/login?redirect=%2Fai');
    await page.locator('#userNo').fill('A000001');
    await page.locator('#password').fill('password');
    await page.locator('button[type="submit"]').click();
    await page.getByRole('heading', { name: 'AI Assistant' }).waitFor();
    const send = page.getByRole('button', { name: 'Send', exact: true });
    const personal = page.getByText('Verified answer.', { exact: true });
    await page.locator('#ai-message').fill('list libraries');
    const [personalCreated] = await Promise.all([
      waitForResult(page, 'POST', '/ai/conversations'), send.click(),
    ]);
    const personalId = (await personalCreated.json()).data.id;
    await personal.waitFor();

    await page.goto('/admin/ai');
    await page.getByRole('heading', { name: 'AI Analytics' }).waitFor();
    await page.locator('#analytics-message').fill('ops:[["queryMetrics",{}]]');
    const [operationsCreated] = await Promise.all([
      waitForResult(page, 'POST', '/admin/ai/conversations'), send.click(),
    ]);
    const operations = (await operationsCreated.json()).data.id;
    assert.notEqual(operations, personalId);
    await page.getByText(/ROOT_RESERVATIONS[\s\S]*Live business data/).waitFor();
    assert.equal(await page.getByText(/MODEL_CLAIM|999999 imaginary/).count(), 0);
    await page.getByRole('button', { name: 'Stop response' }).waitFor({ state: 'hidden' });

    const path = `/admin/ai/conversations/${operations}`;
    const [restored] = await Promise.all([waitForResult(page, 'GET', path), page.reload()]);
    const conversation = (await restored.json()).data;
    assert.equal(conversation.messages.at(-1).results[0].type, 'queryMetrics');
    assert.equal(conversation.actions.length, 0);
    await page.getByText(/ROOT_RESERVATIONS[\s\S]*Live business data/).waitFor();

    await page.goto('/ai');
    await personal.waitFor();
    assert.equal(await page.getByText(/ROOT_RESERVATIONS[\s\S]*Live business data/).count(), 0);
    console.log(`${label} AI Analytics evidence, restored facts and personal chat isolation passed`);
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
