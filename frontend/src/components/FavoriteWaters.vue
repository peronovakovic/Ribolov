<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { loadFavoriteWaters } from '../shared/api/favoriteWaters'
import FavoriteWaterCard from './FavoriteWaterCard.vue'

const props = defineProps<{ context: string }>()
const emit = defineEmits<{ open: [area?: string] }>()
const ids = ref<string[]>([])
const pending = ref(false)
const failed = ref(false)
const page = ref(0)
const size = 3
const visible = computed(() => ids.value.slice(page.value * size, (page.value + 1) * size))
const controller = new AbortController()
async function read() {
  if (pending.value) return
  pending.value = true
  failed.value = false
  try {
    ids.value = await loadFavoriteWaters(props.context, controller.signal)
    page.value = 0
  } catch { failed.value = true }
  finally { pending.value = false }
}
function removed(id: string) {
  ids.value = ids.value.filter(item => item !== id)
  if (page.value && !visible.value.length) page.value--
}
onMounted(read)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <section class="favorites" aria-labelledby="favorite-heading">
    <header>
      <h3 id="favorite-heading"><span aria-hidden="true">★</span> Omiljene vode</h3>
      <button class="text-button" type="button" @click="emit('open')">Pronađi vodu</button>
    </header>
    <p v-if="pending" role="status">Učitavanje omiljenih voda…</p>
    <p v-else-if="failed" role="alert">Omiljene vode trenutno nisu dostupne.
      <button type="button" class="text-button" @click="read">Pokušaj ponovo</button>
    </p>
    <p v-else-if="!ids.length">Dodajte vodu iz vodiča za brzi pregled prognoze, vodostaja i zabrana.</p>
    <template v-else>
      <FavoriteWaterCard v-for="id in visible" :key="id" :context="context" :area="id"
        @open="emit('open', id)" @removed="removed(id)" />
      <nav v-if="ids.length > size" class="pagination" aria-label="Stranice omiljenih voda">
        <button type="button" class="text-button" :disabled="!page" @click="page--">Prethodna</button>
        <span>{{ page + 1 }} / {{ Math.ceil(ids.length / size) }}</span>
        <button type="button" class="text-button" :disabled="(page + 1) * size >= ids.length" @click="page++">Sljedeća</button>
      </nav>
    </template>
  </section>
</template>

<style scoped>
.favorites{min-width:0;border-radius:16px;border:1px solid #d6e2d8;background:#fffefa;padding:14px 18px;color:#173f32}
header,h3{display:flex;align-items:center;gap:8px}
header{justify-content:space-between;flex-wrap:wrap}
h3{font:700 22px Georgia,serif;margin:0}
h3 span{font-size:19px;color:#b97e22}
button{color:#18513c;font-size:14px;font-weight:650;min-height:36px;padding:0}
p{font-size:14px;color:#52655c;margin:4px 0;line-height:1.45}
nav{padding-top:10px}
@media(max-width:540px){.favorites{padding:10px 13px}h3{font-size:19px}button{font-size:13px}}
</style>
