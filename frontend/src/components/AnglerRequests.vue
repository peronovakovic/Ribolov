<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { AccessContext } from '../shared/api/access'
import { ApiError } from '../shared/api/admin'
import { obligationStates } from '../shared/api/billing'
import { amountLabel } from '../shared/api/membership'
import { refundStatuses, requestPeriod, requestStatuses } from '../shared/api/permitRequests'
import { loadOwnRequest, loadOwnRequests, portalTime as dateLabel, withdrawOwnRequest } from '../shared/api/portal'
import type { OwnRequest } from '../shared/api/portal'

// DOZ-05 and UPL-02: where each request of the angler stands, and how to pay for an approved one.
const props = defineProps<{ context: AccessContext; initialId?: string }>()
const emit = defineEmits<{ search: []; permits: []; 'open-association': [id: string] }>()
const requests = ref<OwnRequest[]>([])
const loading = ref(true)
let request: AbortController | undefined
async function refresh() {
  request?.abort()
  const current = request = new AbortController()
  loading.value = true; error.value = ''; confirming.value = ''; reauthenticate.value = false
  try {
    requests.value = (await loadOwnRequests(props.context.id, current.signal)).requests
  } catch (cause) {
    if (current.signal.aborted) return
    requests.value = []
    error.value = cause instanceof Error ? cause.message : 'Zahtjevi trenutno nisu dostupni.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { if (!current.signal.aborted) loading.value = false }
}
const dialog = ref<HTMLDialogElement>()
const detail = ref<OwnRequest>()
const detailError = ref('')
let detailRequest: AbortController | undefined
async function showDetails(id: string) {
  detailRequest?.abort()
  const current = detailRequest = new AbortController()
  detail.value = undefined; detailError.value = ''
  dialog.value?.showModal()
  try {
    const latest = await loadOwnRequest(props.context.id, id, current.signal)
    if (current.signal.aborted) return
    detail.value = latest
    requests.value = requests.value.map(item => item.id === id ? latest : item)
  } catch (cause) {
    if (!current.signal.aborted) detailError.value = cause instanceof Error ? cause.message : 'Detalji nisu dostupni.'
  }
}
onMounted(() => {
  void refresh()
  if (props.initialId) void showDetails(props.initialId)
})
onBeforeUnmount(() => { request?.abort(); detailRequest?.abort() })
const confirming = ref('')
const busy = ref(false)
const error = ref('')
const reauthenticate = ref(false)
// An expired request stays open while its payment may still be recorded or returned.
const open = computed(() => requests.value.filter(item => item.status === 'SUBMITTED' || item.status === 'APPROVED'
  || (item.status === 'EXPIRED' && item.payment === 'SETTLED')))
const closed = computed(() => requests.value.filter(item => !open.value.includes(item)))

const awaitsPayment = (item: OwnRequest) => item.status === 'APPROVED' && item.payment === 'UNSETTLED'
function refundNote(item: OwnRequest) { return item.refund && item.refund !== 'REJECTED' ? refundStatuses[item.refund] : '' }
function stateLabel(item: OwnRequest): string {
  if (item.status === 'SUBMITTED') return 'Čeka odluku udruženja'
  if (awaitsPayment(item)) return 'Odobren, čeka uplatu'
  if (refundNote(item)) return refundNote(item)
  if (item.payment === 'SETTLED' && item.status === 'APPROVED') return 'Plaćen, čeka izdavanje'
  if (item.payment === 'SETTLED' && item.status === 'EXPIRED') return 'Uplata evidentirana poslije isteka zahtjeva'
  return requestStatuses[item.status]
}
async function withdraw(item: OwnRequest) {
  if (busy.value) return
  busy.value = true; error.value = ''; reauthenticate.value = false
  try {
    await withdrawOwnRequest(props.context.id, item)
    confirming.value = ''
    await refresh()
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Zahtjev nije povučen.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { busy.value = false }
}
</script>

<template>
  <section class="angler own-requests" aria-labelledby="own-requests-heading">
    <div class="section-heading"><h2 id="own-requests-heading">Moji zahtjevi</h2>
      <button class="text-button" :disabled="loading || busy" @click="refresh">Osvježi</button>
    </div>
    <p v-if="loading" role="status">Učitavanje zahtjeva…</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else type="button" class="text-button" @click="refresh">Osvježi zahtjeve</button></div>
    <p v-if="!loading && !error && !open.length" class="admin-notice">Nemate otvorenih zahtjeva za dozvolu.</p>
    <div class="editor-actions">
      <button type="button" class="secondary compact" @click="emit('search')">Zatraži dozvolu</button>
      <button type="button" class="text-button" @click="emit('permits')">Prikaži dozvole</button>
    </div>
    <article v-for="item in open" :key="item.id" class="own-request" :class="{ due: awaitsPayment(item) }" :aria-label="'Zahtjev: ' + item.product.name">
      <header><p class="own-request-state">{{ stateLabel(item) }}</p><h4>{{ item.product.name }}</h4>
        <button type="button" class="text-button" @click="emit('open-association', item.organizationId)">{{ item.organizationName }}</button></header>
      <dl>
        <div><dt>Period</dt><dd>{{ requestPeriod(item) }}</dd></div>
        <div><dt>Cijena</dt><dd>{{ Number(item.amount) === 0 ? 'Besplatna' : amountLabel(item.amount) }}</dd></div>
        <div v-if="awaitsPayment(item) && item.paymentDueAt"><dt>Rok uplate</dt><dd>{{ dateLabel(item.paymentDueAt) }} (Sarajevo)</dd></div>
        <div><dt>Poslan</dt><dd>{{ dateLabel(item.submittedAt) }}</dd></div>
      </dl>
      <div v-if="awaitsPayment(item)" class="own-payment">
        <template v-if="item.paymentInstructions"><strong>Uputstvo za uplatu</strong><p class="own-instructions">{{ item.paymentInstructions }}</p></template>
        <p v-else>Udruženje nije objavilo uputstvo za uplatu. Za način plaćanja se obratite udruženju{{ item.contactEmail || item.contactPhone ? ':' : '.' }}
          <a v-if="item.contactEmail" :href="'mailto:' + item.contactEmail">{{ item.contactEmail }}</a>
          <a v-if="item.contactPhone" :href="'tel:' + item.contactPhone.replace(/\s+/g, '')">{{ item.contactPhone }}</a></p>
        <small>Dozvola se izdaje kada udruženje evidentira uplatu. Ako uplata ne stigne do roka, zahtjev ističe.</small>
      </div>
      <small v-if="item.status === 'EXPIRED' && !refundNote(item)">Ako je uplata primljena do roka, udruženje izdaje dozvolu. Ako je stigla kasnije, novac se vraća.</small>
      <button type="button" class="text-button" @click="showDetails(item.id)">Detalji zahtjeva</button>
      <template v-if="item.withdrawable && !loading">
        <div v-if="confirming === item.id" class="editor-actions" role="group" aria-label="Potvrda povlačenja">
          <span>Povući zahtjev?{{ awaitsPayment(item) ? ' Ne povlačite ga ako ste već uplatili.' : '' }}</span>
          <button type="button" class="primary compact" :disabled="busy" @click="withdraw(item)">Da, povuci</button>
          <button type="button" class="secondary compact" :disabled="busy" @click="confirming = ''">Odustani</button>
        </div>
        <button v-else type="button" class="secondary compact" @click="confirming = item.id">Povuci zahtjev</button>
      </template>
    </article>
    <details v-if="closed.length" class="angler-past">
      <summary>Raniji zahtjevi ({{ closed.length }})</summary>
      <ul class="history-list">
        <li v-for="item in closed" :key="item.id">
          <strong>{{ item.product.name }} · {{ stateLabel(item) }}</strong>
          <span>{{ item.organizationName }} · {{ requestPeriod(item) }}</span>
          <span v-if="item.permitNumber">Dozvola {{ item.permitNumber }}</span>
          <span v-if="item.status === 'EXPIRED'">Uplata nije evidentirana do roka{{ item.expiredAt ? ', zahtjev je istekao ' + dateLabel(item.expiredAt) : '' }}.
            Ako ste uplatili na vrijeme, obratite se udruženju.</span>
          <span v-if="item.closeReason">Razlog: {{ item.closeReason }}</span>
          <button type="button" class="text-button" @click="showDetails(item.id)">Detalji zahtjeva</button>
        </li>
      </ul>
    </details>
    <dialog ref="dialog" class="request-dialog" aria-labelledby="request-details-heading"
      @click.self="dialog?.close()" @close="detailRequest?.abort(); detail = undefined">
      <div class="own-request">
        <div class="section-heading">
          <h3 id="request-details-heading">Detalji zahtjeva</h3>
          <button type="button" class="text-button" @click="dialog?.close()">Zatvori</button>
        </div>
        <p v-if="detailError" role="alert">{{ detailError }}</p>
        <p v-else-if="!detail" role="status">Učitavanje detalja…</p>
        <template v-else>
          <header><p class="own-request-state">{{ stateLabel(detail) }}</p>
            <h4>{{ detail.product.name }}</h4>{{ detail.organizationName }}</header>
          <dl>
            <div><dt>Period</dt><dd>{{ requestPeriod(detail) }}</dd></div>
            <div><dt>Područja</dt><dd>{{ detail.product.areas.map(area => area.name).join(', ') }}</dd></div>
            <div><dt>Cijena</dt><dd>{{ amountLabel(detail.amount) }}</dd></div>
            <div v-if="detail.payment"><dt>Obaveza</dt><dd>{{ obligationStates[detail.payment] }}</dd></div>
            <div><dt>Poslan</dt><dd>{{ dateLabel(detail.submittedAt) }}</dd></div>
            <div v-if="detail.approvedAt"><dt>Odobren</dt><dd>{{ dateLabel(detail.approvedAt) }}</dd></div>
            <div v-if="detail.expiredAt"><dt>Istekao</dt><dd>{{ dateLabel(detail.expiredAt) }}</dd></div>
            <div v-if="detail.closedAt"><dt>Zatvoren</dt><dd>{{ dateLabel(detail.closedAt) }}</dd></div>
            <div v-if="detail.closeReason"><dt>Razlog</dt><dd>{{ detail.closeReason }}</dd></div>
            <div v-if="detail.permitNumber"><dt>Dozvola</dt><dd>{{ detail.permitNumber }}</dd></div>
          </dl>
          <div v-if="awaitsPayment(detail)" class="own-payment">
            <strong v-if="detail.paymentDueAt">Rok uplate · {{ dateLabel(detail.paymentDueAt) }}</strong>
            <p v-if="detail.paymentInstructions" class="own-instructions">{{ detail.paymentInstructions }}</p>
            <p v-else>Za način uplate se obratite udruženju.
              <a v-if="detail.contactEmail" :href="'mailto:' + detail.contactEmail">{{ detail.contactEmail }}</a>
              <a v-if="detail.contactPhone" :href="'tel:' + detail.contactPhone">{{ detail.contactPhone }}</a>
            </p>
          </div>
          <p v-if="detail.terms" class="own-instructions">{{ detail.terms }}</p>
          <small>Sva vremena su po vremenu u Sarajevu.</small>
        </template>
      </div>
    </dialog>
  </section>
</template>
