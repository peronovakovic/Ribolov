<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import { amountInput, amountLabel, shiftDate } from '../../shared/api/membership'
import { calendarDate } from '../../shared/api/people'
import { businessDay, durationLabel, durations, offerLabel, permitRequest, productStates, purposes, versionStates } from '../../shared/api/permits'
import type { CoverageArea, Duration, PermitProduct, ProductVersion, Purpose } from '../../shared/api/permits'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Form = '' | 'details' | 'create' | 'draft' | 'publish' | 'retire'
const isAdministrator = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
const products = ref<PermitProduct[]>([])
const loading = ref(true)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const product = ref<PermitProduct>()
const coverage = ref<CoverageArea[]>([])
const coverageLoading = ref(false)
const fields = reactive({ name: '', purpose: 'STANDARD' as Purpose, membershipRequired: true, price: '', exemptionBasis: '', duration: 'DAY' as Duration,
  maxDays: '', firstDay: '', lastDay: '', terms: '', areaIds: [] as string[] })
const today = businessDay(new Date())
const draft = computed(() => product.value?.versions.find(item => item.state === 'DRAFT'))
const hasPublished = computed(() => product.value?.versions.some(item => item.state !== 'DRAFT') ?? false)
// A price of zero makes the permit free, which needs the basis of the exemption.
const free = computed(() => /^0{1,8}([.,]0{1,2})?$/.test(fields.price.trim()))
// Areas of the draft that the association no longer manages stay listed, so that they can be removed.
const areaChoices = computed(() => {
  const known = new Set(coverage.value.map(item => item.id))
  const missing = (form.value === 'draft' ? draft.value?.areas ?? [] : []).filter(item => !known.has(item.id))
  return [...coverage.value.map(item => ({ id: item.id, name: item.name, note: jurisdictionNote(item) })),
    ...missing.map(item => ({ id: item.id, name: item.name, note: 'Udruženje više nema nadležnost nad ovim područjem; uklonite ga.' }))]
})
const submitLabel = computed(() => form.value === 'publish' ? 'Potvrdi objavu' : form.value === 'retire' ? 'Potvrdi povlačenje' : 'Sačuvaj nacrt')
let controller: AbortController | undefined

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Radnja nije uspjela.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
function reset() { error.value = ''; success.value = ''; reauthenticate.value = false }
async function load() {
  controller?.abort()
  controller = new AbortController()
  const current = controller
  loading.value = true; error.value = ''; reauthenticate.value = false
  try {
    const data = await permitRequest<PermitProduct[]>(props.context.id, '', 'GET', undefined, current.signal)
    if (!current.signal.aborted) products.value = data
  } catch (cause) { if (!current.signal.aborted) failure(cause) }
  finally { if (!current.signal.aborted) loading.value = false }
}
async function loadCoverage() {
  coverageLoading.value = true
  try { coverage.value = await permitRequest<CoverageArea[]>(props.context.id, '/areas') }
  catch (cause) { failure(cause) }
  finally { coverageLoading.value = false }
}
async function refresh() {
  const id = product.value?.id
  form.value = ''
  await load()
  if (id) await open(id)
}
async function open(id: string) {
  reset(); form.value = 'details'; product.value = undefined
  try { product.value = await permitRequest<PermitProduct>(props.context.id, '/' + id) }
  catch (cause) { failure(cause) }
}
/** The last day of jurisdiction is the day before it ends, because an offer ends at the start of a day. */
function jurisdictionNote(area: CoverageArea): string {
  return 'Nadležnost udruženja ' + area.jurisdictions.map(item => {
    const first = businessDay(item.validFrom), last = item.validUntil ? shiftDate(businessDay(item.validUntil), -1) : ''
    return (first > today ? 'od ' + calendarDate(first) + ' ' : '') + (last ? 'do ' + calendarDate(last) : 'bez krajnjeg roka')
  }).join('; ')
}
function priceLabel(version: ProductVersion): string {
  return Number(version.price) === 0 ? 'Besplatna · osnov: ' + version.exemptionBasis : amountLabel(version.price)
}
function fill(version?: ProductVersion) {
  Object.assign(fields, version ? { name: version.name, purpose: version.purpose, membershipRequired: version.membershipRequired,
    price: version.price.replace('.', ','), exemptionBasis: version.exemptionBasis ?? '', duration: version.duration,
    maxDays: version.maxDays ? String(version.maxDays) : '', firstDay: version.validFrom, lastDay: version.validUntil ? shiftDate(version.validUntil, -1) : '',
    terms: version.terms ?? '', areaIds: version.areas.map(item => item.id) }
    : { name: '', purpose: 'STANDARD', membershipRequired: true, price: '', exemptionBasis: '', duration: 'DAY', maxDays: '', firstDay: today, lastDay: '',
      terms: '', areaIds: [] })
}
function createForm() { reset(); product.value = undefined; fill(); form.value = 'create'; void loadCoverage() }
function draftForm() { reset(); fill(draft.value); form.value = 'draft'; void loadCoverage() }
function confirmForm(value: 'publish' | 'retire') { reset(); form.value = value }
function cancel() { error.value = ''; reauthenticate.value = false; form.value = product.value ? 'details' : '' }
/** The form shows the last day of the offer; the API takes the first day that is no longer offered. */
function offer() {
  return { name: fields.name, purpose: fields.purpose, membershipRequired: fields.membershipRequired, price: amountInput(fields.price),
    exemptionBasis: free.value ? fields.exemptionBasis || null : null, duration: fields.duration,
    maxDays: fields.duration === 'DATE_RANGE' ? Number(fields.maxDays) : null, validFrom: fields.firstDay,
    validUntil: fields.lastDay ? shiftDate(fields.lastDay, 1) : null, terms: fields.terms || null, areaIds: fields.areaIds }
}
/** A new version starts as a copy of the latest published one, from the next possible day. */
async function newVersion() {
  const item = product.value
  if (!item || busy.value) return
  busy.value = true; emit('busy', true); reset()
  try {
    product.value = await permitRequest<PermitProduct>(props.context.id, '/' + item.id + '/draft', 'POST')
    draftForm()
    success.value = 'Nacrt nove verzije je pripremljen iz posljednje objavljene verzije.'
    void load()
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
async function save() {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  try {
    const item = product.value, current = draft.value
    if (form.value === 'create') {
      product.value = await permitRequest<PermitProduct>(props.context.id, '', 'POST', offer())
      success.value = 'Nacrt je sačuvan. Operateri vide proizvod kada objavite verziju.'
    } else if (form.value === 'draft' && item && current) {
      product.value = await permitRequest<PermitProduct>(props.context.id, '/' + item.id + '/draft', 'PUT', { version: current.version, ...offer() })
      success.value = 'Nacrt je sačuvan.'
    } else if (form.value === 'publish' && item && current) {
      product.value = await permitRequest<PermitProduct>(props.context.id, '/' + item.id + '/draft/publication', 'POST', { version: current.version })
      success.value = 'Verzija je objavljena i više se ne mijenja.'
    } else if (form.value === 'retire' && item) {
      product.value = await permitRequest<PermitProduct>(props.context.id, '/' + item.id + '/retire', 'POST', { version: item.version })
      success.value = 'Proizvod je povučen iz prodaje.'
    }
    form.value = 'details'
    await load()
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
/** The version in force today, otherwise the next one, otherwise the latest. */
function shown(item: PermitProduct): ProductVersion | undefined {
  return item.versions.find(version => version.state === 'CURRENT') ?? item.versions.find(version => version.state === 'UPCOMING')
    ?? item.versions.filter(version => version.state !== 'DRAFT').at(-1) ?? item.versions[0]
}
onMounted(() => { void load() })
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Katalog dozvola">
    <p class="scope-label">{{ roleNames[context.role] }} · {{ context.organization?.name }}</p>
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="busy" @click="refresh">Osvježi katalog</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <p>{{ isAdministrator ? 'Nova verzija proizvoda je nacrt dok je ne objavite. Objavljena verzija se ne mijenja; promjena cijene ili uslova je nova verzija.'
        : 'Prikazane su objavljene verzije. Katalog uređuje administrator udruženja.' }}</p>
      <button v-if="isAdministrator" class="primary compact" :disabled="busy" @click="createForm">Novi proizvod</button>
    </div>

    <section v-if="form" class="editor" aria-label="Proizvod dozvole">
      <template v-if="form === 'details'">
        <template v-if="product">
          <h3>{{ product.name }} · {{ productStates[product.state] }}</h3>
          <p v-if="product.retiredAt">Povučen iz prodaje {{ dateLabel(product.retiredAt) }} ({{ product.retiredBy }}). Objavljene verzije ostaju u historiji.</p>
          <ul class="history-list version-list">
            <li v-for="version in product.versions" :key="version.id" :class="{ draft: version.state === 'DRAFT' }">
              <strong>{{ versionStates[version.state] }} · {{ offerLabel(version.validFrom, version.effectiveUntil) }}</strong>
              <span>{{ version.name }} · {{ purposes[version.purpose] }} · {{ durationLabel(version) }}</span>
              <span>{{ priceLabel(version) }} · {{ version.membershipRequired ? 'samo za članove udruženja' : 'i za osobe koje nisu članovi udruženja' }}</span>
              <span>Područja: {{ version.areas.map(area => area.name).join(', ') }}</span>
              <span v-if="version.terms">Uslovi korištenja: {{ version.terms }}</span>
              <span v-if="version.state !== 'DRAFT' && version.effectiveUntil && version.effectiveUntil !== version.validUntil">Od {{ calendarDate(version.effectiveUntil) }} važi naredna verzija.</span>
              <small>{{ version.publishedAt ? 'Objavio/la ' + version.publishedBy + ', ' + dateLabel(version.publishedAt) : 'Pripremio/la ' + version.createdBy + ', ' + dateLabel(version.createdAt) }}</small>
            </li>
          </ul>
          <div class="editor-actions">
            <template v-if="isAdministrator && !product.retiredAt">
              <template v-if="draft">
                <button class="primary compact" :disabled="busy" @click="confirmForm('publish')">Objavi nacrt</button>
                <button class="secondary compact" :disabled="busy" @click="draftForm">Uredi nacrt</button>
              </template>
              <button v-else-if="hasPublished" class="primary compact" :disabled="busy" @click="newVersion">Nova verzija</button>
              <button class="secondary compact" :disabled="busy" @click="confirmForm('retire')">Povuci iz prodaje</button>
            </template>
            <button class="secondary compact" @click="form = ''">Zatvori</button>
          </div>
        </template>
        <p v-else-if="!error" role="status">Učitavanje proizvoda…</p>
      </template>
      <form v-else @submit.prevent="save">
        <fieldset :disabled="busy">
          <template v-if="form === 'create' || form === 'draft'">
            <h3>{{ form === 'create' ? 'Novi proizvod dozvole' : 'Nacrt verzije · ' + product?.name }}</h3>
            <p>{{ form === 'create' ? 'Proizvod nastaje kao nacrt koji vidi samo administrator.' : 'Nacrt se mijenja do objave; objavljene verzije ostaju kakve jesu.' }}</p>
            <label>Naziv dozvole<input v-model="fields.name" required maxlength="120" autocomplete="off"></label>
            <div class="form-columns">
              <label>Namjena<select v-model="fields.purpose"><option v-for="(label, value) in purposes" :key="value" :value="value">{{ label }}</option></select></label>
              <label>Trajanje<select v-model="fields.duration"><option v-for="(label, value) in durations" :key="value" :value="value">{{ label }}</option></select></label>
            </div>
            <label v-if="fields.duration === 'DATE_RANGE'">Najviše dana<input v-model="fields.maxDays" type="number" min="2" max="365" required>
              <small>Kupac bira uzastopne dane, najviše ovoliko.</small></label>
            <label class="checkbox"><input v-model="fields.membershipRequired" type="checkbox"> Dozvolu kupuju samo članovi udruženja</label>
            <div class="form-columns">
              <label>Cijena (KM)<input v-model="fields.price" required inputmode="decimal" pattern="\d{1,8}([.,]\d{1,2})?" maxlength="11" autocomplete="off">
                <small>Na primjer 15 ili 15,50. Besplatna dozvola ima cijenu 0.</small></label>
              <label v-if="free">Osnov oslobađanja<input v-model="fields.exemptionBasis" required maxlength="500" autocomplete="off">
                <small>Na primjer odluka skupštine udruženja.</small></label>
            </div>
            <div class="form-columns">
              <label>Prvi dan ponude<input v-model="fields.firstDay" type="date" required :min="today"></label>
              <label>Posljednji dan ponude<input v-model="fields.lastDay" type="date" :min="fields.firstDay">
                <small>Prazno polje znači bez krajnjeg roka. Kasnije objavljena verzija svakako zamjenjuje ovu od svog prvog dana.</small></label>
            </div>
            <fieldset class="area-choice">
              <legend>Područja koja dozvola obuhvata</legend>
              <p v-if="coverageLoading" role="status">Učitavanje područja…</p>
              <template v-else>
                <label v-for="area in areaChoices" :key="area.id" class="checkbox"><input v-model="fields.areaIds" type="checkbox" :value="area.id">
                  <span>{{ area.name }}<small>{{ area.note }}</small></span></label>
                <p v-if="!areaChoices.length">Udruženje nema područja u nadležnosti. Nadležnost dodjeljuje sistemski administrator.</p>
              </template>
              <small>Svako područje mora biti u nadležnosti udruženja za cijelu ponudu.</small>
            </fieldset>
            <label>Uslovi korištenja<textarea v-model="fields.terms" maxlength="4000" rows="3"></textarea><small>Opciono.</small></label>
          </template>
          <template v-if="form === 'publish' && draft">
            <h3>Objava verzije · {{ draft.name }}</h3>
            <p>Ponuda {{ offerLabel(draft.validFrom, draft.validUntil) }} · {{ priceLabel(draft) }} · {{ durationLabel(draft) }} · područja: {{ draft.areas.map(area => area.name).join(', ') }}.</p>
            <p>Objavljena verzija se više ne mijenja. Promjena cijene ili uslova je nova verzija s kasnijim prvim danom, koja ovu zamjenjuje od tog dana.</p>
          </template>
          <template v-if="form === 'retire' && product">
            <h3>Povlačenje iz prodaje · {{ product.name }}</h3>
            <p>Povučen proizvod se više ne nudi i ne dobija nove verzije. Objavljene verzije ostaju u historiji. Povlačenje se ne može poništiti.</p>
          </template>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : submitLabel }}</button><button type="button" class="secondary compact" @click="cancel">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <p v-if="loading" role="status">Učitavanje kataloga…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Proizvodi dozvola izabranog udruženja</caption><thead><tr><th>Proizvod</th><th>Stanje</th><th>Cijena i trajanje</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in products" :key="item.id"><td><strong>{{ item.name }}</strong><small v-if="shown(item)">{{ purposes[shown(item)!.purpose] }}</small></td>
          <td>{{ productStates[item.state] }}<small v-if="shown(item)">{{ offerLabel(shown(item)!.validFrom, shown(item)!.effectiveUntil) }}</small></td>
          <td><template v-if="shown(item)">{{ priceLabel(shown(item)!) }}<small>{{ durationLabel(shown(item)!) }}</small></template></td>
          <td class="row-actions"><button class="text-button" :disabled="busy" @click="open(item.id)">Otvori</button></td></tr>
        <tr v-if="!products.length"><td colspan="4">{{ isAdministrator ? 'Udruženje još nema proizvoda dozvola.' : 'Udruženje još nema objavljenih dozvola.' }}</td></tr>
      </tbody></table>
    </div>
  </section>
</template>
