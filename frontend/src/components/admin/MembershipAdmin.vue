<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import type { Page } from '../../shared/api/admin'
import { amountInput, amountLabel, businessYear, categoryRequest, feeOn, membershipRequest, membershipStatuses, shiftDate } from '../../shared/api/membership'
import type { Category, Fee, Membership, MembershipChange, MembershipDetails, MembershipStatus } from '../../shared/api/membership'
import { calendarDate, identityStatuses, peopleRequest } from '../../shared/api/people'
import type { Person, PersonDetails } from '../../shared/api/people'
import { obligationRequest, obligationStates } from '../../shared/api/billing'
import type { Obligation } from '../../shared/api/billing'
import { countryOptions } from '../../shared/countries'
import PeopleAdmin from './PeopleAdmin.vue'
import MemberRoles from './MemberRoles.vue'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean]; openFee: [id: string] }>()
type View = 'memberships' | 'catalog'
type Form = '' | 'request' | 'details' | 'person' | 'status' | 'category' | 'fee' | 'correct' | 'retire' | 'exemption'
const isAdministrator = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
const view = ref<View>('memberships')
const rows = ref<Membership[]>([])
const categories = ref<Category[]>([])
const catalogLoading = ref(true)
const search = ref('')
const statusFilter = ref<MembershipStatus | ''>('')
// Membership fees are annual and cover a calendar year, so the list shows one year at a time; the current one first.
const yearFilter = ref(businessYear())
const years = computed(() => { const now = Number(businessYear()); return [now + 1, now, now - 1, now - 2, now - 3].map(String) })
// The fee of each listed membership, kept by the billing module; a request has none yet.
const fees = ref<Record<string, Obligation>>({})
const page = ref(0)
const hasNext = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const details = ref<MembershipDetails>()
// The fee obligation of the open membership, kept by the billing module; undefined while loading or before approval.
const obligation = ref<Obligation>()
const editCategory = ref<Category>()
const editFee = ref<Fee>()
const people = ref<Person[]>([])
const peopleLoading = ref(false)
const morePeople = ref(false)
// A member who is not yet a person of the association is entered in the same form and saved first.
const newPerson = ref(false)
const candidates = ref<Person[]>([])
const fields = reactive({ personSearch: '', personId: '', categoryId: '', requestYear: '', note: '', nationalId: '', identityCardNumber: '',
  firstName: '', lastName: '', birthDate: '', residenceCountry: 'BA', email: '', phone: '',
  target: 'APPROVED' as MembershipStatus, reason: '', name: '', validFrom: '', amount: '', exemptionAllowed: false })
// A request needs a category that still takes requests and has a price.
const openCategories = computed(() => categories.value.filter(item => !item.retiredAt && item.fees.length))
const requestCategory = computed(() => categories.value.find(item => item.id === fields.categoryId))
const requestFee = computed(() => requestCategory.value && fields.requestYear ? feeOn(requestCategory.value, fields.requestYear + '-01-01', (Number(fields.requestYear) + 1) + '-01-01') : undefined)
// Staff decide on a request; only the administrator changes an approved membership. Closed records offer nothing.
const actions = computed<{ target: MembershipStatus; label: string }[]>(() => {
  const status = details.value?.membership.status
  if (status === 'REQUESTED') return [{ target: 'APPROVED', label: 'Odobri' }, { target: 'REJECTED', label: 'Odbij' }, { target: 'CANCELLED', label: 'Otkaži zahtjev' }]
  if (!isAdministrator.value) return []
  if (status === 'APPROVED') return [{ target: 'SUSPENDED', label: 'Suspenduj' }, { target: 'TERMINATED', label: 'Prekini članstvo' }]
  if (status === 'SUSPENDED') return [{ target: 'APPROVED', label: 'Ukini suspenziju' }, { target: 'TERMINATED', label: 'Prekini članstvo' }]
  return []
})
const change = computed(() => {
  const decision = details.value?.membership.status === 'REQUESTED'
  switch (fields.target) {
    case 'APPROVED': return decision
      ? { title: 'Odobravanje zahtjeva', text: 'Članstvo postaje odobreno za navedeni period i nastaje obaveza članarine od ' + amountLabel(details.value?.membership.fee ?? '0')
          + '. Članstvo je aktivno kada je članarina plaćena ili je član oslobođen plaćanja.', confirm: 'Potvrdi odobrenje', reasonRequired: false }
      : { title: 'Ukidanje suspenzije', text: 'Članstvo se vraća u odobreno stanje.', confirm: 'Potvrdi ukidanje', reasonRequired: true }
    case 'REJECTED': return { title: 'Odbijanje zahtjeva', text: 'Odbijen zahtjev se ne otvara ponovo; za novi pokušaj unosi se novi zahtjev.', confirm: 'Potvrdi odbijanje', reasonRequired: true }
    case 'CANCELLED': return { title: 'Otkazivanje zahtjeva', text: 'Zahtjev se zatvara bez odluke, na primjer zbog pogrešnog unosa ili odustajanja osobe.', confirm: 'Potvrdi otkazivanje', reasonRequired: false }
    case 'SUSPENDED': return { title: 'Suspenzija članstva', text: 'Suspenzija važi od trenutka upisa, dok je administrator ne ukine ili članstvo ne prekine.', confirm: 'Potvrdi suspenziju', reasonRequired: true }
    default: return { title: 'Prekid članstva', text: 'Prekid je konačan: prekinuto članstvo se ne vraća. Za novi period unosi se novi zahtjev.', confirm: 'Potvrdi prekid', reasonRequired: true }
  }
})
const submitLabel = computed(() => form.value === 'request' ? 'Sačuvaj člana' : form.value === 'status' ? change.value.confirm
  : form.value === 'retire' ? 'Potvrdi povlačenje' : form.value === 'exemption' ? 'Potvrdi promjenu' : 'Sačuvaj')
