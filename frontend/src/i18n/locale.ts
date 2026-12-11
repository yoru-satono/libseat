export const defaultLocale = 'zh-CN'
export const supportedLocales = ['zh-CN', 'en-US'] as const
export type AppLocale = (typeof supportedLocales)[number]

export function browserLocale(languages = globalThis.navigator?.languages ?? []): AppLocale {
  for (const tag of languages) {
    const language = tag.toLowerCase().split('-')[0]
    if (language === 'en') return 'en-US'
    if (language === 'zh') return 'zh-CN'
  }
  return defaultLocale
}
