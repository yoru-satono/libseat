import { createPinia, setActivePinia } from 'pinia'
import { applyLocale } from '@/i18n'
import { beforeEach } from 'vitest'

beforeEach(() => {
  Object.defineProperty(navigator, 'languages', { configurable: true, value: ['zh-CN'] })
  applyLocale()
  setActivePinia(createPinia())
  localStorage.clear()
})
