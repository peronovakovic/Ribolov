<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { adminRequest, ApiError, dateLabel, instantOrNull } from '../../shared/api/admin'
import type { Area, Jurisdiction, Page } from '../../shared/api/admin'
import OrganizationLookup from './OrganizationLookup.vue'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Form = '' | 'create' | 'rename' | 'jurisdiction' | 'history'
const isSystem = computed(() => props.context.role === 'SYSTEM_ADMIN')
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
    if (form.value === 'create') {
      await adminRequest(props.context.id, '/areas', 'POST', { name: fields.name, reason: fields.reason })
    } else if (form.value === 'rename' && item) {
      await adminRequest(props.context.id, '/areas/' + item.id, 'PUT', { version: item.version, name: fields.name, reason: fields.reason })
    } else if (form.value === 'jurisdiction' && item) {
      await adminRequest(props.context.id, '/areas/' + item.id + '/jurisdiction', 'POST', { version: item.version, organizationId: fields.organizationId,
        effectiveFrom: instantOrNull(fields.effectiveFrom), validUntil: instantOrNull(fields.validUntil), basis: fields.basis, reason: fields.reason })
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
      <template v-if="form === 'history'">
        <h3>Historija nadležnosti · {{ selected?.name }}</h3>
        <ul class="history-list"><li v-for="item in history" :key="item.id"><strong>{{ item.organization.name }}</strong><span>{{ dateLabel(item.validFrom) }} — {{ dateLabel(item.validUntil) }}</span><span>Osnov: {{ item.basis }}</span></li></ul>
        <p v-if="history.length === 0 && !error">Nema evidentirane nadležnosti.</p>
        <button class="secondary compact" @click="form = ''">Zatvori</button>
      </template>
      <form v-else @submit.prevent="save">
        <fieldset :disabled="busy">
          <template v-if="form === 'create' || form === 'rename'">
            <h3>{{ form === 'create' ? 'Novo područje' : 'Uredi područje' }}</h3>
            <label>Naziv područja<input v-model="fields.name" required maxlength="240"></label>
            <p v-if="form === 'create'">Nadležnost udruženja dodjeljuje se nakon kreiranja područja.</p>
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
          <label>Razlog promjene<textarea v-model="fields.reason" required maxlength="1000" rows="2"></textarea></label>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : 'Sačuvaj' }}</button><button type="button" class="secondary compact" @click="form = ''">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <p v-if="loading" role="status">Učitavanje područja…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Ribolovna područja dostupna u izabranoj ulozi</caption><thead><tr><th>Područje</th><th>Nadležno udruženje</th><th>Nadležnost</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="item in rows" :key="item.id"><td><strong>{{ item.name }}</strong></td>
          <td>{{ item.jurisdiction?.organization.name ?? 'Bez nadležnog udruženja' }}</td>
          <td><template v-if="item.jurisdiction">{{ periodLabel(item.jurisdiction) }}<small>Osnov: {{ item.jurisdiction.basis }}</small></template><template v-else>—</template></td>
          <td class="row-actions">
            <button v-if="isSystem" class="text-button" :disabled="busy" @click="open('rename', item)">Uredi</button>
            <button v-if="isSystem" class="text-button" :disabled="busy" @click="open('jurisdiction', item)">Dodijeli nadležnost</button>
            <button class="text-button" :disabled="busy" @click="showHistory(item)">Historija</button>
          </td></tr>
        <tr v-if="!rows.length"><td colspan="4">Nema područja za ovaj pregled.</td></tr>
      </tbody></table>
    </div>
    <div class="pagination"><button class="secondary compact" :disabled="page === 0 || loading || busy" @click="page--; load()">Prethodna</button><span>Stranica {{ page + 1 }}</span><button class="secondary compact" :disabled="!hasNext || loading || busy" @click="page++; load()">Sljedeća</button></div>
  </section>
</template>
