import { describe, expect, it } from 'vitest'
import { browserLocale } from './locale'

type Messages = { [key: string]: string | Messages }

function flatten(messages: Messages, prefix = ''): [string, string][] {
  return Object.entries(messages).flatMap(([key, value]) =>
    typeof value === 'string' ? [[prefix + key, value]] : flatten(value, prefix + key + '.'),
  )
}

describe('language resources', () => {
  it('checks both language packs for missing keys and interpolation parameters', () => {
    const catalogs = import.meta.glob<Messages>('./*/*.json', { eager: true, import: 'default' })
    const chinese = Object.entries(catalogs).filter(([name]) => name.startsWith('./zh-CN/'))
    const english = Object.keys(catalogs).filter(name => name.startsWith('./en-US/'))
    expect(english.length).toBe(chinese.length)
    for (const [path, messages] of chinese) {
      const translated = new Map(flatten(catalogs[path.replace('zh-CN', 'en-US')]!))
      const original = flatten(messages)
      expect([...translated.keys()].sort()).toEqual(original.map(([key]) => key).sort())
      for (const [key, message] of original) {
        const englishMessage = translated.get(key)!
        expect(englishMessage.trim(), path + ':' + key).not.toBe('')
        expect(englishMessage.match(/\{\w+\}/g)?.sort()).toEqual(message.match(/\{\w+\}/g)?.sort())
      }
    }
  })

  it('uses the first supported browser language in preference order', () => {
    expect(browserLocale(['fr-FR', 'en-GB', 'zh-Hant'])).toBe('en-US')
    expect(browserLocale(['zh-Hant', 'en-US'])).toBe('zh-CN')
    expect(browserLocale(['ar', 'es'])).toBe('zh-CN')
  })
})
