<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext, Role } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { adminRequest, ApiError, dateLabel, organizationTypes } from '../../shared/api/admin'
import type { Organization, OrganizationType, User, Assignment, AuditEvent, Affiliation, Page } from '../../shared/api/admin'
import AreaAdmin from './AreaAdmin.vue'
import InvitationAdmin from './InvitationAdmin.vue'
import AssociationAdmins from './AssociationAdmins.vue'
import OrganizationLookup from './OrganizationLookup.vue'
import MembershipAdmin from './MembershipAdmin.vue'
import FeeAdmin from './FeeAdmin.vue'
import PermitCatalogAdmin from './PermitCatalogAdmin.vue'
import FishingBansAdmin from './FishingBansAdmin.vue'
import PermitRequestsAdmin from './PermitRequestsAdmin.vue'
import IssuedPermitsAdmin from './IssuedPermitsAdmin.vue'
import InspectionList from './InspectionList.vue'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean]; 'organization-changed': [] }>()
type Tab = 'organizations' | 'users' | 'roles' | 'events' | 'invitations' | 'areas' | 'membership' | 'fees' | 'permits' | 'requests' | 'issued' | 'bans' | 'inspections'
// These tabs are separate components with their own loading and forms.
const componentTabs: Tab[] = ['invitations', 'areas', 'membership', 'fees', 'permits', 'requests', 'issued', 'bans', 'inspections']
// Everyday records of an association, kept by its staff and closed to the system level.
// People have no tab of their own: an association keeps them as members, entered and opened from Članstvo.
const staffTabs: Tab[] = ['membership', 'fees', 'permits', 'requests', 'issued', 'bans']
// Findings of wardens are open to the administrator of the association only (IZV-01).
const administratorTabs: Tab[] = ['inspections']
// Accounts, roles and invitations stay with the system level, which appoints the administrators of associations.
// An association's people are kept as members; inviting its own staff comes later.
const systemTabs: Tab[] = ['users', 'roles', 'invitations']
type Form = '' | 'organization' | 'parent' | 'user' | 'revoke' | 'history'
const isSystem = computed(() => props.context.role === 'SYSTEM_ADMIN')
const allTabs: { id: Tab; name: string }[] = [{ id: 'organizations', name: 'Organizacije' }, { id: 'users', name: 'Korisnici' }, { id: 'roles', name: 'Uloge' }, { id: 'invitations', name: 'Pozivi' },
  { id: 'areas', name: 'Područja' }, { id: 'membership', name: 'Članstvo' },
  { id: 'fees', name: 'Članarine' }, { id: 'permits', name: 'Cjenovnik dozvola' },
  { id: 'requests', name: 'Zahtjevi za dozvole' }, { id: 'issued', name: 'Izdate dozvole' }, { id: 'bans', name: 'Zabrane ribolova' }, { id: 'inspections', name: 'Kontrole' }, { id: 'events', name: 'Historija promjena' }]
// People, memberships, fees, permits and bans belong to association staff only; an operator has no administrative records.
// The change history is not needed for now. It is hidden, not removed: a development build shows it when localStorage holds ribolov.deferred-tabs=show, which the browser tests use.
const deferredTabs: Tab[] = ['events']
const showDeferred = import.meta.env.DEV && localStorage.getItem('ribolov.deferred-tabs') === 'show'
const tabs = computed(() => (props.context.role === 'OPERATOR' ? allTabs.filter(item => staffTabs.includes(item.id))
  : props.context.role === 'SYSTEM_ADMIN' ? allTabs.filter(item => !staffTabs.includes(item.id) && !administratorTabs.includes(item.id))
  : allTabs.filter(item => !systemTabs.includes(item.id))).filter(item => showDeferred || !deferredTabs.includes(item.id)))
const tab = ref<Tab>(props.context.role === 'OPERATOR' ? 'membership' : 'organizations')
const organizations = ref<Organization[]>([])
const users = ref<User[]>([])
const assignments = ref<Assignment[]>([])
const events = ref<AuditEvent[]>([])
const history = ref<Affiliation[]>([])
const search = ref('')
const page = ref(0)
const hasNext = ref(false)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const editOrganization = ref<Organization>()
const editUser = ref<User>()
const editAssignment = ref<Assignment>()
// The fee to open when the membership tab sends the user to the fees tab.
const feeTarget = ref<string>()
const fields = reactive({ name: '', type: 'ASSOCIATION' as OrganizationType, email: '', phone: '', paymentInstructions: '', parentId: '', subject: '', active: true,
  effectiveFrom: '', reason: '' })
