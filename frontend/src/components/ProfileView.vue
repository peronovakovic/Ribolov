<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ApiError } from '../shared/api/admin'
import { changeOwnPhoto, loadOwnProfile, ownPhotoUrl, ownProfile, profileOpen } from '../shared/api/profile'
import type { OwnProfile } from '../shared/api/profile'
import PostFeed from './PostFeed.vue'

// The personal profile: the photo, the name and the associations whose member the user is now, or "Gost". The name and
// the membership are kept by the associations; only the photo is changed here.
const profile = ref<OwnProfile>()
const loading = ref(true)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const brokenPhoto = ref(false)
const file = ref<HTMLInputElement>()
const MAX_BYTES = 262_144

const photo = computed(() => profile.value && !brokenPhoto.value ? ownPhotoUrl(profile.value) : null)
const initials = computed(() => (profile.value?.name ?? '').split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase())

async function load() {
  loading.value = true; error.value = ''
  try { profile.value = ownProfile.value = await loadOwnProfile() }
  catch (cause) { error.value = cause instanceof Error ? cause.message : 'Profil nije dostupan.' }
  finally { loading.value = false }
}
async function save(image: string | null) {
  saving.value = true; error.value = ''; notice.value = ''
  try {
    profile.value = ownProfile.value = await changeOwnPhoto(image)
    brokenPhoto.value = false
    notice.value = image ? 'Slika je sačuvana.' : 'Slika je uklonjena.'
  } catch (cause) {
    error.value = cause instanceof ApiError || cause instanceof Error ? cause.message : 'Slika nije sačuvana.'
  } finally { saving.value = false }
}
function choose(event: Event) {
  const input = event.target as HTMLInputElement
  const chosen = input.files?.[0]
  input.value = ''
  if (!chosen) return
  if (!['image/png', 'image/jpeg', 'image/webp'].includes(chosen.type)) { error.value = 'Slika mora biti PNG, JPEG ili WebP.'; return }
  if (chosen.size > MAX_BYTES) { error.value = 'Slika mora biti veličine do 256 KB.'; return }
  const reader = new FileReader()
  reader.onload = () => void save(String(reader.result).replace(/^data:[^,]*,/, ''))
  reader.onerror = () => { error.value = 'Slika nije pročitana. Pokušajte ponovo.' }
  reader.readAsDataURL(chosen)
}
onMounted(load)
</script>

<template>
  <section class="profile" aria-labelledby="profile-heading">
    <button type="button" class="text-button" :disabled="saving" @click="profileOpen = false">Nazad</button>
    <p v-if="loading" role="status">Učitavanje profila…</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <button v-if="!profile" class="secondary" @click="load">Pokušaj ponovo</button></div>
    <p v-if="notice" class="admin-notice" role="status">{{ notice }}</p>
    <article v-if="profile" class="profile-card">
      <img v-if="photo" class="profile-photo" :src="photo" alt="" @error="brokenPhoto = true">
      <span v-else class="profile-photo" aria-hidden="true">{{ initials }}</span>
      <h2 id="profile-heading">{{ profile.name }}</h2>
      <ul v-if="profile.memberOf.length" class="profile-membership">
        <li v-for="association in profile.memberOf" :key="association.id">Član udruženja {{ association.name }}</li>
      </ul>
      <p v-else class="profile-membership">Gost</p>
      <div class="editor-actions">
        <button type="button" class="secondary compact" :disabled="saving" @click="file?.click()">{{ profile.photoUpdatedAt ? 'Promijeni sliku' : 'Dodaj sliku' }}</button>
        <button v-if="profile.photoUpdatedAt" type="button" class="text-button" :disabled="saving" @click="save(null)">Ukloni sliku</button>
        <input ref="file" class="sr-only" type="file" accept="image/png,image/jpeg,image/webp" aria-label="Slika profila" tabindex="-1" @change="choose">
      </div>
      <small>PNG, JPEG ili WebP, do 256 KB. Ime i članstvo vodi udruženje.</small>
    </article>
    <!-- The user's own posts, and only theirs. -->
    <PostFeed v-if="profile" mine />
  </section>
</template>
