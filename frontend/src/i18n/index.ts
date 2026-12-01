import { createI18n } from 'vue-i18n'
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
import { appLocale } from './locale'

const messages = { site, admin, ai, api, auth, common, layouts, notifications, reservations, router, seats, user }
export const i18n = createI18n<[typeof messages], typeof appLocale, false>({
  legacy: false,
  locale: appLocale,
  fallbackLocale: appLocale,
  messages: { [appLocale]: messages },
})

export const t = i18n.global.t
