import { i18n, t } from './index'
export function displayLabel(domain: 'area' | 'quality' | 'target' | 'action' | 'reason' | 'cancel', value: string | null | undefined, fallback?: string | null): string {
  if (!value) return fallback ?? '—'
  const key = `common.display.${domain}.${value}`
  return i18n.global.te(key) ? t(key) : fallback ?? value
}
