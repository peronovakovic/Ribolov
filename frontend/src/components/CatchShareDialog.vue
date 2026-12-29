<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { fetchPhoto, loadJournal } from '../shared/api/journal'
import type { CatchItem } from '../shared/api/journal'
import { publishPost, POST_LIMITS } from '../shared/api/posts'
import type { Post } from '../shared/api/posts'
import { loadSiteAssociations } from '../shared/api/site'
import type { SiteAssociation } from '../shared/api/site'
import { catchCard, catchFacts } from '../shared/catchPost'
import AssociationPicker from './AssociationPicker.vue'

const props = defineProps<{ entry: CatchItem; context: string; year: string; page: number }>()
const emit = defineEmits<{ cancel: []; refresh: []; published: [post: Post] }>()
const dialog = ref<HTMLDialogElement>()
const heading = ref<HTMLElement>()
const controller = new AbortController()
const associations = ref<SiteAssociation[]>([])
const associationId = ref('')
const associationName = ref('')
const visibility = ref<'hidden' | 'spot' | 'gps'>('hidden')
const caption = ref('')
const reviewing = ref(false)
const busy = ref(false)
const error = ref('')
const stale = ref(false)
const loading = ref(true)
const facts = catchFacts(props.entry)
const base = [facts.species, facts.measures, facts.outcome, facts.date].filter(Boolean).join(' · ')
const description = computed(() => {
  const lines = [base]
  if (visibility.value !== 'hidden') lines.push('Mjesto ulova · ' + props.entry.spot)
  if (visibility.value === 'gps' && props.entry.latitude != null && props.entry.longitude != null)
    lines.push('GPS · ' + props.entry.latitude + ', ' + props.entry.longitude)
  if (caption.value.trim()) lines.push(caption.value.trim())
  return lines.join('\n')
})
interface Attachment { url: string; file: File }
const photos = ref<{ id: string; selected: boolean; failed: boolean; image?: Attachment }[]>(
  props.entry.photos.map(id => ({ id, selected: false, failed: false })))
const selected = computed(() => photos.value.filter(p => p.selected && p.image).map(p => p.image!))
const card = ref<Attachment>()
const attachments = computed(() => selected.value.length ? selected.value : card.value ? [card.value] : [])

async function loadPhoto(index: number) {
  const photo = photos.value[index]
  photo.failed = false
  try {
    const blob = await fetchPhoto(props.context, props.entry.id, photo.id, controller.signal)
    if (controller.signal.aborted) return
    const file = new File([blob], 'ulov-' + (index + 1) + '.jpg', { type: 'image/jpeg' })
    photo.image = { file, url: URL.createObjectURL(file) }
  } catch { photo.failed = true }
}
async function loadOptions() {
  loading.value = true
  error.value = ''
  try { associations.value = await loadSiteAssociations('', controller.signal) }
  catch { error.value = 'Udruženja trenutno nisu dostupna.' }
  finally { loading.value = false }
}
onMounted(() => {
  dialog.value?.showModal()
  void loadOptions()
  photos.value.forEach((_, i) => void loadPhoto(i))
})
onBeforeUnmount(() => {
  controller.abort()
  photos.value.forEach(photo => { if (photo.image) URL.revokeObjectURL(photo.image.url) })
  if (card.value) URL.revokeObjectURL(card.value.url)
})

function changeStep(review: boolean) {
  reviewing.value = review
  error.value = ''
  nextTick(() => {
    dialog.value?.scrollTo({ top: 0 })
    heading.value?.focus({ preventScroll: true })
  })
}
async function preview() {
  if (busy.value || !associationId.value || !associationName.value) return
  busy.value = true
  try {
    if (!selected.value.length && !card.value) {
      const file = await catchCard(facts)
      if (controller.signal.aborted) return
      card.value = { file, url: URL.createObjectURL(file) }
    }
    changeStep(true)
  } catch { error.value = 'Kartica se nije mogla pripremiti. Pokušajte ponovo ili odaberite fotografiju.' }
  finally { busy.value = false }
}

