<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { loadJournal, deleteCatch } from '../shared/api/journal'
import type { Journal, CatchItem, Participation } from '../shared/api/journal'
import { calendarDate } from '../shared/api/people'
import CatchForm from './CatchForm.vue'
import CatchPhoto from './CatchPhoto.vue'
import CatchRanking from './CatchRanking.vue'
import RankingChoice from './RankingChoice.vue'
import CatchShareDialog from './CatchShareDialog.vue'
import type { Post } from '../shared/api/posts'

const props = defineProps<{ context: string }>()
const emit = defineEmits<{ published: [post: Post] }>()
const sharing = ref<CatchItem>()
const participating = ref<CatchItem>()
const data = ref<Journal>()
const year = ref('')
const pending = ref(true)
const deleting = ref(false)
const editing = ref(false)
const current = ref<CatchItem>()
const removing = ref<CatchItem>()
const detail = ref<CatchItem>()
const index = ref(0)
const dialog = ref<HTMLDialogElement>()
const heading = ref<HTMLElement>()
const error = ref('')
const message = ref('')
const stats = computed(() => data.value?.stats)
const format = new Intl.NumberFormat('sr-Latn-BA', { maximumFractionDigits: 3 })
const unit = (value: number | null, suffix: string) => value == null ? '—' : format.format(value) + ' ' + suffix
let request: AbortController | undefined
let requestedPage = 0

async function refresh(page = 0, notice = '') {
  request?.abort()
  const signal = (request = new AbortController()).signal
  requestedPage = page
  pending.value = true
  message.value = notice
  error.value = ''
  removing.value = undefined
  data.value = undefined
  try {
    const result = await loadJournal(props.context, year.value, page, signal)
    if (signal.aborted) return
    if (result.items.length === 0 && (page || year.value)) {
      if (!result.stats.count) year.value = ''
      return void refresh(0, notice)
    }
    data.value = result
  } catch (err) {
    if (!signal.aborted) error.value = err instanceof Error ? err.message : 'Dnevnik nije dostupan.'
  } finally { if (!signal.aborted) pending.value = false }
}

