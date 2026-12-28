<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref } from 'vue'
import { loadRanking, rankingMonth } from '../shared/api/journal'
import type { Metric, Ranking } from '../shared/api/journal'

const dialog = ref<HTMLDialogElement>()
const choices = ref<string[]>([])
const months = ref<string[]>([])
const metric = ref<Metric>('WEIGHT')
const species = ref('')
const month = ref('')
const board = ref<Ranking>()
const error = ref('')
const pending = ref(false)
const number = new Intl.NumberFormat('sr-Latn-BA', { maximumFractionDigits: 3 })
let controller: AbortController | undefined
let requestedPage = 0

async function read(page = 0) {
  controller?.abort()
  const signal = (controller = new AbortController()).signal
  error.value = ''
  pending.value = true
  requestedPage = page
  board.value = undefined
  dialog.value?.scrollTo({ top: 0 })
  try {
    const result = await loadRanking(metric.value, species.value, month.value, page, signal)
    if (signal.aborted) return
    choices.value = result.species
    months.value = result.months
    board.value = result
  } catch (cause) {
    if (!signal.aborted) error.value = cause instanceof Error ? cause.message : 'Rang-lista nije dostupna.'
  } finally { if (!signal.aborted) pending.value = false }
}
function clearFilters() {
  species.value = ''
  month.value = ''
  void read()
}
function open() {
  clearFilters()
  dialog.value?.showModal()
}
function close() {
  controller?.abort()
  board.value = undefined
  choices.value = []
  months.value = []
  error.value = ''
}
function choose(next: Metric) {
  if (metric.value === next) return
  metric.value = next
  void read()
}
async function page(target: number) {
  await read(target)
  await nextTick()
  dialog.value?.querySelector<HTMLElement>('.total')?.focus()
}
onBeforeUnmount(close)
</script>

<template>
  <button type="button" class="ranking-launch" aria-haspopup="dialog" @click="open">
    <svg width="24" height="24" viewBox="0 0 24 24" stroke="currentColor" stroke-width="1.8" fill="none" stroke-linejoin="round" aria-hidden="true">
      <path d="M6 3h12v5a6 6 0 0 1-12 0zM6 5H2q0 6 5 6M18 5h4q0 6-5 6M12 14v4m-4 0h8v3H8z"/>
    </svg>
    Rang-lista ulova
    <svg width="19" height="19" viewBox="0 0 20 20" stroke="currentColor" stroke-width="1.8" fill="none" aria-hidden="true"><path d="M4 10h12M10 4l6 6-6 6"/></svg>
  </button>
  <Teleport to="body">
    <dialog class="catch-ranking" ref="dialog" aria-labelledby="rank-title" @close="close">
      <header>
        <div>
          <span>SPORTSKI RIBOLOV</span>
          <h2 id="rank-title">Rang-lista ulova</h2>
        </div>
        <button type="button" class="close" aria-label="Zatvori rang-listu" @click="dialog?.close()">×</button>
      </header>
      <div class="body">
        <div class="filters">
          <div class="metric" role="group" aria-label="Poredak po mjeri">
            <button type="button" :aria-pressed="metric === 'WEIGHT'" @click="choose('WEIGHT')">Težina</button>
            <button type="button" :aria-pressed="metric === 'LENGTH'" @click="choose('LENGTH')">Dužina</button>
          </div>
          <label>Vrsta ribe
            <select v-model="species" @change="read()">
              <option value="">Sve vrste</option>
              <option v-if="species && !choices.includes(species)" :value="species">{{ species }}</option>
              <option v-for="name in choices" :key="name" :value="name">{{ name }}</option>
            </select>
          </label>
          <label>Mjesec ulova
            <select v-model="month" @change="read()">
              <option value="">Svi mjeseci</option>
              <option v-if="month && !months.includes(month)" :value="month">{{ rankingMonth(month) }}</option>
              <option v-for="period in months" :key="period" :value="period">{{ rankingMonth(period) }}</option>
            </select>
          </label>
        </div>
        <p class="hint">Ribolovci sami prijavljuju mjere iz dnevnika ulova. Jednake mjere dijele mjesto.</p>
        <p v-if="pending" role="status">Učitavanje rang-liste…</p>
        <p v-else-if="error" class="error-text" role="alert">{{ error }}
          <button class="text-button" @click="read(requestedPage)">Pokušaj ponovo</button>
        </p>
        <template v-else-if="board">
          <div class="results-heading">
            <h3 class="total" tabindex="-1">{{ metric === 'WEIGHT' ? 'Najteži ulovi' : 'Najduži ulovi' }} · {{ board.total }}</h3>
            <button v-if="species || month" class="text-button" @click="clearFilters">Očisti filtere</button>
          </div>
          <div v-if="!board.items.length" class="empty">
            <strong>{{ species || month ? 'Nema ulova za odabrane filtere.' : 'Još nema prijavljenih ulova s ovom mjerom.' }}</strong>
            <p>Za učešće otvorite svoj dnevnik i uz izmjereni ulov izaberite „Prijavi na rang-listu”.</p>
          </div>
          <ol v-else aria-label="Poredak ulova">
            <li v-for="(item, i) in board.items" :key="i" :class="{ own: item.own }">
              <span class="place" :class="'place-' + item.place">{{ item.place }}.</span>
              <div class="identity">
                <div class="name"><strong>{{ item.angler }}</strong><span v-if="item.own" class="mine">Vaš ulov</span></div>
                <span class="species">{{ item.species }}</span>
              </div>
              <span class="month">{{ rankingMonth(item.month) }}</span>
              <div class="measure">
                <strong v-if="metric === 'WEIGHT' && item.weightKg != null">{{ number.format(item.weightKg) }} kg</strong>
                <strong v-if="metric === 'LENGTH' && item.lengthCm != null">{{ number.format(item.lengthCm) }} cm</strong>
                <small v-if="metric === 'WEIGHT' && item.lengthCm != null">{{ number.format(item.lengthCm) }} cm</small>
                <small v-if="metric === 'LENGTH' && item.weightKg != null">{{ number.format(item.weightKg) }} kg</small>
              </div>
            </li>
          </ol>
          <nav v-if="board.hasNext || board.page" class="pagination" aria-label="Stranice rang-liste">
            <button class="text-button" :disabled="!board.page" @click="page(board.page - 1)">Prethodna</button>
            <span>{{ board.page + 1 }}</span>
            <button class="text-button" :disabled="!board.hasNext" @click="page(board.page + 1)">Sljedeća</button>
          </nav>
        </template>
      </div>
    </dialog>
  </Teleport>
