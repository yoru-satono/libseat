<script setup lang="ts">
import { RouterLink } from 'vue-router'
import type { KnowledgeEvidence } from '@/api/ai'
defineProps<{ evidence: KnowledgeEvidence }>()
</script>

<template>
  <section class="mt-3 border border-surface-200 bg-white rounded-xl overflow-hidden" aria-label="知识来源">
    <div class="px-4 py-2.5 bg-surface-50 border-b border-surface-100 flex flex-wrap justify-between gap-1 items-center">
      <h3 class="text-xs font-semibold text-surface-700">知识依据</h3>
      <span v-if="evidence.status === 'available'" class="text-[11px] text-surface-400">本轮检索 · {{ evidence.sources.length }} 个章节</span>
    </div>
    <div class="px-4 py-3">
      <p v-if="evidence.status === 'unavailable'" class="text-xs leading-6 text-surface-500">知识库暂时不可用。空位、当前馆规则、本人预约和候补仍可查询。</p>
      <p v-else-if="evidence.status === 'empty'" class="text-xs leading-6 text-surface-500">没有找到足够的知识依据，可以补充问题中的操作或规则名称。</p>
      <ol v-else class="space-y-3">
        <li v-for="source in evidence.sources" :key="`${source.sourceId}/${source.sectionId}`" class="min-w-0">
          <RouterLink :to="`/ai/knowledge/${encodeURIComponent(source.sourceId)}/${encodeURIComponent(source.sectionId)}?version=${encodeURIComponent(source.version)}`" class="text-xs font-medium leading-6 text-primary-700 underline underline-offset-4 break-words">
            [{{ source.number }}] {{ source.heading }}
          </RouterLink>
          <p class="text-[11px] mt-0.5 text-surface-400 break-words">{{ source.title }} · 版本 {{ source.version.slice(0, 8) }}</p>
        </li>
      </ol>
      <p v-if="evidence.status === 'available'" class="mt-3 text-[11px] leading-5 text-surface-400">来源是本轮检索快照，点击阅读时会校验版本和访问权限。当前馆参数以实时查询为准。</p>
    </div>
  </section>
</template>