function edit(entry?: CatchItem) {
  message.value = ''
  error.value = ''
  removing.value = undefined
  current.value = entry
  editing.value = true
}
function start() {
  editing.value = false
  current.value = undefined
  window.scrollTo({ top: 0 })
  heading.value?.focus({ preventScroll: true })
}
function confirmed(change: Participation) {
  const entry = participating.value
  if (!entry) return
  entry.ranked = change.ranked
  entry.version = change.version
  participating.value = undefined
  message.value = change.ranked ? 'Ulov je prijavljen na rang-listu.' : 'Ulov je povučen s rang-liste i ostaje u dnevniku.'
}
function saved(item: CatchItem) {
  if (year.value) year.value = String(Number(item.caughtOn.slice(0, 4)))
  const wasRanked = current.value?.ranked
  start()
  void refresh(0, wasRanked ? 'Ulov je sačuvan i povučen s rang-liste.' : 'Ulov je sačuvan.')
}
async function remove(item: CatchItem) {
  if (deleting.value) return
  deleting.value = true
  error.value = ''
  message.value = ''
  try {
    await deleteCatch(props.context, item)
    start()
    await refresh(data.value?.page, 'Ulov je obrisan.')
  } catch (err) {
    error.value = err instanceof Error ? err.message : 'Brisanje nije uspjelo.'
    start()
  } finally { deleting.value = false }
}
async function show(entry: CatchItem) {
  detail.value = entry
  index.value = 0
  await nextTick()
  dialog.value?.showModal()
}
onMounted(() => void refresh())
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="journal" aria-labelledby="journal-title">
    <header class="journal-heading">
      <div>
        <p class="private">
          <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
            <rect x="5" y="10" width="14" height="11" rx="2"/><path d="M8 10V7a4 4 0 0 1 8 0v3M12 14v3"/>
          </svg>
          Privatni dnevnik
        </p>
        <h2 ref="heading" id="journal-title" tabindex="-1">Dnevnik ulova</h2>
      </div>
      <button v-if="data && !editing" type="button" class="primary compact" :disabled="deleting" @click="edit()">
        <span aria-hidden="true">＋</span> Novi ulov
      </button>
    </header>
    <CatchRanking v-if="!editing" />
    <p v-if="message" role="status" class="admin-notice">{{ message }}</p>
    <p v-if="error" role="alert" class="admin-notice error">{{ error }}
      <button class="text-button" @click="refresh(requestedPage)">Osvježi dnevnik</button>
    </p>
    <p v-if="pending" role="status">Učitavanje dnevnika…</p>
    <CatchForm v-else-if="editing && data" :context="context" :today="data.today" :entry="current" @saved="saved" @cancel="start" />
    <template v-else-if="data && stats">
      <div v-if="!stats.count" class="empty">
        <svg viewBox="0 0 180 105" width="145" fill="none" aria-hidden="true">
          <circle cx="106" cy="44" r="37" fill="#f2c48b"/>
          <path d="M12 72q14-7 28 0t28 0 28 0 28 0 28 0m-120 14q13-6 26 0t26 0 26 0 26 0" stroke="#86ab99" stroke-width="3" stroke-linecap="round"/>
          <g transform="rotate(-14 85 51)">
            <path d="M52 52Q83 18 133 50Q91 84 52 55L30 66Q38 54 30 40Z" fill="#186150"/>
            <path d="M55 54Q103 45 130 51Q90 80 55 54" fill="#73af91"/>
            <path d="M106 40Q98 54 110 63" stroke="#dfede0" stroke-width="2"/>
            <circle cx="115" cy="47" r="2.6" fill="#fff"/>
            <path d="M71 39L72 26L97 36M85 56L72 64L71 56" fill="#174b3c"/>
          </g>
        </svg>
        <h3>Zabilježite prvi ulov</h3>
        <p>Unesite vrstu ribe, datum i mjesto. Uz ulov možete dodati mjere, bilješku i fotografije. Ovdje ćete pratiti i svoje rekorde.</p>
      </div>
      <template v-else>
        <section class="statistics" aria-label="Lična statistika">
          <div class="line">
            <h3>Lična statistika</h3>
            <select v-model="year" aria-label="Godina ulova" :disabled="deleting" @change="refresh()">
              <option value="">Sve godine</option>
              <option v-for="y in data.years" :key="y" :value="String(y)">{{ y }}.</option>
            </select>
          </div>
          <dl>
            <div><dt>Ulovi</dt><dd>{{ stats.count }}</dd></div>
            <div><dt>Vrste riba</dt><dd>{{ stats.speciesCount }}</dd></div>
            <div><dt>Vraćeno u vodu</dt><dd>{{ stats.released }}</dd></div>
            <div><dt>Ukupna težina</dt><dd>{{ unit(stats.totalKg, 'kg') }}</dd></div>
            <div><dt>Najteži ulov</dt><dd>{{ unit(stats.heaviestKg, 'kg') }}</dd></div>
            <div><dt>Najduži ulov</dt><dd>{{ unit(stats.longestCm, 'cm') }}</dd></div>
          </dl>
          <small>U zbir i rekorde ulaze samo upisane mjere.</small>
        </section>
        <h3 class="subtitle">Moji ulovi</h3>
        <div class="records">
          <article v-for="entry in data.items" :key="entry.id" :aria-label="entry.species + ', ' + calendarDate(entry.caughtOn)">
            <button v-if="entry.photos.length" class="cover" :aria-label="'Otvori fotografije za ' + entry.species" @click="show(entry)">
              <CatchPhoto :context="context" :entry="entry.id" :photo="entry.photos[0]" :alt="entry.species" />
              <span v-if="entry.photos.length > 1" class="more">1 / {{ entry.photos.length }}</span>
            </button>
            <div class="record">
              <div class="line">
                <time :datetime="entry.caughtOn">{{ calendarDate(entry.caughtOn) }}</time>
                <span :class="['status', { released: entry.released }]">{{ entry.released ? 'Vraćena u vodu' : 'Zadržana' }}</span>
              </div>
              <h4>{{ entry.species }}</h4>
              <p class="spot"><svg viewBox="0 0 24 24" width="16" height="16" stroke="currentColor" stroke-width="2" fill="none" aria-hidden="true">
                <path d="M20 10c0 5-8 12-8 12S4 15 4 10a8 8 0 0 1 16 0z"/><circle cx="12" cy="10" r="3"/>
              </svg>{{ entry.spot }}</p>
              <small v-if="entry.latitude != null">{{ entry.latitude }}, {{ entry.longitude }}</small>
              <p v-if="entry.weightKg || entry.lengthCm" class="measures">
                <span v-if="entry.weightKg">{{ unit(entry.weightKg, 'kg') }}</span>
                <span v-if="entry.lengthCm">{{ unit(entry.lengthCm, 'cm') }}</span>
              </p>
              <p v-if="entry.note" class="note">{{ entry.note }}</p>
              <div v-if="entry.weightKg || entry.lengthCm" class="participation">
                <span v-if="entry.ranked">Na rang-listi</span>
                <button class="text-button" :disabled="deleting" @click="participating = entry">
                  {{ entry.ranked ? 'Povuci s rang-liste' : 'Prijavi na rang-listu' }}
                </button>
              </div>
              <small v-else>Za rang-listu dodajte težinu ili dužinu.</small>
              <div v-if="removing?.id === entry.id" class="confirm" role="group" aria-label="Potvrda brisanja">
                <p>Trajno obrisati ovaj ulov i sve njegove fotografije?</p>
                <button class="primary compact danger" :disabled="deleting" @click="remove(entry)">Potvrdi brisanje</button>
                <button class="text-button" :disabled="deleting" @click="removing = undefined">Odustani</button>
              </div>
              <div v-else class="actions">
                <button class="share-link" :disabled="deleting" @click="sharing = entry">
                  <svg aria-hidden="true" viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="2">
                    <circle cx="5" cy="12" r="3"/><circle cx="18" cy="5" r="3"/><circle cx="18" cy="19" r="3"/>
                    <path d="M8 11l7-4M8 13l7 4"/>
                  </svg>Podijeli ulov
                </button>
                <button class="text-button" :disabled="deleting" @click="edit(entry)">Uredi</button>
                <button class="text-button error-text" :disabled="deleting" @click="removing = entry">Obriši</button>
              </div>
            </div>
          </article>
        </div>
        <nav v-if="data.page || data.hasNext" class="pagination" aria-label="Stranice dnevnika">
          <button class="text-button" :disabled="!data.page || deleting" @click="start(); refresh(data.page - 1)">Prethodna</button>
          <span>{{ data.page + 1 }}</span>
          <button class="text-button" :disabled="!data.hasNext || deleting" @click="start(); refresh(data.page + 1)">Sljedeća</button>
        </nav>
      </template>
    </template>
    <RankingChoice v-if="participating && data" :entry="participating" :context="context" :name="data.participantName"
      @cancel="participating = undefined" @changed="confirmed" @refresh="participating = undefined; refresh(data.page)" />
    <CatchShareDialog v-if="sharing && data" :entry="sharing" :context="context" :year="year" :page="data.page"
      @cancel="sharing = undefined" @refresh="sharing = undefined; refresh(data.page)" @published="emit('published', $event)" />
    <dialog ref="dialog" aria-label="Fotografije ulova" @close="detail = undefined">
      <template v-if="detail">
        <div class="line"><strong>{{ detail.species }}</strong>
          <button class="secondary compact" @click="dialog?.close()">Zatvori</button>
        </div>
        <CatchPhoto :context="context" :entry="detail.id" :photo="detail.photos[index]" :alt="detail.species + ', ' + (index + 1)" />
        <div v-if="detail.photos.length > 1" class="line">
          <button class="text-button" :disabled="!index" @click="index--">Prethodna</button>
          <span>{{ index + 1 }} / {{ detail.photos.length }}</span>
          <button class="text-button" :disabled="index === detail.photos.length - 1" @click="index++">Sljedeća</button>
        </div>
      </template>
    </dialog>
  </section>
