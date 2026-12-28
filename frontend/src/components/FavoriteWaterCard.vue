<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { publicWaters } from '../shared/api/waters'
import type { WaterDetail } from '../shared/api/waters'
import { setFavoriteWater } from '../shared/api/favoriteWaters'
import { portalTime } from '../shared/api/portal'
import WaterConditions from './WaterConditions.vue'

const props = defineProps<{ context: string; area: string }>()
const emit = defineEmits<{ open: []; removed: [] }>()
const detail = ref<WaterDetail>()
const loading = ref(false)
const error = ref('')
const deleting = ref(false)
const failure = ref('')
const controller = new AbortController()
const checked = computed(() => detail.value ? Date.parse(detail.value.checkedAt) : 0)
async function load() {
  if (loading.value) return
  loading.value = true
  detail.value = undefined
  error.value = ''
  try { detail.value = await publicWaters<WaterDetail>('/' + encodeURIComponent(props.area), controller.signal) }
  catch (cause) { error.value = cause instanceof Error && !(cause instanceof TypeError) ? cause.message : 'Podaci o vodi nisu dostupni.' }
  finally { loading.value = false }
}
async function remove() {
  if (deleting.value) return
  deleting.value = true
  failure.value = ''
  try {
    await setFavoriteWater(props.context, props.area, false)
    emit('removed')
  } catch (cause) {
    failure.value = cause instanceof Error ? cause.message : 'Uklanjanje nije uspjelo. Pokušajte ponovo.'
  } finally { deleting.value = false }
}
onMounted(load)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <article class="favorite">
    <p v-if="loading" role="status">Učitavanje podataka o vodi…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="detail">
      <button type="button" class="open" @click="emit('open')">
        <strong>{{ detail.water.title }}</strong><span aria-hidden="true">→</span>
      </button>
      <p class="place">{{ detail.water.area }} · {{ detail.water.association }}</p>
      <div v-for="(ban, i) in detail.bans" :key="i" class="restriction" :class="{ later: Date.parse(ban.from) > checked }">
        <strong>{{ Date.parse(ban.from) > checked ? 'Najavljena zabrana' : 'Zabrana na snazi' }}</strong> · {{ ban.reason }}
        <span>Od {{ portalTime(ban.from) }} {{ ban.until ? 'do ' + portalTime(ban.until) : 'do daljnjeg' }}</span>
      </div>
      <p v-if="!detail.bans.length" class="checked">Nema objavljenih potpunih zabrana.</p>
      <WaterConditions :water="detail.water" compact />
      <p class="checked">Provjera zabrana · {{ portalTime(detail.checkedAt) }}</p>
    </template>
    <p v-if="failure" role="alert">{{ failure }}</p>
    <div v-if="!loading" class="actions">
      <button type="button" class="text-button" @click="load">{{ error ? 'Pokušaj ponovo' : 'Osvježi podatke' }}</button>
      <button type="button" class="text-button" :disabled="deleting" @click="remove">
        {{ deleting ? 'Uklanjanje…' : 'Ukloni iz omiljenih' }}
      </button>
    </div>
  </article>
</template>

<style scoped>
.favorite{border-top:1px solid #dce6dd;padding-top:12px;margin-top:10px;overflow-wrap:anywhere;font-size:14px}
.open,.actions{display:flex;gap:6px;align-items:center;justify-content:space-between}
.open{width:100%;border:0;background:transparent;padding:0;min-height:36px;text-align:left;font-size:20px;color:#164b38}
.open span{font-size:22px}
.place,.checked,.restriction span{font-size:13px;line-height:1.4}
.place,.checked{color:#50655c;margin:3px 0 8px}
.restriction{background:#ffede4;color:#832f19;border-radius:10px;padding:10px 12px;margin:9px 0;line-height:1.45}
.later{color:#724e18;background:#fff2d9}
.restriction span{display:block;margin-top:3px}
.actions{flex-wrap:wrap}
.actions button{padding:0;font-size:13px;min-height:34px;color:#1b5745}
.actions button:last-child{color:#715345}
p[role=alert]{color:#80332c}
</style>
