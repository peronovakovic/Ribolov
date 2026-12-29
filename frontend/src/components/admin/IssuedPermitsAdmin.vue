<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { ApiError, dateLabel, instantOrNull } from '../../shared/api/admin'
import type { Page } from '../../shared/api/admin'
import { amountLabel } from '../../shared/api/membership'
import { calendarDate, identityStatuses } from '../../shared/api/people'
import { durations } from '../../shared/api/permits'
import { coverages, issuedPermitsRequest, permitStates, verdicts } from '../../shared/api/issuedPermits'
import type { PermitArea, PermitBan, PermitCheck, PermitDetails, PermitState, PermitView } from '../../shared/api/issuedPermits'
import PermitDocument from '../PermitDocument.vue'
import PeopleAdmin from './PeopleAdmin.vue'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Form = '' | 'check' | 'details' | 'person' | 'document' | 'revoke' | 'replace'
const rows = ref<PermitView[]>([])
const search = ref('')
const stateFilter = ref<PermitState | ''>('')
const page = ref(0)
const hasNext = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const details = ref<PermitDetails>()
const result = ref<PermitCheck>()
const areas = ref<PermitArea[]>([])
const fields = reactive({ number: '', areaId: '', at: '', reason: '' })
let controller: AbortController | undefined
const isAdministrator = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
const current = computed(() => details.value?.permit)
// A permit that has not ended may be revoked; an ended one stays as it was.
const revocable = computed(() => current.value?.state === 'UPCOMING' || current.value?.state === 'VALID')
// DOZ-12: a replacement carries the name corrected in the register onto a new permit.
const keptName = computed(() => current.value ? current.value.person.firstName + ' ' + current.value.person.lastName : '')
const renamed = computed(() => !!current.value && current.value.holder !== keptName.value)
// The replacement starts when the replaced permit does, or at once if that has passed.
const replacementStart = computed(() => current.value && Date.parse(current.value.startsAt) > Date.now() ? dateLabel(current.value.startsAt) : 'trenutka zamjene')
// Valid for the chosen area is positive; active without a chosen area confirms nothing about the location.
const tone = computed(() => result.value?.verdict === 'VALID' ? 'positive' : result.value?.verdict === 'VALID_AREA_NOT_CHOSEN' ? 'neutral' : 'negative')

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Radnja nije uspjela.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
function reset() { error.value = ''; success.value = ''; reauthenticate.value = false }
async function load() {
  controller?.abort()
  controller = new AbortController()
  const request = controller
  loading.value = true; error.value = ''; reauthenticate.value = false
  try {
    const path = '?page=' + page.value + '&search=' + encodeURIComponent(search.value) + (stateFilter.value ? '&state=' + stateFilter.value : '')
    const data = await issuedPermitsRequest<Page<PermitView>>(props.context.id, path, 'GET', undefined, request.signal)
    if (request.signal.aborted) return
    rows.value = data.items; hasNext.value = data.hasNext
  } catch (cause) { if (!request.signal.aborted) failure(cause) }
  finally { if (!request.signal.aborted) loading.value = false }
}
async function checkForm(number = '') {
  reset(); details.value = undefined; result.value = undefined
  Object.assign(fields, { number, at: '' })
  form.value = 'check'
  if (!areas.value.length) {
    try { areas.value = await issuedPermitsRequest<PermitArea[]>(props.context.id, '/areas') }
    catch (cause) { failure(cause) }
  }
}
async function check() {
  if (busy.value) return
  busy.value = true; emit('busy', true); reset(); result.value = undefined
  try {
    const at = instantOrNull(fields.at)
    const path = '/check?number=' + encodeURIComponent(fields.number.trim()) + (fields.areaId ? '&areaId=' + fields.areaId : '')
      + (at ? '&at=' + encodeURIComponent(at) : '')
    result.value = await issuedPermitsRequest<PermitCheck>(props.context.id, path)
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
async function open(id: string) {
  reset(); form.value = 'details'; details.value = undefined; result.value = undefined
  try { details.value = await issuedPermitsRequest<PermitDetails>(props.context.id, '/' + id) }
  catch (cause) { failure(cause) }
}
async function refresh() {
  const id = current.value?.id
  await load()
  if (id) await open(id); else if (form.value !== 'check') form.value = ''
}
function revokeForm() { reset(); fields.reason = ''; form.value = 'revoke' }
function replaceForm() { reset(); fields.reason = ''; form.value = 'replace' }
async function revoke() {
  const item = current.value
  if (busy.value || !item) return
  busy.value = true; emit('busy', true); reset()
  try {
    if (form.value === 'replace') {
      details.value = await issuedPermitsRequest<PermitDetails>(props.context.id, '/' + item.id + '/replacement', 'POST', { reason: fields.reason })
      success.value = 'Dozvola ' + item.number + ' je opozvana i zamijenjena dozvolom ' + details.value.permit.number + ' na ime ' + details.value.permit.holder + '.'
    } else {
      details.value = await issuedPermitsRequest<PermitDetails>(props.context.id, '/' + item.id + '/revocation', 'POST', { reason: fields.reason })
      success.value = 'Dozvola ' + item.number + ' je opozvana i više ne važi.'
    }
    form.value = 'details'
    await load()
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
function print() { window.print() }
function period(item: Pick<PermitView, 'startsAt' | 'endsAt'>): string { return dateLabel(item.startsAt) + ' – ' + dateLabel(item.endsAt) }
function banLine(item: PermitBan): string {
  return item.area.name + ' · od ' + dateLabel(item.from) + (item.until ? ' do ' + dateLabel(item.until) : ' do daljnjeg') + ' · ' + item.reason
}
onMounted(() => { void load() })
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Izdate dozvole">
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else-if="form !== 'check'" class="text-button" :disabled="busy" @click="refresh">Osvježi pregled</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <form class="search-row" @submit.prevent="page = 0; load()">
        <input v-model="search" aria-label="Pretraga dozvola" placeholder="Broj dozvole ili ime i prezime" maxlength="200" :disabled="busy">
        <select v-model="stateFilter" aria-label="Stanje dozvole" :disabled="busy" @change="page = 0; load()"><option value="">Sva stanja</option>
          <option v-for="(label, state) in permitStates" :key="state" :value="state">{{ label }}</option></select>
        <button class="secondary compact" :disabled="busy || loading">Pretraži</button>
      </form>
      <button class="primary compact" :disabled="busy" @click="checkForm()">Provjeri dozvolu</button>
    </div>

    <!-- People have no tab of their own; a corrected name and the new identity check are made from the permit. -->
    <PeopleAdmin v-if="form === 'person' && current" :context="context" :person-id="current.person.id" back-label="Nazad na dozvolu"
      @close="details && open(details.permit.id)" @busy="busy = $event; emit('busy', $event)" />
    <section v-else-if="form" class="editor" aria-label="Dozvola">
      <form v-if="form === 'check'" @submit.prevent="check">
        <fieldset :disabled="busy">
          <h3>Provjera dozvole</h3>
          <p>Provjerava se dozvola ovog udruženja po broju. Izaberite područje da bi se potvrdilo važenje na lokaciji; bez izbora vremena provjerava se trenutno stanje.</p>
          <div class="form-columns">
            <label>Broj dozvole<input v-model="fields.number" required maxlength="20" placeholder="2026-000123" pattern="\s*\d{4}-\d{6}\s*" autocomplete="off" inputmode="numeric"></label>
            <label>Područje<select v-model="fields.areaId"><option value="">Bez izbora područja</option>
              <option v-for="item in areas" :key="item.id" :value="item.id">{{ item.name }}</option></select></label>
          </div>
          <label>Vrijeme ribolova<input v-model="fields.at" type="datetime-local"><small>Opciono. Prazno polje znači sada.</small></label>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Provjera…' : 'Provjeri' }}</button>
            <button type="button" class="secondary compact" @click="form = ''; result = undefined">Zatvori</button></div>
        </fieldset>
        <div v-if="result" class="check-result" :class="tone" role="status" aria-live="polite">
          <p class="check-verdict"><strong>{{ verdicts[result.verdict] }}</strong><span>{{ result.message }}</span></p>
          <ul class="history-list">
            <li><strong>Dozvola broj {{ result.permit.number }} · {{ permitStates[result.permit.state] }}</strong>
              <span>{{ result.permit.product.name }} · {{ period(result.permit) }}</span>
              <span v-if="result.permit.revokedAt">Opozvana {{ dateLabel(result.permit.revokedAt) }} · {{ result.revokedBy }} · Razlog: {{ result.revocationReason }}</span></li>
            <li><strong>Nosilac {{ result.permit.holder }}</strong>
              <span>Rođen/a {{ calendarDate(result.permit.person.birthDate) }} · identitet: {{ identityStatuses[result.permit.person.identityStatus].toLowerCase() }}</span>
              <span>Uporedite ime i datum rođenja s ličnim dokumentom ribolovca.</span></li>
            <li><strong>{{ result.area ? result.area.name : 'Lokacija' }}</strong><span>{{ coverages[result.coverage] }}</span>
              <span>Dozvola pokriva: {{ result.permit.product.areas.map(area => area.name).join(', ') }}</span></li>
            <li><strong>Zabrane ribolova</strong>
              <span v-if="!result.bans.length">{{ result.area ? 'Nema zabrane na izabranom području u to vrijeme.' : 'Nema zabrane na područjima dozvole u to vrijeme.' }}</span>
              <span v-for="item in result.bans" :key="item.area.id + item.from">{{ banLine(item) }}</span></li>
            <li><strong>Provjereno za {{ dateLabel(result.at) }}</strong><span>Podaci servera od {{ dateLabel(result.checkedAt) }}</span></li>
          </ul>
          <button type="button" class="text-button" :disabled="busy" @click="open(result.permit.id)">Otvori dozvolu</button>
        </div>
      </form>

      <template v-else-if="form === 'details'">
        <template v-if="details && current">
          <h3>Dozvola broj {{ current.number }} · {{ permitStates[current.state] }}</h3>
          <ul class="history-list">
            <li><strong>Nosilac {{ current.holder }}</strong><span>Rođen/a {{ calendarDate(current.person.birthDate) }}</span>
              <span v-if="current.holder !== current.person.firstName + ' ' + current.person.lastName">U evidenciji sada: {{ current.person.firstName }} {{ current.person.lastName }}</span>
              <button type="button" class="text-button" :disabled="busy" @click="form = 'person'">Podaci o osobi</button></li>
            <li><strong>{{ current.product.name }}</strong><span>{{ durations[current.product.duration] }} · {{ current.product.areas.map(area => area.name).join(', ') }}</span></li>
            <li><strong>Važi od {{ dateLabel(current.startsAt) }} do {{ dateLabel(current.endsAt) }}</strong><span>Iznos: {{ amountLabel(current.amount) }}</span></li>
            <li><strong>Izdata</strong><span>{{ dateLabel(current.issuedAt) }} · {{ details.issuedBy }}</span></li>
            <li v-if="current.revokedAt" class="revocation"><strong>Opozvana</strong><span>{{ dateLabel(current.revokedAt) }} · {{ details.revokedBy }}</span>
              <span>Razlog: {{ details.revocationReason }}</span></li>
            <li v-if="details.replaces || details.replacedBy"><strong>Zamjena</strong>
              <span v-if="details.replaces">Zamjena za dozvolu <button type="button" class="text-button" :disabled="busy" @click="open(details.replaces.id)">{{ details.replaces.number }}</button></span>
              <span v-if="details.replacedBy">Zamijenjena dozvolom <button type="button" class="text-button" :disabled="busy" @click="open(details.replacedBy.id)">{{ details.replacedBy.number }}</button></span></li>
            <li v-if="details.terms"><strong>Uslovi</strong><span>{{ details.terms }}</span></li>
          </ul>
          <div class="editor-actions">
            <button class="primary compact" :disabled="busy" @click="checkForm(current.number)">Provjeri</button>
            <button v-if="revocable" class="secondary compact" :disabled="busy" @click="reset(); form = 'document'">Dokument za štampu</button>
            <button v-if="isAdministrator && revocable && renamed" class="secondary compact" :disabled="busy || current.person.identityStatus !== 'VERIFIED'"
              @click="replaceForm">Zamijeni dozvolu</button>
            <button v-if="isAdministrator && revocable" class="secondary compact" :disabled="busy" @click="revokeForm">Opozovi dozvolu</button>
            <button class="secondary compact" @click="form = ''; details = undefined">Zatvori</button>
          </div>
          <small v-if="!isAdministrator && revocable">Dozvolu opoziva i zamjenjuje administrator udruženja.</small>
          <small v-else-if="revocable && renamed && current.person.identityStatus !== 'VERIFIED'">Ime je ispravljeno u evidenciji. Prije zamjene dozvole identitet osobe se ponovo provjerava u podacima o osobi.</small>
          <small v-else-if="revocable && !renamed">Zamjena dozvole prenosi ispravljeno ime na novu dozvolu; ime se prvo ispravlja u podacima o osobi.</small>
        </template>
        <p v-else-if="!error" role="status">Učitavanje dozvole…</p>
      </template>

      <template v-else-if="details && current && form === 'document'">
        <h3>Dokument dozvole broj {{ current.number }}</h3>
        <p>Primjerak za nosioca, s istim brojem i QR kodom (DOZ-13). Štampa ne stvara novu dozvolu, pa se izgubljeni papir samo ponovo štampa.</p>
        <PermitDocument :permit="current" :issuer="context.organization?.name ?? ''" :terms="details.terms" />
        <div class="editor-actions">
          <button class="primary compact" @click="print">Štampaj</button>
          <button class="secondary compact" @click="form = 'details'">Nazad</button>
        </div>
        <Teleport to="body"><div class="print-sheet"><PermitDocument :permit="current" :issuer="context.organization?.name ?? ''" :terms="details.terms" /></div></Teleport>
      </template>

      <form v-else-if="current && form === 'replace'" @submit.prevent="revoke">
        <fieldset :disabled="busy">
          <h3>Zamjena dozvole broj {{ current.number }}</h3>
          <p>{{ current.product.name }} · {{ period(current) }} · {{ amountLabel(current.amount) }}</p>
          <ul class="history-list">
            <li><strong>Na dozvoli</strong><span>{{ current.holder }}</span></li>
            <li><strong>Na novoj dozvoli</strong><span>{{ keptName }} · identitet: {{ identityStatuses[current.person.identityStatus].toLowerCase() }}</span></li>
          </ul>
          <div class="admin-notice error"><p>Dozvola {{ current.number }} se odmah opoziva, a izdaje se nova dozvola s novim brojem: ista dozvola i područja, isti kraj važenja i ista uplata, bez nove naplate.
            Nova dozvola važi od {{ replacementStart }}. Zamjena se ne može poništiti.</p></div>
          <label>Razlog zamjene<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea><small>Razlog se upisuje kao razlog opoziva stare dozvole i vidljiv je u njenoj provjeri.</small></label>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Zamjena…' : 'Potvrdi zamjenu' }}</button>
            <button type="button" class="secondary compact" @click="reset(); form = 'details'">Odustani</button></div>
        </fieldset>
      </form>

      <form v-else-if="current" @submit.prevent="revoke">
        <fieldset :disabled="busy">
          <h3>Opoziv dozvole broj {{ current.number }} · {{ current.holder }}</h3>
          <p>{{ current.product.name }} · {{ period(current) }} · {{ amountLabel(current.amount) }}</p>
          <div class="admin-notice error"><p>Dozvola prestaje da važi odmah, na svim područjima, i provjera će je prikazivati kao opozvanu. Opoziv se ne može poništiti.
            Plaćeni iznos se ovim ne vraća. Povrat se vodi na zahtjevu za dozvolu i sam opoziva dozvolu kada se odobri.
            Ribolovac s povezanim nalogom vidi opoziv u portalu. Sistem pokušava poslati obavještenje na potvrđenu adresu e-pošte.
            Za ispravljeno ime koristite zamjenu dozvole.</p></div>
          <label>Razlog opoziva<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea><small>Razlog je vidljiv u provjeri dozvole.</small></label>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Opoziv…' : 'Potvrdi opoziv' }}</button>
            <button type="button" class="secondary compact" @click="reset(); form = 'details'">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <p v-if="loading" role="status">Učitavanje dozvola…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Dozvole koje je izdalo izabrano udruženje</caption><thead><tr><th>Broj</th><th>Nosilac</th><th>Dozvola</th><th>Stanje</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in rows" :key="item.id" :class="{ 'permit-revoked': item.state === 'REVOKED' }"><td class="identifier">{{ item.number }}</td>
          <td><strong>{{ item.holder }}</strong><small>Rođen/a {{ calendarDate(item.person.birthDate) }}</small></td>
          <td>{{ item.product.name }}<small>{{ period(item) }}</small></td>
          <td>{{ permitStates[item.state] }}<small v-if="item.revokedAt">{{ dateLabel(item.revokedAt) }}</small></td>
          <td class="row-actions"><button class="text-button" :disabled="busy" @click="open(item.id)">Otvori</button></td></tr>
        <tr v-if="!rows.length"><td colspan="5">{{ search || stateFilter ? 'Nema dozvola koje odgovaraju pretrazi.' : 'Udruženje još nema izdatih dozvola.' }}</td></tr>
      </tbody></table>
    </div>
    <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || busy" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || busy" @click="page++; load()">Sljedeća</button></div>
  </section>
</template>
