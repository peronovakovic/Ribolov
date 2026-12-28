<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref } from 'vue'
import { eventPeriod, kinds, loadCalendar } from '../shared/api/calendar'
import type { Entry, FishingMonth } from '../shared/api/calendar'
import { calendarDate } from '../shared/api/people'
import { downloadReminder, reminders } from '../shared/calendarReminder'

const dialog = ref<HTMLDialogElement>()
const data = ref<FishingMonth>()
const area = ref('')
const kind = ref('')
const selected = ref('')
const error = ref('')
const busy = ref(false)
const setting = ref('')
const alarm = ref(0)
const now = ref(Date.now())
const saved = ref('')
const heading = ref<HTMLElement>()
const months = ['Januar', 'Februar', 'Mart', 'April', 'Maj', 'Juni', 'Juli', 'August', 'Septembar', 'Oktobar', 'Novembar', 'Decembar']
const week = ['Po', 'Ut', 'Sr', 'Če', 'Pe', 'Su', 'Ne']
let request: AbortController | undefined
let target = ''

const month = computed(() => data.value?.month ?? '')
const current = computed(() => data.value?.today.slice(0, 7) ?? '')
const monthLabel = computed(() => months[Number(month.value.slice(5)) - 1] + ' ' + month.value.slice(0, 4) + '.')
const areas = computed(() => [...new Map(data.value?.items.map(item => [item.areaId, item.area])).entries()]
  .sort((a, b) => a[1].localeCompare(b[1], 'bs')))
const filtered = computed(() => (data.value?.items ?? []).filter(e =>
  (!area.value || area.value === e.areaId) && (!kind.value || kind.value === e.kind)))
function covers(e: Entry, date: string) { return e.firstDay <= date && (!e.lastDay || e.lastDay >= date) }
const result = computed(() => filtered.value.filter(e => !selected.value || covers(e, selected.value)))
const days = computed(() => {
  const start = new Date(month.value + '-01T00:00:00Z')
  const offset = (start.getUTCDay() + 6) % 7
  const count = new Date(Date.UTC(start.getUTCFullYear(), start.getUTCMonth() + 1, 0)).getUTCDate()
  return Array.from({ length: count }, (_, i) => {
    const date = month.value + '-' + String(i + 1).padStart(2, '0')
    const past = date < data.value!.today
    const hits = past ? [] : filtered.value.filter(e => covers(e, date))
    return { date, past, number: i + 1, column: i === 0 ? offset + 1 : undefined, count: hits.length,
      types: [...new Set(hits.map(e => e.kind))] }
  })
})

function clearSelection() {
  selected.value = ''
  setting.value = ''
  saved.value = ''
}
async function read(requested = '') {
  request?.abort()
  const signal = (request = new AbortController()).signal
  busy.value = true
  error.value = ''
  target = requested
  data.value = undefined
  clearSelection()
  dialog.value?.scrollTo(0, 0)
  try {
    const result = await loadCalendar(requested, signal)
    if (signal.aborted) return
    data.value = result
    if (!areas.value.some(([id]) => id === area.value)) area.value = ''
    now.value = Date.now()
  } catch (cause) {
    if (!signal.aborted) error.value = cause instanceof Error ? cause.message : 'Kalendar nije dostupan.'
  } finally { if (!signal.aborted) busy.value = false }
}
function turn(step: number) {
  const first = new Date(month.value + '-01T00:00:00Z')
  first.setUTCMonth(first.getUTCMonth() + step)
  void read(first.toISOString().slice(0, 7))
}
function open() {
  area.value = ''
  kind.value = ''
  dialog.value?.showModal()
  void read()
}
function close() {
  request?.abort()
  data.value = undefined
}
async function pick(date: string) {
  selected.value = selected.value === date ? '' : date
  setting.value = ''
  await nextTick()
  if (selected.value && window.matchMedia('(max-width: 760px)').matches) heading.value?.focus()
}
function choose(entry: Entry) {
  now.value = Date.now()
  setting.value = setting.value === entry.id ? '' : entry.id
  alarm.value = reminders(entry, now.value)[0]?.at ?? 0
  saved.value = ''
}
function download(entry: Entry) {
  now.value = Date.now()
  if (alarm.value <= now.value) { alarm.value = reminders(entry, now.value)[0]?.at ?? 0; return }
  downloadReminder(entry, alarm.value)
  saved.value = entry.id
  setting.value = ''
}
function overlap(e: Entry) {
  return e.kind !== 'BAN' && data.value?.items.some(b => b.areaId === e.areaId && b.kind === 'BAN'
    && (!b.lastDay || b.lastDay >= e.firstDay) && (!e.lastDay || b.firstDay <= e.lastDay))
}
onBeforeUnmount(close)
</script>

