<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import type { Page } from '../../shared/api/admin'
import { calendarDate, identityStatuses, peopleRequest, personActions, verificationMethods } from '../../shared/api/people'
import type { Person, PersonDetails, PersonEvent, VerificationMethod } from '../../shared/api/people'
import { countryName, countryOptions } from '../../shared/countries'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Form = '' | 'create' | 'details' | 'edit' | 'verify' | 'events'
const isAdministrator = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
const rows = ref<Person[]>([])
const search = ref('')
const page = ref(0)
const hasNext = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const details = ref<PersonDetails>()
const events = ref<PersonEvent[]>([])
const candidates = ref<Person[]>([])
const fields = reactive({ firstName: '', lastName: '', birthDate: '', residenceCountry: '', email: '', phone: '',
  method: 'ID_CARD' as VerificationMethod, note: '', reason: '' })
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
    const data = await peopleRequest<Page<Person>>(props.context.id, '?page=' + page.value + '&search=' + encodeURIComponent(search.value), 'GET', undefined, current.signal)
    if (current.signal.aborted) return
    rows.value = data.items; hasNext.value = data.hasNext
  } catch (cause) { if (!current.signal.aborted) failure(cause) }
  finally { if (!current.signal.aborted) loading.value = false }
}
function createForm() {
  reset(); details.value = undefined
  Object.assign(fields, { firstName: '', lastName: '', birthDate: '', residenceCountry: 'BA', email: '', phone: '', reason: '' })
  form.value = 'create'
}
async function open(id: string) {
  reset(); form.value = 'details'; details.value = undefined
  try { details.value = await peopleRequest<PersonDetails>(props.context.id, '/' + id) }
  catch (cause) { failure(cause) }
}
function editForm() {
  const person = details.value?.person
  if (!person) return
  reset()
  Object.assign(fields, { firstName: person.firstName, lastName: person.lastName, birthDate: person.birthDate,
    residenceCountry: person.residenceCountry ?? '', email: person.email ?? '', phone: person.phone ?? '', reason: '' })
  form.value = 'edit'
}
function verifyForm() { reset(); fields.method = 'ID_CARD'; fields.note = ''; form.value = 'verify' }
async function showEvents() {
  const person = details.value?.person
  if (!person) return
  reset(); form.value = 'events'; events.value = []
  try { events.value = (await peopleRequest<Page<PersonEvent>>(props.context.id, '/' + person.id + '/events?page=0')).items }
  catch (cause) { failure(cause) }
}
function personData() {
  return { firstName: fields.firstName, lastName: fields.lastName, birthDate: fields.birthDate,
    residenceCountry: fields.residenceCountry || null, email: fields.email || null, phone: fields.phone || null }
}
/** `confirmedDistinct` is sent only after the operator has seen the candidates and decided it is another person. */
async function save(confirmedDistinct = false) {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  try {
    const person = details.value?.person
    if (form.value === 'create') {
      details.value = await peopleRequest<PersonDetails>(props.context.id, '', 'POST', { ...personData(), confirmedDistinct })
    } else if (form.value === 'edit' && person) {
      details.value = await peopleRequest<PersonDetails>(props.context.id, '/' + person.id, 'PUT', { version: person.version, ...personData(), reason: fields.reason })
    } else if (form.value === 'verify' && person) {
      details.value = await peopleRequest<PersonDetails>(props.context.id, '/' + person.id + '/identity-verifications', 'POST',
        { version: person.version, method: fields.method, note: fields.note || null })
    }
    candidates.value = []; form.value = 'details'; success.value = 'Promjena je sačuvana.'
    await load()
  } catch (cause) {
    const found = cause instanceof ApiError && cause.status === 409 ? cause.problem.candidates : undefined
    candidates.value = form.value === 'create' && Array.isArray(found) ? found as Person[] : []
    failure(cause)
  } finally { busy.value = false; emit('busy', false) }
}
onMounted(load)
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Evidencija osoba">
    <p class="scope-label">{{ roleNames[context.role] }} · {{ context.organization?.name }}</p>
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p>
      <template v-if="candidates.length">
        <ul class="history-list"><li v-for="item in candidates" :key="item.id"><strong>{{ item.lastName }} {{ item.firstName }}</strong>
          <span>Rođen/a {{ calendarDate(item.birthDate) }} · identitet: {{ identityStatuses[item.identityStatus] }}</span>
          <button type="button" class="text-button" :disabled="busy" @click="open(item.id)">Otvori postojeću osobu</button></li></ul>
        <p>Podudaranje nije dokaz da je riječ o istoj osobi. Ako ste provjerili da je ovo druga osoba, sačuvajte je kao novu.</p>
        <button type="button" class="secondary compact" :disabled="busy" @click="save(true)">Sačuvaj kao novu osobu</button>
      </template>
      <a v-else-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="busy" @click="form = ''; load()">Osvježi evidenciju</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <form class="search-row" @submit.prevent="page = 0; load()">
        <input v-model="search" aria-label="Pretraga osoba" placeholder="Pretraži po imenu i prezimenu" maxlength="200" :disabled="busy">
        <button class="secondary compact" :disabled="busy || loading">Pretraži</button>
      </form>
      <button class="primary compact" :disabled="busy" @click="createForm">Nova osoba</button>
    </div>

    <section v-if="form" class="editor" aria-label="Podaci o osobi">
      <template v-if="form === 'details'">
        <template v-if="details">
          <h3>{{ details.person.firstName }} {{ details.person.lastName }}</h3>
          <ul class="history-list">
            <li><strong>Datum rođenja</strong><span>{{ calendarDate(details.person.birthDate) }}</span></li>
            <li><strong>Država prebivališta</strong><span>{{ countryName(details.person.residenceCountry) }}</span></li>
            <li><strong>Kontakt</strong><span>{{ details.person.email ?? 'Bez adrese e-pošte' }} · {{ details.person.phone ?? 'bez telefona' }}</span></li>
            <li><strong>Identitet: {{ identityStatuses[details.person.identityStatus] }}</strong>
              <span v-for="check in details.verifications" :key="check.id">{{ dateLabel(check.verifiedAt) }} · {{ verificationMethods[check.method] }} · {{ check.verifiedBy }}{{ check.note ? ' · ' + check.note : '' }}</span>
              <span v-if="!details.verifications.length">Identitet još nije provjeren lično.</span>
              <span v-else-if="details.person.identityStatus === 'UNVERIFIED'">Podaci su promijenjeni poslije posljednje provjere; potrebna je nova provjera.</span></li>
            <li><strong>Evidentirano</strong><span>{{ dateLabel(details.registeredAt) }} · {{ details.registeredBy }}</span></li>
          </ul>
          <div class="editor-actions">
            <button class="primary compact" :disabled="busy" @click="verifyForm">Potvrdi identitet</button>
            <button class="secondary compact" :disabled="busy" @click="editForm">Uredi podatke</button>
            <button v-if="isAdministrator" class="secondary compact" :disabled="busy" @click="showEvents">Historija promjena</button>
            <button class="secondary compact" @click="form = ''">Zatvori</button>
          </div>
        </template>
        <p v-else-if="!error" role="status">Učitavanje osobe…</p>
      </template>
      <template v-else-if="form === 'events'">
        <h3>Historija promjena · {{ details?.person.firstName }} {{ details?.person.lastName }}</h3>
        <ul class="history-list"><li v-for="item in events" :key="item.id"><strong>{{ personActions[item.action] ?? item.action }}</strong>
          <span>{{ dateLabel(item.occurredAt) }} · {{ item.actor }} ({{ roleNames[item.actorRole] }})</span>
          <span v-if="item.previousLastName">Prethodno: {{ item.previousFirstName }} {{ item.previousLastName }}, {{ calendarDate(item.previousBirthDate) }}</span>
          <span v-if="item.reason">Razlog: {{ item.reason }}</span></li></ul>
        <button class="secondary compact" @click="form = 'details'">Nazad na osobu</button>
      </template>
      <form v-else @submit.prevent="save()">
        <fieldset :disabled="busy">
          <template v-if="form === 'create' || form === 'edit'">
            <h3>{{ form === 'create' ? 'Nova osoba' : 'Uredi podatke' }}</h3>
            <p v-if="form === 'create'">Osobi nije potreban korisnički nalog ni adresa e-pošte. Broj ličnog dokumenta i JMBG se ne unose.</p>
            <p v-else>Promjena imena, prezimena ili datuma rođenja poništava potvrdu identiteta, pa je potrebna nova lična provjera.</p>
            <div class="form-columns"><label>Ime<input v-model="fields.firstName" required maxlength="100" autocomplete="off"></label><label>Prezime<input v-model="fields.lastName" required maxlength="100" autocomplete="off"></label></div>
            <div class="form-columns">
              <label>Datum rođenja<input v-model="fields.birthDate" type="date" required><small>Evidentiraju se punoljetne osobe.</small></label>
              <label>Država prebivališta<select v-model="fields.residenceCountry"><option value="">Nepoznato</option>
                <option v-for="item in countryOptions" :key="item.code" :value="item.code">{{ item.name }}</option></select><small>Prebivalište, ne državljanstvo.</small></label>
            </div>
            <div class="form-columns"><label>Adresa e-pošte<input v-model="fields.email" type="email" maxlength="254" autocomplete="off"><small>Opciono.</small></label><label>Telefon<input v-model="fields.phone" type="tel" maxlength="50" autocomplete="off"><small>Opciono.</small></label></div>
            <label v-if="form === 'edit'">Razlog promjene<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          </template>
          <template v-if="form === 'verify'">
            <h3>Potvrda identiteta · {{ details?.person.firstName }} {{ details?.person.lastName }}</h3>
            <p>Potvrđujete da ste identitet provjerili lično, uvidom u dokument. Broj i kopija dokumenta se ne unose; bilježe se način provjere, vrijeme i vaš nalog.</p>
            <label>Način provjere<select v-model="fields.method"><option v-for="(label, method) in verificationMethods" :key="method" :value="method">{{ label }}</option></select></label>
            <label>Napomena<input v-model="fields.note" maxlength="500" :required="fields.method === 'OTHER'"><small>{{ fields.method === 'OTHER' ? 'Opišite kako je identitet provjeren.' : 'Opciono.' }}</small></label>
          </template>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : form === 'verify' ? 'Potvrdi identitet' : 'Sačuvaj' }}</button><button type="button" class="secondary compact" @click="form = details ? 'details' : ''; candidates = []; error = ''">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <p v-if="loading" role="status">Učitavanje osoba…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Osobe koje je evidentiralo izabrano udruženje</caption><thead><tr><th>Prezime i ime</th><th>Datum rođenja</th><th>Država prebivališta</th><th>Identitet</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in rows" :key="item.id"><td><strong>{{ item.lastName }} {{ item.firstName }}</strong><small v-if="item.email">{{ item.email }}</small></td>
          <td>{{ calendarDate(item.birthDate) }}</td><td>{{ countryName(item.residenceCountry) }}</td><td>{{ identityStatuses[item.identityStatus] }}</td>
          <td class="row-actions"><button class="text-button" :disabled="busy" @click="open(item.id)">Otvori</button></td></tr>
        <tr v-if="!rows.length"><td colspan="5">{{ search ? 'Nema osoba koje odgovaraju pretrazi.' : 'Udruženje još nema evidentiranih osoba.' }}</td></tr>
      </tbody></table>
    </div>
    <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || busy" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || busy" @click="page++; load()">Sljedeća</button></div>
  </section>
</template>
