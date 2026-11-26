import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import AiQueryCard from './AiQueryCard.vue'
import type { AiQueryResult } from '@/api/ai'

const base = { id: 'query-1', query: {}, queriedAt: '2026-11-26T10:00:00+08:00' }
const page = (items: unknown[]) => ({ items, total: items.length, page: 1, pageSize: 10, totalPages: items.length ? 1 : 0 })
const mountCard = (result: unknown) => mount(AiQueryCard, { props: { result: result as AiQueryResult }, global: { stubs: { RouterLink: { props: ['to'], template: '<a :href="to"><slot /></a>' } } } })

describe('业务查询卡片', () => {
  it('座位显示绝对时段、负楼层、设施和查询快照提示', () => {
    const card = mountCard({ ...base, type: 'searchAvailableSeats', query: { date: '2026-11-27', startTime: '14:00:00', endTime: '16:00:00' }, data: page([{ id: 'seat', libraryName: '中心馆', seatNo: 'B1-001', floor: -1, area: 'QUIET', hasPower: true }]) })
    expect(card.text()).toContain('2026-11-27 · 14:00–16:00')
    expect(card.text()).toContain('-1 层 · 安静区 · 电源')
    expect(card.text()).toContain('仅表示查询时无占用')
    expect(card.text()).toContain('上海时间')
    expect(card.get('a').attributes('href')).toBe('/seats')
  })
  it('无空位明确显示空结果', () => {
    const card = mountCard({ ...base, type: 'searchAvailableSeats', data: page([]) })
    expect(card.text()).toContain('该时段没有匹配的空位')
  })
  it('预约动作仅显示后端允许的操作，详情链接绑定实际编号', () => {
    const card = mountCard({ ...base, type: 'getMyReservation', data: { id: 'reservation-1', seatNo: 'A01', libraryName: '中心馆', date: '2026-11-27', startTime: '14:00', endTime: '16:00', status: 'ACTIVE', canCancel: true, canCheckin: false } })
    expect(card.text()).toContain('当前可用：取消')
    expect(card.text()).not.toContain('签到、')
    expect(card.get('a').attributes('href')).toBe('/reservations/reservation-1')
    expect(card.findAll('button')).toHaveLength(0)
  })
  it('候补显示通知时段及到期时间', () => {
    const card = mountCard({ ...base, type: 'listMyWaitlists', data: page([{ id: 'waitlist', libraryName: '中心馆', seatNo: 'A01', date: '2026-11-27', startTime: '14:00', endTime: '16:00', offeredStartTime: '14:30', offeredEndTime: '15:30', expiresAt: '2026-11-27T15:00:00+08:00', status: 'NOTIFIED' }]) })
    expect(card.text()).toContain('已通知')
    expect(card.text()).toContain('通知时段：14:30–15:30')
    expect(card.text()).toContain('到期：')
  })
  it('规则标明全局回退与馆名', () => {
    const card = mountCard({ ...base, type: 'getEffectiveRules', data: { requestedLibraryName: '分馆', source: 'GLOBAL', cancelBeforeMinutes: 30, renewBeforeMinutes: 15, rules: { openTimeStart: '07:00', openTimeEnd: '22:00', advanceDaysMax: 7 } } })
    expect(card.text()).toContain('分馆')
    expect(card.text()).toContain('使用全局回退规则')
    expect(card.text()).toContain('07:00–22:00')
  })
  it('馆名与地址按纯文本渲染', () => {
    const card = mountCard({ ...base, type: 'listLibraries', data: page([{ id: 'library', name: '<script>alert(1)</script>', address: '<img src=x onerror=alert(1)>' }]) })
    expect(card.find('script').exists()).toBe(false)
    expect(card.find('img').exists()).toBe(false)
    expect(card.text()).toContain('<script>alert(1)</script>')
  })
})
