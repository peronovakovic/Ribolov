<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { adminRequest, ApiError, dateLabel } from '../../shared/api/admin'
import type { Assignment, Organization, Page } from '../../shared/api/admin'

// The administrators of an association, in its edit form at the system level: who they are now, and an invitation for a
// new one. A role is never handed over directly: the invited user accepts it with a confirmed address and a fresh
// sign-in, as every invitation.
const props = defineProps<{ contextId: string; association: Organization }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
const assignments = ref<Assignment[]>([])
const loading = ref(true)
const busy = ref(false)
const error = ref('')
const reauthenticate = ref(false)
const success = ref('')
const email = ref('')
const reason = ref('')
let request: AbortController | undefined

const administrators = computed(() => {
  const now = Date.now()
  return assignments.value.filter(item => item.role === 'ASSOCIATION_ADMIN' && !item.revokedAt
    && (!item.validUntil || Date.parse(item.validUntil) > now))
})

async function load() {
  request?.abort(); request = new AbortController()
  const current = request
  loading.value = true; error.value = ''
  try {
    const page = await adminRequest<Page<Assignment>>(props.contextId, '/roles?page=0&organization=' + encodeURIComponent(props.association.id),
      'GET', undefined, current.signal)
    if (!current.signal.aborted) assignments.value = page.items
  } catch (cause) {
    if (!current.signal.aborted) error.value = cause instanceof Error ? cause.message : 'Administratori nisu dostupni.'
  } finally { if (!current.signal.aborted) loading.value = false }
}
async function invite() {
  if (busy.value || !email.value.trim() || !reason.value.trim()) return
  busy.value = true; emit('busy', true); error.value = ''; success.value = ''; reauthenticate.value = false
  try {
    await adminRequest(props.contextId, '/invitations', 'POST', { email: email.value.trim(), role: 'ASSOCIATION_ADMIN',
      organizationId: props.association.id, validUntil: null, reason: reason.value.trim() })
    success.value = 'Poziv je poslan na ' + email.value.trim() + '. Uloga se aktivira kada korisnik prihvati poziv (važi 48 sati).'
    email.value = ''; reason.value = ''
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Poziv nije poslan.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { busy.value = false; emit('busy', false) }
}
onMounted(load)
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="association-admins" aria-labelledby="association-admins-heading">
    <h3 id="association-admins-heading">Administrator udruženja</h3>
    <p v-if="loading" role="status" class="scope-label">Učitavanje administratora…</p>
    <ul v-else-if="administrators.length" class="history-list">
      <li v-for="item in administrators" :key="item.id"><strong>{{ item.user.displayName }}</strong>
        <span>Od {{ dateLabel(item.validFrom) }}{{ item.validUntil ? ' do ' + dateLabel(item.validUntil) : '' }}</span></li>
    </ul>
    <p v-else-if="!error" class="scope-label">Udruženje još nema administratora.</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a></div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <form class="association-admin-form" @submit.prevent="invite">
      <fieldset :disabled="busy">
        <label>Adresa e-pošte novog administratora<input v-model="email" type="email" required maxlength="254" autocomplete="off"></label>
        <label>Razlog<textarea v-model="reason" required maxlength="1000" rows="2"></textarea></label>
        <small>Korisnik dobija poziv e-poštom. Administrator postaje kada prihvati poziv uz potvrđenu adresu.</small>
        <div class="editor-actions"><button class="primary compact">{{ busy ? 'Slanje…' : 'Pozovi administratora' }}</button></div>
      </fieldset>
    </form>
  </section>
</template>