let controller: AbortController | undefined

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Radnja nije uspjela.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
function reset() { error.value = ''; success.value = ''; reauthenticate.value = false; candidates.value = [] }
async function load() {
  controller?.abort()
  controller = new AbortController()
  const current = controller
  loading.value = true; error.value = ''; reauthenticate.value = false
  try {
    const path = '?page=' + page.value + '&search=' + encodeURIComponent(search.value) + (statusFilter.value ? '&status=' + statusFilter.value : '')
      + (yearFilter.value ? '&year=' + yearFilter.value : '')
    const data = await membershipRequest<Page<Membership>>(props.context.id, path, 'GET', undefined, current.signal)
    if (current.signal.aborted) return
    const billed = data.items.filter(item => hasFee(item.status)).map(item => 'membership=' + item.id)
    const owed = billed.length ? await obligationRequest<Page<Obligation>>(props.context.id, '?page=0&' + billed.join('&'), 'GET', undefined, current.signal) : undefined
    if (current.signal.aborted) return
    fees.value = Object.fromEntries((owed?.items ?? []).map(item => [item.membership.id, item]))
    rows.value = data.items; hasNext.value = data.hasNext
  } catch (cause) { if (!current.signal.aborted) failure(cause) }
  finally { if (!current.signal.aborted) loading.value = false }
}
async function loadCategories() {
  try {
    categories.value = await categoryRequest<Category[]>(props.context.id, '')
    // A new member is a regular member unless another category is chosen.
    if (!openCategories.value.some(item => item.id === fields.categoryId)) fields.categoryId = openCategories.value.find(item => item.regular)?.id ?? ''
  }
  catch (cause) { failure(cause) }
  finally { catalogLoading.value = false }
}
async function refresh() { form.value = ''; await Promise.all([load(), loadCategories()]) }
function show(value: View) { reset(); form.value = ''; view.value = value; if (value === 'catalog') void loadCategories() }
/** A calendar period reads as its first and last day; the API takes the first day that is not covered. */
function period(item: Membership): string { return calendarDate(item.startDate) + ' – ' + calendarDate(shiftDate(item.endDate, -1)) }
/** Approving a request opens its fee, and the fee stays with the membership whatever happens to it later. */
function hasFee(status: MembershipStatus) { return status === 'APPROVED' || status === 'SUSPENDED' || status === 'TERMINATED' }
/** Paid means settled or exempted; a request, an unpaid and a closed fee are not paid. A refused request owes nothing. */
function paid(item: Membership): boolean | undefined {
  if (item.status === 'REJECTED' || item.status === 'CANCELLED') return undefined
  const state = fees.value[item.id]?.state
  return state === 'SETTLED' || state === 'EXEMPTED'
}
function paidLabel(item: Membership): string {
  const fee = fees.value[item.id]
  if (paid(item) === undefined) return '—'
  if (!fee) return item.status === 'REQUESTED' ? 'Ne · zahtjev nije odobren' : 'Ne'
  if (fee.state === 'SETTLED') return 'Da'
  if (fee.state === 'EXEMPTED') return 'Da · oslobođen plaćanja'
  if (fee.state === 'CLOSED') return 'Ne · obaveza zatvorena'
  return fee.overdue ? 'Ne · rok je prošao' : 'Ne'
}
function rowClass(item: Membership) { const state = paid(item); return state === undefined ? '' : state ? 'row-paid' : 'row-unpaid' }
function validityNote(item: Membership): string {
  if (item.status !== 'APPROVED' && item.status !== 'SUSPENDED') return ''
  return item.validity === 'UPCOMING' ? 'Period još nije počeo' : item.validity === 'EXPIRED' ? 'Period je istekao' : ''
}
function changeLabel(item: MembershipChange): string {
  return item.previousStatus ? membershipStatuses[item.previousStatus] + ' → ' + membershipStatuses[item.newStatus] : 'Zahtjev unesen'
}
function feePeriod(fee: Fee): string {
  return 'za periode koji počinju od ' + calendarDate(fee.validFrom) + (fee.validUntil ? ' do ' + calendarDate(shiftDate(fee.validUntil, -1)) : '')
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
function requestForm() {
  reset(); details.value = undefined; newPerson.value = false
  // The year and the category of the previous member stay, because members are usually entered one after another.
  if (!fields.requestYear) fields.requestYear = yearFilter.value || businessYear()
  Object.assign(fields, { personSearch: '', personId: '', note: '', nationalId: '', identityCardNumber: '',
    firstName: '', lastName: '', birthDate: '', residenceCountry: 'BA', email: '', phone: '' })
  people.value = []; form.value = 'request'
  void loadCategories(); void findPeople()
}
/** A member renewing for a new year keeps the numbers given the last time; they can still be changed before saving. */
async function choosePerson() {
  const personId = fields.personId
  if (!personId) return
  try {
    const earlier = await membershipRequest<Page<Membership>>(props.context.id, '?page=0&person=' + personId)
    const last = earlier.items.find(item => item.person.id === personId)
    if (!last || fields.personId !== personId) return
    const record = await membershipRequest<MembershipDetails>(props.context.id, '/' + last.id)
    if (fields.personId !== personId) return
    if (!fields.nationalId) fields.nationalId = record.nationalId ?? ''
    if (!fields.identityCardNumber) fields.identityCardNumber = record.identityCardNumber ?? ''
  } catch { /* The numbers are only a convenience; the form still works without them. */ }
}
function useCandidate(person: Person) {
  newPerson.value = false; people.value = [person]; fields.personId = person.id; candidates.value = []; error.value = ''
  void choosePerson()
}
async function open(id: string) {
  reset(); form.value = 'details'; details.value = undefined
  try { details.value = await membershipRequest<MembershipDetails>(props.context.id, '/' + id); await loadObligation() }
  catch (cause) { failure(cause) }
}
/** The fee exists once the request is approved; it is shown next to the membership, but kept on its own tab. */
async function loadObligation() {
  obligation.value = undefined
  const membership = details.value?.membership
  if (!membership || membership.status === 'REQUESTED' || membership.status === 'REJECTED' || membership.status === 'CANCELLED') return
  const data = await obligationRequest<Page<Obligation>>(props.context.id, '?membership=' + membership.id)
  if (details.value?.membership.id === membership.id) obligation.value = data.items[0]
}
function feeNote(item: Obligation): string {
  if (item.state === 'UNSETTLED') return (item.overdue ? 'Rok plaćanja je prošao ' : 'Rok plaćanja ') + calendarDate(item.dueDate)
  return item.activeMembership ? 'Članstvo je danas aktivno.' : ''
}
function statusForm(target: MembershipStatus) { reset(); fields.target = target; fields.reason = ''; form.value = 'status' }
function categoryForm() { reset(); fields.name = ''; fields.exemptionAllowed = false; form.value = 'category' }
function exemptionForm(category: Category) { reset(); editCategory.value = category; form.value = 'exemption' }
function feeForm(category: Category) { reset(); editCategory.value = category; fields.validFrom = ''; fields.amount = ''; form.value = 'fee' }
function correctForm(category: Category, fee: Fee) {
  reset(); editCategory.value = category; editFee.value = fee; fields.amount = fee.amount.replace('.', ','); fields.reason = ''; form.value = 'correct'
}
function retireForm(category: Category) { reset(); editCategory.value = category; form.value = 'retire' }
function cancel() { form.value = form.value === 'status' && details.value ? 'details' : ''; error.value = ''; reauthenticate.value = false; candidates.value = [] }
/** `confirmedDistinct` is sent only after staff have seen the possible duplicates and decided it is another person. */
async function save(confirmedDistinct = false) {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  try {
    const current = details.value?.membership, category = editCategory.value, fee = editFee.value
    if (form.value === 'request') {
      if (newPerson.value) {
        // The person is saved first; if the membership then fails, the form goes on with the saved person and no duplicate.
        const created = await peopleRequest<PersonDetails>(props.context.id, '', 'POST', { firstName: fields.firstName, lastName: fields.lastName,
          birthDate: fields.birthDate, residenceCountry: fields.residenceCountry || null, email: fields.email || null, phone: fields.phone || null, confirmedDistinct })
        newPerson.value = false; people.value = [created.person]; fields.personId = created.person.id
      }
      const year = Number(fields.requestYear)
      details.value = await membershipRequest<MembershipDetails>(props.context.id, '', 'POST', { personId: fields.personId, categoryId: fields.categoryId,
        startDate: year + '-01-01', endDate: (year + 1) + '-01-01', note: fields.note || null,
        nationalId: fields.nationalId || null, identityCardNumber: fields.identityCardNumber || null })
      form.value = 'details'
      await loadObligation()
    } else if (form.value === 'status' && current) {
      details.value = await membershipRequest<MembershipDetails>(props.context.id, '/' + current.id + '/status', 'POST',
        { version: current.version, status: fields.target, reason: fields.reason || null })
      form.value = 'details'
      await loadObligation()
    } else {
      if (form.value === 'category') await categoryRequest<Category>(props.context.id, '', 'POST', { name: fields.name, exemptionAllowed: fields.exemptionAllowed })
      else if (form.value === 'exemption' && category) await categoryRequest<Category>(props.context.id, '/' + category.id + '/exemption', 'PUT',
        { version: category.version, allowed: !category.exemptionAllowed })
      else if (form.value === 'fee' && category) await categoryRequest<Category>(props.context.id, '/' + category.id + '/fees', 'POST',
        { validFrom: fields.validFrom, amount: amountInput(fields.amount) })
      else if (form.value === 'correct' && category && fee) await categoryRequest<Category>(props.context.id, '/' + category.id + '/fees/' + fee.id, 'PUT',
        { version: fee.version, amount: amountInput(fields.amount), reason: fields.reason })
      else if (form.value === 'retire' && category) await categoryRequest<Category>(props.context.id, '/' + category.id + '/retire', 'POST', { version: category.version })
      form.value = ''
    }
    success.value = 'Promjena je sačuvana.'
    await Promise.all([load(), loadCategories()])
  } catch (cause) {
    const found = cause instanceof ApiError && cause.status === 409 ? cause.problem.candidates : undefined
    candidates.value = form.value === 'request' && newPerson.value && Array.isArray(found) ? found as Person[] : []
    failure(cause)
  } finally { busy.value = false; emit('busy', false) }
}
onMounted(() => { void load(); void loadCategories() })
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Evidencija članstva">
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p>
      <template v-if="candidates.length">
        <ul class="history-list"><li v-for="item in candidates" :key="item.id"><strong>{{ item.lastName }} {{ item.firstName }}</strong>
          <span>Rođen/a {{ calendarDate(item.birthDate) }} · identitet: {{ identityStatuses[item.identityStatus] }}</span>
          <button type="button" class="text-button" :disabled="busy" @click="useCandidate(item)">Izaberi ovu osobu</button></li></ul>
        <p>Podudaranje nije dokaz da je riječ o istoj osobi. Ako ste provjerili da je ovo druga osoba, sačuvajte je kao novu.</p>
        <button type="button" class="secondary compact" :disabled="busy" @click="save(true)">Sačuvaj kao novu osobu</button>
      </template>
      <a v-else-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="busy" @click="refresh">Osvježi evidenciju</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <template v-if="view === 'memberships'">
        <form class="search-row" @submit.prevent="page = 0; load()">
          <input v-model="search" aria-label="Pretraga članstava" placeholder="Pretraži po imenu i prezimenu" maxlength="200" :disabled="busy">
          <select v-model="statusFilter" aria-label="Stanje članstva" :disabled="busy"><option value="">Sva stanja</option>
            <option v-for="(label, status) in membershipStatuses" :key="status" :value="status">{{ label }}</option></select>
          <select v-model="yearFilter" aria-label="Godina članstva" :disabled="busy" @change="page = 0; load()"><option value="">Sve godine</option>
            <option v-for="item in years" :key="item" :value="item">{{ item }}</option></select>
          <button class="secondary compact" :disabled="busy || loading">Pretraži</button>
        </form>
        <div class="toolbar-actions">
          <button class="secondary compact" :disabled="busy" @click="show('catalog')">Kategorije i cjenovnik</button>
          <button class="primary compact" :disabled="busy" @click="requestForm">Novi član</button>
        </div>
      </template>
      <template v-else>
        <button class="secondary compact" :disabled="busy" @click="show('memberships')">Nazad na članstva</button>
        <button v-if="isAdministrator" class="primary compact" :disabled="busy" @click="categoryForm">Nova kategorija</button>
      </template>
    </div>

    <PeopleAdmin v-if="form === 'person' && details" :context="context" :person-id="details.membership.person.id" back-label="Nazad na članstvo" @close="form = 'details'"
      @busy="busy = $event; emit('busy', $event)" @changed="load()" />
    <section v-else-if="form" class="editor" aria-label="Podaci o članstvu">
      <template v-if="form === 'details'">
        <template v-if="details">
          <h3>{{ details.membership.person.firstName }} {{ details.membership.person.lastName }} · {{ details.membership.category.name }}</h3>
          <ul class="history-list">
            <li><strong>Stanje: {{ membershipStatuses[details.membership.status] }}</strong>
              <span v-if="validityNote(details.membership)">{{ validityNote(details.membership) }}</span></li>
            <li><strong>Period</strong><span>{{ period(details.membership) }}</span></li>
            <li><strong>Članarina: {{ amountLabel(details.membership.fee) }}{{ obligation ? ' · ' + obligationStates[obligation.state] : '' }}</strong>
              <span v-if="obligation && feeNote(obligation)">{{ feeNote(obligation) }}</span>
              <span v-else-if="details.membership.status === 'REQUESTED'">Cijena koja je važila na prvi dan perioda. Obaveza članarine nastaje odobravanjem zahtjeva.</span>
              <span v-else-if="details.membership.status === 'REJECTED' || details.membership.status === 'CANCELLED'">Zahtjev nije odobren, pa se članarina ne duguje.</span>
              <button v-if="obligation" class="text-button" :disabled="busy" @click="emit('openFee', obligation.id)">{{ obligation.state === 'UNSETTLED' ? 'Evidentiraj uplatu' : 'Otvori članarinu' }}</button></li>
            <li><strong>Osoba</strong><span>{{ details.membership.person.lastName }} {{ details.membership.person.firstName }} · rođen/a {{ calendarDate(details.membership.person.birthDate) }}</span>
              <button class="text-button" :disabled="busy" @click="form = 'person'">Podaci o osobi</button></li>
            <li v-if="details.memberNumber"><strong>Članski broj</strong><span class="identifier">{{ details.memberNumber }}</span></li>
            <li><strong>JMBG</strong><span>{{ details.nationalId ?? 'Nije unesen' }}</span></li>
            <li><strong>Broj lične karte</strong><span>{{ details.identityCardNumber ?? 'Nije unesen' }}</span></li>
            <li v-if="details.note"><strong>Napomena</strong><span>{{ details.note }}</span></li>
            <li><strong>Historija</strong>
              <span v-for="item in details.history" :key="item.id">{{ dateLabel(item.occurredAt) }} · {{ changeLabel(item) }} · {{ item.actor }} ({{ roleNames[item.actorRole] }}){{ item.reason ? ' · Razlog: ' + item.reason : '' }}</span></li>
          </ul>
          <p v-if="!isAdministrator && (details.membership.status === 'APPROVED' || details.membership.status === 'SUSPENDED')">Odobreno članstvo mijenja administrator udruženja.</p>
          <div class="editor-actions">
            <button v-for="(action, index) in actions" :key="action.target" :class="index === 0 ? 'primary compact' : 'secondary compact'" :disabled="busy" @click="statusForm(action.target)">{{ action.label }}</button>
            <button class="secondary compact" @click="form = ''">Zatvori</button>
          </div>
          <!-- The administrator makes an approved member another administrator or a warden, by invitation. -->
          <MemberRoles v-if="isAdministrator && details.membership.status === 'APPROVED'" :key="details.membership.id" :context="context"
            :person-id="details.membership.person.id" :name="details.membership.person.firstName + ' ' + details.membership.person.lastName"
            @busy="busy = $event; emit('busy', $event)" />
        </template>
        <p v-else-if="!error" role="status">Učitavanje članstva…</p>
      </template>
      <form v-else @submit.prevent="save()">
        <fieldset :disabled="busy">
          <template v-if="form === 'request'">
            <h3>Novi član</h3>
            <p>Članstvo i članarina važe za kalendarsku godinu, od 1. januara do 31. decembra. Za novu godinu unosi se novo članstvo; ranije se ne mijenja.</p>
            <div v-if="!newPerson" class="lookup">
              <label>Osoba<select v-model="fields.personId" required @change="choosePerson"><option value="">{{ people.length ? 'Odaberite osobu' : 'Nema osoba za ovu pretragu' }}</option>
                <option v-for="item in people" :key="item.id" :value="item.id">{{ item.lastName }} {{ item.firstName }} · {{ calendarDate(item.birthDate) }}</option></select></label>
              <div class="search-row">
                <input v-model="fields.personSearch" aria-label="Ime i prezime osobe za pretragu" placeholder="Pretraži članove i osobe udruženja" maxlength="200" @keydown.enter.prevent="findPeople()">
                <button type="button" class="secondary compact" :disabled="peopleLoading" @click="findPeople()">Pronađi osobu</button>
              </div>
              <small>{{ morePeople ? 'Prikazan je dio osoba; suzite pretragu. ' : '' }}Pretražuju se samo osobe koje vodi vaše udruženje.</small>
              <button type="button" class="text-button" @click="newPerson = true; fields.personId = ''">Osobe nema, unesi novu</button>
            </div>
            <template v-else>
              <div class="form-columns"><label>Ime<input v-model="fields.firstName" required maxlength="100" autocomplete="off"></label><label>Prezime<input v-model="fields.lastName" required maxlength="100" autocomplete="off"></label></div>
              <div class="form-columns">
                <label>Datum rođenja<input v-model="fields.birthDate" type="date" required></label>
                <label>Država prebivališta<select v-model="fields.residenceCountry"><option value="">Nepoznato</option>
                  <option v-for="item in countryOptions" :key="item.code" :value="item.code">{{ item.name }}</option></select></label>
              </div>
              <div class="form-columns"><label>Adresa e-pošte<input v-model="fields.email" type="email" maxlength="254" autocomplete="off"><small>Opciono. Članu nije potreban korisnički nalog.</small></label><label>Telefon<input v-model="fields.phone" type="tel" maxlength="50" autocomplete="off"><small>Opciono.</small></label></div>
              <button type="button" class="text-button" @click="newPerson = false; candidates = []">Izaberi postojeću osobu</button>
            </template>
            <div class="form-columns">
              <label>JMBG<input v-model="fields.nationalId" inputmode="numeric" pattern="\d{13}" maxlength="13" autocomplete="off"><small>13 cifara. Opciono, npr. za člana iz inostranstva.</small></label>
              <label>Broj lične karte<input v-model="fields.identityCardNumber" maxlength="30" autocomplete="off"><small>Opciono.</small></label>
            </div>
            <div class="form-columns">
              <label>Kategorija<select v-model="fields.categoryId" required><option value="">Odaberite kategoriju</option>
                <option v-for="item in openCategories" :key="item.id" :value="item.id">{{ item.name }}</option></select>
                <small v-if="!catalogLoading && !openCategories.length">Kategorija „Redovni član” još nema cijenu. Cijenu unosi administrator udruženja u „Kategorije i cjenovnik”.</small></label>
              <label>Godina članstva<select v-model="fields.requestYear" required><option v-for="item in years" :key="item" :value="item">{{ item }}</option></select>
                <small>Od 01.01.{{ fields.requestYear }}. do 31.12.{{ fields.requestYear }}.</small></label>
            </div>
            <p v-if="requestCategory && fields.requestYear" role="status">
              <template v-if="requestFee"><strong>Godišnja članarina: {{ amountLabel(requestFee.amount) }}</strong><small>Primjenjuje se cijena koja važi 1. januara, a ako je tada nije bilo, prva uvedena tokom godine. Ostaje uz članstvo i kada se cjenovnik kasnije promijeni.</small></template>
              <span v-else class="error-text">Kategorija nema cijenu za {{ fields.requestYear }}. godinu.</span>
            </p>
            <label>Napomena<textarea v-model="fields.note" maxlength="1000" rows="2"></textarea><small>Opciono.</small></label>
          </template>
          <template v-if="form === 'status' && details">
            <h3>{{ change.title }} · {{ details.membership.person.firstName }} {{ details.membership.person.lastName }}</h3>
            <p>{{ details.membership.category.name }} · {{ period(details.membership) }}</p>
            <p>{{ change.text }}</p>
            <label>Razlog promjene<textarea v-model="fields.reason" :required="change.reasonRequired" maxlength="1000" rows="2"></textarea><small v-if="!change.reasonRequired">Opciono.</small></label>
          </template>
          <template v-if="form === 'category'">
            <h3>Nova kategorija članstva</h3>
            <p>Naziv se poslije unosa ne mijenja; pogrešno unesenu kategoriju povucite i unesite novu. Zahtjevi su mogući kada kategorija dobije cijenu.</p>
            <label>Naziv kategorije<input v-model="fields.name" required maxlength="100" autocomplete="off"></label>
            <label class="checkbox"><input v-model="fields.exemptionAllowed" type="checkbox"> Članovi ove kategorije mogu biti oslobođeni plaćanja članarine</label>
            <small>Na primjer počasni članovi. O oslobađanju odlučuje administrator, za svako članstvo posebno i uz razlog.</small>
          </template>
          <template v-if="form === 'exemption' && editCategory">
            <h3>{{ editCategory.exemptionAllowed ? 'Ukidanje oslobađanja' : 'Dopuštanje oslobađanja' }} · {{ editCategory.name }}</h3>
            <p v-if="editCategory.exemptionAllowed">Članovi ove kategorije više se neće moći osloboditi plaćanja. Ranije odobrena oslobađanja ostaju.</p>
            <p v-else>Administrator će moći osloboditi plaćanja članove ove kategorije, za svako članstvo posebno i uz razlog.</p>
          </template>
          <template v-if="form === 'fee'">
            <h3>Nova cijena · {{ editCategory?.name }}</h3>
            <p>Promjena cijene je nova stavka cjenovnika. Ranije uneseni zahtjevi zadržavaju cijenu pod kojom su uneseni.</p>
            <div class="form-columns">
              <label>Važi za periode koji počinju od<input v-model="fields.validFrom" type="date" required></label>
              <label>Iznos (KM)<input v-model="fields.amount" required inputmode="decimal" pattern="\d{1,8}([.,]\d{1,2})?" maxlength="11" autocomplete="off"><small>Na primjer 120 ili 120,50.</small></label>
            </div>
          </template>
          <template v-if="form === 'correct'">
            <h3>Ispravka iznosa · {{ editCategory?.name }}</h3>
            <p>Ispravka služi za grešku u unosu i moguća je samo dok po ovoj cijeni nema zahtjeva. Za promjenu cijene unesite novu cijenu s kasnijim početkom važenja.</p>
            <label>Iznos (KM)<input v-model="fields.amount" required inputmode="decimal" pattern="\d{1,8}([.,]\d{1,2})?" maxlength="11" autocomplete="off"><small>Cijena {{ editFee ? feePeriod(editFee) : '' }}.</small></label>
            <label>Razlog ispravke<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          </template>
          <template v-if="form === 'retire'">
            <h3>Povlačenje kategorije · {{ editCategory?.name }}</h3>
            <p>Povučena kategorija ne prima nove zahtjeve ni nove cijene; postojeća članstva ostaju kakva jesu. Povlačenje se ne može poništiti, a isti naziv možete upotrijebiti za novu kategoriju.</p>
          </template>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : submitLabel }}</button><button type="button" class="secondary compact" @click="cancel">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <template v-if="view === 'memberships'">
      <p v-if="loading" role="status">Učitavanje članstava…</p>
      <div v-else class="table-scroll">
        <table><caption class="sr-only">Članstva osoba u izabranom udruženju</caption><thead><tr><th>Prezime i ime</th><th>Kategorija</th><th>Period</th><th>Stanje</th><th>Plaćena članarina</th><th>Radnje</th></tr></thead><tbody>
          <tr v-for="item in rows" :key="item.id" :class="rowClass(item)"><td><strong>{{ item.person.lastName }} {{ item.person.firstName }}</strong><small>Rođen/a {{ calendarDate(item.person.birthDate) }}</small></td>
            <td>{{ item.category.name }}<small>{{ amountLabel(item.fee) }}</small></td><td>{{ period(item) }}</td>
            <td>{{ membershipStatuses[item.status] }}<small v-if="validityNote(item)">{{ validityNote(item) }}</small></td>
            <td>{{ paidLabel(item) }}</td>
            <td class="row-actions"><button class="text-button" :disabled="busy" @click="open(item.id)">Otvori</button></td></tr>
          <tr v-if="!rows.length"><td colspan="6">{{ search || statusFilter ? 'Nema članstava koja odgovaraju pretrazi.' : yearFilter ? 'Nema članstava za ' + yearFilter + '. godinu.' : 'Udruženje još nema evidentiranih članstava.' }}</td></tr>
        </tbody></table>
      </div>
      <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || busy" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || busy" @click="page++; load()">Sljedeća</button></div>
    </template>
    <template v-else>
      <p>Cijena se određuje prema prvom danu perioda članstva. {{ isAdministrator ? 'Promjenu cijene unesite kao novu cijenu s kasnijim početkom važenja.' : 'Kategorije i cjenovnik uređuje administrator udruženja.' }}</p>
      <p v-if="catalogLoading" role="status">Učitavanje cjenovnika…</p>
      <div v-else class="table-scroll">
        <table><caption class="sr-only">Kategorije članstva i cjenovnik izabranog udruženja</caption><thead><tr><th>Kategorija</th><th>Cjenovnik</th><th v-if="isAdministrator">Radnje</th></tr></thead><tbody>
          <tr v-for="category in categories" :key="category.id"><td><strong>{{ category.name }}</strong><small v-if="category.retiredAt">Povučena {{ dateLabel(category.retiredAt) }}</small>
            <small v-if="category.regular">Osnovna kategorija; postoji u svakom udruženju i ne povlači se</small>
            <small v-if="category.exemptionAllowed">Dopušta oslobađanje od plaćanja</small></td>
            <td><ul v-if="category.fees.length" class="price-list">
              <li v-for="fee in category.fees" :key="fee.id"><strong>{{ amountLabel(fee.amount) }}</strong><span>{{ feePeriod(fee) }}</span>
                <small>Unio/la {{ fee.createdBy }}, {{ dateLabel(fee.createdAt) }}{{ fee.used ? ' · po ovoj cijeni postoji zahtjev, pa je iznos konačan' : '' }}</small>
                <button v-if="isAdministrator && !fee.used && !category.retiredAt" class="text-button" :disabled="busy" @click="correctForm(category, fee)">Ispravi iznos</button></li>
            </ul><template v-else>Bez cijene; zahtjevi još nisu mogući.</template></td>
            <td v-if="isAdministrator" class="row-actions"><template v-if="!category.retiredAt">
              <button class="text-button" :disabled="busy" @click="feeForm(category)">Nova cijena</button>
              <button class="text-button" :disabled="busy" @click="exemptionForm(category)">{{ category.exemptionAllowed ? 'Ukini oslobađanje' : 'Dopusti oslobađanje' }}</button>
              <button v-if="!category.regular" class="text-button" :disabled="busy" @click="retireForm(category)">Povuci kategoriju</button></template></td></tr>
          <tr v-if="!categories.length"><td :colspan="isAdministrator ? 3 : 2">Udruženje još nema kategorija članstva.</td></tr>
        </tbody></table>
      </div>
    </template>
  </section>
</template>
