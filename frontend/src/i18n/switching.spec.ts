import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import { defineComponent, nextTick, ref } from 'vue'
import App from '@/App.vue'
import { applyLocale } from './index'
import { displayLabel } from './display'
import SeatFilterFields from '@/components/seats/SeatFilterFields.vue'

describe('language switching without page replacement', () => {
  it('preserves an active page and its unsaved input', async () => {
    let mounts = 0
    const Page = defineComponent({ setup() { mounts++; const draft = ref('draft'); return { draft } }, template: '<input v-model="draft">' })
    const RouterView = defineComponent({ setup(_, { slots }) { return () => slots.default?.({ Component: Page, route: { path: '/', matched: [] } }) } })
    const wrapper = mount(App, { global: { components: { RouterView } } })
    await wrapper.find('input').setValue('unsaved')
    applyLocale('en-US'); await nextTick()
    expect(wrapper.find('input').element.value).toBe('unsaved')
    expect(mounts).toBe(1)
    wrapper.unmount()
  })
  it('updates filter choices while preserving the selected domain value', async () => {
    const filter = { area: 'QUIET' as const }
    const wrapper = mount(SeatFilterFields, { props: { filter, libraries: [], idPrefix: 'test' } })
    expect(wrapper.text()).toContain('安静')
    applyLocale('en-US'); await nextTick()
    expect(wrapper.text()).toContain('Quiet')
    expect(filter.area).toBe('QUIET')
    wrapper.unmount()
  })
  it('translates stable reasons and preserves unknown historical text', () => {
    applyLocale('en-US')
    expect(displayLabel('reason', 'ZERO_BASELINE', '旧中文')).toContain('zero baseline')
    expect(displayLabel('reason', 'FUTURE_REASON', 'legacy text')).toBe('legacy text')
    expect(displayLabel('area', 'FUTURE_AREA')).toBe('FUTURE_AREA')
  })
})
