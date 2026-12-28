<script setup lang="ts">
import { ref, watch } from 'vue'
import { fetchPhoto } from '../shared/api/journal'

const props = defineProps<{ context: string; entry: string; photo: string; alt: string }>()
const src = ref('')
const failed = ref(false)

watch(() => [props.context, props.entry, props.photo], async (_, __, cleanup) => {
  const controller = new AbortController()
  src.value = ''
  failed.value = false
  cleanup(() => {
    controller.abort()
    if (src.value) URL.revokeObjectURL(src.value)
  })
  try {
    const blob = await fetchPhoto(props.context, props.entry, props.photo, controller.signal)
    if (!controller.signal.aborted) src.value = URL.createObjectURL(blob)
  } catch { if (!controller.signal.aborted) failed.value = true }
}, { immediate: true })
</script>

<template>
  <img v-if="src" :src="src" :alt="alt">
  <span v-else-if="failed">Slika nije dostupna.</span>
  <span v-else>Učitavanje…</span>
</template>
