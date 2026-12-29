<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import type { AccessContext } from '../shared/api/access'
import { ApiError } from '../shared/api/admin'
import { permitStates } from '../shared/api/issuedPermits'
import type { PermitBan } from '../shared/api/issuedPermits'
import { calendarDate } from '../shared/api/people'
import { durations } from '../shared/api/permits'
import { loadOwnPermits, portalTime as dateLabel } from '../shared/api/portal'
import type { OwnPermit, OwnPermits } from '../shared/api/portal'
import { permitQrSvg } from '../shared/permitQr'
import AnglerProfileForm from './AnglerProfileForm.vue'
import PermitDocument from './PermitDocument.vue'
import { vPortalTarget } from '../shared/portalTarget'

// DOZ-13 in the portal: the angler shows the QR of a current permit to a warden from the phone, or prints its document.
// The state is the server's at the time shown; the warden's check decides on the water.
const props = defineProps<{ context: AccessContext; initialId?: string }>()
const emit = defineEmits<{ requests: []; search: [] }>()
const overview = ref<OwnPermits>()
const loading = ref(true)
const error = ref('')
const reauthenticate = ref(false)
const printing = ref<OwnPermit>()
const downloading = ref<string>()
const downloadError = ref<string>()
let request: AbortController | undefined

const current = computed(() => (overview.value?.permits ?? []).filter(own => own.permit.state === 'VALID' || own.permit.state === 'UPCOMING')
  .sort((a, b) => Number(b.permit.state === 'VALID') - Number(a.permit.state === 'VALID')))
const past = computed(() => overview.value?.permits.filter(own => own.permit.state === 'EXPIRED' || own.permit.state === 'REVOKED') ?? [])

