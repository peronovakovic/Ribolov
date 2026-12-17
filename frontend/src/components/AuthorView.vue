<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { authorOpen, authorProfilePhotoUrl, loadAuthor, loadMemberships } from '../shared/api/posts'
import ProfileHeader from './ProfileHeader.vue'
import type { Author } from '../shared/api/posts'
import PostFeed from './PostFeed.vue'

// The public profile of another user, opened from their name on a post or comment: their photo, name and shown posts.
// Nothing else of their account is shown; membership, permits and contact stay theirs.
const props = defineProps<{ id: string; name: string; moderation?: Record<string, string> }>()
const author = ref<Author>()
const loading = ref(true)
const error = ref('')
const brokenPhoto = ref(false)
const memberOf = ref<{ id: string; name: string }[] | null>(null)
let request: AbortController | undefined

async function load() {
  request?.abort(); request = new AbortController()
  loading.value = true; error.value = ''; brokenPhoto.value = false; author.value = undefined
  memberOf.value = null
  const signal = request.signal
  void loadMemberships(props.id, signal).then(list => { memberOf.value = list }).catch(() => { memberOf.value = null })
  try { author.value = await loadAuthor(props.id, signal) }
  catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') return
    error.value = cause instanceof Error ? cause.message : 'Profil nije dostupan.'
  } finally { loading.value = false }
}
watch(() => props.id, load, { immediate: true })
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="profile author-profile" aria-labelledby="author-heading">
    <button type="button" class="text-button" @click="authorOpen = null">Nazad</button>
    <p v-if="loading" role="status">Učitavanje profila…</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <button class="secondary" @click="load">Pokušaj ponovo</button></div>
    <article v-if="author" class="profile-card">
      <ProfileHeader heading-id="author-heading" :name="author.name" :photo="brokenPhoto ? null : authorProfilePhotoUrl(author)"
        :posts="author.posts" :member-of="memberOf" @photo-error="brokenPhoto = true" />
    </article>
    <PostFeed v-if="author" :author-id="author.id" :moderation="moderation" />
  </section>
</template>
