<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { loadPosts, postMediaUrl, removePost } from '../shared/api/posts'
import type { Post } from '../shared/api/posts'
import type { SiteAssociation } from '../shared/api/site'
import PostComposer from './PostComposer.vue'

// The posts on an association's site, newest first. Every user publishes one; the author removes their own, and the
// administrator of this association removes any of them with a reason.
const props = defineProps<{ associationId: string; associationName: string; associations: SiteAssociation[]; moderatorContext?: string | null }>()
const emit = defineEmits<{ open: [associationId: string] }>()
const posts = ref<Post[]>([])
const loading = ref(true)
const error = ref('')
const notice = ref<{ text: string; associationId?: string }>()
const composing = ref(false)
const removing = ref<{ id: string; reason: string; asAdministrator: boolean }>()
const busy = ref(false)
let request: AbortController | undefined

async function load() {
  request?.abort(); request = new AbortController()
  loading.value = true; error.value = ''
  try { posts.value = await loadPosts(props.associationId, request.signal) }
  catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') return
    error.value = cause instanceof Error ? cause.message : 'Postovi nisu dostupni.'
  } finally { loading.value = false }
}
function published(post: Post) {
  composing.value = false
  if (post.associationId === props.associationId) {
    posts.value = [post, ...posts.value]
    notice.value = { text: 'Post je objavljen.' }
  } else notice.value = { text: `Post je objavljen na stranici udruženja ${post.associationName}.`, associationId: post.associationId }
}
async function remove() {
  const target = removing.value
  if (!target || busy.value) return
  busy.value = true; error.value = ''
  try {
    await removePost(target.id, target.asAdministrator ? props.moderatorContext ?? undefined : undefined, target.asAdministrator ? target.reason.trim() : undefined)
    posts.value = posts.value.filter(post => post.id !== target.id)
    removing.value = undefined
    notice.value = { text: 'Post je uklonjen.' }
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Post nije uklonjen.'
  } finally { busy.value = false }
}
function when(value: string) {
  return new Date(value).toLocaleString('sr-Latn-BA', { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' })
}
watch(() => props.associationId, () => { notice.value = undefined; removing.value = undefined; void load() }, { immediate: true })
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="posts" aria-labelledby="site-posts">
    <div class="posts-heading">
      <h4 id="site-posts">Postovi</h4>
      <button v-if="!composing" type="button" class="compact" @click="composing = true; notice = undefined">Objavi post</button>
    </div>
    <PostComposer v-if="composing" :associations="associations" @published="published" @cancel="composing = false" />
    <p v-if="notice" class="admin-notice" role="status"><span>{{ notice.text }}</span>
      <button v-if="notice.associationId" type="button" class="text-button" @click="emit('open', notice.associationId)">Otvori tu stranicu</button></p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <button class="secondary" @click="load">Pokušaj ponovo</button></div>
    <p v-if="loading" role="status">Učitavanje postova…</p>
    <p v-else-if="!posts.length && !error" class="scope-label">Još nema postova o udruženju {{ associationName }}.</p>
    <ul v-else class="post-list">
      <li v-for="post in posts" :key="post.id" class="post">
        <header><strong>{{ post.authorName }}</strong><time :datetime="post.createdAt">{{ when(post.createdAt) }}</time></header>
        <p class="post-description">{{ post.description }}</p>
        <div class="post-media" :class="{ single: post.media.length === 1 }">
          <template v-for="item in post.media" :key="item.id">
            <video v-if="item.kind === 'VIDEO'" :src="postMediaUrl(post, item)" controls preload="metadata"></video>
            <img v-else :src="postMediaUrl(post, item)" alt="" loading="lazy">
          </template>
        </div>
        <div v-if="removing?.id === post.id" class="post-removal">
          <label v-if="removing.asAdministrator">Razlog uklanjanja
            <input v-model="removing.reason" maxlength="500" :disabled="busy"></label>
          <p v-else>Ukloniti ovaj post?</p>
          <div class="editor-actions">
            <button type="button" class="secondary compact" :disabled="busy || (removing.asAdministrator && !removing.reason.trim())" @click="remove">Ukloni post</button>
            <button type="button" class="text-button" :disabled="busy" @click="removing = undefined">Odustani</button>
          </div>
        </div>
        <div v-else-if="post.own || moderatorContext" class="editor-actions">
          <button type="button" class="text-button" @click="removing = { id: post.id, reason: '', asAdministrator: !post.own }">Ukloni</button>
        </div>
      </li>
    </ul>
  </section>
</template>
