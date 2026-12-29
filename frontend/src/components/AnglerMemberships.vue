<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { AccessContext } from '../shared/api/access'
import { ApiError } from '../shared/api/admin'
import { obligationStates } from '../shared/api/billing'
import { amountLabel, membershipStatuses, shiftDate } from '../shared/api/membership'
import { calendarDate } from '../shared/api/people'
import { loadOwnMemberships, withdrawMembership } from '../shared/api/portal'
import type { OwnMembership, OwnMemberships } from '../shared/api/portal'
import MembershipCardDialog from './MembershipCardDialog.vue'
import { vPortalTarget } from '../shared/portalTarget'

const props = defineProps<{ context: AccessContext; initialId?: string }>()
const emit = defineEmits<{ 'open-association': [id: string]; search: []; permits: [] }>()
const overview = ref<OwnMemberships>()
const loading = ref(true)
const busy = ref(false)
const confirmId = ref<string>()
const cardId = ref<string>()
const error = ref('')
const reauthenticate = ref(false)
const notice = ref('')
let request: AbortController | undefined
const today = computed(() => overview.value?.today ?? '')
const groups = computed(() => {
  const current: OwnMembership[] = [], history: OwnMembership[] = []
  for (const item of overview.value?.memberships ?? []) {
    const closed = ['REJECTED', 'CANCELLED', 'TERMINATED'].includes(item.status) || item.endDate <= today.value
    if (closed && !item.withdrawable && item.payment !== 'UNSETTLED') history.push(item)
    else current.push(item)
  }
  return [{ past: false, items: current }, { past: true, items: history }].filter(group => group.items.length)
})

function heading(item: OwnMembership) {
  if (item.active) return 'Aktivno članstvo'
  if (item.status === 'REQUESTED') return 'Čeka odluku udruženja'
  if (item.status === 'SUSPENDED') return 'Suspendovano članstvo'
  if (item.status !== 'APPROVED') return membershipStatuses[item.status]
  if (item.endDate <= today.value) return 'Isteklo članstvo'
  if (item.payment === 'UNSETTLED') return 'Odobreno · čeka uplatu'
  if (item.startDate > today.value) return 'Buduće članstvo'
  return 'Odobreno · nije aktivno'
}
function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Podaci o članstvu nisu dostupni.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
async function refresh() {
  request?.abort()
  const current = request = new AbortController()
  loading.value = true; error.value = ''; confirmId.value = undefined
  try {
    const result = await loadOwnMemberships(props.context.id, current.signal)
    if (!current.signal.aborted) overview.value = result
  } catch (cause) {
    if (!current.signal.aborted) { overview.value = undefined; failure(cause) }
  } finally { if (!current.signal.aborted) loading.value = false }
}
async function withdraw(item: OwnMembership) {
  if (busy.value || loading.value) return
  busy.value = true; notice.value = ''; error.value = ''
  try {
    await withdrawMembership(props.context.id, item)
    notice.value = 'Zahtjev za članstvo je povučen.'
    await refresh()
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409) await refresh()
    if (!error.value) failure(cause)
  } finally { busy.value = false; confirmId.value = undefined }
}
onMounted(refresh)
onBeforeUnmount(() => request?.abort())
function closeCard() {
  cardId.value = undefined
  void refresh()
}
</script>

