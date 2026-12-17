<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ensureOwnProfile, ownPhotoUrl, ownProfile, profileOpen } from '../shared/api/profile'
import { composerOpen } from '../shared/api/posts'

// The signed-in user's name opens their own menu: the personal profile, the password and signing out.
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
  if (open.value) { await nextTick(); root.value?.querySelector<HTMLElement>('[role="menuitem"]')?.focus() }
}
function outside(event: MouseEvent) { if (open.value && !root.value?.contains(event.target as Node)) close() }
function key(event: KeyboardEvent) {
  if (!open.value) return
  const items = [...(root.value?.querySelectorAll<HTMLElement>('[role="menuitem"]') ?? [])]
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
function signOut() { close(); emit('sign-out') }
document.addEventListener('click', outside)
onBeforeUnmount(() => document.removeEventListener('click', outside))
</script>

<template>
  <div ref="root" class="account-menu" @keydown="key">
    <button type="button" class="add-post" aria-label="Dodaj post" data-tooltip="Dodaj post" :disabled="props.disabled"
      @click="close(); composerOpen = true">+</button>
    <button ref="toggle" type="button" class="account-toggle" aria-haspopup="menu" :aria-expanded="open" :disabled="props.disabled"
      @click="show"><img v-if="photo" class="account-avatar" :src="photo" alt="" @error="brokenPhoto = true"><span v-else
      class="account-avatar" aria-hidden="true">{{ initials }}</span>{{ props.userName || 'Moj nalog' }}<span aria-hidden="true">▾</span></button>
    <div v-if="open" class="account-dropdown" role="menu" aria-label="Moj nalog">
      <button type="button" role="menuitem" @click="profile">Moj profil</button>
      <a v-if="props.accountUrl" role="menuitem" :href="props.accountUrl" target="_blank" rel="noopener" @click="close()">Promjena lozinke</a>
      <button type="button" role="menuitem" @click="signOut">Odjava</button>
    </div>
  </div>
</template>
