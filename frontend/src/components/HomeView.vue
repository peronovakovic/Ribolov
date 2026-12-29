<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import type { AccessContext } from '../shared/api/access'
import { loadOwnPermits, loadOwnRequests, portalTime as dateLabel } from '../shared/api/portal'
import type { OwnPermit, OwnRequest } from '../shared/api/portal'
import { amountLabel } from '../shared/api/membership'
import { composerOpen } from '../shared/api/posts'
import { ensureOwnProfile, ownPhotoUrl, ownProfile } from '../shared/api/profile'
import { loadSiteAssociations, siteEmblemUrl } from '../shared/api/site'
import type { SiteAssociation } from '../shared/api/site'
import { permitQrSvg } from '../shared/permitQr'
import PostFeed from './PostFeed.vue'
import CatchRanking from './CatchRanking.vue'
import FishingCalendar from './FishingCalendar.vue'
import FavoriteWaters from './FavoriteWaters.vue'

// The home page is laid out as on a social network: shortcuts on the left, the posts in the middle, and on the right what
// matters on the water today. A card without data is left out, so the page serves staff and guests as well as anglers.
const props = defineProps<{ active: boolean; userName?: string | null; angler?: AccessContext; moderation?: Record<string, string>; linkAssociations?: boolean; requesting: boolean }>()
const emit = defineEmits<{ 'open-association': [associationId: string]; permits: []; requests: [id?: string]; memberships: []; profile: []; search: []; 'open-water': [area?: string] }>()

const brokenPhoto = ref(false)
const photo = computed(() => ownProfile.value && !brokenPhoto.value ? ownPhotoUrl(ownProfile.value) : null)
const name = computed(() => ownProfile.value?.name ?? props.userName ?? '')
const firstName = computed(() => name.value.split(/\s+/).filter(Boolean)[0] ?? '')
function initials(value: string) { return value.split(/\s+/).filter(Boolean).slice(0, 2).map(word => word[0]).join('').toUpperCase() }

let request: AbortController | undefined
const permits = ref<OwnPermit[]>([])
const permitsFailed = ref(false)
const checkedAt = ref('')
const deadline = ref<OwnRequest>()
const deadlineRequest = new AbortController()
async function readDeadline() {
  if (!props.angler || !props.requesting) return
  try {
    const { requests } = await loadOwnRequests(props.angler.id, deadlineRequest.signal)
    deadline.value = requests.filter(item => item.status === 'APPROVED' && item.payment === 'UNSETTLED' && item.paymentDueAt)
      .sort((a, b) => Date.parse(a.paymentDueAt!) - Date.parse(b.paymentDueAt!))[0]
  } catch { /* This shortcut must never block access to the QR. */ }
}
const valid = computed(() => permits.value.filter(own => own.permit.state === 'VALID'))
// Several permits may cover the same area; its ban is shown once.
const bans = computed(() => [...new Map(valid.value.flatMap(own => own.bans).map(ban => [ban.area.id + ban.from, ban])).values()])
async function readPermits() {
  if (!props.angler) return
  request?.abort()
  const current = request = new AbortController()
  permitsFailed.value = false
  try {
    const data = await loadOwnPermits(props.angler.id, current.signal)
    permits.value = data.permits
    checkedAt.value = data.checkedAt
  }
  catch { if (!current.signal.aborted) permitsFailed.value = true }
}

const OTHERS_SHOWN = 4
const associations = ref<SiteAssociation[]>([])
const memberOf = computed(() => ownProfile.value?.memberOf ?? [])
const others = computed(() => associations.value.filter(item => !memberOf.value.some(own => own.id === item.id)).slice(0, OTHERS_SHOWN))
const brokenEmblems = ref(new Set<string>())
function emblem(id: string) {
  const association = associations.value.find(item => item.id === id)
  return association && !brokenEmblems.value.has(id) ? siteEmblemUrl(association) : null
}
async function readAssociations() {
  // The list only adds shortcuts; without it associations are still found by the search.
  try { associations.value = await loadSiteAssociations() } catch { associations.value = [] }
}

const shownQr = ref<OwnPermit>()
const dialog = ref<HTMLDialogElement>()
async function showQr(own: OwnPermit) {
  shownQr.value = own
  await nextTick()
  dialog.value?.showModal()
}
function closeQr() { dialog.value?.close(); shownQr.value = undefined }