<template>
  <button type="button" class="launch" aria-haspopup="dialog" @click="open">
    <svg viewBox="0 0 24 24" width="23" height="23" stroke="currentColor" fill="none" stroke-width="1.8" aria-hidden="true">
      <rect x="3" y="5" width="18" height="16" rx="3"/><path d="M3 10h18M8 2v6m8-6v6M7 14h3m3 0h3m-9 3h3"/>
    </svg>
    Ribolovački kalendar
  </button>
  <Teleport to="body">
    <dialog ref="dialog" class="fishing-calendar" aria-labelledby="fishing-title" @close="close">
      <header>
        <div><small>NA VODI</small><h2 id="fishing-title">Ribolovački kalendar</h2></div>
        <button aria-label="Zatvori kalendar" @click="dialog?.close()">×</button>
      </header>
      <p v-if="busy" class="status" role="status">Učitavanje kalendara…</p>
      <p v-else-if="error" class="status" role="alert">{{ error }}
        <button class="text-button" @click="read(target)">Pokušaj ponovo</button>
      </p>
      <div v-else-if="data" class="layout">
        <section class="month" aria-label="Izbor datuma">
          <div class="turn">
            <button aria-label="Prethodni mjesec" :disabled="month === current" @click="turn(-1)">‹</button>
            <h3 aria-live="polite">{{ monthLabel }}</h3>
            <button aria-label="Sljedeći mjesec" :disabled="month === '9998-12'" @click="turn(1)">›</button>
          </div>
          <div class="grid">
            <b v-for="w in week" :key="w">{{ w }}</b>
            <button v-for="d in days" :key="d.date" :style="{ gridColumn: d.column }"
              :aria-label="calendarDate(d.date) + ' Broj događaja ' + d.count" :disabled="d.past"
              :aria-pressed="d.date === selected" :aria-current="d.date === data.today ? 'date' : undefined" @click="pick(d.date)">
              {{ d.number }}
              <span><i v-for="t in d.types" :key="t" :class="t"></i></span>
            </button>
          </div>
          <div class="legend">
            <span v-for="(label, id) in kinds" :key="id"><i :class="id"></i>{{ label }}</span>
          </div>
          <button class="text-button" @click="read()">Danas · {{ calendarDate(data.today) }}</button>
          <p class="info">Prikaz od danas po vremenu u Sarajevu. Prije ribolova provjerite važeće zabrane i uslove dozvole.</p>
        </section>
        <section class="agenda" aria-labelledby="agenda-title">
          <div class="filters">
            <label>Područje<select v-model="area" @change="clearSelection">
              <option value="">Sva područja</option><option v-for="[id, name] in areas" :key="id" :value="id">{{ name }}</option>
            </select></label>
            <label>Vrsta događaja<select v-model="kind" @change="clearSelection">
              <option value="">Svi događaji</option><option v-for="(label, id) in kinds" :key="id" :value="id">{{ label }}</option>
            </select></label>
          </div>
          <div class="row">
            <h3 ref="heading" id="agenda-title" tabindex="-1">{{ selected ? calendarDate(selected) : 'Događaji' }} · {{ result.length }}</h3>
            <button v-if="selected" class="text-button" @click="clearSelection">Cijeli mjesec</button>
          </div>
          <p v-if="!result.length" class="empty">Nema objavljenih događaja za ovaj izbor.</p>
          <article v-for="event in result" :key="event.id" :class="event.kind">
            <span class="category">{{ kinds[event.kind] }}</span>
            <h4>{{ event.title }}</h4>
            <strong>{{ eventPeriod(event) }}</strong>
            <p>{{ event.area }} · {{ event.association }}</p>
            <p v-if="event.details" class="description">{{ event.details }}</p>
            <p v-if="overlap(event)" class="warning">Za ovo područje i period objavljena je i potpuna zabrana ribolova.</p>
            <button v-if="reminders(event, now).length" class="text-button" :aria-expanded="setting === event.id" @click="choose(event)">
              {{ setting === event.id ? 'Odustani' : 'Dodaj podsjetnik' }}
            </button>
            <div v-if="setting === event.id && reminders(event, now).length" class="reminder">
              <label>Podsjeti me<select v-model="alarm">
                <option v-for="option in reminders(event, now)" :key="option.at" :value="option.at">{{ option.label }}</option>
              </select></label>
              <p>Otvorite datoteku u svom kalendaru i provjerite alarm. Kasnije promjene se ne prenose automatski.</p>
              <button class="primary compact" @click="download(event)">Preuzmi podsjetnik (.ics)</button>
            </div>
            <p v-if="saved === event.id" role="status">Otvorite preuzetu datoteku i sačuvajte događaj u kalendaru.</p>
          </article>
        </section>
      </div>
    </dialog>
  </Teleport>
