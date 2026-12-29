<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { emblemUrl, loadAccessContexts, roleNames } from '../../shared/api/access'
import type { AccessContext, Role } from '../../shared/api/access'
import AnglerPermits from '../AnglerPermits.vue'
import CatchJournal from '../CatchJournal.vue'
import AnglerRequests from '../AnglerRequests.vue'
import AnglerMemberships from '../AnglerMemberships.vue'
import { takeOffer } from '../../shared/api/waters'
import type { SiteAction } from '../../shared/api/site'
import AnglerProfileForm from '../AnglerProfileForm.vue'
import SiteView from '../SiteView.vue'
import HomeView from '../HomeView.vue'
import AccountMenu from '../AccountMenu.vue'
import NotificationBell from '../NotificationBell.vue'
import ProfileView from '../ProfileView.vue'
import AuthorView from '../AuthorView.vue'
import SearchView from '../SearchView.vue'
import { authorOpen, searchOpen } from '../../shared/api/posts'
import { ensureOwnProfile, ownPhotoUrl, ownProfile, profileOpen } from '../../shared/api/profile'
import PostComposer from '../PostComposer.vue'
import { composerOpen, publishedPost } from '../../shared/api/posts'
import type { Post } from '../../shared/api/posts'
import AdminConsole from './AdminConsole.vue'
import WardenCheck from './WardenCheck.vue'
import { activeIdentity, identities, storedIdentity } from '../../shared/api/identity'
// The bar at the top carries the brand, or the organization of the chosen role, the search, the parts of the application and the account.
const props = defineProps<{ userName?: string | null; accountUrl?: string | null }>()
const emit = defineEmits<{ 'sign-out': [] }>()
const contexts = ref<AccessContext[]>([])
const loading = ref(true)
const busy = ref(false)
const error = ref('')
// Roles that work in this portal: staff with the records, a warden with the check of permits on the water. An angler sees
// their own permits apart from any role in an association. Every other role only sees its own authorizations.
const workspaceRoles: Role[] = ['SYSTEM_ADMIN', 'ASSOCIATION_ADMIN', 'OPERATOR', 'WARDEN']
const administrative = computed(() => contexts.value.filter(c => workspaceRoles.includes(c.role)))
const angler = computed(() => contexts.value.find(c => c.role === 'ANGLER'))
const others = computed(() => contexts.value.filter(c => !workspaceRoles.includes(c.role) && c.role !== 'ANGLER'))
const heading = computed(() => !administrative.value.length ? (angler.value ? 'Moj ribolov' : 'Vaša ovlaštenja')
  : administrative.value.every(c => c.role === 'WARDEN') ? 'Provjera dozvola'
  : administrative.value.some(c => c.role !== 'OPERATOR' && c.role !== 'WARDEN') ? 'Administracija' : 'Evidencije udruženja')
// The role the user acts in, chosen in the account menu; none while they act privately.
const selected = computed(() => administrative.value.find(c => c.id === activeIdentity.value))
const personal = computed(() => !!administrative.value.length && !selected.value)
// Two parts of the application: the work of the chosen role, and the web site of associations that every signed-in user
// sees and nobody changes there. Records are kept in the administration, which only the association's staff and the
// system level have; a warden checks permits, an angler sees their own permits.
// An account without an angler profile opens one under the same tab: always when it has no role, and a user with a role
// when they ask for a permit on an association's page, to which they return.
// The home page comes first: after signing in every user sees the posts of all users.
type View = 'home' | 'work' | 'own' | 'requests' | 'memberships' | 'journal' | 'site'
const view = ref<View>('home')
const profileFor = ref<SiteAction>()
const resume = ref<SiteAction>()
const targetId = ref<string>()
const visit = ref(0)
const siteAllowed = computed(() => contexts.value.some(c => c.role === 'ASSOCIATION_ADMIN'))
const views = computed(() => {
  const shown: { id: View; name: string }[] = [{ id: 'home', name: 'Početna' }]
  if (selected.value) shown.push({ id: 'work', name: selected.value.role === 'WARDEN' ? 'Provjera dozvola' : 'Administracija' })
  else if (!administrative.value.length && others.value.length) shown.push({ id: 'work', name: 'Ovlaštenja' })
  if (angler.value) shown.push({ id: 'own', name: 'Moje dozvole' }, { id: 'requests', name: 'Moji zahtjevi' },
    { id: 'memberships', name: 'Moja članstva' })
  else if (!contexts.value.length || profileFor.value) shown.push({ id: 'own', name: 'Profil ribolovca' })
  if (angler.value && !selected.value) shown.push({ id: 'journal', name: 'Dnevnik ulova' })
  // The web site of associations is for association administrators.
  if (siteAllowed.value && !personal.value) shown.push({ id: 'site', name: 'Web site' })
  return shown
})
const shownView = computed<View>(() => view.value === 'site' && siteTarget.value ? 'site'
  : views.value.some(item => item.id === view.value) ? view.value : views.value[0].id)
