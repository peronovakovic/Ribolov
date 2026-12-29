<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { preparePhoto, saveCatch } from '../shared/api/journal'
import type { CatchItem } from '../shared/api/journal'
import CatchPhoto from './CatchPhoto.vue'

const props = defineProps<{ context: string; today: string; entry?: CatchItem }>()
const emit = defineEmits<{ saved: [item: CatchItem]; cancel: [] }>()
const form = ref<HTMLFormElement>()
const item = props.entry
const species = ref(item?.species ?? '')
const caughtOn = ref(item?.caughtOn ?? props.today)
const spot = ref(item?.spot ?? '')
const weight = ref(String(item?.weightKg ?? '').replace('.', ','))
const length = ref(String(item?.lengthCm ?? '').replace('.', ','))
const latitude = ref(String(item?.latitude ?? ''))
const longitude = ref(String(item?.longitude ?? ''))
const released = ref(item?.released)
const note = ref(item?.note ?? '')
const keep = ref([...(item?.photos ?? [])])
const added = ref<string[]>([])
const processing = ref(false)
const saving = ref(false)
const locating = ref(false)
const locationError = ref('')
const error = ref('')

onMounted(() => {
  form.value?.focus({ preventScroll: true })
  form.value?.scrollIntoView({ block: 'start' })
})

function locate() {
  if (!navigator.geolocation) { locationError.value = 'Lokacija nije dostupna. Koordinate možete upisati ručno.'; return }
  locationError.value = ''
  locating.value = true
  navigator.geolocation.getCurrentPosition(position => {
    latitude.value = position.coords.latitude.toFixed(6)
    longitude.value = position.coords.longitude.toFixed(6)
    locating.value = false
  }, () => {
    locationError.value = 'Lokacija nije dostupna. Koordinate možete upisati ručno ili ih ostaviti prazne.'
    locating.value = false
  }, { timeout: 10000, enableHighAccuracy: true })
}
async function attach(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  error.value = ''
  if (keep.value.length + added.value.length + files.length > 3) {
    error.value = 'Uz jedan ulov možete sačuvati do tri fotografije.'
    return
  }
  processing.value = true
  try {
    const photos: string[] = []
    for (const file of files) photos.push(await preparePhoto(file))
    added.value.push(...photos)
  } catch (cause) { error.value = cause instanceof Error ? cause.message : 'Fotografiju nije moguće dodati.' }
  finally { processing.value = false }
}

function decimal(text: string, label: string, digits?: number) {
  const value = text.trim().replace(',', '.')
  if (!value) return null
  if (!/^-?\d+(?:\.\d+)?$/.test(value) || !Number.isFinite(Number(value))) throw new Error('Provjerite polje „' + label + '”.')
  if (digits && (Number(value) <= 0 || Number(value) >= 10000 || (value.split('.')[1]?.length ?? 0) > digits))
    throw new Error(label + ' mora biti veća od nule i manja od 10000. Broj dozvoljenih decimala je ' + digits + '.')
  return Number(value)
}

async function submit() {
  if (saving.value || processing.value || locating.value || released.value == null) return
  error.value = ''
  saving.value = true
  try {
    if (!species.value.trim() || !spot.value.trim()) throw new Error('Unesite vrstu ribe i mjesto ulova.')
    const lat = decimal(latitude.value, 'Geografska širina')
    const lon = decimal(longitude.value, 'Geografska dužina')
    if ((lat == null) !== (lon == null) || (lat != null && Math.abs(lat) > 90) || (lon != null && Math.abs(lon) > 180))
      throw new Error('Provjerite obje koordinate ili ih ostavite prazne.')
    const saved = await saveCatch(props.context, item?.id, {
      version: item?.version ?? null, species: species.value.trim(), caughtOn: caughtOn.value, spot: spot.value.trim(),
      latitude: lat, longitude: lon, weightKg: decimal(weight.value, 'Težina', 3), lengthCm: decimal(length.value, 'Dužina', 1),
      released: released.value, note: note.value.trim() || null, keepPhotos: keep.value, newPhotos: added.value,
    })
    emit('saved', saved)
  } catch (cause) { error.value = cause instanceof Error ? cause.message : 'Ulov nije sačuvan.' }
  finally { saving.value = false }
}
</script>

