<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import type { AccessContext, Role } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { adminRequest, ApiError, dateLabel } from '../../shared/api/admin'
import type { Page } from '../../shared/api/admin'
import { peopleRequest } from '../../shared/api/people'
import type { PersonDetails } from '../../shared/api/people'

// A member's record lets the association's administrator make them another administrator or a warden of the association.
// The role is never handed over directly: the member gets an invitation by e-mail and accepts it with their own account.
const props = defineProps<{ context: AccessContext; personId: string; name: string }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
const roles: { role: Role; label: string }[] = [
  { role: 'ASSOCIATION_ADMIN', label: 'Administrator udruženja' },
  { role: 'WARDEN', label: 'Ribočuvar' },
]
const open = ref(false)
const role = ref<Role>('ASSOCIATION_ADMIN')
const email = ref('')
const reason = ref('')
const busy = ref(false)
const error = ref('')
const reauthenticate = ref(false)
const success = ref('')

// The invitations of the association that wait to be accepted, each of which the administrator may revoke, as one sent
// to a wrong address.
interface Invitation { id: string; version: number; email: string; role: Role; expiresAt: string; status: string }
const invitations = ref<Invitation[]>([])
const pending = computed(() => invitations.value.filter(item => item.status === 'PENDING'))
const revoking = ref<Invitation>()
const revokeReason = ref('')
async function loadInvitations() {
  try { invitations.value = (await adminRequest<Page<Invitation>>(props.context.id, '/invitations?page=0')).items }
  catch { invitations.value = [] }
}
async function revoke() {
  const item = revoking.value
  if (busy.value || !item) return
  busy.value = true; emit('busy', true); error.value = ''; success.value = ''; reauthenticate.value = false
  try {
    await adminRequest(props.context.id, '/invitations/' + item.id + '/revoke', 'POST', { version: item.version, reason: revokeReason.value.trim() })
    revoking.value = undefined; revokeReason.value = ''
    await loadInvitations()
    success.value = 'Poziv za ' + item.email + ' je opozvan i više ne važi.'
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Poziv nije opozvan.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { busy.value = false; emit('busy', false) }
}
onMounted(loadInvitations)
// The address kept with the person is offered; the administrator may send the invitation elsewhere.
onMounted(async () => {
  // An address the administrator has already typed is never replaced.
  try { const kept = (await peopleRequest<PersonDetails>(props.context.id, '/' + props.personId)).person.email; if (kept && !email.value) email.value = kept }
  catch { /* The address is then typed in. */ }
})
function start(chosen: Role) { role.value = chosen; open.value = true; error.value = ''; success.value = ''; reauthenticate.value = false }
async function invite() {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false
  try {
    await adminRequest(props.context.id, '/invitations', 'POST', { email: email.value.trim(), role: role.value,
      organizationId: props.context.organization?.id, validUntil: null, reason: reason.value.trim() })
    await loadInvitations()
    success.value = 'Poziv za ulogu „' + roles.find(item => item.role === role.value)!.label + '” poslan je na ' + email.value.trim()
      + '. Uloga se aktivira kada ga ' + props.name + ' prihvati (važi 48 sati).'
    open.value = false; reason.value = ''
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Poziv nije poslan.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { busy.value = false; emit('busy', false) }
}
</script>

<template>
  <section class="member-roles" aria-labelledby="member-roles-heading">
    <h3 id="member-roles-heading">Uloga u udruženju</h3>
    <p class="scope-label">Člana možete postaviti za administratora udruženja ili ribočuvara. Dobiće poziv e-poštom i ulogu kada ga prihvati svojim nalogom.</p>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a></div>
    <div v-if="!open" class="editor-actions">
      <button v-for="item in roles" :key="item.role" type="button" class="secondary compact" @click="start(item.role)">Postavi za: {{ item.label.toLowerCase() }}</button>
    </div>
    <form v-else @submit.prevent="invite">
      <fieldset :disabled="busy">
        <label>Uloga<select v-model="role"><option v-for="item in roles" :key="item.role" :value="item.role">{{ item.label }}</option></select></label>
        <label>Adresa e-pošte za poziv<input v-model="email" type="email" required maxlength="254" autocomplete="off"></label>
        <label>Razlog<textarea v-model="reason" maxlength="1000" rows="2"></textarea><small>Opciono.</small></label>
        <small v-if="role === 'WARDEN'">Ribočuvar provjerava dozvole na područjima koja mu dodijelite u kartici „Područja” („Dodaj ribočuvara”), nakon što prihvati poziv.</small>
        <div class="editor-actions"><button class="primary compact">{{ busy ? 'Slanje…' : 'Pošalji poziv' }}</button>
          <button type="button" class="secondary compact" @click="open = false">Odustani</button></div>
      </fieldset>
    </form>
    <div class="member-invitations">
      <h4 id="pending-invitations-heading">Pozivi na čekanju</h4>
      <ul v-if="pending.length" class="history-list" aria-labelledby="pending-invitations-heading">
        <li v-for="item in pending" :key="item.id"><strong>{{ item.email }}</strong>
          <span>{{ roleNames[item.role] }} · važi do {{ dateLabel(item.expiresAt) }}</span>
          <form v-if="revoking?.id === item.id" class="revoke-form" @submit.prevent="revoke"><fieldset :disabled="busy">
            <label>Razlog opoziva<input v-model="revokeReason" maxlength="1000" autocomplete="off"><small>Opciono.</small></label>
            <div class="editor-actions"><button class="primary compact">{{ busy ? 'Opozivanje…' : 'Potvrdi opoziv' }}</button>
              <button type="button" class="secondary compact" @click="revoking = undefined">Odustani</button></div>
          </fieldset></form>
          <button v-else type="button" class="text-button" :disabled="busy" :aria-label="'Opozovi poziv za ' + item.email"
            @click="revoking = item; revokeReason = ''">Opozovi</button></li>
      </ul>
      <p v-else class="scope-label">Nema poziva na čekanju.</p>
    </div>
  </section>
</template>
