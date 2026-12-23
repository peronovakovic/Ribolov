<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ensureOwnProfile, ownPhotoUrl, ownProfile, profileOpen } from '../shared/api/profile'
import { activeIdentity, forgetIdentity, identities, storeIdentity } from '../shared/api/identity'

// The menu in the top right corner shows who the user acts as: an organization of their role, with its emblem, or
// themselves, with their photo. It switches between them, and opens the personal profile, the password and signing out.
const props = defineProps<{ userName?: string | null; accountUrl?: string | null; disabled?: boolean }>()
const emit = defineEmits<{ 'sign-out': [] }>()
const open = ref(false)
const root = ref<HTMLElement>()
const toggle = ref<HTMLButtonElement>()

function close(focus = false) {
  open.value = false
  if (focus) void nextTick(() => toggle.value?.focus())
}
async function show() {
  open.value = !open.value
  if (open.value) { await nextTick(); root.value?.querySelector<HTMLElement>('[role^="menuitem"]')?.focus() }
}
function outside(event: MouseEvent) { if (open.value && !root.value?.contains(event.target as Node)) close() }
function key(event: KeyboardEvent) {
  if (!open.value) return
  const items = [...(root.value?.querySelectorAll<HTMLElement>('[role^="menuitem"]') ?? [])]
  const index = items.indexOf(document.activeElement as HTMLElement)
  if (event.key === 'Escape') { event.preventDefault(); close(true) }
  else if (event.key === 'ArrowDown') { event.preventDefault(); items[(index + 1) % items.length]?.focus() }
  else if (event.key === 'ArrowUp') { event.preventDefault(); items[(index - 1 + items.length) % items.length]?.focus() }
}
function profile() { close(); profileOpen.value = true }
const brokenPhoto = ref(false)
const photo = computed(() => ownProfile.value && !brokenPhoto.value ? ownPhotoUrl(ownProfile.value) : null)
const initials = computed(() => (ownProfile.value?.name ?? props.userName ?? '').split(/\s+/).filter(Boolean).slice(0, 2)
  .map(word => word[0]).join('').toUpperCase())
onMounted(() => void ensureOwnProfile())
const current = computed(() => identities.value.find(item => item.id === activeIdentity.value))
const brokenEmblems = ref<Record<string, boolean>>({})
function choose(id: string) { close(true); if (activeIdentity.value === id) return; activeIdentity.value = id; storeIdentity(id) }
function signOut() { close(); forgetIdentity(); emit('sign-out') }
document.addEventListener('click', outside)
onBeforeUnmount(() => document.removeEventListener('click', outside))
</script>

<template>
  <div ref="root" class="account-menu" @keydown="key">
    <button ref="toggle" type="button" class="account-toggle" aria-haspopup="menu" :aria-expanded="open" :disabled="props.disabled"
      @click="show"><template v-if="current"><img v-if="current.emblem && !brokenEmblems[current.id]" class="account-avatar emblem-avatar"
      :src="current.emblem" alt="" @error="brokenEmblems[current.id] = true"><span v-else class="account-avatar" aria-hidden="true">{{ current.initials }}</span><span class="account-label">{{ current.name }}</span></template>
      <template v-else><img v-if="photo" class="account-avatar" :src="photo" alt="" @error="brokenPhoto = true"><span v-else
      class="account-avatar" aria-hidden="true">{{ initials }}</span><span class="account-label">{{ props.userName || 'Moj nalog' }}</span></template><span aria-hidden="true">▾</span></button>
    <div v-if="open" class="account-dropdown" role="menu" aria-label="Moj nalog">
      <template v-if="identities.length">
        <p class="identity-caption" aria-hidden="true">Djelujete kao</p>
        <button type="button" role="menuitemradio" class="identity-item" :aria-checked="!current" data-identity="person" @click="choose('')">
          <img v-if="photo" class="account-avatar" :src="photo" alt=""><span v-else class="account-avatar" aria-hidden="true">{{ initials }}</span>
          <span><strong>{{ props.userName || 'Moj nalog' }}</strong><small>Privatni profil</small></span></button>
        <button v-for="item in identities" :key="item.id" type="button" role="menuitemradio" class="identity-item"
          :aria-checked="current?.id === item.id" :data-identity="item.id" @click="choose(item.id)">
          <img v-if="item.emblem && !brokenEmblems[item.id]" class="account-avatar emblem-avatar" :src="item.emblem" alt=""
            @error="brokenEmblems[item.id] = true"><span v-else class="account-avatar" aria-hidden="true">{{ item.initials }}</span>
          <span><strong>{{ item.name }}</strong><small>{{ item.detail }}</small></span></button>
        <hr aria-hidden="true">
      </template>
      <button type="button" role="menuitem" @click="profile">Moj profil</button>
      <a v-if="props.accountUrl" role="menuitem" :href="props.accountUrl" target="_blank" rel="noopener" @click="close()">Promjena lozinke</a>
      <button type="button" role="menuitem" @click="signOut">Odjava</button>
    </div>
  </div>
</template>
