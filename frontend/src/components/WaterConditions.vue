<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { publicWaters } from '../shared/api/waters'
import type { Conditions, Gauge, Water } from '../shared/api/waters'
import { calendarDate } from '../shared/api/people'

const props = defineProps<{ water: Water; compact?: boolean }>()
const sources = {
  RHMZ: { name: 'RHMZ RS', url: 'https://www.rhmzrs.com/page/hidrologija-mapa-stanica' },
  SAVA: { name: 'AVP Sava', url: 'https://voda.ba/vodostaji' },
}
const data = ref<Conditions>()
const busy = ref(false)
const error = ref('')
const selected = ref(-1)
const weather = computed(() => data.value?.weather)
const gauge = computed(() => data.value?.stations[selected.value])
const located = computed(() => props.water.latitude != null && props.water.longitude != null)
const format = new Intl.NumberFormat('sr-Latn-BA', { maximumFractionDigits: 1 })
const unit = (n: number | null, suffix = '') => n == null ? '—' : format.format(n) + suffix
const stamp = (at: string) => calendarDate(at.slice(0, 10)) + ' u ' + at.slice(11, 16)
const headings = ['S', 'SI', 'I', 'JI', 'J', 'JZ', 'Z', 'SZ']
const direction = (degrees: number | null) => degrees == null ? '' : headings[Math.round(degrees / 45) % 8]
const weekdays = ['Nedjelja', 'Ponedjeljak', 'Utorak', 'Srijeda', 'Četvrtak', 'Petak', 'Subota']
const distance = (km: number | null) => km == null ? '' : ' · ' + unit(km, ' km')
function change(g: Gauge) {
  if (g.previousCm == null) return ''
  const delta = g.levelCm - g.previousCm
  return delta === 0 ? 'Bez promjene' : (delta > 0 ? 'Porast za ' : 'Pad za ') + unit(Math.abs(delta), ' cm')
}
const controller = new AbortController()
async function read() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  const previous = gauge.value
  data.value = undefined
  try {
    const result = await publicWaters<Conditions>('/' + encodeURIComponent(props.water.id) + '/conditions', controller.signal)
    if (controller.signal.aborted) return
    data.value = result
    selected.value = previous
      ? result.stations.findIndex(s => s.name === previous.name && s.river === previous.river && s.source === previous.source)
      : result.suggested ?? -1
  } catch {
    if (!controller.signal.aborted) error.value = 'Prognoza i vodostaji trenutno nisu dostupni.'
  } finally { busy.value = false }
}
onMounted(read)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <section class="conditions" :class="{ compact }" aria-label="Vrijeme i vodostaj">
    <div v-if="!compact" class="top">
      <h3>Vrijeme i vodostaj</h3>
      <button type="button" class="text-button" :disabled="busy" @click="read">Osvježi</button>
    </div>
    <p v-if="busy" role="status">Učitavanje prognoze i mjerenja…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <div v-else-if="data && compact" class="brief">
      <div>
        <b>Danas</b>
        <template v-if="weather">
          <strong>{{ unit(weather.temperature, ' °C') }}</strong>
          <span>Vjetar {{ unit(weather.wind, ' km/h') }} {{ direction(weather.direction) }}</span>
          <span>Padavine {{ unit(weather.days[0].rainMm, ' mm') }}</span>
          <small>{{ stamp(weather.at) }}</small>
          <small><a href="https://open-meteo.com/" target="_blank" rel="noopener noreferrer">Open-Meteo</a>
            · <a href="https://creativecommons.org/licenses/by/4.0/" target="_blank" rel="noopener noreferrer">CC BY 4.0</a></small>
        </template>
        <span v-else>{{ located ? 'Prognoza nije dostupna.' : 'Nema koordinata za prognozu.' }}</span>
      </div>
      <div>
        <b>Vodostaj</b>
        <template v-if="gauge">
          <strong>{{ unit(gauge.levelCm, ' cm') }}</strong>
          <span>{{ gauge.river }} · {{ gauge.name }}</span>
          <span v-if="gauge.previousAt">{{ change(gauge) }}</span>
          <span v-if="gauge.delayed" class="delay">Starije od tri sata</span>
          <small>{{ stamp(gauge.at) }}</small>
          <small><a :href="sources[gauge.source].url" target="_blank" rel="noopener noreferrer">{{ sources[gauge.source].name }}</a>{{ distance(gauge.distanceKm) }}</small>
        </template>
        <span v-else-if="!data.stations.length">Nema svježih mjerenja.</span>
        <select v-if="data.stations.length" v-model="selected" aria-label="Vodomjerna stanica">
          <option :value="-1">Izaberite stanicu</option>
          <option v-for="(s, i) in data.stations" :key="i" :value="i">{{ s.river }} · {{ s.name }}{{ distance(s.distanceKm) }}</option>
        </select>
      </div>
    </div>
    <template v-else-if="data">
      <div v-if="weather" class="forecast">
        <div class="current">
          <div><span>Temperatura zraka</span><strong>{{ unit(weather.temperature, ' °C') }}</strong></div>
          <div><span>Vjetar</span><b>{{ unit(weather.wind, ' km/h') }} {{ direction(weather.direction) }}</b></div>
          <svg viewBox="0 0 140 82" fill="none" aria-hidden="true">
            <circle cx="80" cy="39" r="24" fill="#f7c56d"/>
            <path d="M0 59Q32 28 52 39T98 40T142 20V82H0" fill="#518a76"/>
            <path d="M0 62Q48 49 86 57T144 33V82H0" fill="#356d5e"/>
            <path d="M14 66H140V82H4Z" fill="#79af9f"/>
            <path d="M60 70h40m-72 6h28m54-2h20m-60 5h21" stroke="#c9dfbb" stroke-width="2" stroke-linecap="round"/>
          </svg>
          <time>{{ stamp(weather.at) }} · Sarajevo</time>
        </div>
        <table>
          <caption class="sr-only">Prognoza za tri dana po vremenu u Sarajevu</caption>
          <thead><tr><td></td><th v-for="(day, i) in weather.days" :key="day.day" scope="col">
            {{ i === 0 ? 'Danas' : i === 1 ? 'Sutra' : weekdays[new Date(day.day).getUTCDay()] }}
            <span>{{ calendarDate(day.day).slice(0, 6) }}</span>
          </th></tr></thead>
          <tbody>
            <tr><th scope="row">Min / maks (°C)</th><td v-for="day in weather.days" :key="day.day">{{ unit(day.low) }} / <b>{{ unit(day.high) }}</b></td></tr>
            <tr><th scope="row">Maks. vjetar (km/h)</th><td v-for="day in weather.days" :key="day.day">{{ unit(day.windMax) }}</td></tr>
            <tr><th scope="row">Padavine (mm)</th><td v-for="day in weather.days" :key="day.day">{{ unit(day.rainMm) }}</td></tr>
            <tr><th scope="row">Izlazak sunca</th><td v-for="day in weather.days" :key="day.day">{{ day.sunrise ?? '—' }}</td></tr>
            <tr><th scope="row">Zalazak sunca</th><td v-for="day in weather.days" :key="day.day">{{ day.sunset ?? '—' }}</td></tr>
          </tbody>
        </table>
        <footer>Za tačku pristupa vodi · <a href="https://open-meteo.com/" target="_blank" rel="noopener noreferrer">Open-Meteo</a>
          · <a href="https://creativecommons.org/licenses/by/4.0/" target="_blank" rel="noopener noreferrer">CC BY 4.0</a> · zaokruženo</footer>
      </div>
      <p v-else role="status">{{ located ? 'Prognoza trenutno nije dostupna.' : 'Za prognozu nedostaju koordinate pristupa vodi.' }}</p>
      <div class="levels">
        <h4>Vodostaj</h4>
        <template v-if="data.stations.length">
          <label>Vodomjerna stanica
            <select v-model="selected">
              <option :value="-1">Izaberite stanicu</option>
              <option v-for="(s, i) in data.stations" :key="i" :value="i">
                {{ s.river }} · {{ s.name }}{{ distance(s.distanceKm) }} · {{ sources[s.source].name }}
              </option>
            </select>
          </label>
          <div v-if="gauge" class="observation">
            <strong>{{ unit(gauge.levelCm, ' cm') }}</strong>
            <b>{{ gauge.river }} · {{ gauge.name }}</b>
            <span v-if="gauge.distanceKm != null">{{ unit(gauge.distanceKm, ' km') }} zračne linije od pristupa</span>
            <span v-if="gauge.previousAt">{{ change(gauge) }} od {{ stamp(gauge.previousAt) }}</span>
            <span v-if="gauge.waterC != null">Temperatura vode {{ unit(gauge.waterC, ' °C') }}</span>
            <span v-if="gauge.delayed" class="delay">Mjerenje je starije od tri sata.</span>
            <span>{{ stamp(gauge.at) }} · Sarajevo · <a :href="sources[gauge.source].url" target="_blank" rel="noopener noreferrer">{{ sources[gauge.source].name }}</a></span>
          </div>
          <p v-else>Nije odabrana stanica za ovu vodu. Provjerite vodotok i izaberite mjerno mjesto.</p>
          <small>Vodostaj je izmjeren na stanici. Dubina vode na mjestu ribolova može biti drugačija.</small>
        </template>
        <p v-else>Trenutno nema dostupnih mjerenja u posljednja 24 sata.</p>
        <small v-if="data.unavailable.length">Nema svježih očitanja za {{ data.unavailable.map(id => sources[id].name).join(' i ') }}.</small>
      </div>
    </template>
  </section>
