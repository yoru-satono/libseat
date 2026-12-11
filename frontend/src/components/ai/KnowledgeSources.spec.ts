import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import KnowledgeSources from './KnowledgeSources.vue'
import type { KnowledgeEvidence } from '@/api/ai'

const mountSources = (evidence: KnowledgeEvidence) => mount(KnowledgeSources, { props: { evidence }, global: { stubs: { RouterLink: { props: ['to'], template: '<a :href="to"><slot /></a>' } } } })
describe('知识来源', () => {
  it('只用来源标识构造站内链接，忽略响应中任意 URL 和 HTML', () => {
    const card = mountSources({ status: 'available', indexVersion: 'index', sources: [{ number: 1, sourceId: 'user-guide', sectionId: 'cancel-booking', title: '用户说明', heading: '<script>取消规则</script>', version: 'version-1', excerpt: '', url: 'javascript:alert(1)', score: .9 }] })
    expect(card.get('a').attributes('href')).toBe('/ai/knowledge/user-guide/cancel-booking?version=version-1')
    expect(card.find('script').exists()).toBe(false)
    expect(card.text()).toContain('版本 version-')
  })
  it.each(['empty', 'unavailable'] as const)('%s 不展示来源链接', status => {
    const card = mountSources({ status, indexVersion: null, sources: [] })
    expect(card.findAll('a')).toHaveLength(0)
    expect(card.text()).toContain(status === 'empty' ? '没有找到足够的知识依据' : '仍可查询')
  })
})
