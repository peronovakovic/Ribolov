<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import type { Page } from '../../shared/api/admin'
import { businessToday, newOperationKey, obligationRequest, obligationStates, paymentMethods } from '../../shared/api/billing'
import type { Obligation, ObligationDetails, ObligationState, Payment, PaymentMethod } from '../../shared/api/billing'
import { amountInput, amountLabel, membershipStatuses, shiftDate } from '../../shared/api/membership'
import { calendarDate } from '../../shared/api/people'

const props = defineProps<{ context: AccessContext; initial?: string }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Form = '' | 'details' | 'payment' | 'reverse' | 'exempt' | 'close'
const isAdministrator = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
const rows = ref<Obligation[]>([])
const search = ref('')
// Unsettled fees are the everyday work, so they are listed first.
const stateFilter = ref<ObligationState | ''>('UNSETTLED')
const page = ref(0)
const hasNext = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const details = ref<ObligationDetails>()
const editPayment = ref<Payment>()
const fields = reactive({ method: 'CASH' as PaymentMethod, amount: '', collectedOn: '', reference: '', note: '', reason: '' })
// One key per payment form: a repeated submission of the same form returns the payment already recorded.
let operationKey = ''
let controller: AbortController | undefined
const today = businessToday()
const current = computed(() => details.value?.obligation)
const submitLabel = computed(() => ({ payment: 'Evidentiraj uplatu', reverse: 'Potvrdi storno', exempt: 'Potvrdi oslobađanje', close: 'Potvrdi zatvaranje' } as Record<string, string>)[form.value] ?? 'Sačuvaj')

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
    const data = await obligationRequest<Page<Obligation>>(props.context.id, path, 'GET', undefined, request.signal)
    if (request.signal.aborted) return
    rows.value = data.items; hasNext.value = data.hasNext
  } catch (cause) { if (!request.signal.aborted) failure(cause) }
  finally { if (!request.signal.aborted) loading.value = false }
}
function period(item: Obligation): string {
  return calendarDate(item.membership.startDate) + ' – ' + calendarDate(shiftDate(item.membership.endDate, -1))
}
function stateNote(item: Obligation): string {
  if (item.overdue) return 'Rok je prošao'
  if (item.state === 'UNSETTLED') return 'Rok ' + calendarDate(item.dueDate)
  return item.activeMembership ? 'Članstvo je danas aktivno' : ''
}
function paymentLine(item: Payment): string {
  return amountLabel(item.amount) + ' · ' + paymentMethods[item.method] + ' · naplaćeno ' + calendarDate(item.collectedOn)
    + ' · ' + (item.method === 'CASH' ? 'potvrda ' : 'referenca ') + item.reference
}
async function open(id: string) {
  reset(); form.value = 'details'; details.value = undefined
  try { details.value = await obligationRequest<ObligationDetails>(props.context.id, '/' + id) }
  catch (cause) { failure(cause) }
}
async function refresh() {
  const id = current.value?.id
  await load()
  if (id) await open(id); else form.value = ''
}
function paymentForm() {
  if (!current.value) return
  reset()
  Object.assign(fields, { method: 'CASH', amount: current.value.amount.replace('.', ','), collectedOn: today, reference: '', note: '' })
  operationKey = newOperationKey(); form.value = 'payment'
}
function reverseForm(item: Payment) { reset(); editPayment.value = item; fields.reason = ''; form.value = 'reverse' }
function decisionForm(value: 'exempt' | 'close') { reset(); fields.reason = ''; form.value = value }
function cancel() { form.value = details.value ? 'details' : ''; error.value = ''; reauthenticate.value = false }
async function save() {
  const item = current.value
  if (busy.value || !item) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  try {
    const base = '/' + item.id
    if (form.value === 'payment') {
      details.value = await obligationRequest<ObligationDetails>(props.context.id, base + '/payments', 'POST', { method: fields.method,
        amount: amountInput(fields.amount), collectedOn: fields.collectedOn, reference: fields.reference, note: fields.note || null }, undefined, operationKey)
      success.value = 'Uplata je evidentirana.'
    } else if (form.value === 'reverse' && editPayment.value) {
      details.value = await obligationRequest<ObligationDetails>(props.context.id, base + '/payments/' + editPayment.value.id + '/reversal', 'POST',
        { version: editPayment.value.version, reason: fields.reason })
      success.value = 'Uplata je stornirana. Članarina je ponovo neizmirena.'
    } else if (form.value === 'exempt' || form.value === 'close') {
      details.value = await obligationRequest<ObligationDetails>(props.context.id, base + (form.value === 'exempt' ? '/exemption' : '/closure'), 'POST',
        { version: item.version, reason: fields.reason })
      success.value = 'Odluka je sačuvana.'
    }
    form.value = 'details'
    await load()
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
onMounted(() => { void load(); if (props.initial) void open(props.initial) })
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Evidencija članarina">
    <p class="scope-label">{{ roleNames[context.role] }} · {{ context.organization?.name }}</p>
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="busy" @click="refresh">Osvježi evidenciju</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <form class="search-row" @submit.prevent="page = 0; load()">
        <input v-model="search" aria-label="Pretraga članarina" placeholder="Pretraži po imenu i prezimenu" maxlength="200" :disabled="busy">
        <select v-model="stateFilter" aria-label="Stanje članarine" :disabled="busy" @change="page = 0; load()"><option value="">Sva stanja</option>
          <option v-for="(label, state) in obligationStates" :key="state" :value="state">{{ label }}</option></select>
        <button class="secondary compact" :disabled="busy || loading">Pretraži</button>
      </form>
    </div>

    <section v-if="form" class="editor" aria-label="Podaci o članarini">
      <template v-if="form === 'details'">
        <template v-if="details && current">
          <h3>{{ current.person.firstName }} {{ current.person.lastName }} · {{ current.membership.category }}</h3>
          <ul class="history-list">
            <li><strong>Članarina: {{ obligationStates[current.state] }}</strong><span v-if="stateNote(current)">{{ stateNote(current) }}</span></li>
            <li><strong>Iznos: {{ amountLabel(current.amount) }}</strong><span>Cijena pod kojom je zahtjev unesen. Rok plaćanja {{ calendarDate(current.dueDate) }}</span></li>
            <li><strong>Članstvo</strong><span>{{ period(current) }} · {{ membershipStatuses[current.membership.status] }}</span>
              <span>{{ current.activeMembership ? 'Članstvo je danas aktivno.' : 'Članstvo danas nije aktivno: aktivno je odobreno članstvo u toku perioda, s plaćenom članarinom ili oslobođenjem.' }}</span></li>
            <li><strong>Obaveza nastala</strong><span>{{ dateLabel(details.createdAt) }}, odobravanjem zahtjeva za članstvo</span></li>
            <li v-if="details.decidedAt"><strong>{{ current.state === 'EXEMPTED' ? 'Oslobađanje od plaćanja' : 'Zatvaranje obaveze' }}</strong>
              <span>{{ dateLabel(details.decidedAt) }} · {{ details.decidedBy }} · Razlog: {{ details.decisionReason }}</span></li>
            <li><strong>Uplate</strong>
              <span v-if="!details.payments.length">Nema evidentiranih uplata.</span>
              <span v-for="item in details.payments" :key="item.id" class="payment-entry" :class="{ reversed: item.reversedAt }">
                <span>{{ paymentLine(item) }}</span>
                <small>Unio/la {{ item.recordedBy }} ({{ roleNames[item.recordedByRole] }}), {{ dateLabel(item.recordedAt) }}{{ item.note ? ' · ' + item.note : '' }}</small>
                <small v-if="item.reversedAt">Stornirano {{ dateLabel(item.reversedAt) }} · {{ item.reversedBy }} · Razlog: {{ item.reversalReason }}</small>
                <button v-if="isAdministrator && !item.reversedAt" class="text-button" :disabled="busy" @click="reverseForm(item)">Storniraj</button>
              </span></li>
          </ul>
          <p v-if="!isAdministrator && current.state === 'UNSETTLED'">Oslobađanje od plaćanja, zatvaranje obaveze i storno uplate odobrava administrator udruženja.</p>
          <div class="editor-actions">
            <button v-if="current.state === 'UNSETTLED'" class="primary compact" :disabled="busy" @click="paymentForm">Evidentiraj uplatu</button>
            <template v-if="isAdministrator && current.state === 'UNSETTLED'">
              <button v-if="current.exemptionAllowed" class="secondary compact" :disabled="busy" @click="decisionForm('exempt')">Oslobodi plaćanja</button>
              <button class="secondary compact" :disabled="busy" @click="decisionForm('close')">Zatvori obavezu</button>
            </template>
            <button class="secondary compact" @click="form = ''; details = undefined">Zatvori</button>
          </div>
        </template>
        <p v-else-if="!error" role="status">Učitavanje članarine…</p>
      </template>
      <form v-else-if="current" @submit.prevent="save">
        <fieldset :disabled="busy">
          <h3>{{ form === 'payment' ? 'Uplata članarine' : form === 'reverse' ? 'Storno uplate' : form === 'exempt' ? 'Oslobađanje od plaćanja' : 'Zatvaranje obaveze' }}
            · {{ current.person.firstName }} {{ current.person.lastName }}</h3>
          <p>{{ current.membership.category }} · {{ period(current) }} · {{ amountLabel(current.amount) }}</p>
          <template v-if="form === 'payment'">
            <p>Evidentira se stvarno primljen novac: gotovina uz blagajničku potvrdu ili bankovni prenos koji se vidi na izvodu. Uplata se prima samo u punom iznosu članarine.</p>
            <div class="form-columns">
              <label>Način plaćanja<select v-model="fields.method" required><option v-for="(label, method) in paymentMethods" :key="method" :value="method">{{ label }}</option></select></label>
              <label>Iznos (KM)<input v-model="fields.amount" required inputmode="decimal" pattern="\d{1,8}([.,]\d{1,2})?" maxlength="11" autocomplete="off"></label>
            </div>
            <div class="form-columns">
              <label>Datum naplate<input v-model="fields.collectedOn" type="date" required :max="today"></label>
              <label>{{ fields.method === 'CASH' ? 'Broj blagajničke potvrde' : 'Referenca transakcije s izvoda' }}<input v-model="fields.reference" required maxlength="100" autocomplete="off">
                <small>{{ fields.method === 'CASH' ? 'Jedan broj potvrde koristi se jednom u godini.' : 'Ista referenca ne može se evidentirati dva puta.' }}</small></label>
            </div>
            <label>Napomena<textarea v-model="fields.note" maxlength="1000" rows="2"></textarea><small>Opciono.</small></label>
            <small>Ako veza pukne prije potvrde, ponovite slanje ovog obrasca: ista uplata se neće evidentirati dva puta.</small>
          </template>
          <template v-else>
            <p v-if="form === 'reverse' && editPayment">Storno služi za pogrešno unesenu uplatu: {{ paymentLine(editPayment) }}. Uplata ostaje u evidenciji s oznakom storna, a članarina ponovo postaje neizmirena. Storno se ne može poništiti.</p>
            <p v-if="form === 'exempt'">Kategorija „{{ current.membership.category }}” dopušta oslobađanje. Oslobođen član ne plaća ovu članarinu, a članstvo se smatra aktivnim kao da je plaćeno. Odluka se ne može poništiti.</p>
            <p v-if="form === 'close'">Zatvorena obaveza se više ne naplaćuje i ne vodi kao dug, ali članstvo ne čini aktivnim. Koristi se, na primjer, kada je članstvo prekinuto prije uplate. Odluka se ne može poništiti.</p>
            <label>Razlog<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          </template>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : submitLabel }}</button><button type="button" class="secondary compact" @click="cancel">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <p v-if="loading" role="status">Učitavanje članarina…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Članarine izabranog udruženja</caption><thead><tr><th>Prezime i ime</th><th>Članstvo</th><th>Iznos</th><th>Stanje</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in rows" :key="item.id"><td><strong>{{ item.person.lastName }} {{ item.person.firstName }}</strong><small>Rođen/a {{ calendarDate(item.person.birthDate) }}</small></td>
          <td>{{ item.membership.category }}<small>{{ period(item) }}</small></td><td>{{ amountLabel(item.amount) }}</td>
          <td :class="{ 'error-text': item.overdue }">{{ obligationStates[item.state] }}<small v-if="stateNote(item)">{{ stateNote(item) }}</small></td>
          <td class="row-actions"><button class="text-button" :disabled="busy" @click="open(item.id)">Otvori</button></td></tr>
        <tr v-if="!rows.length"><td colspan="5">{{ search || stateFilter ? 'Nema članarina koje odgovaraju pretrazi.' : 'Udruženje još nema članarina. Članarina nastaje odobravanjem zahtjeva za članstvo.' }}</td></tr>
      </tbody></table>
    </div>
    <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || busy" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || busy" @click="page++; load()">Sljedeća</button></div>
  </section>
</template>
