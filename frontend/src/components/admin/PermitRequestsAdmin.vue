<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import type { Page } from '../../shared/api/admin'
import { businessToday, newOperationKey, paymentMethods } from '../../shared/api/billing'
import type { PaymentMethod } from '../../shared/api/billing'
import { amountInput, amountLabel } from '../../shared/api/membership'
import { calendarDate, identityStatuses, peopleRequest } from '../../shared/api/people'
import type { Person } from '../../shared/api/people'
import { durationLabel, durations, permitRequest as catalogRequest } from '../../shared/api/permits'
import type { PermitProduct, ProductVersion } from '../../shared/api/permits'
import { paymentStates, permitRequestsRequest, refundStatuses, requestPeriod, requestStatuses } from '../../shared/api/permitRequests'
import type { PermitPayment, PermitRequestDetails, PermitRequestView, Quote, Refund, RequestStatus, Unissued } from '../../shared/api/permitRequests'
import PeopleAdmin from './PeopleAdmin.vue'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Form = '' | 'request' | 'details' | 'person' | 'approve' | 'reject' | 'cancel' | 'payment' | 'refund' | 'refundApproval' | 'refundRejection' | 'payout'
const rows = ref<PermitRequestView[]>([])
// DOZ-06: paid requests that still have no permit, the longest waiting first.
const unissued = ref<Unissued[]>([])
const search = ref('')
const statusFilter = ref<RequestStatus | ''>('')
const page = ref(0)
const hasNext = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const details = ref<PermitRequestDetails>()
const quote = ref<Quote>()
const people = ref<Person[]>([])
const morePeople = ref(false)
const peopleLoading = ref(false)
const products = ref<PermitProduct[]>([])
const catalogLoading = ref(false)
const fields = reactive({ personSearch: '', personId: '', productId: '', firstDay: '', lastDay: '', nextYear: false,
  method: 'CASH' as PaymentMethod, amount: '', collectedOn: '', paidOn: '', reference: '', note: '', reason: '' })
// One key per payment form: a repeated submission of the same form returns the payment already recorded.
let operationKey = ''
let controller: AbortController | undefined
const today = businessToday()
const nextYear = String(Number(today.slice(0, 4)) + 1)
const current = computed(() => details.value?.request)
const saleable = computed(() => products.value.filter(item => item.state === 'OFFERED' || item.state === 'UPCOMING'))
// The form asks for the days the version offered on the first day needs; the server decides on the exact version.
const version = computed<ProductVersion | undefined>(() => {
  const published = (products.value.find(item => item.id === fields.productId)?.versions ?? []).filter(item => item.state !== 'DRAFT')
  const day = fields.firstDay || today
  return published.filter(item => item.validFrom <= day).sort((x, y) => y.validFrom.localeCompare(x.validFrom))[0] ?? published[0]
})
const submitLabel = computed(() => ({ approve: 'Potvrdi odobravanje', reject: 'Potvrdi odbijanje', cancel: 'Potvrdi otkazivanje',
  payment: 'Evidentiraj uplatu', refund: 'Zatraži povrat', refundApproval: activePermit.value ? 'Odobri povrat i opozovi dozvolu' : 'Odobri povrat',
  refundRejection: 'Odbij povrat', payout: 'Evidentiraj isplatu' } as Record<string, string>)[form.value] ?? 'Sačuvaj')
const formTitle = computed(() => ({ payment: 'Uplata za dozvolu', approve: 'Odobravanje zahtjeva', reject: 'Odbijanje zahtjeva',
  cancel: 'Otkazivanje zahtjeva', refund: 'Zahtjev za povrat', refundApproval: 'Odobravanje povrata', refundRejection: 'Odbijanje povrata',
  payout: 'Isplata povrata' } as Record<string, string>)[form.value] ?? '')
