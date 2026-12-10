import { createRequire } from 'node:module';

const require = createRequire(new URL('../../../libseat/frontend/package.json', import.meta.url));
const { chromium } = require('@playwright/test');

export const frontends = [
  ['Java', process.env.LIBSEAT_JAVA_FRONTEND_URL ?? 'http://localhost:15171'],
  ['.NET', process.env.LIBSEAT_DOTNET_FRONTEND_URL ?? 'http://localhost:15172'],
];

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
