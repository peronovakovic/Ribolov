<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { publicWaters, rememberOffer, waterKinds } from '../shared/api/waters'
import type { Water, WaterPage, WaterDetail, WaterKind } from '../shared/api/waters'
import type { SiteAction, SiteOffer } from '../shared/api/site'
import { amountLabel, shiftDate } from '../shared/api/membership'
import { durations } from '../shared/api/permits'
import { calendarDate } from '../shared/api/people'
import { portalTime } from '../shared/api/portal'
import WatersLandscape from './WatersLandscape.vue'
import WaterConditions from './WaterConditions.vue'
import FavoriteWaterButton from './FavoriteWaterButton.vue'

const WaterMap = defineAsyncComponent(() => import('./WaterMap.vue'))
const props = defineProps<{ signedIn?: boolean; anglerContext?: string; initialArea?: string }>()
const emit = defineEmits<{ request: [action: SiteAction] }>()
const kinds: Record<WaterKind, string> = { RIVER: 'Rijeke', LAKE: 'Jezera', REVIR: 'Reviri', OTHER: 'Ostalo' }
const text = ref('')
const kind = ref<WaterKind | ''>('')
const result = ref<WaterPage>()
const detail = ref<WaterDetail>()
const pending = ref(true)
const error = ref('')
const signinError = ref('')
const listHeading = ref<HTMLElement>()
const heading = ref<HTMLElement>()
const lastSelected = ref<HTMLElement>()
const mapMode = ref(false)
let timer: ReturnType<typeof setTimeout> | undefined
let controller: AbortController | undefined
let retry = () => {}
const locations = computed(() => detail.value ? [detail.value.water] : result.value?.items ?? [])
const mapped = (water: Water) => water.latitude != null && water.longitude != null
const hasMap = computed(() => locations.value.some(mapped))
const mapKey = computed(() => (detail.value ? 'single' : 'all') + locations.value.map(w => w.id).join())
const formatTime = (value: string) => portalTime(value)
const active = (from: string) => !!detail.value && Date.parse(from) <= Date.parse(detail.value.checkedAt)

function begin() {
  clearTimeout(timer)
  controller?.abort()
  controller = new AbortController()
  pending.value = true
  error.value = ''; signinError.value = ''
  return controller.signal
}
function failure(cause: unknown) {
  error.value = cause instanceof Error && !(cause instanceof TypeError) ? cause.message : 'Pregled voda trenutno nije dostupan. Provjerite vezu.'
}
async function search(page = 0) {
  const signal = begin()
  retry = () => void search(page)
  const params = new URLSearchParams({ page: String(page), search: text.value.trim() })
  if (kind.value) params.set('kind', kind.value)
  detail.value = undefined
  result.value = undefined
  try {
    const data = await publicWaters<WaterPage>('?' + params, signal)
    if (!signal.aborted) result.value = data
  } catch (cause) { if (!signal.aborted) failure(cause) }
  finally { if (!signal.aborted) pending.value = false }
}
function schedule() {
  begin()
  detail.value = undefined
  result.value = undefined
  timer = setTimeout(() => void search(), 280)
}
watch(text, schedule, { flush: 'sync' })
function choose(value: WaterKind | '') { kind.value = value; void search() }
function clear() { text.value = ''; choose('') }
function back() {
  if (!result.value) { void search(); return }
  controller?.abort(); error.value = ''; pending.value = false
  detail.value = undefined
  void nextTick(() => (lastSelected.value?.isConnected ? lastSelected.value : listHeading.value)?.focus())
}
async function select(water: Pick<Water, 'id'>, target?: EventTarget | null) {
  if (detail.value?.water.id === water.id) return
  if (target instanceof HTMLElement) lastSelected.value = target
  const signal = begin()
  retry = () => void select(water)
  try {
    const data = await publicWaters<WaterDetail>('/' + encodeURIComponent(water.id), signal)
    if (!signal.aborted) {
      detail.value = data
      mapMode.value = false
      await nextTick()
      heading.value?.focus({ preventScroll: true })
      heading.value?.scrollIntoView({ block: 'nearest' })
    }
  } catch (cause) { if (!signal.aborted) failure(cause) }
  finally { if (!signal.aborted) pending.value = false }
}
function request(offer: SiteOffer) {
  if (!detail.value) return
  const action: SiteAction = { kind: 'permit', id: offer.productId, associationId: detail.value.associationId }
  if (props.signedIn) { emit('request', action); return }
  try {
    rememberOffer(action)
    window.location.assign('/oauth2/authorization/keycloak')
  } catch {
    signinError.value = 'Odabir nije sačuvan. Prijavite se i pronađite vodu u pretrazi.'
  }
}
onMounted(() => {
  if (props.initialArea) void select({ id: props.initialArea })
  else void search()
})
onBeforeUnmount(() => { controller?.abort(); clearTimeout(timer) })
</script>