async function publish() {
  if (!reviewing.value || busy.value || stale.value || !associationId.value || !attachments.value.length) return
  error.value = ''
  busy.value = true
  try {
    // Recheck the current account and version before copying a private entry into the signed-in feed.
    const current = await loadJournal(props.context, props.year, props.page, controller.signal)
    if (controller.signal.aborted) return
    if (!current.items.some(item => item.id === props.entry.id && item.version === props.entry.version)) {
      stale.value = true
      error.value = 'Ulov je izmijenjen ili više nije na ovoj stranici. Osvježite dnevnik i provjerite zapis.'
      return
    }
    const post = await publishPost(associationId.value, description.value, attachments.value.map(image => image.file))
    emit('published', post)
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Objava nije uspjela. Provjerite vezu.'
  } finally { busy.value = false }
}
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" class="post-dialog share-dialog" aria-labelledby="share-title" @cancel.prevent="!busy && emit('cancel')">
      <div class="post-composer">
        <header>
          <span>DIJELJENJE ULOVA · {{ reviewing ? '2' : '1' }} / 2</span>
          <button type="button" class="close" :disabled="busy" aria-label="Zatvori" @click="emit('cancel')">×</button>
          <h2 id="share-title" ref="heading" tabindex="-1">{{ reviewing ? 'Pregled objave' : 'Podijeli ulov' }}</h2>
        </header>
        <div v-show="!reviewing" class="settings">
          <p class="facts">{{ base }}</p>
          <div class="post-field">
            <label for="catch-association">Ribolovačko udruženje</label>
            <AssociationPicker v-model="associationId" :associations="associations" :disabled="loading || busy" input-id="catch-association"
              @picked="associationName = $event.name" />
            <small v-if="loading" role="status">Učitavanje udruženja…</small>
            <button v-else-if="!associations.length" type="button" class="text-button" @click="loadOptions">Ponovo učitaj udruženja</button>
          </div>
          <fieldset :disabled="busy">
            <legend>Lokacija u objavi</legend>
            <label><input v-model="visibility" type="radio" name="catch-location" value="hidden"> Bez lokacije</label>
            <label><input v-model="visibility" type="radio" name="catch-location" value="spot"> Samo opis mjesta</label>
            <label v-if="entry.latitude != null && entry.longitude != null">
              <input v-model="visibility" type="radio" name="catch-location" value="gps"> Opis mjesta i GPS koordinate
            </label>
            <small v-if="visibility !== 'hidden'" class="location">{{ entry.spot }}<template v-if="visibility === 'gps'"> · {{ entry.latitude }}, {{ entry.longitude }}</template></small>
          </fieldset>
          <div class="media">
            <strong>{{ photos.length ? 'Odaberite fotografije' : 'Kartica ulova' }}</strong>
            <div v-if="photos.length" class="choices">
              <template v-for="(photo, i) in photos" :key="photo.id">
                <label v-if="photo.image" :class="{ chosen: photo.selected }">
                  <img :src="photo.image.url" alt="">
                  <input v-model="photo.selected" type="checkbox" :disabled="busy" :aria-label="'Fotografija ' + (i + 1)">
                </label>
                <button v-else-if="photo.failed" class="text-button" type="button" @click="loadPhoto(i)">Ponovo učitaj sliku {{ i + 1 }}</button>
                <small v-else>Učitavanje…</small>
              </template>
            </div>
            <small>{{ selected.length ? 'Provjerite može li se mjesto prepoznati na odabranim fotografijama.' : 'Bez odabranih fotografija objavit će se ilustrirana kartica ulova.' }}</small>
          </div>
          <label>Poruka (opcionalno)
            <textarea v-model="caption" :disabled="busy" :maxlength="Math.min(1500, POST_LIMITS.description - base.length - 250)"
              rows="2" placeholder="Napišite nešto o ulovu…"></textarea>
          </label>
          <small>Vaša bilješka iz dnevnika ostaje privatna.</small>
        </div>
        <div v-if="reviewing" class="review">
          <p>Objavu će vidjeti prijavljeni korisnici na početnoj stranici, vašem profilu i stranici udruženja <strong>{{ associationName }}</strong>.</p>
          <div class="sample">
            <p class="post-description">{{ description }}</p>
            <img v-for="(image, i) in attachments" :key="image.url" :src="image.url" :alt="selected.length ? 'Fotografija ulova ' + (i + 1) : 'Kartica ulova'">
          </div>
          <p class="privacy" :class="{ warning: visibility !== 'hidden' }">{{ visibility === 'gps'
            ? 'U objavi su tačne GPS koordinate i opis mjesta.' : visibility === 'spot'
            ? 'U objavi je opis mjesta iz dnevnika, bez GPS koordinata.' : 'Lokacija iz dnevnika je skrivena.' }}</p>
          <small>Objava je zasebna kopija. Izmjena ili brisanje ulova u dnevniku neće promijeniti objavu.</small>
        </div>
        <div v-if="error" class="admin-notice error" role="alert">{{ error }}
          <button v-if="stale" class="text-button" type="button" @click="emit('refresh')">Osvježi dnevnik</button>
        </div>
        <div class="editor-actions">
          <button v-if="!reviewing" class="primary compact" type="button" :disabled="busy || !associationId" @click="preview">Pregledaj objavu</button>
          <button v-else class="primary compact" type="button" :disabled="busy || stale" @click="publish">{{ busy ? 'Objavljivanje…' : 'Objavi ulov' }}</button>
          <button v-if="reviewing && !stale" class="text-button" type="button" :disabled="busy" @click="changeStep(false)">Nazad</button>
          <button type="button" class="text-button" :disabled="busy" @click="emit('cancel')">Odustani</button>
        </div>
      </div>
    </dialog>
  </Teleport>
