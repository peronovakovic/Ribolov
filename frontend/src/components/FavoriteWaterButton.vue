<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { loadFavoriteWaters, setFavoriteWater } from '../shared/api/favoriteWaters'

const props = defineProps<{ context: string; area: string }>()
const favorite = ref<boolean>()
const error = ref('')
const busy = ref(false)
const controller = new AbortController()
async function read() {
  error.value = ''
  try {
    const ids = await loadFavoriteWaters(props.context, controller.signal)
    favorite.value = ids.includes(props.area)
  } catch {
    if (!controller.signal.aborted) error.value = 'Omiljene vode trenutno nisu dostupne.'
  }
}
async function toggle() {
  if (busy.value || favorite.value == null) return
  busy.value = true
  error.value = ''
  const next = !favorite.value
  try {
    await setFavoriteWater(props.context, props.area, next)
    favorite.value = next
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Izbor nije sačuvan. Pokušajte ponovo.'
  } finally { busy.value = false }
}
onMounted(read)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <div class="favorite-action">
    <button v-if="favorite != null" type="button" :aria-pressed="favorite" :disabled="busy" @click="toggle">
      <svg viewBox="0 0 24 24" width="19" height="19" stroke="currentColor" stroke-width="1.8"
        :fill="favorite ? '#f3c465' : 'none'" stroke-linejoin="round" aria-hidden="true">
        <path d="m12 2 3.1 6.4 7 1-5 5 1.2 7-6.3-3.3-6.3 3.3 1.2-7-5-5 7-1z"/>
      </svg>
      {{ busy ? 'Čuvanje…' : favorite ? 'Ukloni iz omiljenih' : 'Dodaj u omiljene' }}
    </button>
    <p v-if="error" role="alert">{{ error }}
      <button v-if="favorite == null" type="button" class="text-button" @click="read">Pokušaj ponovo</button>
    </p>
  </div>
</template>

<style scoped>
.favorite-action{margin:12px 0}
.favorite-action>button{display:flex;align-items:center;gap:8px;padding:8px 14px;border-radius:20px;border:1px solid #b8d0bd;background:#fff;color:#164937;min-height:42px;font-size:14px;font-weight:650}
.favorite-action>button[aria-pressed=true]{background:#fff4d9;color:#754815;border-color:#e7cb8b}
.favorite-action>button:disabled{opacity:.6}
p{color:#833525;font-size:14px}
</style>