</template>

<style scoped>
.ranking-launch{display:flex;align-items:center;gap:11px;background:#e6eee4;color:#174b3c;border:1px solid #cbdccc;border-radius:12px;font-size:15px;font-weight:700;min-height:50px;width:100%;padding:10px 17px;text-align:left}
.ranking-launch:hover{background:#d6e6d7}
.ranking-launch svg:first-child{color:#96611d}
.ranking-launch svg:last-child{margin-left:auto}
.catch-ranking{width:min(830px,calc(100vw - 28px));max-height:88dvh;border:0;border-radius:20px;padding:0;background:#fffefa;color:#18372f;overscroll-behavior:contain}
.catch-ranking::backdrop{background:#0c2e2499}
header,.results-heading,.name,.metric,.filters{display:flex;align-items:center;gap:10px}
header{justify-content:space-between;padding:22px 26px;background:#153f35;color:white;position:sticky;top:0;z-index:1}
header span{display:block;font-size:11px;letter-spacing:1.7px;color:#ffdba2;font-weight:700;margin-bottom:5px}
h2{font:700 32px Georgia,serif;margin:0}
.close{width:40px;height:40px;flex:none;background:#2c594e;color:white;border:0;border-radius:50%;font-size:25px}
.body{padding:22px 26px}
.filters{align-items:flex-end;gap:14px}
.metric{background:#eaf0e9;border-radius:12px;gap:0;padding:4px}
.metric button{border:0;background:transparent;color:#265141;padding:9px 16px;font-size:14px;font-weight:700;border-radius:9px}
.metric button[aria-pressed=true]{background:#185340;color:white}
label{display:grid;gap:6px;min-width:0;font-size:13px;font-weight:600;flex:1}
select{background:white;color:#18372f;border:1px solid #adbfad;border-radius:10px;padding:0 8px;font:inherit;font-weight:450;width:100%;min-width:0;height:44px}
.hint,.empty p{font-size:13px;line-height:1.55;color:#53695e}
.results-heading{justify-content:space-between;flex-wrap:wrap;margin:20px 0 10px}
h3{font:700 21px Georgia,serif;margin:0;scroll-margin-top:105px}
.empty{padding:22px 18px;background:#eff3ec;border-radius:14px;font-size:15px}
.empty p{margin-bottom:0}
ol{list-style:none;margin:0;padding:0}
li{display:grid;grid-template-columns:42px minmax(0,1fr) auto minmax(112px,auto);align-items:center;gap:16px;padding:14px 10px;border-top:1px solid #e1e7dd}
.place{font-size:15px;font-weight:700;text-align:center;min-height:40px;display:grid;place-content:center;border-radius:50%}
.place-1{background:#fbe6ae;color:#73480c}
.place-2{background:#e6eaf2;color:#3f526d}
.place-3{background:#fae3d2;color:#874a2c}
.own{background:#ecf5ed}
.name{flex-wrap:wrap;gap:5px 8px;overflow-wrap:anywhere;font-size:16px}
.mine{padding:3px 8px;border-radius:10px;color:#20503e;background:#d5e9d9;font-size:11px;font-weight:700}
.species,.month,.measure small{color:#586a5f;font-size:14px;overflow-wrap:anywhere}
.measure{text-align:right;display:grid;gap:3px;font-size:17px;font-variant-numeric:tabular-nums;color:#0f5640}
button:disabled{opacity:.5;cursor:default}
@media(max-width:670px){
  .catch-ranking{width:calc(100vw - 16px);border-radius:16px;max-height:94dvh}
  header{padding:16px}
  h2{font-size:25px}
  .body{padding:15px}
  .filters{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}
  .metric{grid-column:1/-1}
  .metric button{flex:1}
  li{grid-template-columns:34px minmax(0,1fr) auto;gap:2px 9px;padding:13px 4px}
  .place,.measure{grid-row:1/3}
  .place{min-height:34px;font-size:13px}
  .measure{grid-column:3;font-size:15px}
  .month{grid-column:2;grid-row:2;font-size:12px}
  .name{font-size:14px}
  .species,.measure small{font-size:13px}
  h3{font-size:19px}
}
</style>