// The site opens on the association of the chosen role, when it has one.
const roleAssociation = computed(() => selected.value?.organization?.id ?? null)
// A post on the home page opens the site of its association; otherwise the site opens on the association of the role.
const siteTarget = ref<string | null>(null)
const siteAssociation = computed(() => siteTarget.value ?? roleAssociation.value)
// The floating house returns to the home page from anywhere: a profile, an author's profile or any tab.
const atHome = computed(() => !profileOpen.value && !authorOpen.value && !searchOpen.value && shownView.value === 'home')
// A profile or the search stands over the open part, so no part is marked then; choosing one leaves them.
const atView = (id: View) => !profileOpen.value && !authorOpen.value && !searchOpen.value && shownView.value === id
function openView(id: View) {
  targetId.value = undefined
  profileOpen.value = false
  authorOpen.value = null
  searchOpen.value = false
  if (id !== 'site') siteTarget.value = null
  profileFor.value = undefined
  resume.value = undefined
  view.value = id
  window.scrollTo({ top: 0 })
}
function showRequests(id?: string) {
  openView('requests')
  targetId.value = id
}
function openNotification(destination: 'requests' | 'own' | 'memberships' | 'water', id: string) {
  if (destination === 'water') return goWaters(id)
  openView(destination)
  targetId.value = id
  // Allow reopening the same detail, even when already on its tab.
  visit.value++
}
function goHome() {
  profileFor.value = undefined
  resume.value = undefined
  profileOpen.value = false
  authorOpen.value = null
  searchOpen.value = false
  view.value = 'home'
  window.scrollTo({ top: 0, behavior: 'smooth' })
}
// The panel's last button opens the user's own profile, shown with their photo, as on a social network.
const brokenOwnPhoto = ref(false)
const ownPhoto = computed(() => ownProfile.value && !brokenOwnPhoto.value ? ownPhotoUrl(ownProfile.value) : null)
watch(() => ownProfile.value?.photoUpdatedAt, () => { brokenOwnPhoto.value = false })
const ownInitials = computed(() => (ownProfile.value?.name ?? props.userName ?? '').split(/\s+/).filter(Boolean).slice(0, 2)
  .map(word => word[0]).join('').toUpperCase())
// Acting as an association the panel's last button follows the account menu: its emblem opens the association's page.
const actingAssociation = computed(() => selected.value?.organization ? selected.value : undefined)
const actingEmblem = computed(() => actingAssociation.value && !brokenEmblem.value ? emblemUrl(actingAssociation.value) : null)
const atActingAssociation = computed(() => !!actingAssociation.value && !profileOpen.value && !authorOpen.value && !searchOpen.value
  && shownView.value === 'site' && siteAssociation.value === actingAssociation.value.organization!.id)
