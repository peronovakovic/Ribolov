<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { authorOpen, authorProfilePhotoUrl, loadAuthor } from '../shared/api/posts'
import type { Author } from '../shared/api/posts'
import PostFeed from './PostFeed.vue'

// The public profile of another user, opened from their name on a post or comment: their photo, name and shown posts.
// Nothing else of their account is shown; membership, permits and contact stay theirs.
const props = defineProps<{ id: string; name: string; moderation?: Record<string, string> }>()
const author = ref<Author>()
const loading = ref(true)
const error = ref('')
const brokenPhoto = ref(false)
let request: AbortController | undefined

async function load() {
  request?.abort(); request = new AbortController()
  loading.value = true; error.value = ''; brokenPhoto.value = false; author.value = undefined
  try { author.value = await loadAuthor(props.id, request.signal) }
  catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') return
    error.value = cause instanceof Error ? cause.message : 'Profil nije dostupan.'
  } finally { loading.value = false }
}
function initials(name: string) { return name.split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase() }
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
      <img v-if="authorProfilePhotoUrl(author) && !brokenPhoto" class="profile-photo" :src="authorProfilePhotoUrl(author)!" alt=""
        @error="brokenPhoto = true">
      <span v-else class="profile-photo" aria-hidden="true">{{ initials(author.name) }}</span>
      <h2 id="author-heading">{{ author.name }}</h2>
      <p class="profile-membership">{{ author.posts === 1 ? '1 objava' : author.posts + (author.posts % 10 >= 2 && author.posts % 10 <= 4 && (author.posts % 100 < 12 || author.posts % 100 > 14) ? ' objave' : ' objava') }}</p>
    </article>
    <PostFeed v-if="author" :author-id="author.id" :moderation="moderation" />
  </section>
</template>