// The emblem in the organization form: the one already set, a newly chosen file, or its removal.
const emblem = reactive({ current: '', preview: '', data: '', remove: false, error: '' })
const emblemTypes = ['image/png', 'image/jpeg', 'image/webp']
const emblemMaxBytes = 262_144
const emblemChanged = computed(() => !!emblem.data || emblem.remove)
function resetEmblem() {
  if (emblem.current) URL.revokeObjectURL(emblem.current)
  Object.assign(emblem, { current: '', preview: '', data: '', remove: false, error: '' })
}
async function loadEmblem(item: Organization) {
  if (!item.emblemUpdatedAt) return
  try {
    const response = await fetch('/api/v1/admin/organizations/' + item.id + '/emblem',
      { headers: { 'X-Access-Context': props.context.id }, credentials: 'same-origin', cache: 'no-store' })
    if (response.ok && editOrganization.value?.id === item.id) emblem.current = URL.createObjectURL(await response.blob())
  } catch { /* The form still works; the current emblem is only not previewed. */ }
}
function pickEmblem(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  emblem.error = ''
  if (!file) return
  if (!emblemTypes.includes(file.type)) { emblem.error = 'Grb mora biti PNG, JPEG ili WebP slika.'; return }
  if (file.size > emblemMaxBytes) { emblem.error = 'Grb mora biti slika veličine do 256 KB.'; return }
  const reader = new FileReader()
  reader.onload = () => {
    const url = String(reader.result)
    Object.assign(emblem, { preview: url, data: url.slice(url.indexOf(',') + 1), remove: false })
  }
  reader.onerror = () => { emblem.error = 'Slika nije pročitana. Pokušajte ponovo.' }
  reader.readAsDataURL(file)
}
function removeEmblem() { Object.assign(emblem, { preview: '', data: '', remove: !!emblem.current, error: '' }) }
const roleOptions = computed<Role[]>(() => isSystem.value ? ['MINISTRY_ANALYST', 'FEDERATION_ANALYST', 'ASSOCIATION_ADMIN'] : ['OPERATOR', 'WARDEN'])
// A federation belongs to a ministry; an association to a federation or, where there is none, directly to a ministry.
const parentType = computed<OrganizationType[]>(() => fields.type === 'FEDERATION' ? ['MINISTRY'] : ['FEDERATION', 'MINISTRY'])
const zone = Intl.DateTimeFormat().resolvedOptions().timeZone
let requestNumber = 0
let controller: AbortController | undefined

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Radnja nije uspjela.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
async function load() {
  const request = ++requestNumber
  controller?.abort()
  controller = new AbortController()
  loading.value = true; error.value = ''; reauthenticate.value = false
  organizations.value = []; users.value = []; assignments.value = []; events.value = []
  const path = '/' + tab.value + '?page=' + page.value + '&search=' + encodeURIComponent(search.value)
  try {
    const data = await adminRequest<Page<Organization | User | Assignment | AuditEvent>>(props.context.id, path, 'GET', undefined, controller.signal)
    if (request !== requestNumber) return
    hasNext.value = data.hasNext
    if (tab.value === 'organizations') organizations.value = data.items as Organization[]
    else if (tab.value === 'users') users.value = data.items as User[]
    else if (tab.value === 'roles') assignments.value = data.items as Assignment[]
    else events.value = data.items as AuditEvent[]
  } catch (cause) { if (request === requestNumber && !controller.signal.aborted) failure(cause) }
  finally { if (request === requestNumber) loading.value = false }
}
function switchTab(value: Tab) {
  if (saving.value) return
  tab.value = value; page.value = 0; search.value = ''; form.value = ''; success.value = ''; feeTarget.value = undefined; if (!componentTabs.includes(value)) void load()
}
function openFee(id: string) { switchTab('fees'); feeTarget.value = id }
function clearForm() {
  error.value = ''; success.value = ''; reauthenticate.value = false
  editOrganization.value = undefined; editUser.value = undefined; editAssignment.value = undefined
  resetEmblem()
  Object.assign(fields, { name: '', type: 'ASSOCIATION', email: '', phone: '', paymentInstructions: '', parentId: '', subject: '', active: true, effectiveFrom: '', reason: '' })
}
function organizationForm(item?: Organization) {
  clearForm(); form.value = 'organization'; editOrganization.value = item
  if (item) {
    Object.assign(fields, { name: item.name, type: item.type, email: item.contactEmail ?? '', phone: item.contactPhone ?? '', paymentInstructions: item.paymentInstructions ?? '', parentId: item.parent?.id ?? '' })
    void loadEmblem(item)
  }
}
function userForm(item: User) {
  clearForm(); form.value = 'user'; editUser.value = item
  if (item) Object.assign(fields, { name: item.displayName, subject: item.subject, active: item.active })
}
function parentForm(item: Organization) {
  clearForm(); editOrganization.value = item; fields.type = item.type; form.value = 'parent'
}
function revokeForm(item: Assignment) {
  clearForm(); editAssignment.value = item; form.value = 'revoke'
}
async function showHistory(item: Organization) {
  clearForm(); form.value = 'history'; editOrganization.value = item; history.value = []
  try { history.value = await adminRequest<Affiliation[]>(props.context.id, '/organizations/' + item.id + '/history') }
  catch (cause) { failure(cause) }
}
function timestamp(value: string) {
  if (!value) return null
  const result = new Date(value)
  if (Number.isNaN(result.getTime())) throw new Error('Datum nije ispravan.')
  return result.toISOString()
}
async function save() {
  if (saving.value) return
  saving.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  let organizationChanged = false
  try {
    if (form.value === 'organization') {
      const item = editOrganization.value
      const saved = await adminRequest<Organization>(props.context.id, '/organizations' + (item ? '/' + item.id : ''), item ? 'PUT' : 'POST',
        { ...(item ? { version: item.version, paymentInstructions: fields.paymentInstructions || null } : { type: fields.type, parentId: fields.type === 'MINISTRY' ? null : fields.parentId }),
          name: fields.name, contactEmail: fields.email || null, contactPhone: fields.phone || null, reason: fields.reason })
      organizationChanged = true
      if (item && emblemChanged.value) {
        try {
          await adminRequest(props.context.id, '/organizations/' + item.id + '/emblem', 'PUT',
            { version: saved.version, image: emblem.remove ? null : emblem.data, reason: fields.reason })
        } catch (cause) {
          // The other changes are already saved; the form closes so that it is reopened with the new version.
          form.value = ''; resetEmblem(); await load()
          const message = 'Podaci su sačuvani, ali grb nije: ' + (cause instanceof Error ? cause.message : 'pokušajte ponovo.')
          throw cause instanceof ApiError ? new ApiError(message, cause.status, cause.reauthenticate, cause.problem) : new Error(message)
        }
      }
    } else if (form.value === 'parent' && editOrganization.value) {
      await adminRequest(props.context.id, '/organizations/' + editOrganization.value.id + '/parent', 'POST',
        { version: editOrganization.value.version, parentId: fields.parentId, effectiveFrom: timestamp(fields.effectiveFrom), reason: fields.reason })
    } else if (form.value === 'user') {
      const item = editUser.value
      if (!item) throw new Error('Odaberite korisnika.')
      await adminRequest(props.context.id, '/users/' + item.id, 'PUT',
        { version: item.version, active: fields.active, displayName: fields.name, reason: fields.reason })
    } else if (form.value === 'revoke' && editAssignment.value) {
      await adminRequest(props.context.id, '/roles/' + editAssignment.value.id + '/revoke', 'POST',
        { version: editAssignment.value.version, reason: fields.reason })
    }
    form.value = ''; resetEmblem(); success.value = 'Promjena je sačuvana.'
    await load()
  } catch (cause) { failure(cause) }
  finally {
    saving.value = false; emit('busy', false)
    // The name and the emblem beside the role come from the access contexts.
    if (organizationChanged) emit('organization-changed')
  }
}
const actionNames: Record<string, string> = {
  INVITATION_CREATED: 'Kreiranje poziva', INVITATION_REVOKED: 'Opoziv poziva', INVITATION_RESENT: 'Ponovno slanje poziva', INVITATION_ACCEPTED: 'Prihvatanje poziva',
  BOOTSTRAP_ADMIN: 'Početni administrator', ORGANIZATION_CREATED: 'Nova organizacija', ORGANIZATION_UPDATED: 'Izmjena organizacije', EMBLEM_CHANGED: 'Promjena grba',
  PARENT_CHANGED: 'Promjena pripadnosti', USER_CONNECTED: 'Povezivanje naloga', USER_UPDATED: 'Izmjena korisnika', ROLE_GRANTED: 'Dodjela uloge', ROLE_REVOKED: 'Opoziv uloge',
  AREA_CREATED: 'Novo područje', AREA_UPDATED: 'Izmjena područja', JURISDICTION_ASSIGNED: 'Dodjela nadležnosti nad područjem',
  TERRITORY_GRANTED: 'Dodjela područja ribočuvaru', TERRITORY_REVOKED: 'Opoziv područja ribočuvaru',
}
onMounted(() => { if (!componentTabs.includes(tab.value)) void load() })
onBeforeUnmount(() => { requestNumber++; controller?.abort(); resetEmblem() })
</script>