</template>

<style scoped>
.launch,.turn,.row,header,.legend,.legend span,.grid span{display:flex;align-items:center;gap:8px}
.launch{justify-content:center;background:#e6eee4;color:#174b3c;border:1px solid #cbdccc;border-radius:12px;font-size:15px;font-weight:700;min-height:50px;padding:10px}
.launch:hover{background:#d6e6d7}
.launch svg{flex:none;color:#96611d}
.fishing-calendar{width:min(960px,96vw);max-height:90dvh;padding:0;border:0;border-radius:20px;color:#163d33;background:#fffefa;overscroll-behavior:contain}
.fishing-calendar::backdrop{background:#0c2e2499}
header,.turn,.row{justify-content:space-between}
header{position:sticky;top:0;z-index:2;padding:20px 26px;color:white;background:#153f35}
header small{color:#ffdba2;letter-spacing:2px;font-size:11px;font-weight:700}
h2,h3,h4{font:700 31px Georgia,serif;margin:3px 0 0}
header button,.turn button{flex:none;border:0;width:40px;height:40px;border-radius:50%;font-size:24px;background:#2c594e;color:white}
.layout{display:grid;grid-template-columns:minmax(320px,42%) minmax(0,1fr);gap:28px;padding:24px 26px;align-items:start}
.month{position:sticky;top:128px}
h3{font-size:22px;margin:0;scroll-margin-top:108px}
.turn button{background:#e9f0e9;color:#154837}
button:disabled{opacity:.36;cursor:default}
.grid{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:3px;margin:18px 0}
.grid b{text-align:center;font-size:12px;color:#65766c;padding-bottom:6px}
.grid button{display:grid;align-content:center;gap:4px;background:transparent;color:#193a31;border:1px solid transparent;border-radius:10px;min-height:45px;font-weight:650;font-size:15px;padding:3px 0}
.grid button[aria-current=date]{border-color:#46725d}
.grid button:enabled:hover{background:#e8f1ea}
.grid button[aria-pressed=true],.grid button[aria-pressed=true]:hover{color:white;background:#164f3d}
.grid span{height:6px;justify-content:center;gap:2px}
.legend{flex-wrap:wrap;border-top:1px solid #dfe7de;padding:15px 0;font-size:13px;gap:10px 16px}
.CLOSED_SEASON{--ink:#a45417;--wash:#fff0df}
.BAN{--ink:#ab3936;--wash:#fbe7e3}
.COMPETITION{--ink:#335ca0;--wash:#e9effb}
.SEASON_OPENING{--ink:#216949;--wash:#e5f2e8}
i{height:6px;width:6px;border-radius:50%;background:var(--ink)}
.grid button[aria-pressed=true] i{box-shadow:0 0 0 1px white}
.legend i{height:9px;width:9px}
.status{min-height:150px;padding:20px}
.info,.empty,.reminder p{color:#51665c;font-size:13px;line-height:1.55}
.filters{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}
label{display:grid;gap:6px;font-size:13px;font-weight:600}
select{width:100%;min-width:0;background:white;color:#18372f;border:1px solid #adbfad;border-radius:10px;padding:0 7px;font:inherit;font-weight:450;height:44px}
.row{margin:22px 0 12px;flex-wrap:wrap}
article,.empty{border:1px solid #dfe6de;border-radius:14px;background:white;padding:16px;margin:10px 0;overflow-wrap:anywhere;font-size:14px;line-height:1.45}
article:last-child{margin-bottom:0}
.category{display:inline-block;color:var(--ink);background:var(--wash);padding:4px 9px;font-weight:700;font-size:12px;border-radius:18px}
h4{font-size:21px;margin:9px 0 6px}
article p{margin:5px 0 0;color:#52675b}
.description{white-space:pre-line}
.warning{color:#953124}
.text-button{color:#18513c;padding:6px 0;font-size:14px;font-weight:650}
article .text-button{margin-top:5px;min-height:36px}
.reminder{background:#eff5ef;padding:14px;border-radius:12px}
.reminder p{margin:10px 0}
@media(max-height:670px){.month{position:static}}
@media(max-width:760px){
  .layout{display:block;padding:15px}
  .month{position:static;border-bottom:1px solid #dfe7de;margin-bottom:16px}
  header{padding:14px 16px}
  h2{font-size:23px}
  h3{font-size:20px}
  .fishing-calendar{max-height:94dvh;border-radius:15px}
  .grid{gap:1px;margin:12px 0}
  .grid button{min-height:38px;font-size:14px}
  .legend{gap:9px;font-size:12px;padding:10px 0}
  .info{margin:5px 0 12px}
  article{padding:12px}
}
@media(max-width:500px){.launch{font-size:14px;text-align:left;padding:7px 10px}}
</style>
