<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError } from '../shared/api/admin'
import { rankingMonth, setParticipation } from '../shared/api/journal'
import type { CatchItem, Participation } from '../shared/api/journal'
import { catchFacts } from '../shared/catchPost'

const props = defineProps<{ context: string; name: string; entry: CatchItem }>()
const emit = defineEmits<{ cancel: []; refresh: []; changed: [value: Participation] }>()
const dialog = ref<HTMLDialogElement>()
const busy = ref(false)
const stale = ref(false)
const error = ref('')
const join = !props.entry.ranked
const facts = catchFacts(props.entry)

async function confirm() {
  if (busy.value || stale.value) return
  busy.value = true
  error.value = ''
  try {
    const change = await setParticipation(props.context, props.entry, join)
    emit('changed', change)
  } catch (cause) {
    stale.value = cause instanceof ApiError && [404, 409].includes(cause.status)
    error.value = cause instanceof Error ? cause.message : 'Promjena nije sačuvana. Provjerite dnevnik.'
  } finally { busy.value = false }
}
onMounted(() => dialog.value?.showModal())
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" class="rank-choice" aria-labelledby="choice-heading" @cancel.prevent="!busy && emit('cancel')">
      <h2 id="choice-heading">{{ join ? 'Prijava na rang-listu' : 'Povući ulov s rang-liste?' }}</h2>
      <p v-if="join">Ako potvrdite prijavu, prijavljeni korisnici portala vidjet će ove podatke o ulovu.</p>
      <p v-else>Ulov će nestati s rang-liste. Zapis u dnevniku i postojeće objave ostaju sačuvani.</p>
      <div class="summary">
        <span>{{ name }} · {{ rankingMonth(entry.caughtOn) }}</span>
        <strong>{{ facts.species }}</strong>
        <b>{{ facts.measures }}</b>
      </div>
      <p v-if="join">Mjesto, koordinate, dan ulova, fotografije i bilješka ostaju u dnevniku. Prijavu možete povući u svakom trenutku.</p>
      <p v-if="error" class="error-text" role="alert">{{ error }}</p>
      <div class="buttons">
        <button v-if="stale" type="button" class="secondary compact" @click="emit('refresh')">Osvježi dnevnik</button>
        <button v-else type="button" class="primary compact" :disabled="busy" @click="confirm">
          {{ busy ? 'Čuvanje…' : join ? 'Potvrdi prijavu' : 'Potvrdi povlačenje' }}
        </button>
        <button class="text-button" type="button" :disabled="busy" @click="emit('cancel')">Odustani</button>
      </div>
    </dialog>
  </Teleport>
</template>

<style scoped>
.rank-choice{width:min(455px,calc(100vw - 28px));border:0;border-radius:18px;background:#fffef9;color:#153f33;padding:24px;overflow-wrap:anywhere}
.rank-choice::backdrop{background:#0c2e24a1}
h2{font:700 25px Georgia,serif;margin:0}
p{font-size:14px;line-height:1.55;margin:16px 0}
.summary{display:grid;gap:5px;background:#e6efe6;padding:16px;border-radius:12px}
.summary span{font-size:14px}
.summary strong{font:700 23px Georgia,serif}
.buttons{display:flex;flex-wrap:wrap;gap:14px;margin-top:22px}
.buttons button{min-height:44px}
.buttons button:disabled{opacity:.6;cursor:wait}
</style>
