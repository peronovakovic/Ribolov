<script setup lang="ts">
import { nextTick, ref } from 'vue'
import { likePost, likerPhotoUrl, likesLabel, loadLikers } from '../shared/api/posts'
import type { Liker, Post } from '../shared/api/posts'
import { openAuthor } from '../shared/api/author'

// The actions under a post's photos, as on a social network: the heart likes the post or takes the like back and the
// number beside it opens who likes it; the bubble and the number of comments beside it go to the comments.
const props = defineProps<{ post: Post }>()
const emit = defineEmits<{ comment: [] }>()
const likes = ref(props.post.likes)
const liked = ref(props.post.liked)
const busy = ref(false)
const error = ref('')
const dialog = ref<HTMLDialogElement>()
const listOpen = ref(false)
const likers = ref<Liker[]>([])
const loadingLikers = ref(false)
const likersError = ref('')
const brokenPhotos = ref(new Set<string>())
// The list of likers waits for a like still on its way, so it shows the user's own.
let pending: Promise<void> = Promise.resolve()

function toggle() {
  if (busy.value) return
  pending = send()
}
async function send() {
  const before = { likes: likes.value, liked: liked.value }
  // The heart answers at once; the server's count follows.
  liked.value = !before.liked
  likes.value = Math.max(0, before.likes + (liked.value ? 1 : -1))
  busy.value = true; error.value = ''
  try {
    const result = await likePost(props.post.id, liked.value)
    likes.value = result.likes; liked.value = result.liked
  } catch (cause) {
    likes.value = before.likes; liked.value = before.liked
    error.value = cause instanceof Error ? cause.message : 'Sviđanje nije zabilježeno.'
  } finally { busy.value = false }
}
async function showLikers() {
  listOpen.value = true
  await nextTick(); dialog.value?.showModal()
  loadingLikers.value = true; likersError.value = ''
  await pending
  try { likers.value = await loadLikers(props.post.id) }
  catch (cause) { likersError.value = cause instanceof Error ? cause.message : 'Sviđanja nisu dostupna.' }
  finally { loadingLikers.value = false }
}
function closeLikers() { dialog.value?.close(); listOpen.value = false }
function open(liker: Liker) { closeLikers(); openAuthor({ id: liker.id, name: liker.name }, liker.own) }
function initials(name: string) { return name.split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase() }
</script>

<template>
  <div class="post-actions">
    <button type="button" class="post-icon post-like" :class="{ liked }" :aria-pressed="liked"
      :aria-label="liked ? 'Ne sviđa mi se više' : 'Sviđa mi se'" :title="liked ? 'Ne sviđa mi se više' : 'Sviđa mi se'" @click="toggle">
      <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path
        d="M12 21s-7.5-4.6-9.6-9.1C1 8.8 2.9 5 6.6 5c2.1 0 3.6 1.2 4.4 2.5h2C13.8 6.2 15.3 5 17.4 5 21.1 5 23 8.8 21.6 11.9 19.5 16.4 12 21 12 21z"/></svg><span class="post-icon-label">Sviđa mi se</span>
    </button>
    <button v-if="likes" type="button" class="post-count post-like-count" :aria-label="likesLabel(likes) + ', pogledaj ko'" :title="'Kome se sviđa'"
      @click="showLikers">{{ likes }}</button>
    <button type="button" class="post-icon post-comment-icon" aria-label="Komentiraj" title="Komentiraj" @click="emit('comment')">
      <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path
        d="M21 11.5a8.4 8.4 0 0 1-12.3 7.4L3 21l1.9-5.4A8.4 8.4 0 1 1 21 11.5z"/></svg><span class="post-icon-label">Komentar</span>
    </button>
    <button v-if="post.comments" type="button" class="post-count post-comment-count" :data-unit="post.comments % 10 === 1 && post.comments % 100 !== 11 ? 'komentar' : 'komentara'"
      :aria-label="post.comments + (post.comments % 10 === 1 && post.comments % 100 !== 11 ? ' komentar' : ' komentara') + ', pogledaj'"
      title="Komentari" @click="emit('comment')">{{ post.comments }}</button>
  </div>
  <p v-if="error" class="error-text" role="alert">{{ error }}</p>
  <dialog v-if="listOpen" ref="dialog" class="post-dialog likers-dialog" aria-labelledby="likers-heading" @cancel.prevent="closeLikers"
    @click.self="closeLikers">
    <header><h3 id="likers-heading">Sviđanja</h3>
      <button type="button" class="post-icon" aria-label="Zatvori" title="Zatvori" @click="closeLikers">✕</button></header>
    <p v-if="loadingLikers" role="status" class="scope-label">Učitavanje…</p>
    <p v-if="likersError" class="error-text" role="alert">{{ likersError }}</p>
    <ul class="liker-list">
      <li v-for="liker in likers" :key="liker.id">
        <button type="button" class="liker" @click="open(liker)">
          <img v-if="likerPhotoUrl(liker) && !brokenPhotos.has(liker.id)" class="comment-avatar" :src="likerPhotoUrl(liker)!" alt=""
            @error="brokenPhotos = new Set([...brokenPhotos, liker.id])">
          <span v-else class="comment-avatar" aria-hidden="true">{{ initials(liker.name) }}</span>
          <strong>{{ liker.name }}</strong>
        </button>
      </li>
    </ul>
  </dialog>
</template>
