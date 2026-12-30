<script setup lang="ts">
import { computed, useId } from 'vue'
import InfoTip from '@/components/InfoTip.vue'
import { LOCALES, locale, t, type Locale } from '@/i18n'
import { chooseLanguage } from '@/lib/language'

/** English / Magyar. Each option is named in its own language, so it can be found in either. */
const name = useId()
const choice = computed<Locale>({ get: () => locale.value, set: (next) => void chooseLanguage(next) })
</script>

<template>
  <div class="lang">
    <fieldset class="segmented">
      <legend class="sr-only">{{ t('common.language.label') }}</legend>
      <label v-for="option in LOCALES" :key="option" class="seg" :class="{ on: choice === option }" :lang="option">
        <input v-model="choice" type="radio" :name="name" :value="option" class="sr-only" />
        {{ t(`common.language.${option}`) }}
      </label>
    </fieldset>
    <InfoTip :text="t('common.language.hint')" :label="t('common.moreInfo', { label: t('common.language.label') })" />
  </div>
</template>

<style scoped>
.lang {
  display: flex;
  align-items: center;
  gap: var(--s-1);
}
</style>
