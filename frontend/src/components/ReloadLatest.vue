<script setup lang="ts">
import { t } from '@/i18n'

/** Shown beside a write refused because the data changed meanwhile (409 web.etag.version_mismatch). */
defineEmits<{ reload: [] }>()
</script>

<template>
  <button type="button" class="btn btn-sm" @click="$emit('reload')">{{ t('common.reloadLatest') }}</button>
</template>