</template>

<style scoped>
.conditions{margin-top:20px;min-width:0;container-type:inline-size}
.conditions.compact{margin:10px 0}
.brief{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
.brief>div{display:flex;flex-direction:column;align-items:stretch;gap:4px;background:#e8f1e7;color:#19513d;font-size:13px;line-height:1.4;padding:12px;border-radius:12px}
.brief>div+div{background:#e6f1f3;color:#1b5058}
.brief strong{font:700 26px Georgia,serif;margin:3px 0}
.brief small{font-size:12px;color:#455f54}
.brief select{width:100%;border:1px solid #a8c5c8;border-radius:8px;padding:4px;color:#214d52;background:white;font-size:13px;min-height:36px;margin-top:4px}
@container(max-width:340px){
  .brief>div{padding:9px;font-size:12px}
  .brief strong{font-size:22px}
  .brief select{font-size:12px}
}
.top{display:flex;align-items:center;justify-content:space-between;gap:6px;margin-bottom:10px}
.top h3{font-size:19px;letter-spacing:-.4px;margin:0}
.top button{font-size:13px;color:#205c47;padding:8px 0}
.forecast,.levels{border:1px solid #d0dfd5;border-radius:16px;overflow:hidden;background:#fffefa}
.current{position:relative;isolation:isolate;display:flex;align-items:center;gap:10px 28px;flex-wrap:wrap;background:#16473b;color:#fff;padding:17px 18px}
.current svg{position:absolute;z-index:-1;right:0;bottom:0;width:32%;max-width:175px}
.current span{display:block;color:#d0e8d9;font-size:13px}
.current strong{display:block;font:700 32px Georgia,serif;margin-top:4px;letter-spacing:-.5px}
.current b{display:block;font-size:17px;margin-top:8px}
time{width:100%;font-size:12px;color:#d1e7dd}
.forecast table{table-layout:fixed;border-collapse:collapse;border:0;width:100%;min-width:0;margin:4px 0}
.forecast th,.forecast td{font-size:13px;line-height:1.35;color:#204938;text-align:center;padding:8px 2px;border:0;border-bottom:1px solid #e0e9e1;white-space:normal;background:transparent;vertical-align:middle;text-transform:none;letter-spacing:0}
.forecast tr>:first-child{width:34%;text-align:left;padding-left:15px;font-weight:500;color:#486255}
.forecast th span{display:block;color:#567164;font-weight:400;font-size:12px}
footer,.levels small{font-size:12px;line-height:1.5;color:#51675d}
footer{margin:0;border:0;padding:8px 14px 12px}
.conditions a{color:#146348}
.levels{margin-top:12px;padding:16px}
.levels h4{font:700 23px Georgia,serif;color:#184938;margin:0 0 12px}
.levels label{display:grid;min-width:0;gap:5px;font-weight:600;font-size:13px}
.levels select{min-width:0;max-width:100%;width:100%;height:44px;font:inherit;font-weight:450;padding:0 8px;color:#18372f;background:white;border:1px solid #afc7b6;border-radius:9px}
.levels small{display:block;margin-top:9px}
.conditions p{font-size:14px;color:#4b6456;line-height:1.55}
.observation{display:grid;grid-template-columns:auto minmax(0,1fr);align-items:center;gap:5px 16px;padding:14px;background:#e8f2ef;color:#225849;margin-top:12px;border-radius:12px;font-size:13px;line-height:1.4}
.observation strong{font:700 27px Georgia,serif;grid-row:1 / 3;color:#15483e}
.observation b{font-size:15px}
.observation span{grid-column:2}
.delay{color:#93411b;font-weight:650}
@container(max-width:410px){
  .forecast th,.forecast td{font-size:12px;padding:7px 2px}
  .forecast tr>:first-child{width:35%;padding-left:10px}
  .current{padding:14px;gap:8px 14px}
  .current strong{font-size:27px}
  .current b{font-size:15px}
  .current svg{width:26%}
  .levels{padding:13px}
  .observation{grid-template-columns:minmax(0,1fr)}
  .observation strong,.observation span{grid-area:auto}
}
@container(max-width:318px){
  .current svg{display:none}
  .forecast th,.forecast td{font-size:11px}
  .forecast tr>:first-child{padding-left:7px;width:32%}
}
</style>
