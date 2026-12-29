<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { adminRequest, ApiError, dateLabel, instantOrNull } from '../../shared/api/admin'
import type { Area, AreaWarden, Assignment, Jurisdiction, Page, TerritoryStatus } from '../../shared/api/admin'
import type { AreaGuide } from '../../shared/api/waters'
import { waterKinds } from '../../shared/api/waters'
import OrganizationLookup from './OrganizationLookup.vue'
import AreaCalendar from './AreaCalendar.vue'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Form = '' | 'create' | 'rename' | 'jurisdiction' | 'history' | 'warden' | 'revoke-warden' | 'guide' | 'calendar'
const isSystem = computed(() => props.context.role === 'SYSTEM_ADMIN')
// The administrator of the association decides which of its wardens work in which of its areas.
const isAssociation = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
const wardens = ref<Assignment[]>([])
const moreWardens = ref(false)
const selectedWarden = ref<AreaWarden>()
const wardenFields = reactive({ assignmentId: '', validFrom: '', validUntil: '' })
// Only exceptions are spelled out beside a name; a warden who works in the area now needs no remark.
const wardenRemarks: Partial<Record<TerritoryStatus, string>> = { SCHEDULED: 'zakazano', ROLE_INACTIVE: 'uloga nije aktivna', NO_JURISDICTION: 'bez nadležnosti udruženja' }
const rows = ref<Area[]>([])
const history = ref<Jurisdiction[]>([])
const search = ref('')
const page = ref(0)
const hasNext = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const selected = ref<Area>()
const guide = ref<AreaGuide>()
const current = (area: Area) => assignable(area) && Date.parse(area.jurisdiction!.validFrom) <= Date.now()
async function editGuide(item: Area) {
  open('guide', item)
  guide.value = undefined
  try {
    const data = await adminRequest<AreaGuide>(props.context.id, '/jurisdictions/' + item.jurisdiction!.id + '/guide')
    if (selected.value === item && form.value === 'guide') guide.value = data
  } catch (cause) { if (selected.value === item) failure(cause) }
}
const fields = reactive({ name: '', organizationId: '', effectiveFrom: '', validUntil: '', basis: '', reason: '' })
const zone = Intl.DateTimeFormat().resolvedOptions().timeZone
let controller: AbortController | undefined

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Radnja nije uspjela.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
async function load() {
  controller?.abort()
  controller = new AbortController()
  const current = controller
  loading.value = true; error.value = ''; reauthenticate.value = false
  try {
    const data = await adminRequest<Page<Area>>(props.context.id, '/areas?page=' + page.value + '&search=' + encodeURIComponent(search.value), 'GET', undefined, current.signal)
    if (current.signal.aborted) return
    rows.value = data.items; hasNext.value = data.hasNext
  } catch (cause) { if (!current.signal.aborted) failure(cause) }
  finally { if (!current.signal.aborted) loading.value = false }
}
function open(action: Form, item?: Area) {
  error.value = ''; success.value = ''; reauthenticate.value = false
  form.value = action; selected.value = item
  Object.assign(fields, { name: item?.name ?? '', organizationId: '', effectiveFrom: '', validUntil: '', basis: '', reason: '' })
}
/** A new authorization can be given only while the association's jurisdiction over the area has not ended. */
function assignable(item: Area) {
  return !!item.jurisdiction && (!item.jurisdiction.validUntil || new Date(item.jurisdiction.validUntil).getTime() > Date.now())
}
async function wardenForm(item: Area) {
  open('warden', item)
  Object.assign(wardenFields, { assignmentId: '', validFrom: '', validUntil: '' })
  // The list of an earlier opening is never offered for this area while the new one loads.
  wardens.value = []; moreWardens.value = false
  try {
    const data = await adminRequest<Page<Assignment>>(props.context.id, '/wardens?page=0')
    // A warden already responsible for the area is not offered again.
    const present = new Set((item.wardens ?? []).map(w => w.warden.id))
    wardens.value = data.items.filter(w => !present.has(w.user.id)); moreWardens.value = data.hasNext
  } catch (cause) { failure(cause) }
}
function revokeWardenForm(item: Area, warden: AreaWarden) {
  open('revoke-warden', item); selectedWarden.value = warden
}
function wardenPeriod(item: AreaWarden) {
  const remark = wardenRemarks[item.status]
  const until = item.validUntil ? 'do ' + dateLabel(item.validUntil) : ''
  const from = item.status === 'SCHEDULED' ? 'od ' + dateLabel(item.validFrom) : ''
  return [remark, from, until].filter(Boolean).join(', ')
}
async function showHistory(item: Area) {
  open('history', item); history.value = []
  try { history.value = await adminRequest<Jurisdiction[]>(props.context.id, '/areas/' + item.id + '/jurisdictions') }
  catch (cause) { failure(cause) }
}
/** Describes the period relative to now, so a scheduled or ended jurisdiction is never read as current. */
function periodLabel(item: Jurisdiction): string {
  const now = Date.now()
  if (new Date(item.validFrom).getTime() > now) return 'Zakazano od ' + dateLabel(item.validFrom)
  if (item.validUntil && new Date(item.validUntil).getTime() <= now) return 'Prestala ' + dateLabel(item.validUntil)
  return 'Od ' + dateLabel(item.validFrom) + (item.validUntil ? ' do ' + dateLabel(item.validUntil) : '')
}
async function save() {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  try {
    const item = selected.value
    if (form.value === 'guide' && item?.jurisdiction && guide.value) {
      const { latitude, longitude } = guide.value
      await adminRequest(props.context.id, '/jurisdictions/' + item.jurisdiction.id + '/guide', 'PUT', {
        guide: { ...guide.value, latitude: typeof latitude === 'number' ? latitude : null, longitude: typeof longitude === 'number' ? longitude : null },
        reason: fields.reason,
      })
    } else if (form.value === 'create') {
      await adminRequest(props.context.id, '/areas', 'POST', { name: fields.name, reason: fields.reason })
    } else if (form.value === 'rename' && item) {
      await adminRequest(props.context.id, '/areas/' + item.id, 'PUT', { version: item.version, name: fields.name, reason: fields.reason })
    } else if (form.value === 'jurisdiction' && item) {
      await adminRequest(props.context.id, '/areas/' + item.id + '/jurisdiction', 'POST', { version: item.version, organizationId: fields.organizationId,
        effectiveFrom: instantOrNull(fields.effectiveFrom), validUntil: instantOrNull(fields.validUntil), basis: fields.basis, reason: fields.reason })
    } else if (form.value === 'warden' && item) {
      await adminRequest(props.context.id, '/territories', 'POST', { assignmentId: wardenFields.assignmentId, areaId: item.id,
        validFrom: instantOrNull(wardenFields.validFrom), validUntil: instantOrNull(wardenFields.validUntil), reason: fields.reason })
    } else if (form.value === 'revoke-warden' && selectedWarden.value) {
      await adminRequest(props.context.id, '/territories/' + selectedWarden.value.authorizationId + '/revoke', 'POST',
        { version: selectedWarden.value.version, reason: fields.reason })
    }
    form.value = ''; success.value = 'Promjena je sačuvana.'
    await load()
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
onMounted(load)
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Ribolovna područja">
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p><a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="busy" @click="form = ''; load()">Osvježi područja</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <form class="search-row" @submit.prevent="page = 0; load()">
        <input v-model="search" aria-label="Pretraga područja" placeholder="Pretraži po nazivu" maxlength="240" :disabled="busy">
        <button class="secondary compact" :disabled="busy || loading">Pretraži</button>
      </form>
      <button v-if="isSystem" class="primary compact" :disabled="busy" @click="open('create')">Novo područje</button>
    </div>
    <p v-if="!isSystem">Prikazana su područja koja su bila ili jesu u nadležnosti vašeg udruženja. Nadležnost evidentira administrator sistema.</p>

    <section v-if="form" class="editor" aria-label="Uređivanje područja">
      <AreaCalendar v-if="form === 'calendar' && selected?.jurisdiction" :key="selected.jurisdiction.id"
        :area="selected.name" :context="context.id" :jurisdiction="selected.jurisdiction.id"
        @close="form = ''" @busy="busy = $event; emit('busy', $event)" />
      <template v-else-if="form === 'history'">
        <h3>Historija nadležnosti · {{ selected?.name }}</h3>
        <ul class="history-list"><li v-for="item in history" :key="item.id"><strong>{{ item.organization.name }}</strong><span>{{ dateLabel(item.validFrom) }} — {{ dateLabel(item.validUntil) }}</span><span>Osnov: {{ item.basis }}</span></li></ul>
        <p v-if="history.length === 0 && !error">Nema evidentirane nadležnosti.</p>
        <button class="secondary compact" @click="form = ''">Zatvori</button>
      </template>
      <div v-else-if="form === 'guide' && !guide">
        <p v-if="!error" role="status">Učitavanje podataka za portal…</p>
        <button type="button" class="secondary compact" @click="form = ''">Zatvori</button>
      </div>
      <form v-else @submit.prevent="save">
        <fieldset :disabled="busy">
          <template v-if="form === 'create' || form === 'rename'">
            <h3>{{ form === 'create' ? 'Novo područje' : 'Uredi područje' }}</h3>
            <label>Naziv područja<input v-model="fields.name" required maxlength="240"></label>
            <p v-if="form === 'create'">Nadležnost udruženja dodjeljuje se nakon kreiranja područja.</p>
          </template>
          <template v-if="form === 'guide' && guide">
            <h3>Javni portal · {{ selected?.name }}</h3>
            <div class="form-columns">
              <label>Naziv vode ili revira<input v-model="guide.title" required maxlength="160"></label>
              <label>Vrsta<select v-model="guide.kind" aria-label="Vrsta" required>
                <option disabled :value="null">Izaberite vrstu</option>
                <option v-for="(label, key) in waterKinds" :key="key" :value="key">{{ label }}</option>
              </select></label>
            </div>
            <p>Tačka pristupa na karti je opciona. Unesite obje koordinate u decimalnim stepenima ili ostavite oba polja prazna.</p>
            <div class="form-columns">
              <label>Geografska širina<input v-model.number="guide.latitude" type="number" min="-85" max="85" step="any"></label>
              <label>Geografska dužina<input v-model.number="guide.longitude" type="number" min="-180" max="180" step="any"></label>
            </div>
            <label>Kako do vode<textarea v-model="guide.directions" rows="2" maxlength="1000"></textarea></label>
            <label>Pravila ribolova<textarea v-model="guide.rules" rows="5" required maxlength="4000"></textarea></label>
            <label class="checkbox"><input type="checkbox" v-model="guide.published"> Objavi na javnom portalu</label>
            <p>Posjetioci bez prijave vidjet će ove podatke, kontakt udruženja, zabrane i ponudu dozvola. Isključite objavu da povučete vodu s portala.</p>
          </template>
          <template v-if="form === 'jurisdiction'">
            <h3>Dodjela nadležnosti · {{ selected?.name }}</h3>
            <p>Prethodna nadležnost prestaje na početku nove i ostaje u historiji. Ribočuvari prethodnog udruženja od tada više ne rade u ovom području.</p>
            <OrganizationLookup v-model="fields.organizationId" :context="context.id" type="ASSOCIATION" label="Nadležno udruženje" />
            <div class="form-columns">
              <label>Početak nadležnosti ({{ zone }})<input v-model="fields.effectiveFrom" type="datetime-local"><small>Prazno polje znači odmah.</small></label>
              <label>Kraj nadležnosti ({{ zone }})<input v-model="fields.validUntil" type="datetime-local"><small>Opciono. Prazno znači bez krajnjeg roka.</small></label>
            </div>
            <label>Osnov nadležnosti<input v-model="fields.basis" required maxlength="500"><small>Broj i datum rješenja ili drugog potvrđenog dokumenta.</small></label>
          </template>
          <template v-if="form === 'warden'">
            <h3>Nadležni ribočuvar · {{ selected?.name }}</h3>
            <p>Područje može imati više nadležnih ribočuvara. Ribočuvar radi u području dok važe njegova uloga, ova dodjela i nadležnost udruženja.</p>
            <label>Ribočuvar<select v-model="wardenFields.assignmentId" required><option value="">Odaberite ribočuvara</option>
              <option v-for="w in wardens" :key="w.id" :value="w.id">{{ w.user.displayName }}</option></select>
              <small v-if="!wardens.length">Nema ribočuvara udruženja koji već nisu nadležni za ovo područje.</small>
              <small v-else-if="moreWardens">Prikazano je prvih 50 ribočuvara.</small></label>
            <div class="form-columns">
              <label>Početak ({{ zone }})<input v-model="wardenFields.validFrom" type="datetime-local"><small>Prazno polje znači odmah.</small></label>
              <label>Kraj ({{ zone }})<input v-model="wardenFields.validUntil" type="datetime-local"><small>Opciono. Prazno znači bez krajnjeg roka.</small></label>
            </div>
          </template>
          <template v-if="form === 'revoke-warden'">
            <h3>Opoziv nadležnog ribočuvara</h3><p><strong>{{ selectedWarden?.warden.displayName }}</strong> · {{ selected?.name }}</p>
            <p>Ribočuvar nakon potvrde više ne radi u ovom području. Zapis ostaje u historiji i opoziv se ne može poništiti.</p>
          </template>
          <label>Razlog promjene<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : form === 'revoke-warden' ? 'Potvrdi opoziv' : form === 'warden' ? 'Dodijeli' : 'Sačuvaj' }}</button><button type="button" class="secondary compact" @click="form = ''">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <p v-if="loading" role="status">Učitavanje područja…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Ribolovna područja dostupna u izabranoj ulozi</caption><thead><tr><th>Područje</th><th>Nadležno udruženje</th><th>Nadležnost</th><th>Nadležni ribočuvari</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in rows" :key="item.id"><td><strong>{{ item.name }}</strong></td>
          <td>{{ item.jurisdiction?.organization.name ?? 'Bez nadležnog udruženja' }}</td>
          <td><template v-if="item.jurisdiction">{{ periodLabel(item.jurisdiction) }}<small>Osnov: {{ item.jurisdiction.basis }}</small></template><template v-else>—</template></td>
          <td>
            <ul v-if="item.wardens?.length" class="warden-list">
              <li v-for="w in item.wardens" :key="w.authorizationId"><span>{{ w.warden.displayName }}<small v-if="isSystem">{{ w.organization.name }}</small>
                <small v-if="wardenPeriod(w)">{{ wardenPeriod(w) }}</small></span>
                <button v-if="isAssociation" class="text-button" :disabled="busy" :aria-label="'Opozovi ' + w.warden.displayName" @click="revokeWardenForm(item, w)">Opozovi</button></li>
            </ul>
            <template v-else>—</template>
          </td>
          <td class="row-actions">
            <button v-if="isSystem" class="text-button" :disabled="busy" @click="open('rename', item)">Uredi</button>
            <button v-if="isSystem" class="text-button" :disabled="busy" @click="open('jurisdiction', item)">Dodijeli nadležnost</button>
            <button v-if="isAssociation && current(item)" class="text-button" :disabled="busy" @click="editGuide(item)">Javni portal</button>
            <button v-if="isAssociation && current(item)" class="text-button" :disabled="busy" @click="open('calendar', item)">Kalendar</button>
            <button v-if="isAssociation && assignable(item)" class="text-button" :disabled="busy" @click="wardenForm(item)">Dodaj ribočuvara</button>
            <button class="text-button" :disabled="busy" @click="showHistory(item)">Historija</button>
          </td></tr>
        <tr v-if="!rows.length"><td colspan="5">Nema područja za ovaj pregled.</td></tr>
      </tbody></table>
    </div>
    <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || busy" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || busy" @click="page++; load()">Sljedeća</button></div>
  </section>
</template>
