<script setup lang="ts">
import { appLocale } from '@/i18n'
</script>

<template>
  <RouterView v-slot="{ Component, route }">
    <Transition name="page" mode="out-in">
      <component :is="Component" :key="appLocale + (route.matched[0]?.path || route.path)" />
    </Transition>
  </RouterView>
</template>
