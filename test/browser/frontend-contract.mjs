import { createRequire } from 'node:module';
import { resolve } from 'node:path';

const require = createRequire(process.env.LIBSEAT_BASELINE_DIR
  ? resolve(process.env.LIBSEAT_BASELINE_DIR, 'frontend/package.json')
  : new URL('../../../libseat/frontend/package.json', import.meta.url));
const { chromium } = require('@playwright/test');

export const frontends = [
  ['Java', process.env.LIBSEAT_JAVA_FRONTEND_URL ?? 'http://localhost:15171'],
  ['.NET', process.env.LIBSEAT_DOTNET_FRONTEND_URL ?? 'http://localhost:15172'],
].filter(([name]) => !process.env.LIBSEAT_CONTRACT_BACKEND || process.env.LIBSEAT_CONTRACT_BACKEND === 'both'
  || (name === 'Java' ? 'java' : 'dotnet') === process.env.LIBSEAT_CONTRACT_BACKEND);

export function launchBrowser() {
  return chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE_PATH });
}

export function waitForResult(page, method, route, code = '00000') {
  return page.waitForResponse(async (response) => {
    if (new URL(response.url()).pathname !== `/api/v1${route}` || response.request().method() !== method) {
      return false;
    }
    return response.status() === 200 && (await response.json()).code === code;
  });
}