</template>

<style scoped>
.share-dialog{color:#18372f;max-height:calc(100dvh - 32px);border-radius:18px;overscroll-behavior:contain}
.share-dialog .post-composer{padding:22px 24px;min-width:0;grid-template-columns:minmax(0,1fr);gap:16px}
.settings,.review{display:grid;grid-template-columns:minmax(0,1fr);gap:15px;font-size:14px;line-height:1.5}
header{display:grid;grid-template-columns:1fr auto;align-items:center}
header span{color:#4e695d;letter-spacing:1.2px;font-size:11px;font-weight:700}
h2{margin:0;font:700 29px Georgia,serif;letter-spacing:-.5px}
.close{border:0;background:#e8eee8;color:#174b3c;border-radius:50%;width:36px;height:36px;font-size:24px;grid-area:1 / 2 / 3 / 3}
button:disabled{opacity:.5;cursor:not-allowed}
p{margin:0;overflow-wrap:anywhere}
.facts,.privacy{background:#e4efe7;color:#1b533e;padding:10px 12px;border-radius:10px;font-weight:600}
.warning,.location{background:#fff0dc;color:#784621}
fieldset{min-width:0;margin:0;padding:0;border:0}
legend{font-weight:700;padding:0;margin-bottom:3px}
fieldset label{display:flex;align-items:center;min-height:35px;gap:9px;cursor:pointer;font-weight:450}
input[type=radio],input[type=checkbox]{width:19px;height:19px;margin:0;accent-color:#19563e;cursor:pointer}
.location{padding:8px;overflow-wrap:anywhere;border-radius:6px}
.choices{display:flex;gap:10px;flex-wrap:wrap;margin:7px 0}
.choices label{position:relative;cursor:pointer;flex:0 1 30%;max-width:130px}
.choices img{width:100%;aspect-ratio:1.28;object-fit:cover;border-radius:9px;border:2px solid #cadad0}
.chosen img{border-color:#196246;outline:2px solid #196246}
.choices input{position:absolute;bottom:6px;left:6px;box-shadow:0 0 0 2px white;border-radius:2px}
.share-dialog small{line-height:1.5;color:#4a6559}
.share-dialog .location{color:#784621}
.settings label+small{margin-top:-10px}
textarea{resize:vertical;font-weight:400}
.sample{display:grid;gap:10px;background:white;border:1px solid #cdd9d1;padding:14px;border-radius:14px}
.sample img{display:block;width:100%;max-height:330px;object-fit:contain;border-radius:9px;background:#f1f4ed}
.post-description{font-size:15px}
.editor-actions{flex-wrap:wrap;align-items:center}
.editor-actions button{min-height:42px}
@media(max-width:520px){
  .share-dialog{width:calc(100vw - 20px)}
  .share-dialog .post-composer{padding:16px;gap:12px}
  .settings,.review{gap:12px}
  .sample{padding:10px}
  .editor-actions{justify-content:space-between;gap:5px}
  .editor-actions button{font-size:13px}
  .editor-actions .compact{padding-inline:11px}
  h2{font-size:24px}
}
</style>