<template>
  <section class="angler own-memberships" aria-labelledby="memberships-heading">
    <div class="section-heading"><h2 id="memberships-heading">Moja članstva</h2>
      <button type="button" class="text-button" :disabled="loading || busy" @click="notice = ''; refresh()">Osvježi</button>
    </div>
    <p v-if="loading" role="status">Učitavanje članstava…</p>
    <p v-if="notice" role="status" class="admin-notice">{{ notice }}</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else type="button" class="text-button" :disabled="busy || loading" @click="refresh">Pokušaj ponovo</button>
    </div>
    <div v-if="overview && !overview.hasProfile" class="admin-notice">
      <p>Vaš nalog još nije povezan s evidencijom ribolovca. Ako vas udruženje već vodi u evidenciji, zatražite poziv za povezivanje.</p>
      <button type="button" class="secondary compact" @click="emit('permits')">Otvori profil ribolovca</button>
    </div>
    <template v-else-if="overview">
      <p v-if="initialId && !overview.memberships.some(item => item.id === initialId)" class="admin-notice" role="status">Traženo članstvo više nije u pregledu.</p>
      <div class="join-association">
        <div>
          <strong v-if="!groups.length">Još nemate članstava ni zahtjeva.</strong>
          <p>Za učlanjenje ili obnovu izaberite kategoriju pod „Godišnja članarina” na stranici udruženja.</p>
        </div>
        <button type="button" class="secondary compact" @click="emit('search')">Pronađi udruženje</button>
      </div>
      <component :is="group.past ? 'details' : 'div'" v-for="group in groups" :key="String(group.past)" class="membership-group angler-past">
        <summary v-if="group.past">Ranija članstva i zahtjevi ({{ group.items.length }})</summary>
        <article v-for="item in group.items" :key="item.id" v-portal-target="item.id === initialId" class="own-membership" :aria-label="item.organizationName + ' · ' + item.startDate.slice(0, 4)">
          <header>
            <div>
              <p class="membership-state" :class="{ active: item.active, pending: item.payment === 'UNSETTLED' }">{{ heading(item) }}</p>
              <h3>{{ item.organizationName }}</h3>
              <p>{{ item.category }}</p>
            </div>
            <strong class="membership-year">{{ item.startDate.slice(0, 4) }}</strong>
          </header>
          <dl>
            <div><dt>Period</dt><dd>{{ calendarDate(item.startDate) }} – {{ calendarDate(shiftDate(item.endDate, -1)) }}</dd></div>
            <div v-if="item.memberNumber"><dt>Članski broj</dt><dd class="identifier">{{ item.memberNumber }}</dd></div>
            <div><dt>Članarina</dt><dd>{{ amountLabel(item.amount) }}</dd></div>
            <div v-if="item.payment"><dt>Obaveza</dt><dd>{{ obligationStates[item.payment] }}</dd></div>
            <div v-if="item.paidOn"><dt>Uplaćeno</dt><dd>{{ calendarDate(item.paidOn) }}</dd></div>
          </dl>
          <div v-if="item.payment === 'UNSETTLED'" class="own-payment">
            <strong v-if="item.dueDate" :class="{ overdue: item.dueDate < today }">
              {{ item.dueDate < today ? 'Rok za uplatu je istekao' : 'Uplatiti do' }} · {{ calendarDate(item.dueDate) }}
            </strong>
            <p>Za uplatu članarine obratite se udruženju.</p>
            <div v-if="item.contactEmail || item.contactPhone" class="site-contact">
              <a v-if="item.contactEmail" :href="'mailto:' + item.contactEmail">{{ item.contactEmail }}</a>
              <a v-if="item.contactPhone" :href="'tel:' + item.contactPhone.replace(/\s+/g, '')">{{ item.contactPhone }}</a>
            </div>
          </div>
          <div v-if="confirmId === item.id" class="admin-notice">
            <p>Povući zahtjev za članstvo za {{ item.startDate.slice(0, 4) }}. godinu?</p>
            <div class="editor-actions">
              <button type="button" class="primary compact" :disabled="busy" @click="withdraw(item)">Da, povuci zahtjev</button>
              <button type="button" class="text-button" :disabled="busy" @click="confirmId = undefined">Odustani</button>
            </div>
          </div>
          <div v-else-if="item.memberNumber || item.canVisit || item.withdrawable" class="membership-actions">
            <button v-if="item.memberNumber" type="button" class="primary compact show-member-card" :disabled="loading || busy"
              @click="cardId = item.id" aria-haspopup="dialog">
              <svg aria-hidden="true" viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="1.8">
                <rect x="2" y="4" width="20" height="16" rx="3"/><circle cx="8" cy="10" r="2.2"/>
                <path d="M4.5 16a3.7 3.7 0 0 1 7 0M14 10h5m-5 4h4"/>
              </svg>Članska kartica
            </button>
            <button v-if="item.canVisit" type="button" class="text-button" @click="emit('open-association', item.organizationId)">Otvori udruženje</button>
            <button v-if="item.withdrawable" type="button" class="text-button" :disabled="busy || loading" @click="confirmId = item.id">Povuci zahtjev</button>
          </div>
        </article>
      </component>
    </template>
    <MembershipCardDialog v-if="cardId" :id="cardId" :context="context.id" @close="closeCard" />
  </section>
</template>

<style scoped>
.show-member-card{display:inline-flex;align-items:center;justify-content:center;gap:8px}
@media(max-width:440px){.show-member-card{width:100%}}
</style>
