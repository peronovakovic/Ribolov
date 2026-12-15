<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import type { Page } from '../../shared/api/admin'
import { newOperationKey } from '../../shared/api/billing'
import { documents, findings, inspectionsRequest, irregularities, supplementKinds } from '../../shared/api/inspections'
import type { Finding, Inspection } from '../../shared/api/inspections'
import { verdicts } from '../../shared/api/issuedPermits'

// The inspections of a warden, or all of the association for its administrator. Neither changes one; both add to it (KON-04).
const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
const isWarden = computed(() => props.context.role === 'WARDEN')
const inspections = ref<Inspection[]>([])
const finding = ref<Finding | ''>('')
const page = ref(0)
const hasNext = ref(false)
const loading = ref(true)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const target = ref('')
const text = ref('')
let supplementId = ''
let controller: AbortController | undefined

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Radnja nije uspjela.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
async function load() {
  controller?.abort()
  controller = new AbortController()
  const current = controller
  loading.value = true; error.value = ''; reauthenticate.value = false; target.value = ''
  try {
    const data = await inspectionsRequest<Page<Inspection>>(props.context.id, '?page=' + page.value + (finding.value ? '&finding=' + finding.value : ''),
      'GET', undefined, current.signal)
    if (!current.signal.aborted) { inspections.value = data.items; hasNext.value = data.hasNext }
  } catch (cause) { if (!current.signal.aborted) failure(cause) }
  finally { if (!current.signal.aborted) loading.value = false }
}
function show(value: number) { page.value = value; success.value = ''; void load() }
function supplementForm(item: Inspection) {
  error.value = ''; success.value = ''; reauthenticate.value = false
  target.value = item.id; text.value = ''; supplementId = newOperationKey()
}
async function supplement(item: Inspection) {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false
  try {
    const updated = await inspectionsRequest<Inspection>(props.context.id, '/' + item.id + '/supplements', 'POST', { id: supplementId, text: text.value })
    inspections.value = inspections.value.map(candidate => candidate.id === updated.id ? updated : candidate)
    target.value = ''
    success.value = isWarden.value ? 'Dopuna je sačuvana uz kontrolu.' : 'Napomena je sačuvana uz kontrolu.'
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
onMounted(() => { void load() })
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section class="inspections" :aria-label="isWarden ? 'Moje kontrole' : 'Kontrole na terenu'">
    <p v-if="!isWarden" class="scope-label">{{ roleNames[context.role] }} · {{ context.organization?.name }}</p>
    <div class="admin-toolbar">
      <p>{{ isWarden ? 'Kontrole koje ste sačuvali. Ispravku ili naknadni podatak dodajte kao dopunu.'
        : 'Kontrole ribočuvara udruženja. Nalaz je zapažanje ribočuvara, a ne utvrđen prekršaj. Sačuvana kontrola se ne mijenja.' }}</p>
      <label>Nalaz<select v-model="finding" :disabled="busy" @change="show(0)"><option value="">Svi nalazi</option>
        <option v-for="(name, item) in findings" :key="item" :value="item">{{ name }}</option></select></label>
    </div>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else-if="!target" class="text-button" :disabled="busy" @click="load">Osvježi kontrole</button></div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>

    <p v-if="loading" role="status">Učitavanje kontrola…</p>
    <p v-else-if="!inspections.length && !error">{{ finding ? 'Nema kontrola s ovim nalazom.' : 'Još nema sačuvanih kontrola.' }}</p>
    <article v-for="item in loading ? [] : inspections" :key="item.id" class="inspection" :class="item.finding.toLowerCase()"
      :aria-label="'Kontrola od ' + dateLabel(item.recordedAt)">
      <header><strong>{{ findings[item.finding] }}</strong>
        <span>{{ dateLabel(item.recordedAt) }} · {{ item.area.name }}<template v-if="!isWarden"> · {{ item.inspector }}</template></span></header>
      <p v-if="item.irregularity"><strong>{{ irregularities[item.irregularity] }}</strong></p>
      <p v-if="item.permit">Dozvola {{ item.permit.number }} · {{ item.permit.holder }}
        <small>{{ item.numberSource === 'QR' ? 'Skeniran QR' : 'Ukucan broj' }} · rezultat provjere: {{ verdicts[item.verdict!] }}, {{ dateLabel(item.checkedAt) }}</small></p>
      <p v-else>{{ documents[item.document] }}<template v-if="item.number"> · {{ item.number }}</template></p>
      <p v-if="item.note" class="inspection-note">{{ item.note }}</p>
      <ul v-if="item.supplements.length" class="history-list">
        <li v-for="entry in item.supplements" :key="entry.id"><strong>{{ supplementKinds[entry.kind] }}</strong><span class="inspection-note">{{ entry.text }}</span>
          <span>{{ dateLabel(entry.addedAt) }}<template v-if="entry.author"> · {{ entry.author }}</template></span></li>
      </ul>
      <form v-if="target === item.id" @submit.prevent="supplement(item)">
        <label>{{ isWarden ? 'Šta ispravljate ili dopunjavate i zašto' : 'Napomena administratora' }}
          <textarea v-model="text" required maxlength="1000" rows="3" :disabled="busy"></textarea></label>
        <div class="editor-actions"><button class="primary compact" :disabled="busy">{{ busy ? 'Čuvanje…' : isWarden ? 'Sačuvaj dopunu' : 'Sačuvaj napomenu' }}</button>
          <button type="button" class="secondary compact" :disabled="busy" @click="target = ''; error = ''">Odustani</button></div>
      </form>
      <button v-else type="button" class="text-button" :disabled="busy" @click="supplementForm(item)">{{ isWarden ? 'Dodaj dopunu' : 'Dodaj napomenu' }}</button>
    </article>
    <div v-if="!loading && (page > 0 || hasNext)" class="pagination">
      <button class="secondary compact" :disabled="busy || page === 0" @click="show(page - 1)">Prethodna</button><span>Stranica {{ page + 1 }}</span>
      <button class="secondary compact" :disabled="busy || !hasNext" @click="show(page + 1)">Sljedeća</button></div>
  </section>
</template>