// UPL-07 and ODL-14: the administrator alone requests, decides and records a refund; staff see it.
const administrator = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
// The refund that holds the payment: requested, approved or executed. A rejected one no longer does.
const openRefund = computed<Refund | undefined>(() => details.value?.settlement?.refunds.find(item => item.status !== 'REJECTED'))
const refundedPayment = computed(() => details.value?.settlement?.payments.find(item => item.id === openRefund.value?.paymentId))
// The permit in force is revoked by the approval of a refund; one that has ended is not, so its money is not returned.
const activePermit = computed(() => details.value?.permit && !details.value.permit.revokedAt ? details.value.permit : undefined)
const refundable = computed(() => {
  const item = current.value
  return administrator.value && !!item && (item.status === 'APPROVED' || item.status === 'EXPIRED' || item.status === 'ISSUED') && item.payment === 'SETTLED'
    && !openRefund.value && !(activePermit.value && Date.parse(activePermit.value.endsAt) <= Date.now())
})
// Any change of the request makes the computed price and period stale.
watch(() => [fields.personId, fields.productId, fields.firstDay, fields.lastDay, fields.nextYear], () => { quote.value = undefined })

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
    const path = '?page=' + page.value + '&search=' + encodeURIComponent(search.value) + (statusFilter.value ? '&status=' + statusFilter.value : '')
    const [data, waiting] = await Promise.all([
      permitRequestsRequest<Page<PermitRequestView>>(props.context.id, path, 'GET', undefined, request.signal),
      permitRequestsRequest<Unissued[]>(props.context.id, '/unissued', 'GET', undefined, request.signal)])
    if (request.signal.aborted) return
    rows.value = data.items; hasNext.value = data.hasNext; unissued.value = waiting
  } catch (cause) { if (!request.signal.aborted) failure(cause) }
  finally { if (!request.signal.aborted) loading.value = false }
}
async function findPeople() {
  peopleLoading.value = true
  try {
    const data = await peopleRequest<Page<Person>>(props.context.id, '?page=0&search=' + encodeURIComponent(fields.personSearch))
    people.value = data.items; morePeople.value = data.hasNext
    if (!people.value.some(item => item.id === fields.personId)) fields.personId = ''
  } catch (cause) { failure(cause) }
  finally { peopleLoading.value = false }
}
async function loadProducts() {
  catalogLoading.value = true
  try { products.value = await catalogRequest<PermitProduct[]>(props.context.id, '') }
  catch (cause) { failure(cause) }
  finally { catalogLoading.value = false }
}
function requestForm() {
  reset(); details.value = undefined; quote.value = undefined
  // The product stays, because staff usually sell the same permit one after another.
  Object.assign(fields, { personSearch: '', personId: '', firstDay: today, lastDay: today, nextYear: false })
  people.value = []; form.value = 'request'
  void loadProducts(); void findPeople()
}
function submission() {
  const duration = version.value?.duration
  const firstDay = duration === 'CALENDAR_YEAR' ? (fields.nextYear ? nextYear + '-01-01' : today) : fields.firstDay
  return { personId: fields.personId, productId: fields.productId, firstDay, lastDay: duration === 'DATE_RANGE' ? fields.lastDay : null }
}
async function open(id: string) {
  reset(); form.value = 'details'; details.value = undefined
  try { details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, '/' + id) }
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
function decisionForm(value: 'approve' | 'reject' | 'cancel') { reset(); fields.reason = ''; form.value = value }
function refundForm(value: 'refund' | 'refundApproval' | 'refundRejection' | 'payout') {
  reset()
  Object.assign(fields, { reason: '', method: 'CASH', paidOn: today, reference: '' })
  form.value = value
}
function cancelForm() { form.value = details.value ? 'details' : ''; error.value = ''; reauthenticate.value = false }
function paymentLine(item: PermitPayment): string {
  return amountLabel(item.amount) + ' · ' + paymentMethods[item.method] + ' · naplaćeno ' + calendarDate(item.collectedOn)
    + ' · ' + (item.method === 'CASH' ? 'potvrda ' : 'referenca ') + item.reference
}
function refundLine(item: Refund): string {
  return refundStatuses[item.status] + ' · ' + amountLabel(item.amount) + ' · Razlog: ' + item.reason
}
function payoutLine(item: Refund): string {
  return 'Isplaćeno ' + calendarDate(item.paidOn ?? '') + ' · ' + (item.method ? paymentMethods[item.method] : '') + ' · '
    + (item.method === 'CASH' ? 'isplatnica ' : 'referenca ') + item.reference
}
function stateNote(item: PermitRequestView): string {
  const refund = item.refund && item.refund !== 'REJECTED' ? refundStatuses[item.refund] : ''
  if (item.permitNumber) return 'Broj ' + item.permitNumber + (item.permitRevoked ? ' · opozvana' : '') + (refund ? ' · ' + refund : '')
  if (refund) return refund
  if (item.status === 'APPROVED' && item.payment) return paymentStates[item.payment]
  if (item.status === 'EXPIRED') return item.payment === 'SETTLED' ? 'Uplata evidentirana' : 'Nije plaćen u roku'
  if (item.status === 'SUBMITTED' && item.channel === 'PORTAL') return 'Poslan preko portala'
  return ''
}
async function enter() {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  try {
    // The first submission shows the price and the period; the second enters the request as shown.
    if (!quote.value) quote.value = await permitRequestsRequest<Quote>(props.context.id, '/preview', 'POST', submission())
    else {
      details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, '', 'POST', submission())
      success.value = 'Zahtjev je unesen.'; form.value = 'details'; quote.value = undefined
      await load()
    }
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
async function save() {
  const item = current.value
  if (busy.value || !item) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  try {
    const base = '/' + item.id
    if (form.value === 'payment') {
      details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, base + '/payments', 'POST', { method: fields.method,
        amount: amountInput(fields.amount), collectedOn: fields.collectedOn, reference: fields.reference, note: fields.note || null }, undefined, operationKey)
      success.value = 'Uplata je evidentirana.' + (details.value.blockers.length ? '' : ' Dozvola se sada može izdati.')
    } else if (form.value === 'approve') {
      details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, base + '/approval', 'POST', { version: item.version })
      success.value = details.value.permit ? 'Zahtjev je odobren i besplatna dozvola ' + details.value.permit.number + ' je izdata.' : 'Zahtjev je odobren.'
    } else if (form.value === 'reject' || form.value === 'cancel') {
      details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, base + (form.value === 'reject' ? '/rejection' : '/cancellation'),
        'POST', { version: item.version, reason: fields.reason })
      success.value = form.value === 'reject' ? 'Zahtjev je odbijen.' : 'Zahtjev je otkazan.'
    } else if (form.value === 'refund') {
      const inForce = activePermit.value?.number
      details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, base + '/refunds', 'POST',
        { version: item.version, reason: fields.reason })
      success.value = 'Povrat je zatražen.' + (inForce ? ' Dozvola ' + inForce + ' važi dok se povrat ne odobri.' : '')
    } else if (openRefund.value) {
      const refund = openRefund.value
      const path = base + '/refunds/' + refund.id
      if (form.value === 'refundApproval') {
        const revoked = activePermit.value?.number
        details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, path + '/approval', 'POST', { version: refund.version })
        success.value = 'Povrat je odobren' + (revoked ? ' i dozvola ' + revoked + ' je opozvana.' : '.') + ' Isplata se evidentira kada je novac vraćen.'
      } else if (form.value === 'refundRejection') {
        details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, path + '/rejection', 'POST',
          { version: refund.version, reason: fields.reason })
        success.value = 'Povrat je odbijen.'
      } else if (form.value === 'payout') {
        details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, path + '/execution', 'POST',
          { version: refund.version, method: fields.method, paidOn: fields.paidOn, reference: fields.reference })
        success.value = 'Isplata je evidentirana i obaveza je zatvorena.'
          + (details.value.request.status === 'CLOSED_WITHOUT_ISSUE' ? ' Zahtjev je zatvoren bez izdavanja.' : '')
      }
    }
    form.value = 'details'
    await load()
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
async function issue() {
  const item = current.value
  if (busy.value || !item) return
  busy.value = true; emit('busy', true); reset()
  try {
    details.value = await permitRequestsRequest<PermitRequestDetails>(props.context.id, '/' + item.id + '/permit', 'POST')
    success.value = 'Dozvola ' + details.value.permit?.number + ' je izdata.'
    await load()
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
onMounted(() => { void load() })
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Zahtjevi za dozvole">
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else-if="form !== 'request'" class="text-button" :disabled="busy" @click="refresh">Osvježi pregled</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <form class="search-row" @submit.prevent="page = 0; load()">
        <input v-model="search" aria-label="Pretraga zahtjeva" placeholder="Pretraži po imenu i prezimenu" maxlength="200" :disabled="busy">
        <select v-model="statusFilter" aria-label="Stanje zahtjeva" :disabled="busy" @change="page = 0; load()"><option value="">Sva stanja</option>
          <option v-for="(label, status) in requestStatuses" :key="status" :value="status">{{ label }}</option></select>
        <button class="secondary compact" :disabled="busy || loading">Pretraži</button>
      </form>
      <button class="primary compact" :disabled="busy" @click="requestForm">Novi zahtjev</button>
    </div>

    <section v-if="unissued.length && !form" class="unissued" aria-labelledby="unissued-heading">
      <h3 id="unissued-heading">Plaćeno, a dozvola nije izdata ({{ unissued.length }})</h3>
      <ul class="history-list">
        <li v-for="item in unissued" :key="item.request.id"><strong>{{ item.request.person.lastName }} {{ item.request.person.firstName }} · {{ item.request.product.name }}</strong>
          <span>{{ item.paidOn ? 'Uplata primljena ' + calendarDate(item.paidOn) + ' · ' : '' }}{{ item.daysWaiting === 0 ? 'čeka od danas' : 'dana čekanja: ' + item.daysWaiting }}</span>
          <span v-for="blocker in item.blockers" :key="blocker">{{ blocker }}</span>
          <button class="text-button" :disabled="busy" @click="open(item.request.id)">Otvori zahtjev</button></li>
      </ul>
    </section>

    <!-- People have no tab of their own; the identity of the applicant is checked from the request. -->
    <PeopleAdmin v-if="form === 'person' && current" :context="context" :person-id="current.person.id" back-label="Nazad na zahtjev" @close="details && open(details.request.id)"
      @busy="busy = $event; emit('busy', $event)" />
    <section v-else-if="form" class="editor" aria-label="Zahtjev za dozvolu">
      <form v-if="form === 'request'" @submit.prevent="enter">
        <fieldset :disabled="busy">
          <h3>Novi zahtjev za dozvolu</h3>
          <p>Zahtjev se unosi za osobu iz evidencije udruženja. Prije unosa sistem izračuna period i cijenu i provjeri uslove: ponudu, nadležnost nad područjima, zabrane ribolova, članstvo kada ga dozvola traži i postojeću dozvolu iste vrste.</p>
          <div class="lookup">
            <label>Osoba<select v-model="fields.personId" required><option value="">{{ people.length ? 'Odaberite osobu' : 'Nema osoba za ovu pretragu' }}</option>
              <option v-for="item in people" :key="item.id" :value="item.id">{{ item.lastName }} {{ item.firstName }} · {{ calendarDate(item.birthDate) }}{{ item.identityStatus === 'VERIFIED' ? '' : ' · identitet nije provjeren' }}</option></select></label>
            <div class="search-row">
              <input v-model="fields.personSearch" aria-label="Ime i prezime osobe za pretragu" placeholder="Pretraži osobe po imenu i prezimenu" maxlength="200" @keydown.enter.prevent="findPeople()">
              <button type="button" class="secondary compact" :disabled="peopleLoading" @click="findPeople()">Pronađi osobu</button>
            </div>
            <small>{{ morePeople ? 'Prikazan je dio osoba; suzite pretragu. ' : '' }}Zahtjev se odobrava tek kada je identitet osobe provjeren u podacima o osobi.</small>
          </div>
          <label>Dozvola<select v-model="fields.productId" required><option value="">Odaberite dozvolu</option>
            <option v-for="item in saleable" :key="item.id" :value="item.id">{{ item.name }}</option></select>
            <small v-if="!catalogLoading && !saleable.length">Udruženje nema dozvolu u prodaji. Katalog uređuje administrator udruženja.</small>
            <small v-else-if="version">{{ durationLabel(version) }}{{ version.membershipRequired ? ' · samo za članove' : '' }} · {{ version.areas.map(area => area.name).join(', ') }}</small></label>
          <template v-if="version?.duration === 'CALENDAR_YEAR'">
            <fieldset class="period-choice">
              <legend>Godina</legend>
              <label class="checkbox"><input v-model="fields.nextYear" type="radio" :value="false" name="permit-year"> Ova godina, od izdavanja do 31.12.{{ today.slice(0, 4) }}.</label>
              <label class="checkbox"><input v-model="fields.nextYear" type="radio" :value="true" name="permit-year"> Sljedeća godina, od 01.01.{{ nextYear }}.</label>
            </fieldset>
          </template>
          <div v-else-if="version" class="form-columns">
            <label>{{ version.duration === 'DAY' ? 'Dan ribolova' : 'Prvi dan' }}<input v-model="fields.firstDay" type="date" required :min="today">
              <small>Dozvola za današnji dan važi od izdavanja.</small></label>
            <label v-if="version.duration === 'DATE_RANGE'">Posljednji dan<input v-model="fields.lastDay" type="date" required :min="fields.firstDay">
              <small>Najviše {{ version.maxDays }} dana, zaključno s ovim danom.</small></label>
          </div>
          <ul v-if="quote" class="history-list" role="status">
            <li><strong>{{ quote.product.name }} · {{ quote.person.firstName }} {{ quote.person.lastName }}</strong><span>{{ requestPeriod(quote) }}</span></li>
            <li><strong>Cijena: {{ amountLabel(quote.amount) }}</strong><span v-if="quote.exemptionBasis">Besplatna dozvola: {{ quote.exemptionBasis }}. Izdaje se odmah po odobravanju.</span>
              <span v-else>Uplata se evidentira poslije odobravanja; rok je 48 sati, a najkasnije prije početka dozvole.</span></li>
            <li><strong>Područja</strong><span>{{ quote.product.areas.map(area => area.name).join(', ') }}</span></li>
            <li v-if="quote.terms"><strong>Uslovi</strong><span>{{ quote.terms }}</span></li>
          </ul>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Provjera…' : quote ? 'Unesi zahtjev' : 'Izračunaj i provjeri' }}</button>
            <button type="button" class="secondary compact" @click="form = ''; quote = undefined">Odustani</button></div>
        </fieldset>
      </form>

      <template v-else-if="form === 'details'">
        <template v-if="details && current">
          <h3>{{ current.person.firstName }} {{ current.person.lastName }} · {{ current.product.name }}</h3>
          <div v-if="details.blockers.length" class="admin-notice error" role="status">
            <p>{{ current.status === 'SUBMITTED' ? 'Zahtjev se trenutno ne može odobriti:' : 'Dozvola se trenutno ne može izdati:' }}</p>
            <p v-for="item in details.blockers" :key="item">{{ item }}</p>
          </div>
          <div v-if="details.possibleDuplicates.length" class="admin-notice error" role="status">
            <p><strong>Moguć dupli upis.</strong> U evidenciji udruženja već postoji osoba s istim imenom i datumom rođenja. Provjerite lični dokument prije nego što potvrdite identitet:</p>
            <p v-for="item in details.possibleDuplicates" :key="item.id">{{ item.lastName }} {{ item.firstName }} · rođen/a {{ calendarDate(item.birthDate) }}</p>
          </div>
          <ul class="history-list">
            <li><strong>Stanje: {{ requestStatuses[current.status] }}</strong><span v-if="current.payment">Plaćanje: {{ paymentStates[current.payment] }}</span>
              <span v-if="current.status === 'APPROVED' && current.payment === 'UNSETTLED' && current.paymentDueAt">Rok za uplatu {{ dateLabel(current.paymentDueAt) }}</span>
              <span v-if="current.expiredAt">Istekao {{ dateLabel(current.expiredAt) }}{{ current.paymentDueAt ? ' · rok za uplatu bio je ' + dateLabel(current.paymentDueAt) : '' }}</span></li>
            <li><strong>Osoba</strong><span>{{ current.person.lastName }} {{ current.person.firstName }} · rođen/a {{ calendarDate(current.person.birthDate) }}</span>
              <span>Identitet: {{ identityStatuses[details.identityStatus] }}</span>
              <button class="text-button" :disabled="busy" @click="form = 'person'">Podaci o osobi</button></li>
            <li><strong>Period</strong><span>{{ requestPeriod(current) }}</span></li>
            <li><strong>Dozvola</strong><span>{{ durations[current.product.duration] }}{{ current.product.membershipRequired ? ' · samo za članove' : '' }}</span>
              <span>{{ current.product.areas.map(area => area.name).join(', ') }}</span></li>
            <li><strong>Iznos: {{ amountLabel(current.amount) }}</strong><span v-if="details.exemptionBasis">Besplatna dozvola: {{ details.exemptionBasis }}</span></li>
            <li><strong>Zahtjev unesen</strong><span>{{ dateLabel(current.submittedAt) }} · {{ details.submittedBy }}{{ current.channel === 'PORTAL' ? ' · preko portala' : '' }}</span></li>
            <li v-if="details.approvedAt"><strong>Odobren</strong><span>{{ dateLabel(details.approvedAt) }} · {{ details.approvedBy }}</span></li>
            <li v-if="details.closedAt"><strong>{{ requestStatuses[current.status] }}</strong>
              <span>{{ dateLabel(details.closedAt) }} · {{ details.closedBy }} · Razlog: {{ details.closeReason }}</span></li>
            <li v-if="details.permit"><strong>Dozvola broj {{ details.permit.number }}</strong><span>Nosilac {{ details.permit.holder }}</span>
              <span>Važi od {{ dateLabel(details.permit.startsAt) }} do {{ dateLabel(details.permit.endsAt) }}</span>
              <span>Izdao/la {{ details.permit.issuedBy }}, {{ dateLabel(details.permit.issuedAt) }}</span>
              <span v-if="details.permit.revokedAt">Opozvana {{ dateLabel(details.permit.revokedAt) }} · {{ details.permit.revokedBy }} · Razlog: {{ details.permit.revocationReason }}</span>
              <small>Provjera, opoziv i zamjena su u kartici „Izdate dozvole”.</small></li>
            <li v-if="details.earlierPermits.length"><strong>Ranije dozvole</strong>
              <span v-for="item in details.earlierPermits" :key="item.id" class="payment-entry reversed">
                <span>Broj {{ item.number }} · nosilac {{ item.holder }}</span>
                <small>Opozvana {{ item.revokedAt ? dateLabel(item.revokedAt) : '' }} · {{ item.revokedBy }} · Razlog: {{ item.revocationReason }}</small></span></li>
            <li v-if="details.settlement && !details.exemptionBasis"><strong>Uplate</strong>
              <span v-if="!details.settlement.payments.length">Nema evidentiranih uplata.</span>
              <span v-for="item in details.settlement.payments" :key="item.id" class="payment-entry" :class="{ reversed: item.reversedAt }">
                <span>{{ paymentLine(item) }}</span>
                <small>Unio/la {{ item.recordedBy }}, {{ dateLabel(item.recordedAt) }}{{ item.note ? ' · ' + item.note : '' }}</small></span></li>
            <li v-if="details.settlement?.refunds.length"><strong>Povrati</strong>
              <span v-for="item in details.settlement.refunds" :key="item.id" class="payment-entry" :class="{ reversed: item.status === 'REJECTED' }">
                <span>{{ refundLine(item) }}</span>
                <small>Zatražio/la {{ item.requestedBy }}, {{ dateLabel(item.requestedAt) }}</small>
                <small v-if="item.decidedAt">{{ item.status === 'REJECTED' ? 'Odbio/la' : 'Odobrio/la' }} {{ item.decidedBy }}, {{ dateLabel(item.decidedAt) }}{{ item.rejectionReason ? ' · Razlog: ' + item.rejectionReason : '' }}</small>
                <small v-if="item.executedAt">{{ payoutLine(item) }} · evidentirao/la {{ item.executedBy }}, {{ dateLabel(item.executedAt) }}</small></span>
              <small v-if="!administrator && openRefund && openRefund.status !== 'EXECUTED'">Povrat vodi administrator udruženja.</small></li>
            <li v-if="details.terms"><strong>Uslovi</strong><span>{{ details.terms }}</span></li>
          </ul>
          <div class="editor-actions">
            <template v-if="current.status === 'SUBMITTED'">
              <button class="primary compact" :disabled="busy || details.blockers.length > 0" @click="decisionForm('approve')">Odobri</button>
              <button class="secondary compact" :disabled="busy" @click="decisionForm('reject')">Odbij</button>
              <button class="secondary compact" :disabled="busy" @click="decisionForm('cancel')">Otkaži</button>
            </template>
            <template v-if="current.status === 'APPROVED' || current.status === 'EXPIRED'">
              <button v-if="current.payment === 'UNSETTLED'" class="primary compact" :disabled="busy" @click="paymentForm">Evidentiraj uplatu</button>
              <button v-else class="primary compact" :disabled="busy || details.blockers.length > 0" @click="issue">{{ busy ? 'Izdavanje…' : 'Izdaj dozvolu' }}</button>
              <button v-if="current.payment === 'UNSETTLED'" class="secondary compact" :disabled="busy" @click="decisionForm('cancel')">Otkaži</button>
            </template>
            <button v-if="refundable" class="secondary compact" :disabled="busy" @click="refundForm('refund')">Zatraži povrat</button>
            <template v-if="administrator && openRefund?.status === 'REQUESTED'">
              <button class="primary compact" :disabled="busy" @click="refundForm('refundApproval')">Odobri povrat</button>
              <button class="secondary compact" :disabled="busy" @click="refundForm('refundRejection')">Odbij povrat</button>
            </template>
            <button v-if="administrator && openRefund?.status === 'APPROVED'" class="primary compact" :disabled="busy" @click="refundForm('payout')">Evidentiraj isplatu</button>
            <button class="secondary compact" @click="form = ''; details = undefined">Zatvori</button>
          </div>
        </template>
        <p v-else-if="!error" role="status">Učitavanje zahtjeva…</p>
      </template>

      <form v-else-if="current" @submit.prevent="save">
        <fieldset :disabled="busy">
          <h3>{{ formTitle }} · {{ current.person.firstName }} {{ current.person.lastName }}</h3>
          <p>{{ current.product.name }} · {{ requestPeriod(current) }} · {{ amountLabel(current.amount) }}</p>
          <template v-if="form === 'payment'">
            <p>Evidentira se stvarno primljen novac: gotovina uz blagajničku potvrdu ili bankovni prenos koji se vidi na izvodu. Uplata se prima samo u punom iznosu dozvole.</p>
            <p v-if="current.status === 'EXPIRED'">Zahtjev je istekao. Ako je uplata primljena do roka{{ current.paymentDueAt ? ' (' + dateLabel(current.paymentDueAt) + ')' : '' }}, dozvola se poslije evidentiranja može izdati. Kasnija uplata se evidentira da bi se vratila.</p>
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
            <small>Ako veza pukne prije potvrde, ponovite slanje ovog obrasca: ista uplata se neće evidentirati dva puta. Uplata za dozvolu se ne stornira; novac se vraća povratom, koji vodi administrator udruženja.</small>
          </template>
          <template v-else-if="form === 'refund'">
            <p>Povrat se vodi za cijelu uplatu od {{ amountLabel(current.amount) }}. Sistem ne prebacuje novac: ovdje se evidentira zahtjev, a poslije odobravanja i stvarna isplata.</p>
            <p v-if="activePermit">Dozvola {{ activePermit.number }} ostaje važeća dok se povrat ne odobri. Odobravanjem povrata dozvola se trajno opoziva.</p>
            <p v-else-if="current.status !== 'ISSUED'">Dozvola nije izdata. Dok traje povrat, dozvola se ne izdaje; po isplati se zahtjev zatvara bez izdavanja.</p>
            <label>Razlog povrata<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          </template>
          <template v-else-if="form === 'refundApproval' && openRefund">
            <p>{{ refundLine(openRefund) }}</p>
            <p v-if="activePermit" class="admin-notice error">Odobravanjem se dozvola {{ activePermit.number }} ({{ activePermit.holder }}) odmah i trajno opoziva, s razlogom povrata. Opoziv se ne može poništiti.</p>
            <p v-else>Zahtjev nema dozvolu koja važi, pa se odobravanjem ništa ne opoziva.</p>
          </template>
          <template v-else-if="form === 'refundRejection' && openRefund">
            <p>{{ refundLine(openRefund) }}</p>
            <p>Odbijanjem uplata ostaje kako je evidentirana{{ current.status === 'APPROVED' ? ', a dozvola se može izdati' : '' }}. Za istu uplatu može se kasnije zatražiti novi povrat.</p>
            <label>Razlog odbijanja<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          </template>
          <template v-else-if="form === 'payout' && openRefund">
            <p>Evidentira se novac koji je stvarno vraćen: {{ amountLabel(openRefund.amount) }}. Isplatom se obaveza zatvara{{ current.status !== 'ISSUED' ? ', a zahtjev se zatvara bez izdavanja' : '' }}.</p>
            <div class="form-columns">
              <label>Način isplate<select v-model="fields.method" required><option v-for="(label, method) in paymentMethods" :key="method" :value="method">{{ label }}</option></select></label>
              <label>Datum isplate<input v-model="fields.paidOn" type="date" required :max="today" :min="refundedPayment?.collectedOn"></label>
            </div>
            <label>{{ fields.method === 'CASH' ? 'Broj isplatnice' : 'Referenca transakcije s izvoda' }}<input v-model="fields.reference" required maxlength="100" autocomplete="off">
              <small>{{ fields.method === 'CASH' ? 'Jedan broj isplatnice koristi se jednom u godini.' : 'Ista referenca ne može se evidentirati dva puta.' }}</small></label>
          </template>
          <template v-else-if="form === 'approve'">
            <p v-if="details?.exemptionBasis">Dozvola je besplatna ({{ details.exemptionBasis }}) i izdaje se odmah po odobravanju.</p>
            <p v-else>Odobravanjem nastaje obaveza plaćanja {{ amountLabel(current.amount) }}. Uplata se očekuje u roku od 48 sati, a najkasnije prije početka dozvole. Dozvola se izdaje kada je uplata evidentirana.</p>
          </template>
          <template v-else-if="form === 'reject' || form === 'cancel'">
            <p v-if="form === 'reject'">Odbijen zahtjev se ne može ponovo otvoriti. Za istu dozvolu može se unijeti novi zahtjev.</p>
            <p v-else>Otkazuje se zahtjev za koji nije evidentirana uplata{{ current.status !== 'SUBMITTED' ? '; obaveza plaćanja se zatvara' : '' }}. Otkazivanje se ne može poništiti.</p>
            <label>Razlog<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          </template>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : submitLabel }}</button><button type="button" class="secondary compact" @click="cancelForm">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <p v-if="loading" role="status">Učitavanje zahtjeva…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Zahtjevi za dozvole izabranog udruženja</caption><thead><tr><th>Prezime i ime</th><th>Dozvola</th><th>Iznos</th><th>Stanje</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in rows" :key="item.id"><td><strong>{{ item.person.lastName }} {{ item.person.firstName }}</strong><small>Rođen/a {{ calendarDate(item.person.birthDate) }}</small></td>
          <td>{{ item.product.name }}<small>{{ requestPeriod(item) }}</small></td><td>{{ amountLabel(item.amount) }}</td>
          <td>{{ requestStatuses[item.status] }}<small v-if="stateNote(item)">{{ stateNote(item) }}</small></td>
          <td class="row-actions"><button class="text-button" :disabled="busy" @click="open(item.id)">Otvori</button></td></tr>
        <tr v-if="!rows.length"><td colspan="5">{{ search || statusFilter ? 'Nema zahtjeva koji odgovaraju pretrazi.' : 'Udruženje još nema zahtjeva za dozvole.' }}</td></tr>
      </tbody></table>
    </div>
    <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || busy" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || busy" @click="page++; load()">Sljedeća</button></div>
  </section>
</template>
