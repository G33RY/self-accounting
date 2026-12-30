<script setup lang="ts">
import PageHeader from '@/components/PageHeader.vue'
import { t } from '@/i18n'
import { paths } from '@/lib/paths'
</script>

<template>
  <div>
    <PageHeader :title="t('common.notFound.title')">{{ t('common.notFound.body') }}</PageHeader>
    <RouterLink :to="paths.dashboard" class="btn btn-primary">{{ t('common.notFound.home') }}</RouterLink>
  </div>
</template>