<template>
  <section class="waters-guide" aria-label="Pretraga ribolovnih voda">
    <div class="water-hero" :class="{ small: signedIn }">
      <WatersLandscape class="scene" />
      <div class="hero-copy">
        <p>Vodič za ribolov</p>
        <h1>Gdje na ribolov?</h1>
        <form class="water-search" role="search" @submit.prevent="search()">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
            <circle cx="10" cy="10" r="7"/><path d="m15 15 6 6"/>
          </svg>
          <input v-model="text" type="search" aria-label="Voda, revir, područje ili udruženje" placeholder="Voda, revir ili udruženje" maxlength="120">
          <button>Pretraži</button>
        </form>
      </div>
    </div>
    <div class="water-filters" role="group" aria-label="Vrsta vode">
      <button :aria-pressed="!kind" @click="choose('')">Sve vode</button>
      <button v-for="(label, key) in kinds" :key="key" :aria-pressed="kind === key" @click="choose(key)">{{ label }}</button>
    </div>
    <div v-if="error" class="water-msg" role="alert">{{ error }} <button class="text-button" @click="retry()">Pokušaj ponovo</button></div>
    <p v-if="pending" class="water-msg" role="status">{{ result ? 'Učitavanje detalja…' : 'Tražimo vode…' }}</p>
    <div v-if="result && !result.items.length" class="water-empty">
      <svg viewBox="0 0 44 32" aria-hidden="true"><path d="M2 9q5 6 10 0t10 0t10 0t10 0M2 20q5 6 10 0t10 0t10 0t10 0"/></svg>
      <h2>{{ text.trim() || kind ? 'Nema voda za ovu pretragu' : 'Još nema objavljenih voda' }}</h2>
      <button v-if="text.trim() || kind" class="text-button" @click="clear">Prikaži sve vode</button>
      <p v-else>Ovdje će se prikazati lokacije, pravila i cijene dozvola koje objave udruženja.</p>
    </div>
    <div v-else-if="result || detail" class="water-grid" :class="{ 'with-map': hasMap, 'show-map': mapMode, 'show-detail': !!detail }">
      <div v-if="result" v-show="!detail" class="water-results">
        <h2 ref="listHeading" tabindex="-1">Ribolovne vode</h2>
        <div class="water-list">
          <button v-for="(water, index) in result.items" :key="water.id" class="water-row" @click="select(water, $event.currentTarget)">
            <span class="number" :class="water.kind">{{ index + 1 }}</span>
            <span><small>{{ waterKinds[water.kind] }}</small><strong>{{ water.title }}</strong>
              <span v-if="water.title !== water.area">{{ water.area }} · </span>{{ water.association }}</span>
            <svg viewBox="0 0 24 24" aria-hidden="true"><path d="m9 5 7 7-7 7"/></svg>
          </button>
        </div>
        <div v-if="result.page || result.hasNext" class="pages">
          <button :disabled="!result.page" @click="search(result.page - 1)">Prethodna</button>
          <span>{{ result.page + 1 }}</span>
          <button :disabled="!result.hasNext" @click="search(result.page + 1)">Sljedeća</button>
        </div>
      </div>
      <article v-if="detail" class="water-detail">
        <button class="text-button" @click="back">← Nazad na rezultate</button>
        <h2 ref="heading" tabindex="-1">{{ detail.water.title }}</h2>
        <p class="area-line">{{ waterKinds[detail.water.kind] }} · {{ detail.water.area }} · {{ detail.water.association }}</p>
        <FavoriteWaterButton v-if="anglerContext" :key="anglerContext + detail.water.id" :context="anglerContext" :area="detail.water.id" />
        <div v-for="ban in detail.bans" :key="ban.from" class="water-ban">
          <strong>{{ active(ban.from) ? 'Zabrana ribolova je na snazi' : 'Najavljena zabrana ribolova' }}</strong>
          <p>{{ ban.reason }}</p>
          <span>Od {{ formatTime(ban.from) }} {{ ban.until ? 'do ' + formatTime(ban.until) : 'do daljnjeg' }}</span>
        </div>
        <h3>Pravila ribolova</h3><p>{{ detail.rules }}</p>
        <p v-if="!detail.bans.length">Nema objavljenih potpunih zabrana za ovo područje.</p>
        <small>Provjereno {{ formatTime(detail.checkedAt) }} (Sarajevo)</small>
        <WaterConditions :key="detail.water.id" :water="detail.water" />
        <template v-if="detail.directions || hasMap">
          <h3>Kako do vode</h3><p v-if="detail.directions">{{ detail.directions }}</p>
          <p v-if="hasMap">Tačka pristupa · {{ detail.water.latitude }}, {{ detail.water.longitude }}</p>
        </template>
        <h3>Dozvole i cijene</h3>
        <p v-if="!detail.permits.length">Za ovu vodu trenutno nema javno objavljenih dozvola. Obratite se udruženju.</p>
        <p v-else>Prije slanja zahtjeva provjeravaju se datum, obuhvat i zabrane. {{ signedIn ? '' : 'Za zahtjev se prijavite ili otvorite nalog.' }}</p>
        <section v-for="offer in detail.permits" :key="offer.productId" class="water-offer">
          <header><strong>{{ offer.name }}</strong><b>{{ Number(offer.price) ? amountLabel(offer.price) : 'Besplatno' }}</b></header>
          <p>{{ durations[offer.duration] }}{{ offer.maxDays ? ', do ' + offer.maxDays + ' dana' : '' }} · {{ offer.membershipRequired ? 'Potrebno članstvo' : 'Bez uslova članstva' }}</p>
          <p>U ponudi od {{ calendarDate(offer.validFrom) }}<span v-if="offer.validUntil"> do {{ calendarDate(shiftDate(offer.validUntil, -1)) }}</span></p>
          <p v-if="offer.areas.length > 1">Područja · {{ offer.areas.map(a => a.name).join(', ') }}</p>
          <p v-if="offer.terms">{{ offer.terms }}</p>
          <p v-if="offer.exemptionBasis">{{ offer.exemptionBasis }}</p>
          <button class="primary compact" @click="request(offer)">{{ signedIn ? 'Zatraži dozvolu' : 'Prijavi se za dozvolu' }}</button>
        </section>
        <p v-if="signinError" role="alert">{{ signinError }}</p>
        <h3>Kontakt udruženja</h3>
        <p>{{ detail.water.association }}</p>
        <a v-if="detail.contactEmail" :href="'mailto:' + detail.contactEmail">{{ detail.contactEmail }}</a>
        <a v-if="detail.contactPhone" :href="'tel:' + detail.contactPhone">{{ detail.contactPhone }}</a>
        <p v-if="!detail.contactPhone && !detail.contactEmail">Kontakt još nije objavljen.</p>
      </article>
      <button v-if="hasMap" class="map-toggle secondary compact" :aria-expanded="mapMode" @click="mapMode = !mapMode">
        {{ mapMode ? 'Sakrij kartu' : 'Prikaži kartu' }}
      </button>
      <div v-if="hasMap" class="map-panel">
        <WaterMap :key="mapKey" :waters="locations" @select="select" />
      </div>
      <p v-else-if="detail" class="location-note">Udruženje još nije označilo tačku pristupa na karti.</p>
    </div>
  </section>
