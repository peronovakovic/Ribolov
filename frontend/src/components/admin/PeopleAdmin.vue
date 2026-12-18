<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import type { Page } from '../../shared/api/admin'
import { accountInvitationStatuses, calendarDate, identityStatuses, peopleRequest, personActions, verificationMethods } from '../../shared/api/people'
import type { AccountInvitation, Person, PersonDetails, PersonEvent, VerificationMethod } from '../../shared/api/people'
import { countryName, countryOptions } from '../../shared/countries'

// With `personId` the component shows only that person, opened from a member's record; the list of people stays hidden,
// because an association keeps people as its members.
const props = defineProps<{ context: AccessContext; personId?: string; backLabel?: string }>()
const emit = defineEmits<{ busy: [value: boolean]; close: []; changed: [] }>()
type Form = '' | 'create' | 'details' | 'edit' | 'verify' | 'events' | 'invite' | 'revoke-invitation' | 'unlink'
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
  method: 'ID_CARD' as VerificationMethod, note: '', reason: '', inviteEmail: '' })
// Only an invitation that is still open can be accepted or revoked.
const pendingInvitation = computed(() => details.value?.invitation?.status === 'PENDING' ? details.value.invitation : undefined)
const accountLabel = computed(() => details.value?.account ? 'povezan' : pendingInvitation.value ? 'poziv na čekanju' : 'nije povezan')
let controller: AbortController | undefined

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Radnja nije uspjela.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
function reset() { error.value = ''; success.value = ''; reauthenticate.value = false; candidates.value = [] }
async function load() {
  if (props.personId) return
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
function inviteForm() { reset(); fields.inviteEmail = details.value?.person.email ?? ''; form.value = 'invite' }
function confirmForm(action: 'revoke-invitation' | 'unlink') { reset(); fields.reason = ''; form.value = action }
function deliveryLabel(item: AccountInvitation): string {
  if (item.sentAt) return 'Predato pošti: ' + dateLabel(item.sentAt)
  if (!item.deliveryFailure) return 'Čeka slanje'
  return item.attempts >= 5 ? 'Dostava nije uspjela; opozovite poziv i pošaljite novi' : 'Dostava se ponavlja'
}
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
    } else if (form.value === 'invite' && person) {
      details.value = await peopleRequest<PersonDetails>(props.context.id, '/' + person.id + '/account-invitations', 'POST',
        { version: person.version, email: fields.inviteEmail })
    } else if (form.value === 'revoke-invitation' && person && pendingInvitation.value) {
      details.value = await peopleRequest<PersonDetails>(props.context.id, '/' + person.id + '/account-invitations/' + pendingInvitation.value.id + '/revoke', 'POST',
        { version: pendingInvitation.value.version })
    } else if (form.value === 'unlink' && person && details.value?.account) {
      details.value = await peopleRequest<PersonDetails>(props.context.id, '/' + person.id + '/account/unlink', 'POST',
        { version: details.value.account.version, reason: fields.reason })
    }
    const invited = form.value === 'invite'
    candidates.value = []; form.value = 'details'
    success.value = invited ? 'Poziv je sačuvan. Slanje poruke obrađuje se u pozadini.' : 'Promjena je sačuvana.'
    emit('changed')
    await load()
  } catch (cause) {
    const found = cause instanceof ApiError && cause.status === 409 ? cause.problem.candidates : undefined
    candidates.value = form.value === 'create' && Array.isArray(found) ? found as Person[] : []
    failure(cause)
  } finally { busy.value = false; emit('busy', false) }
}
onMounted(() => props.personId ? open(props.personId) : load())
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Evidencija osoba">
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
      <button v-else-if="!personId" class="text-button" :disabled="busy" @click="form = ''; load()">Osvježi evidenciju</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div v-if="!personId" class="admin-toolbar">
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
            <li><strong>Korisnički nalog: {{ accountLabel }}</strong>
              <span v-if="details.account">Povezan {{ dateLabel(details.account.linkedAt) }}. Osoba se prijavljuje vlastitim nalogom.</span>
              <template v-else-if="pendingInvitation">
                <span>Poziv poslan na {{ pendingInvitation.email }} · važi do {{ dateLabel(pendingInvitation.expiresAt) }}</span>
                <span>{{ deliveryLabel(pendingInvitation) }}</span>
              </template>
              <template v-else>
                <span v-if="details.invitation">Posljednji poziv ({{ details.invitation.email }}) je {{ accountInvitationStatuses[details.invitation.status] }}.</span>
                <span v-if="details.person.identityStatus !== 'VERIFIED'">Poziv za povezivanje naloga moguć je nakon potvrde identiteta.</span>
              </template></li>
            <li><strong>Evidentirano</strong><span>{{ dateLabel(details.registeredAt) }} · {{ details.registeredBy }}</span></li>
          </ul>
          <div class="editor-actions">
            <button class="primary compact" :disabled="busy" @click="verifyForm">Potvrdi identitet</button>
            <button class="secondary compact" :disabled="busy" @click="editForm">Uredi podatke</button>
            <button v-if="!details.account && !pendingInvitation && details.person.identityStatus === 'VERIFIED'" class="secondary compact" :disabled="busy" @click="inviteForm">Pozovi na povezivanje naloga</button>
            <button v-if="pendingInvitation" class="secondary compact" :disabled="busy" @click="confirmForm('revoke-invitation')">Opozovi poziv</button>
            <button v-if="details.account && isAdministrator" class="secondary compact" :disabled="busy" @click="confirmForm('unlink')">Prekini vezu s nalogom</button>
            <button v-if="isAdministrator" class="secondary compact" :disabled="busy" @click="showEvents">Historija promjena</button>
            <button class="secondary compact" @click="personId ? emit('close') : form = ''">{{ personId ? backLabel ?? 'Nazad' : 'Zatvori' }}</button>
          </div>
        </template>
        <p v-else-if="!error" role="status">Učitavanje osobe…</p>
      </template>
      <template v-else-if="form === 'events'">
        <h3>Historija promjena · {{ details?.person.firstName }} {{ details?.person.lastName }}</h3>
        <ul class="history-list"><li v-for="item in events" :key="item.id"><strong>{{ personActions[item.action] ?? item.action }}</strong>
          <span>{{ dateLabel(item.occurredAt) }} · {{ item.actor ?? 'Osoba, vlastitim nalogom' }} ({{ roleNames[item.actorRole] }})</span>
          <span v-if="item.previousLastName">Prethodno: {{ item.previousFirstName }} {{ item.previousLastName }}, {{ calendarDate(item.previousBirthDate) }}</span>
          <span v-if="item.reason">Razlog: {{ item.reason }}</span></li></ul>
        <button class="secondary compact" @click="form = 'details'">Nazad na osobu</button>
      </template>
      <form v-else @submit.prevent="save()">
        <fieldset :disabled="busy">
          <template v-if="form === 'create' || form === 'edit'">
            <h3>{{ form === 'create' ? 'Nova osoba' : 'Uredi podatke' }}</h3>
            <p v-if="form === 'create'">Osobi nije potreban korisnički nalog ni adresa e-pošte. JMBG i broj lične karte unose se uz članstvo.</p>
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
          <template v-if="form === 'invite'">
            <h3>Poziv za povezivanje naloga · {{ details?.person.firstName }} {{ details?.person.lastName }}</h3>
            <p>Osoba dobija jednokratnu vezu koja važi 48 sati. Nalog se povezuje tek kada se osoba prijavi ovom adresom, potvrdi je i sama prihvati poziv.</p>
            <p>Pažljivo provjerite adresu: ko primi poruku i prijavi se tom adresom može svoj nalog povezati s ovom osobom.</p>
            <label>Adresa e-pošte za poziv<input v-model="fields.inviteEmail" type="email" required maxlength="254" autocomplete="off"></label>
          </template>
          <template v-if="form === 'revoke-invitation'">
            <h3>Opoziv poziva · {{ details?.person.firstName }} {{ details?.person.lastName }}</h3>
            <p>Veza poslana na {{ pendingInvitation?.email }} odmah prestaje važiti. Novi poziv možete poslati poslije opoziva.</p>
          </template>
          <template v-if="form === 'unlink'">
            <h3>Prekid veze s nalogom · {{ details?.person.firstName }} {{ details?.person.lastName }}</h3>
            <p>Nalog odmah prestaje predstavljati ovu osobu. Sam nalog ostaje, a osobu možete ponovo pozvati. Prekid se ne može poništiti.</p>
            <label>Razlog prekida<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          </template>
          <template v-if="form === 'verify'">
            <h3>Potvrda identiteta · {{ details?.person.firstName }} {{ details?.person.lastName }}</h3>
            <p>Potvrđujete da ste identitet provjerili lično, uvidom u dokument. Broj i kopija dokumenta se ne unose; bilježe se način provjere, vrijeme i vaš nalog.</p>
            <label>Način provjere<select v-model="fields.method"><option v-for="(label, method) in verificationMethods" :key="method" :value="method">{{ label }}</option></select></label>
            <label>Napomena<input v-model="fields.note" maxlength="500" :required="fields.method === 'OTHER'"><small>{{ fields.method === 'OTHER' ? 'Opišite kako je identitet provjeren.' : 'Opciono.' }}</small></label>
          </template>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : form === 'verify' ? 'Potvrdi identitet' : form === 'invite' ? 'Pošalji poziv' : form === 'revoke-invitation' ? 'Potvrdi opoziv' : form === 'unlink' ? 'Potvrdi prekid' : 'Sačuvaj' }}</button><button type="button" class="secondary compact" @click="form = details ? 'details' : ''; candidates = []; error = ''">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <template v-if="!personId">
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
    </template>
  </section>
</template>
