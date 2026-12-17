<script setup lang="ts">
import { onMounted, ref } from 'vue'
import type { AccessContext, Role } from '../../shared/api/access'
import { adminRequest, ApiError } from '../../shared/api/admin'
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

// The address kept with the person is offered; the administrator may send the invitation elsewhere.
onMounted(async () => {
  try { email.value = (await peopleRequest<PersonDetails>(props.context.id, '/' + props.personId)).person.email ?? '' }
  catch { /* The address is then typed in. */ }
})
function start(chosen: Role) { role.value = chosen; open.value = true; error.value = ''; success.value = ''; reauthenticate.value = false }
async function invite() {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false
  try {
    await adminRequest(props.context.id, '/invitations', 'POST', { email: email.value.trim(), role: role.value,
      organizationId: props.context.organization?.id, validUntil: null, reason: reason.value.trim() })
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
        <label>Razlog<textarea v-model="reason" required maxlength="1000" rows="2"></textarea></label>
        <small v-if="role === 'WARDEN'">Ribočuvar provjerava dozvole na područjima koja mu dodijelite u kartici „Područja” („Dodaj ribočuvara”), nakon što prihvati poziv.</small>
        <div class="editor-actions"><button class="primary compact">{{ busy ? 'Slanje…' : 'Pošalji poziv' }}</button>
          <button type="button" class="secondary compact" @click="open = false">Odustani</button></div>
      </fieldset>
    </form>
  </section>
</template>
