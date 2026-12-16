<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { emblemUrl, loadAccessContexts, roleNames } from '../../shared/api/access'
import type { AccessContext, Role } from '../../shared/api/access'
import AnglerPermits from '../AnglerPermits.vue'
import AdminConsole from './AdminConsole.vue'
import WardenCheck from './WardenCheck.vue'
// With an organization chosen this heading replaces the page header, so it carries the user's name and sign-out.
defineProps<{ userName?: string | null }>()
const emit = defineEmits<{ 'sign-out': []; identity: [shown: boolean] }>()
const contexts = ref<AccessContext[]>([])
const selectedId = ref('')
const loading = ref(true)
const busy = ref(false)
const error = ref('')
// Roles that work in this portal: staff with the records, a warden with the check of permits on the water. An angler sees
// their own permits apart from any role in an association. Every other role only sees its own authorizations.
const workspaceRoles: Role[] = ['SYSTEM_ADMIN', 'ASSOCIATION_ADMIN', 'OPERATOR', 'WARDEN']
const administrative = computed(() => contexts.value.filter(c => workspaceRoles.includes(c.role)))
const angler = computed(() => contexts.value.find(c => c.role === 'ANGLER'))
const others = computed(() => contexts.value.filter(c => !workspaceRoles.includes(c.role) && c.role !== 'ANGLER'))
const workspace = computed(() => loading.value || !!error.value || administrative.value.length > 0 || others.value.length > 0 || !angler.value)
const heading = computed(() => !administrative.value.length ? 'Vaša ovlaštenja'
  : administrative.value.every(c => c.role === 'WARDEN') ? 'Provjera dozvola'
  : administrative.value.some(c => c.role !== 'OPERATOR' && c.role !== 'WARDEN') ? 'Administracija' : 'Evidencije udruženja')
const selected = computed(() => administrative.value.find(c => c.id === selectedId.value))
// An emblem that fails to load falls back to the initials until another emblem or role is shown.
const brokenEmblem = ref(false)
watch(() => selected.value && emblemUrl(selected.value), () => { brokenEmblem.value = false })
watch(() => !!selected.value, shown => emit('identity', shown), { immediate: true })
async function refresh() {
  if (busy.value) return
  loading.value = true
  error.value = ''
  try {
    contexts.value = await loadAccessContexts()
    if (!administrative.value.some(c => c.id === selectedId.value)) selectedId.value = administrative.value[0]?.id ?? ''
  } catch (cause) {
    contexts.value = []
    selectedId.value = ''
    error.value = cause instanceof Error ? cause.message : 'Ovlaštenja nisu dostupna.'
  } finally { loading.value = false }
}
// Stands in for the association's emblem until organizations keep one: the initials of the capitalized words of its name.
function initials(context: AccessContext) {
  if (!context.organization) return 'RS'
  const words = context.organization.name.split(/\s+/).filter(word => /^\p{Lu}/u.test(word))
  return (words.length ? words : [context.organization.name]).slice(0, 2).map(word => word[0]).join('').toUpperCase()
}
// After an organization is edited its name and emblem are read again without closing the open records.
async function reloadOrganization() {
  try { contexts.value = await loadAccessContexts() }
  catch { /* The previous name and emblem stay until the next refresh. */ }
}
onMounted(refresh)
</script>
<template>
  <AnglerPermits v-if="angler && !loading" :key="angler.id" :context="angler" />
  <section v-if="workspace" class="workspace" aria-labelledby="workspace-heading">
    <div class="section-heading">
      <div v-if="selected" class="organization-identity">
        <img v-if="emblemUrl(selected) && !brokenEmblem" class="emblem" :src="emblemUrl(selected)!" alt="" @error="brokenEmblem = true">
        <span v-else class="emblem" aria-hidden="true">{{ initials(selected) }}</span>
        <div>
          <h2 id="workspace-heading">{{ selected.organization?.name ?? 'Sistemski nivo' }}</h2>
          <select v-if="administrative.length > 1" v-model="selectedId" class="role-switch" :disabled="busy" aria-label="Aktivna uloga">
            <option v-for="context in administrative" :key="context.id" :value="context.id">{{ roleNames[context.role] }}{{ context.organization ? ' · ' + context.organization.name : '' }}</option>
          </select>
          <span v-else class="role-name">{{ roleNames[selected.role] }}</span>
        </div>
      </div>
      <h2 v-else id="workspace-heading">{{ heading }}</h2>
      <div v-if="selected" class="account">
        <span v-if="userName" class="account-name">{{ userName }}</span>
        <button class="secondary" :disabled="busy" @click="emit('sign-out')">Odjava</button>
      </div>
      <button v-else class="text-button" :disabled="loading || busy" @click="refresh">Osvježi ovlaštenja</button>
    </div>
    <p v-if="loading" role="status">Provjera ovlaštenja…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="administrative.length">
      <WardenCheck v-if="selected?.role === 'WARDEN'" :key="selected.id" :context="selected" @busy="busy = $event" />
      <AdminConsole v-else-if="selected" :key="selected.id" :context="selected" @busy="busy = $event" @organization-changed="reloadOrganization" />
      <p v-else>Odaberite ulogu za rad s evidencijama.</p>
    </template>
    <ul v-else-if="others.length" class="context-list">
      <li v-for="context in others" :key="context.id"><strong>{{ roleNames[context.role] }}</strong><span>{{ context.organization?.name ?? 'Sistemski nivo' }}</span></li>
    </ul>
    <p v-else>Vaš nalog još nema aktivna poslovna ovlaštenja. Obratite se administratoru.</p>
  </section>
</template>
