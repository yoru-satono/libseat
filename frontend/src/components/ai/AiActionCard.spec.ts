import { afterEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import AiActionCard from './AiActionCard.vue'
import type { AiAction } from '@/api/ai'

const action = (status: AiAction['status'] = 'PENDING'): AiAction => ({
  id: 'action-1', conversationId: 'conversation', type: 'CREATE', status,
  target: { seat: { id: 'seat-1', libraryId: 'library', libraryName: '中心馆', seatNo: '0-Q-001', floor: 0, area: 'QUIET', hasPower: true, hasComputer: false, hasWindow: false }, reservationId: null, date: '2026-11-27', startTime: '14:00:00', endTime: '16:00:00' },
  createdAt: new Date().toISOString(), expiresAt: new Date(Date.now() + 300000).toISOString(), completedAt: null, result: null, error: null,
})
const render = (value: AiAction, busy = false) => mount(AiActionCard, { props: { action: value, busy, enabled: true }, global: { stubs: { RouterLink: { props: ['to'], template: '<a :href="to"><slot /></a>' } } } })
describe('操作确认卡', () => {
  afterEach(() => vi.useRealTimers())
  it('显示固定日期时段，并且只有点击才发送操作编号', async () => {
    const card = render(action())
    expect(card.text()).toContain('2026-11-27 · 14:00–16:00')
    expect(card.text()).toContain('此卡片不预留座位')
    expect(card.emitted('confirm')).toBeUndefined()
    await card.findAll('button').find(button => button.text() === '确认预约')!.trigger('click')
    expect(card.emitted('confirm')).toEqual([['action-1']])
    card.unmount()
  })
  it('关闭确认项与取消业务预约分开', async () => {
    const card = render({ ...action(), type: 'CANCEL' })
    await card.findAll('button').find(button => button.text() === '暂不操作')!.trigger('click')
    expect(card.emitted('dismiss')).toEqual([['action-1']]); expect(card.emitted('confirm')).toBeUndefined()
    card.unmount()
  })
  it('只有SUCCEEDED显示成功，失败保留真实错误', () => {
    const card = render({ ...action('FAILED'), error: { code: 'B0200', message: '该时段已被预约' } })
    expect(card.text()).toContain('该时段已被预约')
    expect(card.text()).not.toContain('预约已成功创建')
    expect(card.text()).toContain('重新查询')
    card.unmount()
  })
  it('客户端期限到达后不再提供确认按钮', () => {
    vi.useFakeTimers(); const value = action(); const card = render(value)
    vi.setSystemTime(Date.parse(value.expiresAt)); vi.advanceTimersByTime(1000)
    expect(card.vm.$props.action.id).toBe('action-1')
    return card.vm.$nextTick().then(() => {
      expect(card.text()).toContain('已过期')
      expect(card.findAll('button').some(button => button.text() === '确认预约')).toBe(false)
      card.unmount()
    })
  })
  it('处理中禁用确认，关闭状态不显示业务取消成功', () => {
    const busy = render(action(), true)
    expect(busy.findAll('button').find(button => button.text() === '确认预约')!.attributes('disabled')).toBeDefined()
    busy.unmount()
    const closed = render({ ...action('CANCELLED'), type: 'CANCEL' })
    expect(closed.text()).toContain('已关闭'); expect(closed.text()).not.toContain('预约已取消')
    closed.unmount()
  })
})