</template>
<style scoped>
.waters-guide{--deep:#123f35;--leaf:#19624e;color:var(--deep);width:100%;min-width:0}
.water-hero{isolation:isolate;position:relative;overflow:hidden;border-radius:24px;background:#e6eee4}
.scene{position:absolute;right:0;bottom:0;width:76%;height:100%;z-index:-1}
.hero-copy{padding:58px 5% 60px}
.hero-copy p,.water-row small{text-transform:uppercase;letter-spacing:1.7px;color:#396859;font-size:12px;font-weight:750;margin:0}
.hero-copy h1,.water-grid h2,.water-empty h2{font-family:Georgia,'Times New Roman',serif;letter-spacing:-.04em;line-height:1.05;color:var(--deep)}
.hero-copy h1{font-size:clamp(42px,5.4vw,74px);margin:14px 0 30px}
.small .hero-copy{padding:30px 4%}.small h1{font-size:42px}
.water-search{width:min(510px,58%);display:flex;align-items:center;gap:12px;padding:7px 7px 7px 18px;background:#fff;border:1px solid #23473821;border-radius:14px;box-shadow:0 6px 18px #274e3b12}
.water-search:focus-within{outline:2px solid #a55721;outline-offset:2px}
.water-search svg,.water-row svg,.water-empty svg{width:22px;flex:none;stroke:currentColor;stroke-width:1.8;fill:none;stroke-linecap:round;stroke-linejoin:round}
.water-search input{margin:0;min-width:0;flex:1;padding:0;border:0;outline:none;font:inherit;font-size:16px;color:var(--deep);background:none}
.water-search button,.pages button,.water-filters button{font-size:14px;font-weight:650;min-height:44px;border:1px solid #c8d6ce;border-radius:30px;padding:9px 19px;background:transparent;color:var(--deep)}
.water-search button,.water-filters button[aria-pressed=true]{background:var(--deep);border-color:var(--deep);color:#fff}
.water-search button{border-radius:9px;padding:12px 22px}
.water-search button:hover,.water-filters button:hover{border-color:#287059;background:#24604f;color:white}
.water-filters,.pages{display:flex;align-items:center;gap:9px;flex-wrap:wrap;margin:26px 0}
.pages{justify-content:space-between}.pages button:disabled{opacity:.5}
.water-grid{display:grid;gap:22px;align-items:start;grid-template-columns:minmax(0,1fr)}
.water-grid.with-map{grid-template-columns:minmax(325px,.88fr) minmax(350px,1.12fr);gap:30px}
.water-grid h2{font-size:clamp(28px,3vw,38px);margin:0 0 20px}
.water-list{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(330px,100%),1fr));gap:12px}
.water-row{display:grid;grid-template-columns:42px minmax(0,1fr) 20px;align-items:center;gap:15px;background:#fff;border-radius:16px;border:1px solid #d7e1da;color:#50645e;padding:18px;text-align:left;font-size:14px;line-height:1.5;overflow-wrap:anywhere}
.water-row strong{display:block;color:var(--deep);font-size:20px;margin:1px 0 3px;letter-spacing:-.45px}
.water-row small{font-size:11px;letter-spacing:1.3px}
.number{display:grid;place-items:center;background:#e1efe7;color:#1b594a;width:42px;height:42px;border-radius:50%;font-size:16px;font-weight:750}
.number.LAKE{background:#e0eef3;color:#305a74}.number.REVIR{background:#f7e8d0;color:#794519}
.water-row:hover{border-color:var(--leaf);box-shadow:0 4px 16px #174b3c12}
.map-panel{position:sticky;top:125px;min-width:0}
.map-toggle{display:none}
.water-msg{margin:20px 0;line-height:1.5}
.water-detail{overflow-wrap:anywhere;max-width:760px}
.water-detail>.text-button{margin:0 0 18px}
.water-detail h2{margin-bottom:10px}
.water-detail h3{margin:24px 0 5px;font-size:19px;letter-spacing:-.4px}
.water-detail p,.location-note,.water-empty p{margin:7px 0;line-height:1.55;white-space:pre-line;color:#40594e;font-size:15px}
.water-detail small{font-size:13px;color:#556960}
.water-detail a{display:block;padding:5px 0;color:var(--leaf)}
.water-ban,.water-offer{border-radius:14px;padding:18px;margin-top:14px;border:1px solid #d7e1da;background:white}
.water-ban{color:#792f1e;background:#fff0e1;border-color:#e8b49a;font-size:15px}.water-ban p{color:inherit}
.water-offer header{display:flex;justify-content:space-between;gap:10px;font-size:18px}.water-offer b{white-space:nowrap;color:var(--leaf)}
.water-offer button{margin-top:10px;min-height:44px}
.water-empty{text-align:center;background:#eef1e8;padding:40px 24px;border-radius:18px}
.water-empty svg{width:44px;stroke-width:2.5;color:var(--leaf)}
.water-empty h2{font-size:28px;margin:15px 0}
@media(max-width:880px){.hero-copy{padding:38px 4%}.water-grid.with-map{gap:18px;grid-template-columns:minmax(0,1fr) minmax(0,1fr)}.water-search{width:min(420px,65%)}.water-row{padding:14px;gap:10px}.water-row strong{font-size:18px}}
@media(max-width:720px){
  .water-grid.with-map{display:flex;flex-direction:column;align-items:stretch;gap:12px}
  .map-panel{display:none;order:-1;position:static}.show-map .map-panel{display:block}
  .map-toggle{display:block;order:-2;align-self:stretch;min-height:44px}
  .water-hero{border-radius:18px}.hero-copy,.small .hero-copy{padding:25px 18px clamp(124px,38vw,200px)}
  .hero-copy h1,.small .hero-copy h1{font-size:clamp(34px,8.6vw,46px);margin:10px 0 18px}
  .scene{width:100%;height:clamp(165px,53vw,280px);mask-image:linear-gradient(transparent,#000 25%)}
  .water-search{width:100%;gap:6px;padding:5px 5px 5px 12px}.water-search svg{display:none}
  .water-search input{font-size:16px;letter-spacing:-.3px}.water-search button{padding:9px 12px}
  .water-filters{gap:6px;margin:16px 0}.water-filters button{padding:8px 12px;font-size:13px}
  .water-grid h2{margin:8px 0 14px}.water-row{gap:12px}.water-offer button{width:100%}
}
@media(max-width:400px){.hero-copy,.small .hero-copy{padding-inline:12px}.water-search input::placeholder{font-size:13px}.water-filters button{padding-inline:9px}}
</style>