onMounted(() => { void ensureOwnProfile(); void readPermits(); void readDeadline(); void readAssociations() })
onBeforeUnmount(() => { request?.abort(); deadlineRequest.abort() })
</script>

<template>
  <div class="home-layout">
    <aside class="home-left" aria-label="Prečice">
      <button type="button" class="home-row" @click="emit('profile')">
        <img v-if="photo" class="home-avatar" :src="photo" alt="" @error="brokenPhoto = true">
        <span v-else class="home-avatar" aria-hidden="true">{{ initials(name) }}</span>
        <strong>{{ name || 'Vaš nalog' }}</strong>
      </button>
      <button v-if="angler" type="button" class="home-row" @click="emit('permits')">
        <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><rect x="3" y="5" width="18" height="14" rx="2"/><path d="M7 10h5M7 14h3M16 10v5"/></svg>
        Moje dozvole</button>
      <button v-if="angler" type="button" class="home-row" @click="emit('requests')">
        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6 3h9l4 4v14H6zM9 11h7M9 15h5M14 3v5h5"/></svg>
        Moji zahtjevi</button>
      <button v-if="angler" type="button" class="home-row" @click="emit('memberships')">
        <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="9" cy="8" r="4"/><path d="M2 21v-2a7 6 0 0 1 14 0v2M16 10l2 2 4-5"/></svg>
        Moja članstva</button>
      <button type="button" class="home-row" @click="emit('profile')">
        <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><rect x="3" y="5" width="18" height="14" rx="2"/><circle cx="8.5" cy="10" r="1.5"/><path d="m4 18 5-5 3 3 4-5 5 6"/></svg>
        Moje objave</button>
      <button type="button" class="home-row" @click="emit('search')">
        <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><circle cx="9" cy="8" r="3.5"/><path d="M2.5 20c0-4 3-6 6.5-6s6.5 2 6.5 6M16 5a3.5 3.5 0 0 1 0 6.5M18 14.5c2.2.8 3.5 2.7 3.5 5.5"/></svg>
        Pronađi udruženje</button>
      <section v-if="memberOf.length" aria-labelledby="home-member-heading">
        <h3 id="home-member-heading">Moja udruženja</h3>
        <button v-for="item in memberOf" :key="item.id" type="button" class="home-row" @click="emit('open-association', item.id)">
          <img v-if="emblem(item.id)" class="home-avatar emblem-avatar" :src="emblem(item.id)!" alt="" @error="brokenEmblems = new Set([...brokenEmblems, item.id])">
          <span v-else class="home-avatar" aria-hidden="true">{{ initials(item.name) }}</span>
          <span>{{ item.name }}</span>
        </button>
      </section>
    </aside>

    <div class="home-feed">
      <!-- A post needs its association, text and a photo or a video, so everything here opens the composer. -->
      <section class="home-card home-composer" aria-label="Nova objava">
        <div class="home-composer-line">
          <img v-if="photo" class="home-avatar" :src="photo" alt="" @error="brokenPhoto = true">
          <span v-else class="home-avatar" aria-hidden="true">{{ initials(name) }}</span>
          <button type="button" class="home-prompt" @click="composerOpen = true">Šta ima novo na vodi{{ firstName ? ', ' + firstName : '' }}?</button>
        </div>
        <div class="home-composer-kinds">
          <button type="button" class="kind-photo" @click="composerOpen = true">
            <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><rect x="3" y="5" width="18" height="14" rx="2"/><circle cx="8.5" cy="10" r="1.5"/><path d="m4 18 5-5 3 3 4-5 5 6"/></svg>Fotografija</button>
          <button type="button" class="kind-video" @click="composerOpen = true">
            <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><rect x="3" y="6" width="12" height="12" rx="2"/><path d="m15 11 6-4v10l-6-4z"/></svg>Video</button>
          <button type="button" class="kind-association" @click="composerOpen = true">
            <svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path d="M12 21c4-5 7-8 7-11.5a7 7 0 0 0-14 0C5 13 8 16 12 21z"/><circle cx="12" cy="9.5" r="2.3"/></svg>Udruženje</button>
        </div>
      </section>
      <div class="home-tools"><FishingCalendar /><CatchRanking /></div>
      <FavoriteWaters v-if="active && angler" :key="angler.id" :context="angler.id" @open="emit('open-water', $event)" />
      <PostFeed :moderation="moderation" :link-associations="linkAssociations" @open-association="emit('open-association', $event)" />
    </div>

    <aside class="home-right" aria-label="Danas na vodi">
      <section v-for="own in valid" :key="own.permit.id" class="home-permit" :aria-label="'Važeća dozvola ' + own.permit.number">
        <div>
          <p class="home-permit-state">Važeća dozvola</p>
          <h3>{{ own.permit.product.name }}</h3>
          <p>{{ own.issuer }}</p>
        </div>
        <dl>
          <div><dt>Vode</dt><dd>{{ own.permit.product.areas.map(area => area.name).join(', ') }}</dd></div>
          <div><dt>Važi do</dt><dd>{{ dateLabel(own.permit.endsAt) }} (Sarajevo)</dd></div>
        </dl>
        <button type="button" class="home-qr-button" @click="showQr(own)">Prikaži QR</button>
      </section>
      <section v-if="permitsFailed" class="home-card">
        <p role="status">Dozvole trenutno nisu dostupne.</p>
        <button type="button" class="text-button" @click="readPermits">Pokušaj ponovo</button>
      </section>
      <section v-if="bans.length" class="home-ban" aria-labelledby="home-bans-heading">
        <h3 id="home-bans-heading">Zabrana ribolova</h3>
        <p v-for="ban in bans" :key="ban.area.id + ban.from"><strong>{{ ban.area.name }}</strong>
          <span>{{ Date.parse(ban.from) > Date.parse(checkedAt) ? 'Počinje' : 'Od' }} {{ dateLabel(ban.from) }} {{ ban.until ? 'do ' + dateLabel(ban.until) : 'do daljnjeg' }}</span>
          <span>{{ ban.reason }}</span></p>
      </section>
      <section v-if="deadline?.paymentDueAt" class="home-card home-deadline">
        <h3>Za uplatu · {{ amountLabel(deadline.amount) }}</h3>
        <p>{{ deadline.product.name }} · {{ deadline.organizationName }}</p>
        <p>Rok {{ dateLabel(deadline.paymentDueAt) }} (Sarajevo)</p>
        <button type="button" class="text-button" @click="emit('requests', deadline.id)">Pogledaj zahtjev i uplatu</button>
      </section>
      <button v-if="requesting" type="button" class="secondary compact home-apply" @click="emit('search')">Zatraži dozvolu</button>
      <section v-if="others.length" class="home-card home-others" aria-labelledby="home-others-heading">
        <h3 id="home-others-heading">{{ memberOf.length ? 'Druga udruženja' : 'Udruženja' }}</h3>
        <button v-for="item in others" :key="item.id" type="button" class="home-row" @click="emit('open-association', item.id)">
          <img v-if="emblem(item.id)" class="home-avatar emblem-avatar" :src="emblem(item.id)!" alt="" @error="brokenEmblems = new Set([...brokenEmblems, item.id])">
          <span v-else class="home-avatar" aria-hidden="true">{{ initials(item.name) }}</span>
          <span>{{ item.name }}</span>
        </button>
      </section>
    </aside>

    <dialog v-if="shownQr" ref="dialog" class="post-dialog home-qr" aria-labelledby="home-qr-heading" @cancel.prevent="closeQr" @click.self="closeQr">
      <div>
        <h3 id="home-qr-heading">{{ shownQr.permit.product.name }}</h3>
        <!-- The SVG is drawn from the permit number alone. -->
        <div class="home-qr-code" role="img" :aria-label="'QR kod dozvole ' + shownQr.permit.number" v-html="permitQrSvg(shownQr.permit.number)"></div>
        <p class="angler-number identifier">{{ shownQr.permit.number }}</p>
        <p>{{ shownQr.permit.holder }}</p>
        <button type="button" class="secondary" @click="closeQr">Zatvori</button>
      </div>
    </dialog>
  </div>
</template>

<style scoped>
.home-tools{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}
@media(max-width:520px){
  .home-tools :deep(.ranking-launch){font-size:14px;padding:7px 10px;gap:8px}
  .home-tools :deep(.ranking-launch svg:last-child){display:none}
  .home-tools :deep(.ranking-launch svg:first-child){flex:none}
}
</style>
