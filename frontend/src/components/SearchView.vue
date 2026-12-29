<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { authorProfilePhotoUrl, searchAuthors } from '../shared/api/posts'
import type { Author } from '../shared/api/posts'
import { loadSiteAssociations, siteEmblemUrl } from '../shared/api/site'
import type { SiteAssociation } from '../shared/api/site'
import PublicWaters from './PublicWaters.vue'
import type { SiteAction } from '../shared/api/site'
import { openAuthor } from '../shared/api/author'

// The search behind the magnifier of the floating panel: associations open their web site and users their profile.
// Every active user can be found.
const emit = defineEmits<{ 'open-association': [associationId: string]; request: [action: SiteAction] }>()
const props = defineProps<{ anglerContext?: string; waterTarget?: string }>()
const waters = ref(props.waterTarget != null)
const initialArea = ref(props.waterTarget)
const text = ref('')
const associations = ref<SiteAssociation[]>([])
const users = ref<Author[]>([])
const searching = ref(false)
const searched = ref('')
const error = ref('')
const input = ref<HTMLInputElement>()
const broken = ref(new Set<string>())
let request: AbortController | undefined
let timer: ReturnType<typeof setTimeout> | undefined

async function search(value: string) {
  request?.abort()
  if (!value) { associations.value = []; users.value = []; searched.value = ''; error.value = ''; searching.value = false; return }
  request = new AbortController()
  const signal = request.signal
  searching.value = true; error.value = ''
  try {
    const [foundAssociations, foundUsers] = await Promise.allSettled([loadSiteAssociations(value, signal), searchAuthors(value, signal)])
    if (signal.aborted) return
    associations.value = foundAssociations.status === 'fulfilled' ? foundAssociations.value.slice(0, 20) : []
    users.value = foundUsers.status === 'fulfilled' ? foundUsers.value : []
    searched.value = value
    if (foundAssociations.status === 'rejected' && foundUsers.status === 'rejected') throw foundAssociations.reason
    if (foundAssociations.status === 'rejected') error.value = 'Pretraga udruženja trenutno nije dostupna.'
    if (foundUsers.status === 'rejected') error.value = 'Pretraga korisnika trenutno nije dostupna.'
  } catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') return
    error.value = cause instanceof Error ? cause.message : 'Pretraga nije uspjela.'
  } finally { if (!signal.aborted) searching.value = false }
}
watch(text, value => { clearTimeout(timer); timer = setTimeout(() => void search(value.trim()), 250) })
function initials(name: string) { return name.split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase() }
function postsLabel(count: number) {
  return count + (count % 10 === 1 && count % 100 !== 11 ? ' objava' : count % 10 >= 2 && count % 10 <= 4 && (count % 100 < 12 || count % 100 > 14) ? ' objave' : ' objava')
}
onMounted(async () => { await nextTick(); input.value?.focus() })
onBeforeUnmount(() => { request?.abort(); clearTimeout(timer) })
</script>

<template>
  <div v-if="waters">
    <button class="text-button" style="margin-bottom: 18px" @click="waters = false; initialArea = undefined">← Udruženja i korisnici</button>
    <PublicWaters signed-in :angler-context="anglerContext" :initial-area="initialArea" @request="emit('request', $event)" />
  </div>
  <section v-else class="search-view" aria-labelledby="search-heading">
    <h2 id="search-heading" class="sr-only">Pretraga</h2>
    <label class="search-box">
      <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 4.5 4.5"/></svg>
      <input ref="input" v-model="text" type="search" placeholder="Pretražite udruženja i korisnike" aria-label="Pretraga" maxlength="100">
    </label>
    <button class="text-button" @click="waters = true">Pretraži ribolovne vode i revire →</button>
    <p v-if="searching" role="status" class="scope-label">Pretraga…</p>
    <p v-if="error" class="error-text" role="alert">{{ error }}</p>
    <template v-if="searched && !searching">
      <p v-if="!error && !associations.length && !users.length" class="scope-label">Nema rezultata za „{{ searched }}”.</p>
      <section v-if="associations.length" class="search-group" aria-label="Udruženja">
        <h3>Udruženja</h3>
        <ul>
          <li v-for="association in associations" :key="association.id">
            <button type="button" class="search-result" @click="emit('open-association', association.id)">
              <img v-if="siteEmblemUrl(association) && !broken.has(association.id)" class="search-avatar" :src="siteEmblemUrl(association)!" alt=""
                @error="broken = new Set([...broken, association.id])">
              <span v-else class="search-avatar" aria-hidden="true">{{ initials(association.name) }}</span>
              <span><strong>{{ association.name }}</strong><small>Udruženje</small></span>
            </button>
          </li>
        </ul>
      </section>
      <section v-if="users.length" class="search-group" aria-label="Korisnici">
        <h3>Korisnici</h3>
        <ul>
          <li v-for="user in users" :key="user.id">
            <button type="button" class="search-result" @click="openAuthor({ id: user.id, name: user.name }, false)">
              <img v-if="authorProfilePhotoUrl(user) && !broken.has(user.id)" class="search-avatar" :src="authorProfilePhotoUrl(user)!" alt=""
                @error="broken = new Set([...broken, user.id])">
              <span v-else class="search-avatar" aria-hidden="true">{{ initials(user.name) }}</span>
              <span><strong>{{ user.name }}</strong><small>{{ postsLabel(user.posts) }}</small></span>
            </button>
          </li>
        </ul>
      </section>
    </template>
  </section>
</template>