function goIdentity() {
  if (actingAssociation.value) openAssociation(actingAssociation.value.organization!.id)
  else goProfile()
}
const waterTarget = ref<string>()
const waterVisit = ref(0)
function goWaters(area?: string) {
  // Two notices for the same water can open in succession. Fetch the guide again for each.
  waterVisit.value++
  goSearch()
  waterTarget.value = area ?? ''
}
function goSearch() {
  waterTarget.value = undefined
  profileOpen.value = false
  authorOpen.value = null
  searchOpen.value = true
  window.scrollTo({ top: 0, behavior: 'smooth' })
}
function goProfile() {
  authorOpen.value = null
  searchOpen.value = false
  profileOpen.value = true
  void ensureOwnProfile()
  window.scrollTo({ top: 0, behavior: 'smooth' })
}
function requestProfile(action: SiteAction) {
  openView('own')
  profileFor.value = action
}
// The new profile brought the angler role; the user goes on to the association they came from.
async function profileOpened() {
  const action = profileFor.value
  await refresh()
  if (action && !error.value && angler.value) {
    resumeAtAssociation(action)
  }
}
function resumeAtAssociation(action: SiteAction) {
  openAssociation(action.associationId)
  // A search can select another offer while this same association is already open.
  visit.value++
  resume.value = action
}
function openAssociation(id: string) {
  profileFor.value = undefined
  resume.value = undefined
  siteTarget.value = id; view.value = 'site'; authorOpen.value = null; searchOpen.value = false; profileOpen.value = false
  window.scrollTo({ top: 0 })
}
// The account menu's profile and a new post leave an author's profile.
watch(profileOpen, open => { if (open) { authorOpen.value = null; searchOpen.value = false } })
watch(roleAssociation, () => { siteTarget.value = null })
// A published post comes first on the home page, from wherever it was written.
function published(post: Post) {
  composerOpen.value = false
  profileOpen.value = false
  authorOpen.value = null
  searchOpen.value = false
  publishedPost.value = post
  view.value = 'home'
  window.scrollTo({ top: 0 })
}
// The association administrator removes posts from the site of their association, in that role.
const moderation = computed(() => personal.value ? {} : Object.fromEntries(contexts.value
  .filter(c => c.role === 'ASSOCIATION_ADMIN' && c.organization).map(c => [c.organization!.id, c.id])))