async function refresh(downloadId?: string) {
  if (downloading.value) return
  request?.abort()
  request = new AbortController()
  loading.value = true; error.value = ''; reauthenticate.value = false
  downloading.value = downloadId
  downloadError.value = undefined
  const signal = request.signal
  try {
    const latest = await loadOwnPermits(props.context.id, signal)
    if (signal.aborted) return
    overview.value = latest
    if (!downloadId) return
    const document = current.value.find(item => item.permit.id === downloadId)
    if (!document) {
      error.value = 'Dozvola više nije dostupna za preuzimanje. Pregled je osvježen.'
      return
    }
    try {
      const { downloadPermit } = await import('../shared/portalPdf')
      await downloadPermit(document, latest.checkedAt, signal)
    } catch {
      if (!signal.aborted) downloadError.value = downloadId
    }
  } catch (cause) {
    if (signal.aborted) return
    error.value = cause instanceof Error ? cause.message : 'Dozvole trenutno nisu dostupne.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { if (!signal.aborted) { loading.value = false; downloading.value = undefined } }
}
async function print(own: OwnPermit) {
  printing.value = own
  await nextTick()
  window.print()
}
function qr(number: string) { return permitQrSvg(number) }
function banLine(item: PermitBan): string {
  return item.area.name + ' · od ' + dateLabel(item.from) + (item.until ? ' do ' + dateLabel(item.until) : ' do daljnjeg') + ' · ' + item.reason
}
// After printing, the page prints as itself again.
function printed() { printing.value = undefined }
onMounted(() => { window.addEventListener('afterprint', printed); void refresh() })
onBeforeUnmount(() => { window.removeEventListener('afterprint', printed); request?.abort() })
</script>

<template>
  <section class="angler" aria-labelledby="angler-heading">
    <div class="section-heading"><h2 id="angler-heading">Moje dozvole</h2>
      <button class="text-button" :disabled="loading" @click="refresh()">Osvježi</button>
    </div>
    <p v-if="loading && !overview" role="status">Učitavanje dozvola…</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="secondary" @click="refresh()">Pokušaj ponovo</button></div>

    <template v-if="overview">
      <template v-if="!overview.holder">
        <div class="admin-notice"><p>Vaš nalog još nije povezan s evidencijom ribolovca.</p></div>
        <AnglerProfileForm @opened="refresh()" />
      </template>
      <template v-else>
        <p class="scope-label">{{ overview.holder.firstName }} {{ overview.holder.lastName }} · rođen/a {{ calendarDate(overview.holder.birthDate) }}</p>
        <p v-if="initialId && !overview.permits.some(item => item.permit.id === initialId)" class="admin-notice" role="status">Tražena dozvola više nije u pregledu.</p>
        <p v-if="!current.length" class="admin-notice">Trenutno nemate važeću ni buduću dozvolu. Dozvolu zatražite na stranici udruženja.</p>
        <div class="editor-actions angler-actions">
          <button type="button" class="secondary compact" @click="emit('search')">Zatraži dozvolu</button>
          <button type="button" class="text-button" @click="emit('requests')">Prati zahtjeve</button>
        </div>

        <article v-for="own in current" :key="own.permit.id" class="angler-permit" :class="own.permit.state === 'VALID' ? 'valid' : 'upcoming'"
          v-portal-target="own.permit.id === initialId"
          :aria-label="'Dozvola broj ' + own.permit.number">
          <header>
            <p class="angler-permit-state">{{ permitStates[own.permit.state] }}</p>
            <h3>{{ own.permit.product.name }}</h3>
            <p>{{ own.issuer }}</p>
          </header>
          <!-- The SVG is drawn from the permit number alone. -->
          <div class="angler-qr" role="img" :aria-label="'QR kod dozvole ' + own.permit.number" v-html="qr(own.permit.number)"></div>
          <p class="identifier angler-number">{{ own.permit.number }}</p>
          <dl>
            <div><dt>Nosilac</dt><dd>{{ own.permit.holder }}</dd></div>
            <div><dt>Područja</dt><dd>{{ own.permit.product.areas.map(area => area.name).join(', ') }}</dd></div>
            <div><dt>Važi od</dt><dd>{{ dateLabel(own.permit.startsAt) }}</dd></div>
            <div><dt>Važi do</dt><dd>{{ dateLabel(own.permit.endsAt) }}</dd></div>
            <div><dt>Trajanje</dt><dd>{{ durations[own.permit.product.duration] }}</dd></div>
          </dl>
          <div v-if="own.bans.length" class="admin-notice error angler-bans">
            <p><strong>Zabrana ribolova</strong> Dok zabrana traje, na tom području se ne lovi ni s ovom dozvolom.</p>
            <ul><li v-for="item in own.bans" :key="item.area.id + item.from">{{ banLine(item) }}</li></ul>
          </div>
          <p v-if="own.terms" class="permit-terms"><strong>Uslovi:</strong> {{ own.terms }}</p>
          <p v-if="downloadError === own.permit.id" role="alert" class="error-text">PDF nije pripremljen. Pokušajte ponovo.</p>
          <div class="document-actions">
            <button type="button" class="primary compact" :disabled="loading" @click="refresh(own.permit.id)">
              {{ downloading === own.permit.id ? 'Priprema PDF-a…' : 'Preuzmi PDF' }}
            </button>
            <button type="button" class="secondary compact" :disabled="loading" @click="print(own)">Štampaj dokument</button>
          </div>
        </article>

        <details v-if="past.length" class="angler-past">
          <summary>Ranije dozvole ({{ past.length }})</summary>
          <ul class="history-list">
            <li v-for="own in past" :key="own.permit.id" v-portal-target="own.permit.id === initialId" :class="{ revocation: own.permit.state === 'REVOKED' }">
              <strong>{{ own.permit.number }} · {{ permitStates[own.permit.state] }}</strong>
              <span>{{ own.permit.product.name }} · {{ own.issuer }}</span>
              <span>Od {{ dateLabel(own.permit.startsAt) }} do {{ dateLabel(own.permit.endsAt) }}</span>
              <span v-if="own.permit.revokedAt">Opozvana {{ dateLabel(own.permit.revokedAt) }} · Razlog: {{ own.revocationReason }}</span>
              <span v-if="own.replacedBy">Zamijenjena dozvolom {{ own.replacedBy.number }}</span>
            </li>
          </ul>
        </details>
        <small class="angler-note">Pokažite QR kod ribočuvaru; kod sadrži samo broj dozvole, a ribočuvar važenje provjerava u sistemu.
          Podaci servera od {{ dateLabel(overview.checkedAt) }}. Sva vremena su po vremenu u Sarajevu.</small>
      </template>
    </template>
    <Teleport to="body"><div v-if="printing" class="print-sheet">
      <PermitDocument :permit="printing.permit" :issuer="printing.issuer" :terms="printing.terms" /></div></Teleport>
  </section>
</template>
