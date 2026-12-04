<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { adminRequest, ApiError, dateLabel, instantOrNull } from '../../shared/api/admin'
import type { Area, Assignment, Page, TerritoryAuthorization, TerritoryStatus } from '../../shared/api/admin'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
const isAssociation = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
const rows = ref<TerritoryAuthorization[]>([])
const wardens = ref<Assignment[]>([])
const areas = ref<Area[]>([])
const moreWardens = ref(false)
const moreAreas = ref(false)
const page = ref(0)
const hasNext = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<'' | 'grant' | 'revoke'>('')
const selected = ref<TerritoryAuthorization>()
const fields = reactive({ assignmentId: '', areaId: '', validFrom: '', validUntil: '', reason: '' })
const zone = Intl.DateTimeFormat().resolvedOptions().timeZone
const statuses: Record<TerritoryStatus, string> = { ACTIVE: 'Važi', SCHEDULED: 'Zakazano', EXPIRED: 'Isteklo', REVOKED: 'Opozvano',
  ROLE_INACTIVE: 'Ne važi: uloga ribočuvara nije aktivna', NO_JURISDICTION: 'Ne važi: područje nije u nadležnosti udruženja' }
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
    const data = await adminRequest<Page<TerritoryAuthorization>>(props.context.id, '/territories?page=' + page.value, 'GET', undefined, current.signal)
    if (current.signal.aborted) return
    rows.value = data.items; hasNext.value = data.hasNext
  } catch (cause) { if (!current.signal.aborted) failure(cause) }
  finally { if (!current.signal.aborted) loading.value = false }
}
/** Only areas whose jurisdiction has not ended can receive a new authorization. */
function assignable(area: Area) {
  return !!area.jurisdiction && (!area.jurisdiction.validUntil || new Date(area.jurisdiction.validUntil).getTime() > Date.now())
}
async function grantForm() {
  error.value = ''; success.value = ''; reauthenticate.value = false; selected.value = undefined
  Object.assign(fields, { assignmentId: '', areaId: '', validFrom: '', validUntil: '', reason: '' })
  form.value = 'grant'
  try {
    const [wardenPage, areaPage] = await Promise.all([
      adminRequest<Page<Assignment>>(props.context.id, '/wardens?page=0'),
      adminRequest<Page<Area>>(props.context.id, '/areas?page=0&search=')])
    wardens.value = wardenPage.items; moreWardens.value = wardenPage.hasNext
    areas.value = areaPage.items.filter(assignable); moreAreas.value = areaPage.hasNext
  } catch (cause) { failure(cause) }
}
function revokeForm(item: TerritoryAuthorization) {
  error.value = ''; success.value = ''; reauthenticate.value = false
  selected.value = item; fields.reason = ''; form.value = 'revoke'
}
async function save() {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false; success.value = ''
  try {
    if (form.value === 'grant') {
      await adminRequest(props.context.id, '/territories', 'POST', { assignmentId: fields.assignmentId, areaId: fields.areaId,
        validFrom: instantOrNull(fields.validFrom), validUntil: instantOrNull(fields.validUntil), reason: fields.reason })
    } else if (form.value === 'revoke' && selected.value) {
      await adminRequest(props.context.id, '/territories/' + selected.value.id + '/revoke', 'POST', { version: selected.value.version, reason: fields.reason })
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
  <section aria-label="Ovlaštenja ribočuvara po područjima">
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p><a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="busy" @click="form = ''; load()">Osvježi ovlaštenja</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <p>Ribočuvar radi u području samo dok važe njegova uloga, ovo ovlaštenje i nadležnost udruženja nad područjem.</p>
      <button v-if="isAssociation" class="primary compact" :disabled="busy" @click="grantForm">Dodijeli područje</button>
    </div>

    <form v-if="form" class="editor" @submit.prevent="save"><fieldset :disabled="busy">
      <template v-if="form === 'grant'">
        <h3>Novo ovlaštenje ribočuvara</h3>
        <label>Ribočuvar<select v-model="fields.assignmentId" required><option value="">Odaberite ribočuvara</option>
          <option v-for="item in wardens" :key="item.id" :value="item.id">{{ item.user.displayName }}</option></select>
          <small v-if="!wardens.length">Udruženje nema aktivnih ribočuvara. Pozovite korisnika u ulogu ribočuvara.</small>
          <small v-else-if="moreWardens">Prikazano je prvih 50 ribočuvara.</small></label>
        <label>Područje<select v-model="fields.areaId" required><option value="">Odaberite područje</option>
          <option v-for="item in areas" :key="item.id" :value="item.id">{{ item.name }}</option></select>
          <small v-if="!areas.length">Udruženje nema područje u nadležnosti. Nadležnost evidentira administrator sistema.</small>
          <small v-else-if="moreAreas">Prikazana su područja s prve stranice pregleda.</small></label>
        <div class="form-columns">
          <label>Početak ovlaštenja ({{ zone }})<input v-model="fields.validFrom" type="datetime-local"><small>Prazno polje znači odmah.</small></label>
          <label>Kraj ovlaštenja ({{ zone }})<input v-model="fields.validUntil" type="datetime-local"><small>Opciono. Prazno znači bez krajnjeg roka.</small></label>
        </div>
      </template>
      <template v-else>
        <h3>Opoziv ovlaštenja</h3><p><strong>{{ selected?.warden.displayName }}</strong> · {{ selected?.area.name }}</p>
        <p>Ribočuvar nakon potvrde više ne radi u ovom području. Zapis ostaje u historiji i opoziv se ne može poništiti.</p>
      </template>
      <label>Razlog promjene<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
      <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : form === 'revoke' ? 'Potvrdi opoziv' : 'Dodijeli' }}</button><button type="button" class="secondary compact" @click="form = ''">Odustani</button></div>
    </fieldset></form>

    <p v-if="loading" role="status">Učitavanje ovlaštenja…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Ovlaštenja ribočuvara po područjima</caption><thead><tr><th>Ribočuvar</th><th>Područje</th><th>Važenje</th><th>Stanje</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in rows" :key="item.id"><td><strong>{{ item.warden.displayName }}</strong><small v-if="!isAssociation">{{ item.organization.name }}</small></td>
          <td>{{ item.area.name }}</td>
          <td>{{ dateLabel(item.validFrom) }}<small>{{ item.revokedAt ? 'Opozvano: ' + dateLabel(item.revokedAt) : dateLabel(item.validUntil) }}</small></td>
          <td>{{ statuses[item.status] ?? item.status }}</td>
          <td class="row-actions"><button v-if="isAssociation && !item.revokedAt" class="text-button" :disabled="busy" @click="revokeForm(item)">Opozovi</button></td></tr>
        <tr v-if="!rows.length"><td colspan="5">Nema ovlaštenja za ovaj pregled.</td></tr>
      </tbody></table>
    </div>
    <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || busy" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || busy" @click="page++; load()">Sljedeća</button></div>
  </section>
</template>
