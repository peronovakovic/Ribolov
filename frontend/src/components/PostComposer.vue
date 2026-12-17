<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { loadSiteAssociations } from '../shared/api/site'
import { POST_LIMITS, POST_TYPES, publishPost, sizeLabel } from '../shared/api/posts'
import type { Post } from '../shared/api/posts'
import type { SiteAssociation } from '../shared/api/site'

// A new post: photos, videos or both with a description. The fishing association is chosen from the list and is
// required; until it is chosen the post is not published. It opens as a dialog over whatever the user was doing.
const associations = ref<SiteAssociation[]>([])
const dialog = ref<HTMLDialogElement>()
const emit = defineEmits<{ published: [post: Post]; cancel: [] }>()
const associationId = ref('')
const description = ref('')
const files = ref<{ file: File; url: string }[]>([])
const saving = ref(false)
const error = ref('')
const input = ref<HTMLInputElement>()

const total = computed(() => files.value.reduce((sum, item) => sum + item.file.size, 0))
const missing = computed(() => [
  !associationId.value && 'označite udruženje',
  !description.value.trim() && 'napišite opis',
  !files.value.length && 'dodajte sliku ili video',
].filter(Boolean) as string[])

function choose(event: Event) {
  const target = event.target as HTMLInputElement
  const chosen = [...(target.files ?? [])]
  target.value = ''
  error.value = ''
  for (const file of chosen) {
    if (!POST_TYPES.includes(file.type)) { error.value = `„${file.name}” nije slika PNG, JPEG ili WebP, ni video MP4, WebM ili MOV.`; continue }
    const video = file.type.startsWith('video/')
    if (file.size > (video ? POST_LIMITS.video : POST_LIMITS.image)) { error.value = `„${file.name}” je prevelik: ${video ? 'video do 50 MB' : 'slika do 5 MB'}.`; continue }
    if (files.value.length >= POST_LIMITS.files) { error.value = 'Post može imati najviše 10 slika i videa.'; break }
    if (total.value + file.size > POST_LIMITS.total) { error.value = 'Post može imati ukupno najviše 100 MB.'; break }
    files.value.push({ file, url: URL.createObjectURL(file) })
  }
}
function drop(index: number) {
  const [item] = files.value.splice(index, 1)
  if (item) URL.revokeObjectURL(item.url)
}
async function publish() {
  if (missing.value.length || saving.value) return
  saving.value = true; error.value = ''
  try {
    const post = await publishPost(associationId.value, description.value.trim(), files.value.map(item => item.file))
    files.value.forEach(item => URL.revokeObjectURL(item.url))
    files.value = []; description.value = ''; associationId.value = ''
    emit('published', post)
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Post nije objavljen.'
  } finally { saving.value = false }
}
onMounted(async () => {
  dialog.value?.showModal()
  try { associations.value = await loadSiteAssociations() }
  catch (cause) { error.value = cause instanceof Error ? cause.message : 'Udruženja nisu dostupna.' }
})
function cancel(event?: Event) {
  event?.preventDefault()
  if (!saving.value) emit('cancel')
}
onBeforeUnmount(() => files.value.forEach(item => URL.revokeObjectURL(item.url)))
</script>

<template>
  <dialog ref="dialog" class="post-dialog" aria-labelledby="post-composer-heading" @cancel="cancel">
  <form class="post-composer" @submit.prevent="publish">
    <h4 id="post-composer-heading">Novi post</h4>
    <label><span>Ribolovačko udruženje <span class="required" aria-hidden="true">*</span></span>
      <select v-model="associationId" required :disabled="saving" aria-describedby="post-association-hint">
        <option value="" disabled>Odaberite udruženje…</option>
        <option v-for="item in associations" :key="item.id" :value="item.id">{{ item.name }}</option>
      </select>
      <small id="post-association-hint">Post se objavljuje na stranici označenog udruženja.</small>
    </label>
    <label>Opis
      <textarea v-model="description" rows="4" :maxlength="POST_LIMITS.description" required :disabled="saving"
        placeholder="Gdje, šta i kako ste ulovili…"></textarea>
      <small>{{ description.length }} / {{ POST_LIMITS.description }}</small>
    </label>
    <div class="post-files">
      <button type="button" class="secondary compact" :disabled="saving || files.length >= POST_LIMITS.files" @click="input?.click()">Dodaj slike ili video</button>
      <input ref="input" class="sr-only" type="file" multiple tabindex="-1" aria-label="Slike i video posta"
        :accept="POST_TYPES.join(',')" @change="choose">
      <small>Slike PNG, JPEG ili WebP do 5 MB; video MP4, WebM ili MOV do 50 MB; najviše 10 fajlova.</small>
      <ul v-if="files.length" class="post-previews">
        <li v-for="(item, index) in files" :key="item.url">
          <video v-if="item.file.type.startsWith('video/')" :src="item.url" muted preload="metadata"></video>
          <img v-else :src="item.url" :alt="item.file.name">
          <span>{{ sizeLabel(item.file.size) }}</span>
          <button type="button" class="text-button" :disabled="saving" :aria-label="'Ukloni ' + item.file.name" @click="drop(index)">Ukloni</button>
        </li>
      </ul>
    </div>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p></div>
    <p v-if="missing.length" class="scope-label" role="status">Da biste objavili post, {{ missing.join(', ') }}.</p>
    <div class="editor-actions">
      <button type="submit" class="primary compact" :disabled="saving || missing.length > 0">{{ saving ? 'Objavljivanje…' : 'Objavi post' }}</button>
      <button type="button" class="text-button" :disabled="saving" @click="cancel()">Odustani</button>
    </div>
  </form>
  </dialog>
</template>
