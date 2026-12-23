<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { authorPhotoUrl, loadPosts, POST_PAGE, postMediaUrl, publishedPost, removePost } from '../shared/api/posts'
import type { Post } from '../shared/api/posts'
import PostLikes from './PostLikes.vue'
import { openAuthor } from '../shared/api/author'
import PostComments from './PostComments.vue'

// The posts, newest first: of every association on the home page, or of one on its site. The author removes their own,
// and the administrator of the post's association removes any of them with a reason; `moderation` maps an association to
// the role context in which its administrator acts.
// With `mine` only the user's own posts, for their profile. `linkAssociations` makes a post's association open its site.
const props = defineProps<{ associationId?: string | null; associationName?: string; moderation?: Record<string, string>
  mine?: boolean; linkAssociations?: boolean; authorId?: string | null }>()
const emit = defineEmits<{ 'open-association': [associationId: string]; removed: [postId: string] }>()
const more = ref(false)
const loadingMore = ref(false)
const posts = ref<Post[]>([])
const loading = ref(true)
const error = ref('')
const notice = ref<{ text: string }>()
const removing = ref<{ id: string; reason: string; asAdministrator: boolean }>()
const busy = ref(false)
let request: AbortController | undefined

async function load() {
  request?.abort(); request = new AbortController()
  loading.value = true; error.value = ''
  try {
    posts.value = await loadPosts({ associationId: props.associationId, authorId: props.authorId, mine: props.mine }, request.signal)
    more.value = posts.value.length >= POST_PAGE
    published(publishedPost.value)
  }
  catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') return
    error.value = cause instanceof Error ? cause.message : 'Postovi nisu dostupni.'
  } finally { loading.value = false }
}
async function loadMore() {
  const last = posts.value.at(-1)
  if (!last || loadingMore.value) return
  loadingMore.value = true; error.value = ''
  try {
    const earlier = (await loadPosts({ associationId: props.associationId, authorId: props.authorId, mine: props.mine, before: last.createdAt })).filter(post => !posts.value.some(item => item.id === post.id))
    posts.value = [...posts.value, ...earlier]
    more.value = earlier.length >= POST_PAGE
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Starije objave nisu dostupne.'
  } finally { loadingMore.value = false }
}
// A post just published here comes first, said once.
function published(post: Post | undefined) {
  if (!post || (props.associationId && post.associationId !== props.associationId) || props.authorId) return
  if (!posts.value.some(item => item.id === post.id)) posts.value = [post, ...posts.value]
  notice.value = { text: 'Post je objavljen.' }
  publishedPost.value = undefined
}
async function remove() {
  const target = removing.value
  if (!target || busy.value) return
  busy.value = true; error.value = ''
  try {
    const post = posts.value.find(item => item.id === target.id)
    const context = target.asAdministrator && post ? props.moderation?.[post.associationId] : undefined
    await removePost(target.id, context, target.asAdministrator ? target.reason.trim() : undefined)
    posts.value = posts.value.filter(post => post.id !== target.id)
    removing.value = undefined
    notice.value = { text: 'Post je uklonjen.' }
    emit('removed', target.id)
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Post nije uklonjen.'
  } finally { busy.value = false }
}
const brokenPhotos = ref(new Set<string>())
// The bubble under a post's photos asks its comments to open; the count changes with every click.
const commentFocus = ref<Record<string, number>>({})
function focusComments(post: Post) { commentFocus.value = { ...commentFocus.value, [post.id]: (commentFocus.value[post.id] ?? 0) + 1 } }
function initials(name: string) { return name.split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase() }
function when(value: string) {
  return new Date(value).toLocaleString('sr-Latn-BA', { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' })
}
watch(() => [props.associationId, props.authorId], () => { notice.value = undefined; removing.value = undefined; void load() }, { immediate: true })
watch(publishedPost, post => { if (!loading.value) published(post) })
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="posts" :class="{ home: !associationId && !mine && !authorId, mine: mine || authorId }" aria-labelledby="posts-heading">
    <h3 v-if="mine" id="posts-heading">Moje objave</h3>
    <h3 v-else-if="authorId" id="posts-heading">Objave</h3>
    <h3 v-else-if="!associationId" id="posts-heading" class="sr-only">Objave</h3>
    <h4 v-else id="posts-heading">Postovi</h4>
    <p v-if="notice" class="admin-notice" role="status">{{ notice.text }}</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <button class="secondary" @click="load">Pokušaj ponovo</button></div>
    <p v-if="loading" role="status">Učitavanje objava…</p>
    <p v-else-if="!posts.length && !error" class="scope-label">{{ authorId ? 'Nema prikazanih objava.' : mine ? 'Još niste ništa objavili. Objavu dodajete dugmetom „Dodaj post” na dnu ekrana.'
      : associationId ? 'Još nema postova o udruženju ' + associationName + '.'
      : 'Još nema objava. Objavite prvu dugmetom „Dodaj post” na dnu ekrana.' }}</p>
    <ul v-else class="post-list">
      <li v-for="post in posts" :key="post.id" class="post">
        <!-- The author stands over the photos, with their small profile photo on the left, as on a social network. -->
        <div class="post-frame">
          <header class="post-author">
            <!-- The photo and the name open the author's profile, as on a social network. -->
            <button type="button" class="post-author-link" :title="'Profil: ' + post.authorName"
              @click="openAuthor({ id: post.authorId, name: post.authorName }, post.own)">
              <img v-if="authorPhotoUrl(post) && !brokenPhotos.has(post.id)" class="post-avatar" :src="authorPhotoUrl(post)!" alt=""
                @error="brokenPhotos = new Set([...brokenPhotos, post.id])">
              <span v-else class="post-avatar" aria-hidden="true">{{ initials(post.authorName) }}</span>
              <strong>{{ post.authorName }}</strong>
            </button>
            <time :datetime="post.createdAt">{{ when(post.createdAt) }}</time>
          </header>
          <div class="post-media" :class="{ single: post.media.length === 1 }">
            <template v-for="item in post.media" :key="item.id">
              <video v-if="item.kind === 'VIDEO'" :src="postMediaUrl(post, item)" controls preload="metadata"></video>
              <img v-else :src="postMediaUrl(post, item)" alt="" loading="lazy">
            </template>
          </div>
        </div>
        <PostLikes :post="post" @comment="focusComments(post)" />
        <p class="post-association"><svg class="post-pin" viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path
          d="M12 2a7 7 0 0 0-7 7c0 5.25 7 13 7 13s7-7.75 7-13a7 7 0 0 0-7-7zm0 9.5A2.5 2.5 0 1 1 12 6.5a2.5 2.5 0 0 1 0 5z"/></svg><button v-if="linkAssociations && !associationId" type="button" class="link-button"
          :title="'Otvori stranicu udruženja ' + post.associationName" @click="emit('open-association', post.associationId)">{{ post.associationName }}</button>
          <template v-else>{{ post.associationName }}</template></p>
        <p class="post-description">{{ post.description }}</p>
        <PostComments :post="post" :moderator-context="moderation?.[post.associationId] ?? null" :focus="commentFocus[post.id]"
          @count="post.comments = $event" />
        <div v-if="removing?.id === post.id" class="post-removal">
          <label v-if="removing.asAdministrator">Razlog uklanjanja
            <input v-model="removing.reason" maxlength="500" :disabled="busy"></label>
          <p v-else>Ukloniti ovaj post?</p>
          <div class="editor-actions">
            <button type="button" class="secondary compact" :disabled="busy || (removing.asAdministrator && !removing.reason.trim())" @click="remove">Ukloni post</button>
            <button type="button" class="text-button" :disabled="busy" @click="removing = undefined">Odustani</button>
          </div>
        </div>
        <div v-else-if="post.own || moderation?.[post.associationId]" class="editor-actions">
          <button type="button" class="text-button" @click="removing = { id: post.id, reason: '', asAdministrator: !post.own }">Ukloni</button>
        </div>
      </li>
    </ul>
    <button v-if="more && !loading" type="button" class="secondary compact load-more" :disabled="loadingMore" @click="loadMore">
      {{ loadingMore ? 'Učitavanje…' : 'Učitaj starije objave' }}</button>
  </section>
</template>