<template>
  <div class="admin-console">
    <nav class="admin-tabs" aria-label="Administrativne evidencije">
      <button v-for="item in tabs" :key="item.id" :class="{ active: tab === item.id }" :aria-current="tab === item.id ? 'page' : undefined" :disabled="saving" @click="switchTab(item.id)">{{ item.name }}</button>
    </nav>
    <InvitationAdmin v-if="tab === 'invitations'" :context="context" @busy="saving = $event; emit('busy', $event)" />
    <AreaAdmin v-else-if="tab === 'areas'" :context="context" @busy="saving = $event; emit('busy', $event)" />
    <MembershipAdmin v-else-if="tab === 'membership'" :context="context" @busy="saving = $event; emit('busy', $event)" @open-fee="openFee" />
    <FeeAdmin v-else-if="tab === 'fees'" :key="feeTarget ?? 'list'" :context="context" :initial="feeTarget" @busy="saving = $event; emit('busy', $event)" />
    <PermitCatalogAdmin v-else-if="tab === 'permits'" :context="context" @busy="saving = $event; emit('busy', $event)" />
    <PermitRequestsAdmin v-else-if="tab === 'requests'" :context="context" @busy="saving = $event; emit('busy', $event)" />
    <IssuedPermitsAdmin v-else-if="tab === 'issued'" :context="context" @busy="saving = $event; emit('busy', $event)" />
    <FishingBansAdmin v-else-if="tab === 'bans'" :context="context" @busy="saving = $event; emit('busy', $event)" />
    <InspectionList v-else-if="tab === 'inspections'" :context="context" @busy="saving = $event; emit('busy', $event)" />
    <template v-else>
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p><a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="saving" @click="form = ''; load()">Osvježi pregled</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <form v-if="tab === 'organizations' || tab === 'users'" class="search-row" @submit.prevent="page = 0; load()">
        <input v-model="search" :aria-label="tab === 'organizations' ? 'Pretraga organizacija' : 'Pretraga korisnika'" placeholder="Pretraži po nazivu ili imenu" maxlength="240" :disabled="saving">
        <button class="secondary compact" :disabled="saving || loading">Pretraži</button>
      </form>
      <button v-if="tab === 'organizations' && isSystem" class="primary compact" :disabled="saving" @click="organizationForm()">Nova organizacija</button>
      <button v-if="tab === 'roles'" class="primary compact" :disabled="saving" @click="switchTab('invitations')">Pozovi korisnika</button>
    </div>

    <section v-if="form" class="editor" aria-label="Uređivanje evidencije">
      <template v-if="form === 'history'">
        <h3>Historija pripadnosti · {{ editOrganization?.name }}</h3>
        <ul class="history-list"><li v-for="item in history" :key="item.id"><strong>{{ item.parent.name }}</strong><span>{{ dateLabel(item.validFrom) }} — {{ dateLabel(item.validUntil) }}</span></li></ul>
        <p v-if="history.length === 0">Nema evidentiranih veza.</p>
        <button class="secondary compact" @click="form = ''">Zatvori</button>
      </template>
      <form v-else @submit.prevent="save">
        <fieldset :disabled="saving">
          <template v-if="form === 'organization'">
            <h3>{{ editOrganization ? 'Uredi organizaciju' : 'Nova organizacija' }}</h3>
            <label>Naziv<input v-model="fields.name" required maxlength="240" autocomplete="organization"></label>
            <label v-if="!editOrganization">Tip<select v-model="fields.type"><option v-for="(label, type) in organizationTypes" :key="type" :value="type">{{ label }}</option></select></label>
            <OrganizationLookup v-if="!editOrganization && fields.type !== 'MINISTRY'" v-model="fields.parentId" :context="context.id" :type="parentType" label="Nadređena organizacija" />
            <div class="form-columns"><label>Email<input v-model="fields.email" type="email" maxlength="254" autocomplete="email"></label><label>Telefon<input v-model="fields.phone" type="tel" maxlength="50" autocomplete="tel"></label></div>
            <label v-if="editOrganization?.type === 'ASSOCIATION'">Uputstvo za uplatu<textarea v-model="fields.paymentInstructions" maxlength="1000" rows="4"></textarea>
              <small>Vidi ga ribolovac kada mu odobrite zahtjev za dozvolu: broj računa, primalac, svrha uplate ili gdje se plaća gotovinom.</small></label>
            <div v-if="editOrganization" class="emblem-field" role="group" aria-labelledby="emblem-label">
              <span id="emblem-label" class="field-label">Grb</span>
              <div class="emblem-row">
                <img v-if="emblem.preview" class="emblem" :src="emblem.preview" alt="Novi grb">
                <img v-else-if="emblem.current && !emblem.remove" class="emblem" :src="emblem.current" alt="Trenutni grb">
                <span v-else class="emblem empty" aria-hidden="true">Bez grba</span>
                <label class="secondary compact file-pick">{{ emblem.current || emblem.preview ? 'Promijeni sliku' : 'Dodaj sliku' }}
                  <input type="file" accept="image/png,image/jpeg,image/webp" @change="pickEmblem"></label>
                <button v-if="emblem.preview || (emblem.current && !emblem.remove)" type="button" class="text-button" @click="removeEmblem">Ukloni grb</button>
              </div>
              <small>PNG, JPEG ili WebP do 256 KB. Najbolje izgleda kvadratna slika.<template v-if="emblem.remove"> Grb će biti uklonjen nakon čuvanja.</template></small>
              <p v-if="emblem.error" class="error-text" role="alert">{{ emblem.error }}</p>
            </div>
          </template>
          <template v-if="form === 'parent'">
            <h3>Promjena pripadnosti · {{ editOrganization?.name }}</h3>
            <p>Prethodna veza ostaje u historiji.</p>
            <OrganizationLookup v-model="fields.parentId" :context="context.id" :type="parentType" :excluded="editOrganization?.parent?.id" label="Nova nadređena organizacija" />
            <label>Početak važenja ({{ zone }})<input v-model="fields.effectiveFrom" type="datetime-local"><small>Prazno polje znači odmah.</small></label>
          </template>
          <template v-if="form === 'user'">
            <h3>Uredi korisnika</h3>
            <label>Ime za prikaz<input v-model="fields.name" required maxlength="240" autocomplete="name"></label>
            <label v-if="editUser" class="checkbox"><input v-model="fields.active" type="checkbox"> Nalog je aktivan</label>
          </template>
          <template v-if="form === 'revoke'">
            <h3>Opoziv uloge</h3><p><strong>{{ editAssignment?.user.displayName }}</strong> · {{ editAssignment ? roleNames[editAssignment.role] : '' }} · {{ editAssignment?.organization?.name }}</p>
            <p>Ovlaštenje prestaje nakon potvrde. Historijski zapis ostaje sačuvan.</p>
          </template>
          <label>Razlog promjene<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          <div class="editor-actions"><button class="primary compact">{{ saving ? 'Čuvanje…' : form === 'revoke' ? 'Potvrdi opoziv' : 'Sačuvaj' }}</button><button type="button" class="secondary compact" @click="form = ''">Odustani</button></div>
        </fieldset>
      </form>
      <!-- At the system level an association's edit form also appoints its administrator, by invitation. -->
      <AssociationAdmins v-if="form === 'organization' && isSystem && editOrganization?.type === 'ASSOCIATION'" :key="editOrganization.id"
        :context-id="context.id" :association="editOrganization" @busy="emit('busy', $event)" />
    </section>

    <p v-if="loading" role="status">Učitavanje podataka…</p>
    <div v-else class="table-scroll">
      <table v-if="tab === 'organizations'"><caption class="sr-only">Organizacije dostupne u izabranoj ulozi</caption><thead><tr><th>Naziv</th><th>Tip</th><th v-if="isSystem">Nadređena organizacija</th><th>Kontakt</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in organizations" :key="item.id"><td><strong>{{ item.name }}</strong><small v-if="item.status !== 'ACTIVE'">Arhivirano</small></td><td>{{ organizationTypes[item.type] }}</td><td v-if="isSystem">{{ item.parent?.name ?? '—' }}</td><td>{{ item.contactEmail ?? '—' }}<small>{{ item.contactPhone }}</small></td><td class="row-actions">
          <button v-if="item.status === 'ACTIVE'" class="text-button" :disabled="saving" @click="organizationForm(item)">Uredi</button>
          <button v-if="isSystem && item.type !== 'MINISTRY' && item.status === 'ACTIVE'" class="text-button" :disabled="saving" @click="parentForm(item)">Promijeni pripadnost</button>
          <button v-if="isSystem && item.type !== 'MINISTRY'" class="text-button" :disabled="saving" @click="showHistory(item)">Historija</button>
        </td></tr><tr v-if="!organizations.length"><td :colspan="isSystem ? 5 : 4">Nema organizacija za ovaj pregled.</td></tr>
      </tbody></table>
      <table v-if="tab === 'users'"><caption class="sr-only">Korisnički nalozi</caption><thead><tr><th>Korisnik</th><th>Status</th><th v-if="isSystem">Radnje</th></tr></thead><tbody>
        <tr v-for="item in users" :key="item.id"><td><strong>{{ item.displayName }}</strong></td><td>{{ item.active ? 'Aktivan' : 'Neaktivan' }}</td><td v-if="isSystem"><button class="text-button" :disabled="saving" @click="userForm(item)">Uredi</button></td></tr>
        <tr v-if="!users.length"><td :colspan="isSystem ? 3 : 2">Nema korisnika za ovaj pregled.</td></tr>
      </tbody></table>
      <table v-if="tab === 'roles'"><caption class="sr-only">Dodjele uloga</caption><thead><tr><th>Korisnik i uloga</th><th>Organizacija</th><th>Važenje</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in assignments" :key="item.id"><td><strong>{{ item.user.displayName }}</strong><small>{{ roleNames[item.role] }}</small></td><td>{{ item.organization?.name ?? 'Sistemski / lični nivo' }}</td><td>{{ dateLabel(item.validFrom) }}<small>{{ item.revokedAt ? 'Opozvano: ' + dateLabel(item.revokedAt) : dateLabel(item.validUntil) }}</small></td><td>
          <button v-if="!item.revokedAt && roleOptions.includes(item.role)" class="text-button" :disabled="saving" @click="revokeForm(item)">Opozovi</button>
        </td></tr><tr v-if="!assignments.length"><td colspan="4">Nema dodjela za ovaj pregled.</td></tr>
      </tbody></table>
      <table v-if="tab === 'events'"><caption class="sr-only">Historija administrativnih promjena</caption><thead><tr><th>Vrijeme i radnja</th><th>Odgovorna osoba</th><th>Evidencija</th><th>Razlog</th></tr></thead><tbody>
        <tr v-for="item in events" :key="item.id"><td>{{ dateLabel(item.occurredAt) }}<small>{{ actionNames[item.action] ?? item.action }}</small></td><td>{{ item.actor }}</td><td>{{ item.organization ?? item.targetUser ?? 'Sistemski nivo' }}<small v-if="item.role">{{ roleNames[item.role] }}</small><small v-if="item.area">Područje: {{ item.area }}</small></td><td>{{ item.reason }}</td></tr>
        <tr v-if="!events.length"><td colspan="4">Nema zabilježenih promjena.</td></tr>
      </tbody></table>
    </div>
    <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || saving" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || saving" @click="page++; load()">Sljedeća</button></div>
    </template>
  </div>
</template>