<template>
  <form ref="form" class="editor catch-form" tabindex="-1" aria-labelledby="catch-heading" @submit.prevent="submit">
    <h3 id="catch-heading">{{ entry ? 'Uredi ulov' : 'Novi ulov' }}</h3>
    <p v-if="entry?.ranked" class="admin-notice">Čuvanjem izmjena povlačite ovaj ulov s rang-liste. Možete ga ponovo prijaviti iz dnevnika.</p>
    <fieldset :disabled="saving">
      <div class="pair first">
        <label>Vrsta ribe<input v-model="species" required maxlength="80" list="fish-names" placeholder="Npr. pastrmka"></label>
        <datalist id="fish-names">
          <option v-for="name in ['Klen','Lipljen','Mladica','Pastrmka','Smuđ','Som','Šaran','Štuka']" :key="name" :value="name" />
        </datalist>
        <label>Datum ulova<input v-model="caughtOn" required type="date" :max="today"></label>
      </div>
      <label>Mjesto ulova<input v-model="spot" required maxlength="160" placeholder="Voda i opis mjesta"></label>
      <details :open="!!latitude || !!longitude" class="location">
        <summary>Koordinate mjesta (opcionalno)</summary>
        <div class="pair">
          <label>Geografska širina<input v-model="latitude" :disabled="locating" inputmode="decimal" placeholder="44,73"></label>
          <label>Geografska dužina<input v-model="longitude" :disabled="locating" inputmode="decimal" placeholder="17,17"></label>
        </div>
        <button type="button" class="text-button" :disabled="locating" @click="locate">
          {{ locating ? 'Određivanje lokacije…' : 'Upiši trenutnu lokaciju' }}
        </button>
        <p v-if="locationError" role="alert">{{ locationError }}</p>
      </details>
      <div class="pair">
        <label>Težina (kg)<input v-model="weight" inputmode="decimal" placeholder="npr. 1,250"></label>
        <label>Dužina (cm)<input v-model="length" inputmode="decimal" placeholder="npr. 45,5"></label>
      </div>
      <small>Ostavite prazna polja za mjere koje ne znate.</small>
      <div class="choice" role="group" aria-label="Šta je bilo s ribom?">
        <label class="checkbox"><input v-model="released" type="radio" name="release" :value="true" required>Vraćena u vodu</label>
        <label class="checkbox"><input v-model="released" type="radio" name="release" :value="false" required>Zadržana</label>
      </div>
      <label>Bilješka (opcionalno)<textarea v-model="note" maxlength="1000" rows="3" placeholder="Mamac, tehnika, uslovi na vodi…"></textarea></label>
      <div>
        <label>Fotografije (do 3)
          <input type="file" accept="image/jpeg,image/png,image/webp" multiple :disabled="processing || keep.length + added.length >= 3" @change="attach">
        </label>
        <small>JPEG, PNG ili WebP do 15 MB po slici. Fotografije se smanjuju prije slanja.</small>
        <p v-if="processing" role="status">Priprema fotografija…</p>
        <div class="pictures">
          <figure v-for="(id, i) in keep" :key="id">
            <CatchPhoto v-if="entry" :context="context" :entry="entry.id" :photo="id" alt="Sačuvana fotografija" />
            <button type="button" class="text-button" @click="keep.splice(i, 1)">Ukloni</button>
          </figure>
          <figure v-for="(src, i) in added" :key="i">
            <img :src="'data:image/jpeg;base64,' + src" alt="Nova fotografija">
            <button type="button" class="text-button" @click="added.splice(i, 1)">Ukloni</button>
          </figure>
        </div>
      </div>
      <p v-if="error" class="error-text" role="alert">{{ error }}</p>
      <div class="editor-actions">
        <button class="primary compact" :disabled="processing || locating">{{ saving ? 'Čuvanje…' : 'Sačuvaj ulov' }}</button>
        <button type="button" class="secondary compact" @click="emit('cancel')">Odustani</button>
      </div>
    </fieldset>
  </form>
</template>

<style scoped>
.catch-form{border-radius:16px;background:white;max-width:700px;margin:0 auto;scroll-margin-top:155px}
.pair{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:16px}
.pair label{min-width:0}
.pair+small{margin-top:-12px}
.choice,.pictures{display:flex;gap:12px 20px;flex-wrap:wrap}
.choice label{min-height:36px}
.location{font-size:14px;margin-top:-6px}
.location summary{cursor:pointer;color:#225944;font-weight:600}
.location[open] summary{margin-bottom:12px}
.pictures{gap:10px}
figure{margin:14px 0 0;width:min(28%,120px);text-align:center;overflow-wrap:anywhere;font-size:12px}
figure :deep(img){display:block;width:100%;aspect-ratio:1;object-fit:cover;border-radius:10px}
input[type=file]{font-size:13px}
textarea{resize:vertical}
@media(max-width:540px){.first{grid-template-columns:1fr}.pair{gap:10px}.catch-form{padding:16px}.choice{gap:4px 12px}}
</style>