</template>

<style scoped>
.journal{margin:0 auto;max-width:950px;overflow-wrap:anywhere}
.journal-heading,.line{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.journal-heading{margin-bottom:23px}
.private{display:flex;align-items:center;gap:6px;margin:0 0 7px;color:#456554;font-size:13px}
.journal-heading h2{font:700 clamp(27px,4vw,40px)/1.1 Georgia,serif;color:#143e33;letter-spacing:-1px}
.journal-heading button{border-radius:24px;min-height:44px}
.empty{background:#e4eee5;border:1px solid #cfdfd4;border-radius:20px;padding:38px 22px;text-align:center}
.empty p{max-width:430px;margin:10px auto;color:#415e50;line-height:1.55}
.empty h3{font:700 25px Georgia,serif;margin:6px 0}
.statistics{background:#143f35;color:#fff;border-radius:18px;padding:22px 26px}
.statistics select{background:#235448;color:white;border:1px solid #83a197;border-radius:10px;width:auto;font-size:14px;padding:9px}
.line h3{margin:0;font-size:18px}
.statistics dl{display:grid;grid-template-columns:repeat(6,minmax(0,1fr));gap:18px 10px;margin:22px 0 14px}
.statistics dt{font-size:13px;color:#d4e6da}
.statistics dd{margin:5px 0 0;font-weight:650;letter-spacing:-.5px;font-size:clamp(18px,2vw,23px);color:#ffdcab}
.statistics small{color:#d4e6da}
.subtitle{margin:28px 0 15px;font:700 25px Georgia,serif}
.records{display:grid;gap:18px;grid-template-columns:repeat(2,minmax(0,1fr));align-items:start}
article{background:#fff;border:1px solid #d4e0d9;border-radius:16px;overflow:hidden}
.record{padding:18px 22px 8px}
.cover{position:relative;padding:0;border:0;width:100%;display:grid;place-items:center;min-height:90px;background:#dfeae4;color:#174b3c}
.cover:focus-visible{outline-offset:-4px}
.cover :deep(img){width:100%;height:220px;object-fit:cover}
.more{position:absolute;bottom:12px;right:12px;background:#12372cda;color:#fff;padding:4px 10px;border-radius:15px;font-size:13px}
time{font-size:14px;color:#546b61}
.status{padding:5px 10px;background:#faf0dd;color:#835320;border-radius:20px;font-size:12px;font-weight:650}
.status.released{background:#e0f0e5;color:#156148}
h4{font:700 26px Georgia,serif;margin:10px 0 5px}
.spot,.measures,.actions{display:flex;align-items:center;gap:8px}
.spot{font-size:15px;color:#496457;margin:0}
.spot svg{flex:none}
.measures{font-weight:650;flex-wrap:wrap;gap:18px;margin:14px 0 0}
.note{white-space:pre-wrap;font-size:14px;line-height:1.5;margin:12px 0 0}
.participation{display:flex;align-items:center;justify-content:space-between;gap:6px;flex-wrap:wrap;margin:10px 0 -10px}
.participation span{color:#85521e;background:#fff0d3;border-radius:20px;padding:4px 9px;font-size:13px;font-weight:650}
.participation button{min-height:38px;padding-inline:0;font-weight:600}
.journal :deep(.ranking-launch){margin-bottom:16px}
.actions,.confirm{border-top:1px solid #e3e9e5;margin-top:16px;font-size:14px}
.actions{justify-content:space-between;flex-wrap:wrap}
.share-link{display:flex;align-items:center;gap:6px;border:0;background:none;color:#15573f;font-size:14px;padding:6px 0;margin-right:auto}
.share-link:hover{text-decoration:underline;text-underline-offset:3px}
.actions button{min-height:42px;font-weight:600}
.confirm{padding-bottom:12px}
.danger{background:#923d25;border-color:#923d25;margin-right:10px}
dialog{background:white;border:0;border-radius:14px;color:#143f35;width:min(880px,94vw);padding:16px}
dialog::backdrop{background:#071b15c9}
dialog :deep(img){display:block;width:100%;max-height:68vh;object-fit:contain;margin:12px 0}
@media(max-width:920px){.statistics dl{grid-template-columns:repeat(3,minmax(0,1fr))}}
@media(max-width:710px){
  .records{grid-template-columns:minmax(0,1fr)}
  .journal-heading{gap:8px}
  .journal-heading button{padding:9px 12px}
  .statistics,.record{padding:16px}
  .record{padding-bottom:6px}
  .statistics dt,.statistics small{font-size:12px}
  .line h3{font-size:16px}
  .statistics dl{margin:18px 0 12px}
  .statistics dd{font-size:17px}
  .journal{margin-top:-20px}
}
@media(max-width:420px){.statistics dl{grid-template-columns:repeat(2,minmax(0,1fr))}}
</style>
