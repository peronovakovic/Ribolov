<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { loadAccessContexts, roleNames } from '../../shared/api/access'
import type { AccessContext, Role } from '../../shared/api/access'
import AnglerPermits from '../AnglerPermits.vue'
import AdminConsole from './AdminConsole.vue'
import WardenCheck from './WardenCheck.vue'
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
async function refresh() {
  if (busy.value) return
  loading.value = true
  error.value = ''
  try {
    contexts.value = await loadAccessContexts()
    if (!administrative.value.some(c => c.id === selectedId.value)) selectedId.value = administrative.value.length === 1 ? administrative.value[0]!.id : ''
  } catch (cause) {
    contexts.value = []
    selectedId.value = ''
    error.value = cause instanceof Error ? cause.message : 'Ovlaštenja nisu dostupna.'
  } finally { loading.value = false }
}
onMounted(refresh)
</script>
<template>
  <AnglerPermits v-if="angler && !loading" :key="angler.id" :context="angler" />
  <section v-if="workspace" class="workspace" aria-labelledby="workspace-heading">
    <div class="section-heading"><h2 id="workspace-heading">{{ heading }}</h2>
      <button class="text-button" :disabled="loading || busy" @click="refresh">Osvježi ovlaštenja</button>
    </div>
    <p v-if="loading" role="status">Provjera ovlaštenja…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <template v-else-if="administrative.length">
      <label class="context-picker">Aktivna uloga
        <select v-model="selectedId" :disabled="busy"><option value="">Odaberite ulogu</option>
          <option v-for="context in administrative" :key="context.id" :value="context.id">{{ roleNames[context.role] }}{{ context.organization ? ' · ' + context.organization.name : '' }}</option>
        </select>
      </label>
      <WardenCheck v-if="selected?.role === 'WARDEN'" :key="selected.id" :context="selected" @busy="busy = $event" />
      <AdminConsole v-else-if="selected" :key="selected.id" :context="selected" @busy="busy = $event" />
      <p v-else>Odaberite ulogu za rad s evidencijama.</p>
    </template>
    <ul v-else-if="others.length" class="context-list">
      <li v-for="context in others" :key="context.id"><strong>{{ roleNames[context.role] }}</strong><span>{{ context.organization?.name ?? 'Sistemski nivo' }}</span></li>
    </ul>
    <p v-else>Vaš nalog još nema aktivna poslovna ovlaštenja. Obratite se administratoru.</p>
  </section>
</template>