// An emblem that fails to load falls back to the initials until another emblem or role is shown.
const brokenEmblem = ref(false)
watch(() => selected.value && emblemUrl(selected.value), () => { brokenEmblem.value = false })
async function continueOffer(action: SiteAction) {
  activeIdentity.value = ''
  await nextTick()
  if (!angler.value) requestProfile(action)
  else {
    resumeAtAssociation(action)
  }
}
async function refresh() {
  if (busy.value) return
  loading.value = true
  error.value = ''
  try {
    contexts.value = await loadAccessContexts()
    // After signing in the user acts privately; a role chosen since then stays on reloading, while it lasts.
    const stored = storedIdentity()
    if (!administrative.value.some(c => c.id === activeIdentity.value))
      activeIdentity.value = administrative.value.find(c => c.id === stored)?.id ?? ''
    const action = takeOffer()
    if (action) await continueOffer(action)
  } catch (cause) {
    contexts.value = []
    activeIdentity.value = ''
    error.value = cause instanceof Error ? cause.message : 'Ovlaštenja nisu dostupna.'
  } finally { loading.value = false }
}
// Stands in for the association's emblem until organizations keep one: the initials of the capitalized words of its name.
function initials(context: AccessContext) {
  if (!context.organization) return 'RS'
  const words = context.organization.name.split(/\s+/).filter(word => /^\p{Lu}/u.test(word))
  return (words.length ? words : [context.organization.name]).slice(0, 2).map(word => word[0]).join('').toUpperCase()
}
// The account menu offers every role to act in, with the organization's name and emblem.
watch(administrative, roles => {
  identities.value = roles.map(c => ({ id: c.id, name: c.organization?.name ?? 'Sistemski nivo',
    detail: roleNames[c.role], emblem: emblemUrl(c), initials: initials(c) }))
}, { immediate: true })
onBeforeUnmount(() => { identities.value = []; activeIdentity.value = '' })
// After an organization is edited its name and emblem are read again without closing the open records.
async function reloadOrganization() {
  try { contexts.value = await loadAccessContexts() }
  catch { /* The previous name and emblem stay until the next refresh. */ }
}
onMounted(refresh)
</script>
<template>
  <Teleport to="#app-bar">
    <header class="app-bar">
      <div v-if="selected" class="organization-identity">
        <img v-if="emblemUrl(selected) && !brokenEmblem" class="emblem" :src="emblemUrl(selected)!" alt="" @error="brokenEmblem = true">
        <span v-else class="emblem" aria-hidden="true">{{ initials(selected) }}</span>
        <div>
          <h2 id="workspace-heading">{{ selected.organization?.name ?? 'Sistemski nivo' }}</h2>
          <span class="role-name">{{ roleNames[selected.role] }}</span>
        </div>
      </div>
      <a v-else class="brand" href="/">Ribolov</a>
      <template v-if="!loading && !error">
        <button type="button" class="bar-search" :disabled="busy" aria-label="Pretražite udruženja i korisnike" @click="goSearch">
          <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 5 5"/></svg>
          <span>Pretražite udruženja i korisnike</span>
        </button>
        <nav class="workspace-tabs" :class="{ 'portal-tabs': angler && !selected }" aria-label="Dijelovi aplikacije">
          <button v-for="item in views" :key="item.id" :class="{ active: atView(item.id) }" :aria-current="atView(item.id) ? 'page' : undefined"
            :disabled="busy" @click="openView(item.id)">{{ item.name }}</button>
        </nav>
      </template>
      <div class="account">
        <NotificationBell v-if="angler && !selected && !loading && !error" :key="angler.id" :context="angler.id" @open="openNotification" />
        <AccountMenu :user-name="userName" :account-url="accountUrl" :disabled="busy" @sign-out="emit('sign-out')" />
      </div>
    </header>
  </Teleport>
  <section class="workspace" :class="{ 'at-home': atHome }" aria-labelledby="workspace-heading">
    <div v-if="!selected" class="section-heading" :class="{ 'sr-only': atHome || heading === 'Vaša ovlaštenja' || personal || !!angler }">
      <h2 id="workspace-heading">{{ personal ? 'Privatni profil' : heading }}</h2>
    </div>
    <PostComposer v-if="composerOpen" @published="published" @cancel="composerOpen = false" />
    <p v-if="loading" role="status">Provjera ovlaštenja…</p>
    <p v-else-if="error" role="alert">{{ error }}</p>
    <!-- The profile stands in for the work while it is open; the open records stay as they were. -->
    <ProfileView v-if="profileOpen && !loading && !error" :has-angler-role="!!angler" @memberships="openView('memberships')" />
    <SearchView v-else-if="searchOpen && !loading && !error" :key="waterTarget == null ? 'search' : waterVisit"
      :angler-context="selected ? undefined : angler?.id" :water-target="waterTarget"
      @open-association="openAssociation" @request="continueOffer" />
    <AuthorView v-else-if="authorOpen && !loading && !error" :id="authorOpen.id" :name="authorOpen.name" :moderation="moderation" />
    <div v-if="!loading && !error" v-show="!profileOpen && !authorOpen && !searchOpen" class="workspace-body">
      <HomeView v-if="shownView === 'home'" :active="atView('home')" :key="selected?.id ?? angler?.id ?? 'none'" :user-name="userName" :angler="selected ? undefined : angler"
        :requesting="!selected && (!!angler || !contexts.length)" :moderation="moderation" :link-associations="siteAllowed || !!angler"
        @open-association="openAssociation" @permits="openView('own')" @requests="showRequests" @memberships="openView('memberships')" @profile="goProfile" @search="goSearch" @open-water="goWaters" />
      <SiteView v-else-if="shownView === 'site'" :key="(roleAssociation ?? 'none') + visit" :preferred-id="siteAssociation" :moderation="moderation"
        :requesting="!selected" :angler="angler" :resume="resume" @resumed="resume = undefined"
        @open-profile="requestProfile" @requests="openView('requests')" @memberships="openView('memberships')" />
      <CatchJournal v-else-if="shownView === 'journal' && angler && !selected" :key="angler.id" :context="angler.id" @published="published" />
      <AnglerPermits v-else-if="shownView === 'own' && angler" :key="angler.id + visit" :context="angler" :initial-id="targetId" @requests="openView('requests')" @search="goSearch" />
      <AnglerRequests v-else-if="shownView === 'requests' && angler" :key="angler.id + visit" :context="angler" :initial-id="targetId"
        @open-association="openAssociation" @permits="openView('own')" @search="goSearch" />
      <AnglerMemberships v-else-if="shownView === 'memberships' && angler" :key="angler.id + visit" :context="angler" :initial-id="targetId"
        @open-association="openAssociation" @permits="openView('own')" @search="goSearch" />
      <section v-else-if="shownView === 'own'" class="angler" aria-label="Profil ribolovca"><AnglerProfileForm @opened="profileOpened" /></section>
      <template v-else-if="administrative.length">
        <WardenCheck v-if="selected?.role === 'WARDEN'" :key="selected.id" :context="selected" @busy="busy = $event" />
        <AdminConsole v-else-if="selected" :key="selected.id" :context="selected" @busy="busy = $event" @organization-changed="reloadOrganization" />
        <p v-else>Odaberite ulogu za rad s evidencijama.</p>
      </template>
      <ul v-else-if="others.length" class="context-list">
        <li v-for="context in others" :key="context.id"><strong>{{ roleNames[context.role] }}</strong><span>{{ context.organization?.name ?? 'Sistemski nivo' }}</span></li>
      </ul>
    </div>
    <nav v-if="!loading && !error" class="floating-nav" aria-label="Brza navigacija">
      <button type="button" class="floating-home" :class="{ active: atHome }" aria-label="Početna" data-tooltip="Početna"
        :aria-current="atHome ? 'page' : undefined" :disabled="busy" @click="goHome">
        <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path d="M3 10.5 12 3l9 7.5V20a1 1 0 0 1-1 1h-5.5v-6.5h-5V21H4a1 1 0 0 1-1-1z"/></svg>
      </button>
      <button type="button" class="floating-home floating-search" :class="{ active: searchOpen }" aria-label="Pretraga" data-tooltip="Pretraga"
        :aria-current="searchOpen ? 'page' : undefined" :disabled="busy" @click="goSearch">
        <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 4.5 4.5"/></svg>
      </button>
      <!-- A new post is added from wherever the user is. -->
      <button type="button" class="floating-home floating-add" aria-label="Dodaj post" data-tooltip="Dodaj post" :disabled="busy"
        @click="composerOpen = true">
        <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><rect x="3.5" y="3.5" width="17" height="17" rx="4.5"/><path d="M12 8v8M8 12h8"/></svg>
      </button>
      <button v-if="actingAssociation" type="button" class="floating-home floating-profile" :class="{ active: atActingAssociation }"
        aria-label="Profil udruženja" :data-tooltip="actingAssociation.organization!.name" :aria-current="atActingAssociation ? 'page' : undefined"
        :disabled="busy" @click="goIdentity">
        <img v-if="actingEmblem" class="floating-avatar emblem-avatar" :src="actingEmblem" alt="" @error="brokenEmblem = true">
        <span v-else class="floating-avatar" aria-hidden="true">{{ initials(actingAssociation) }}</span>
      </button>
      <button v-else type="button" class="floating-home floating-profile" :class="{ active: profileOpen }" aria-label="Moj profil" data-tooltip="Moj profil"
        :aria-current="profileOpen ? 'page' : undefined" :disabled="busy" @click="goProfile">
        <img v-if="ownPhoto" class="floating-avatar" :src="ownPhoto" alt="" @error="brokenOwnPhoto = true">
        <span v-else class="floating-avatar" aria-hidden="true">{{ ownInitials }}</span>
      </button>
    </nav>
    <p v-if="!loading && !error && !profileOpen && !authorOpen && !searchOpen && shownView !== 'home' && shownView !== 'own' && shownView !== 'site' && !administrative.length && !others.length && !angler" class="scope-label">Vaš nalog nema poslovnih ovlaštenja.</p>
  </section>
</template>
