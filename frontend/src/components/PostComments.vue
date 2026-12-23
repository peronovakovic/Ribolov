<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import { addComment, COMMENT_MAX, commentPhotoUrl, loadComments, removeComment } from '../shared/api/posts'
import type { Post, PostComment } from '../shared/api/posts'
import { openAuthor } from '../shared/api/author'

// The comments on a post: "Pogledaj komentare" opens them, oldest first, and the field below adds one. The author of a
// comment removes it; so does the administrator of the post's association, in that role.
const props = defineProps<{ post: Post; moderatorContext?: string | null; focus?: number }>()
const emit = defineEmits<{ count: [count: number] }>()
const count = ref(props.post.comments)
// The number beside the bubble follows the comments shown here.
watch(count, value => emit('count', value))
const open = ref(false)
const comments = ref<PostComment[]>([])
const loading = ref(false)
const text = ref('')
const saving = ref(false)
const error = ref('')
const input = ref<HTMLInputElement>()
const brokenPhotos = ref(new Set<string>())

async function show() {
  open.value = true
  loading.value = true; error.value = ''
  try { comments.value = await loadComments(props.post.id); count.value = comments.value.length }
  catch (cause) { error.value = cause instanceof Error ? cause.message : 'Komentari nisu dostupni.' }
  finally { loading.value = false }
}
async function send() {
  const value = text.value.trim()
  if (!value || saving.value) return
  saving.value = true; error.value = ''
  try {
    const comment = await addComment(props.post.id, value)
    if (!open.value) await show()
    if (!comments.value.some(item => item.id === comment.id)) comments.value = [...comments.value, comment]
    count.value = comments.value.length
    text.value = ''
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Komentar nije objavljen.'
  } finally { saving.value = false }
}
async function remove(comment: PostComment) {
  error.value = ''
  try {
    await removeComment(props.post.id, comment.id, comment.own ? undefined : props.moderatorContext ?? undefined)
    comments.value = comments.value.filter(item => item.id !== comment.id)
    count.value = comments.value.length
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Komentar nije uklonjen.'
  }
}
function initials(name: string) { return name.split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase() }
function when(value: string) {
  return new Date(value).toLocaleString('sr-Latn-BA', { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' })
}
// The bubble under the photos opens the comments and puts the cursor in the field.
watch(() => props.focus, async () => {
  if (!open.value && count.value) await show()
  await nextTick(); input.value?.focus()
})
</script>

<template>
  <section class="post-comments" :aria-label="'Komentari na objavu korisnika ' + post.authorName">
    <button v-if="count && !open" type="button" class="text-button post-comments-toggle" @click="show">Pogledaj komentare ({{ count }})</button>
    <button v-else-if="open && count" type="button" class="text-button post-comments-toggle" @click="open = false">Sakrij komentare</button>
    <p v-if="loading" role="status" class="scope-label">Učitavanje komentara…</p>
    <ul v-if="open && comments.length" class="comment-list">
      <li v-for="comment in comments" :key="comment.id" class="comment">
        <img v-if="commentPhotoUrl(post.id, comment) && !brokenPhotos.has(comment.id)" class="comment-avatar" :src="commentPhotoUrl(post.id, comment)!"
          alt="" @error="brokenPhotos = new Set([...brokenPhotos, comment.id])">
        <span v-else class="comment-avatar" aria-hidden="true">{{ initials(comment.authorName) }}</span>
        <div class="comment-body">
          <p><button type="button" class="comment-author" :title="'Profil: ' + comment.authorName"
            @click="openAuthor({ id: comment.authorId, name: comment.authorName }, comment.own)">{{ comment.authorName }}</button> {{ comment.text }}</p>
          <small><time :datetime="comment.createdAt">{{ when(comment.createdAt) }}</time>
            <button v-if="comment.own || moderatorContext" type="button" class="text-button" @click="remove(comment)">Ukloni</button></small>
        </div>
      </li>
    </ul>
    <p v-if="error" class="error-text" role="alert">{{ error }}</p>
    <form class="comment-form" @submit.prevent="send">
      <input ref="input" v-model="text" :maxlength="COMMENT_MAX" placeholder="Dodajte komentar…" aria-label="Komentar" :disabled="saving">
      <button type="submit" class="text-button comment-send" :disabled="saving || !text.trim()">Objavi</button>
    </form>
  </section>
</template>
