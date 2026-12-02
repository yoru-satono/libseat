import { createI18n } from 'vue-i18n'
import { watchEffect } from 'vue'
import admin from './zh-CN/admin.json'
import ai from './zh-CN/ai.json'
import api from './zh-CN/api.json'
import auth from './zh-CN/auth.json'
import common from './zh-CN/common.json'
import layouts from './zh-CN/layouts.json'
import notifications from './zh-CN/notifications.json'
import reservations from './zh-CN/reservations.json'
import router from './zh-CN/router.json'
import seats from './zh-CN/seats.json'
import user from './zh-CN/user.json'
import site from './zh-CN/site.json'
import adminEn from './en-US/admin.json'
import aiEn from './en-US/ai.json'
import apiEn from './en-US/api.json'
import authEn from './en-US/auth.json'
import commonEn from './en-US/common.json'
import layoutsEn from './en-US/layouts.json'
import notificationsEn from './en-US/notifications.json'
import reservationsEn from './en-US/reservations.json'
import routerEn from './en-US/router.json'
import seatsEn from './en-US/seats.json'
import userEn from './en-US/user.json'
import siteEn from './en-US/site.json'
import { browserLocale, defaultLocale, type AppLocale } from './locale'

const messages = { site, admin, ai, api, auth, common, layouts, notifications, reservations, router, seats, user }
export const i18n = createI18n<[typeof messages], AppLocale, false>({
  legacy: false,
  locale: browserLocale(),
  fallbackLocale: defaultLocale,
  messages: {
    [defaultLocale]: messages,
    'en-US': { admin: adminEn, ai: aiEn, api: apiEn, auth: authEn, common: commonEn, layouts: layoutsEn, notifications: notificationsEn, reservations: reservationsEn, router: routerEn, seats: seatsEn, user: userEn, site: siteEn },
  },
})

export const t = i18n.global.t

export const appLocale = i18n.global.locale

export function formatList(values: string[]) {
  return new Intl.ListFormat(appLocale.value, { type: 'unit' }).format(values)
}

export function applyLocale(preference?: AppLocale | null) {
  appLocale.value = preference === 'en-US' || preference === 'zh-CN' ? preference : browserLocale()
}

watchEffect(() => {
  if (typeof document === 'undefined') return
  document.documentElement.lang = appLocale.value
  document.title = t('site.title')
  document.querySelector('meta[name="description"]')?.setAttribute('content', t('site.description'))
})
