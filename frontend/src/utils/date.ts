import { appLocale } from '@/i18n'
import dayjs from 'dayjs'
import 'dayjs/locale/zh-cn'
import relativeTime from 'dayjs/plugin/relativeTime'

dayjs.extend(relativeTime)
const businessDate = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' })

export function formatDate(date: string): string {
  return dayjs(date).format('YYYY-MM-DD')
}

export function formatDateTime(dt: string): string {
  return dayjs(dt).format('YYYY-MM-DD HH:mm')
}

export function fromNow(dt: string): string {
  return dayjs(dt).locale(appLocale.value === 'en-US' ? 'en' : 'zh-cn').fromNow()
}

export function today(): string {
  return businessDate.format(new Date())
}

export function tomorrow(): string {
  return dayjs(today()).add(1, 'day').format('YYYY-MM-DD')
}

export function isFuture(dateStr: string): boolean {
  return dayjs(dateStr).isAfter(dayjs(today()), 'day')
}
