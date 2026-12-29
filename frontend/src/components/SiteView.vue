<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { portalTime as dateLabel } from '../shared/api/portal'
import { amountLabel } from '../shared/api/membership'
import { calendarDate } from '../shared/api/people'
import { durations } from '../shared/api/permits'
import { loadSite, loadSiteAssociations, siteEmblemUrl } from '../shared/api/site'
import type { Site, SiteAction, SiteAssociation, SiteBan, SiteOffer, SiteMembershipPrice } from '../shared/api/site'
import type { AccessContext } from '../shared/api/access'
import PermitRequestForm from './PermitRequestForm.vue'
import MembershipRequestForm from './MembershipRequestForm.vue'
import PostFeed from './PostFeed.vue'

// The web site of an association, as every signed-in user sees it. The association changes its data in the
// administration. A user who acts privately (`requesting`) asks for a permit here, once they have an angler profile.
// The administrator of an association removes posts from its site in their role: `moderation` maps an association to
// the role context in which its administrator acts.
const props = defineProps<{ preferredId?: string | null; moderation?: Record<string, string>; requesting?: boolean; angler?: AccessContext; resume?: SiteAction }>()
const emit = defineEmits<{ 'open-profile': [action: SiteAction]; resumed: []; requests: []; memberships: [] }>()
const requested = ref<SiteOffer>()
const joining = ref<SiteMembershipPrice>()
const offers = ref<HTMLElement>()
const fees = ref<HTMLElement>()
// Every click starts a new request, also for the permit that was asked for a moment ago.
const attempt = ref(0)
const associations = ref<SiteAssociation[]>([])
const selectedId = ref('')
const site = ref<Site>()
const loading = ref(true)
const error = ref('')
const brokenEmblem = ref(false)
let request: AbortController | undefined

const emblem = computed(() => site.value && !brokenEmblem.value ? siteEmblemUrl(site.value) : null)
const initials = computed(() => {
  const name = site.value?.name ?? ''
  const words = name.split(/\s+/).filter(word => /^\p{Lu}/u.test(word))
  return (words.length ? words : [name]).slice(0, 2).map(word => word[0] ?? '').join('').toUpperCase()
})

async function loadList() {
  loading.value = true; error.value = ''
  try {
    associations.value = await loadSiteAssociations()
    // The chosen association might be outside the first page of the picker.
    selectedId.value = props.preferredId ?? (associations.value.length === 1 ? associations.value[0].id : '')
    if (!selectedId.value) loading.value = false
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Udruženja nisu dostupna.'
    loading.value = false
  }
}
async function open(id: string) {
  request?.abort()
  site.value = undefined; brokenEmblem.value = false; requested.value = undefined; joining.value = undefined
  if (!id) return
  const current = request = new AbortController()
  loading.value = true; error.value = ''
  try {
    const page = await loadSite(id, current.signal)
    if (current.signal.aborted) return
    site.value = page
    if (!associations.value.some(item => item.id === id))
      associations.value.unshift({ id: page.id, name: page.name, emblemUpdatedAt: page.emblemUpdatedAt })
    const action = props.resume
    if (action?.associationId === id && props.requesting && props.angler) {
      if (action.kind === 'permit') requested.value = page.permits.find(item => item.productId === action.id)
      else joining.value = page.membership.find(item => item.categoryId === action.id)
      if (!requested.value && !joining.value) error.value = 'Odabrana ponuda više nije dostupna. Izaberite drugu iz cjenovnika.'
      emit('resumed')
    }
  }
  catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') return
    error.value = cause instanceof Error ? cause.message : 'Stranica udruženja nije dostupna.'
  } finally { if (!current.signal.aborted) loading.value = false }
}
watch(selectedId, open)
// Another association asked for, such as from a post on the home page, opens its site.
watch(() => props.preferredId, id => { if (id) selectedId.value = id })
onMounted(loadList)
onBeforeUnmount(() => request?.abort())

function showSection(heading?: HTMLElement) {
  heading?.focus({ preventScroll: true })
  heading?.scrollIntoView({ block: 'start' })
}
function requestPermit(offer: SiteOffer) {
  if (props.angler) { joining.value = undefined; requested.value = offer; attempt.value++ }
  else if (site.value) emit('open-profile', { associationId: site.value.id, kind: 'permit', id: offer.productId })
}
function join(price: SiteMembershipPrice) {
  if (props.angler) { requested.value = undefined; joining.value = price; attempt.value++ }
  else if (site.value) emit('open-profile', { associationId: site.value.id, kind: 'membership', id: price.categoryId })
}
function banLine(ban: SiteBan) {
  return 'Od ' + dateLabel(ban.from) + (ban.until ? ' do ' + dateLabel(ban.until) : ', do daljnjeg') + ' · ' + ban.reason
}
function durationLabel(offer: SiteOffer) {
  return durations[offer.duration] + (offer.duration === 'DATE_RANGE' && offer.maxDays ? ', najviše ' + offer.maxDays + ' dana' : '')
}
function offerPeriod(offer: SiteOffer, day: string) {
  if (offer.validFrom > day) return 'U ponudi od ' + calendarDate(offer.validFrom)
  if (offer.validUntil) return 'U ponudi do ' + calendarDate(previousDay(offer.validUntil))
  return ''
}
// The last day of an offer is the day before the first day it is no longer offered.
function previousDay(value: string) {
  const day = new Date(value + 'T12:00:00Z'); day.setUTCDate(day.getUTCDate() - 1)
  return day.toISOString().slice(0, 10)
}
</script>

<template>
  <section class="site" aria-label="Web site udruženja">
    <label v-if="associations.length > 1" class="site-picker">Udruženje
      <select v-model="selectedId" aria-label="Udruženje" :disabled="loading && !site">
        <option value="" disabled>Izaberite udruženje</option>
        <option v-for="item in associations" :key="item.id" :value="item.id">{{ item.name }}</option>
      </select>
    </label>
    <p v-if="loading && !site" role="status">Učitavanje stranice udruženja…</p>
    <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
      <button class="secondary" @click="selectedId ? open(selectedId) : loadList()">Pokušaj ponovo</button></div>
    <p v-else-if="!loading && !associations.length" class="admin-notice">Još nema udruženja čija se stranica prikazuje.</p>
    <p v-else-if="!loading && !selectedId" class="admin-notice">Izaberite udruženje da vidite njegova područja, cjenovnik dozvola i članarinu.</p>

    <article v-if="site" class="site-page">
      <header class="site-header">
        <img v-if="emblem" class="emblem" :src="emblem" alt="" @error="brokenEmblem = true">
        <span v-else class="emblem" aria-hidden="true">{{ initials }}</span>
        <div>
          <h3>{{ site.name }}</h3>
          <p v-if="site.contactEmail || site.contactPhone" class="site-contact">
            <a v-if="site.contactEmail" :href="'mailto:' + site.contactEmail">{{ site.contactEmail }}</a>
            <a v-if="site.contactPhone" :href="'tel:' + site.contactPhone.replace(/\s+/g, '')">{{ site.contactPhone }}</a>
          </p>
        </div>
      </header>

      <div v-if="requesting && (site.permits.length || site.membership.length)" class="site-shortcuts">
        <button v-if="site.permits.length" type="button" class="secondary compact" @click="showSection(offers)">Cjenovnik dozvola</button>
        <button v-if="site.membership.length" type="button" class="secondary compact" @click="showSection(fees)">Članstvo i članarina</button>
      </div>
      <PostFeed :association-id="site.id" :association-name="site.name" :moderation="moderation" />

      <section aria-labelledby="site-areas">
        <h4 id="site-areas">Područja</h4>
        <p v-if="!site.areas.length" class="scope-label">Udruženje trenutno ne upravlja nijednim područjem.</p>
        <ul v-else class="site-areas">
          <li v-for="area in site.areas" :key="area.id" :class="{ banned: area.bans.length }">
            <strong>{{ area.name }}</strong>
            <span v-if="area.managedFrom">Udruženje upravlja područjem od {{ dateLabel(area.managedFrom) }}</span>
            <span v-if="!area.bans.length" class="site-open">Nema zabrane ribolova</span>
            <span v-for="ban in area.bans" :key="ban.from + ban.reason" class="site-ban">Zabrana ribolova: {{ banLine(ban) }}</span>
          </li>
        </ul>
      </section>

      <section aria-labelledby="site-permits">
        <h4 id="site-permits" ref="offers" tabindex="-1">Cjenovnik dozvola</h4>
        <p v-if="!site.permits.length" class="scope-label">Udruženje trenutno nema dozvola u ponudi.</p>
        <div v-else class="table-scroll"><table class="site-offers">
          <caption class="sr-only">Cjenovnik dozvola udruženja {{ site.name }}</caption>
          <thead><tr><th>Dozvola</th><th>Trajanje</th><th>Područja</th><th>Cijena</th><th v-if="requesting"><span class="sr-only">Zahtjev</span></th></tr></thead>
          <tbody><tr v-for="offer in site.permits" :key="offer.productId">
            <td><strong>{{ offer.name }}</strong>
              <small v-if="offer.membershipRequired">Samo za članove udruženja</small>
              <small v-if="offerPeriod(offer, site.day)">{{ offerPeriod(offer, site.day) }}</small>
              <small v-if="offer.terms">{{ offer.terms }}</small></td>
            <td>{{ durationLabel(offer) }}</td>
            <td>{{ offer.areas.map(area => area.name).join(', ') || '—' }}</td>
            <td>{{ Number(offer.price) === 0 ? 'Besplatna' : amountLabel(offer.price) }}
              <small v-if="Number(offer.price) === 0 && offer.exemptionBasis">{{ offer.exemptionBasis }}</small></td>
            <td v-if="requesting"><button type="button" class="secondary compact" :aria-label="'Zatraži dozvolu: ' + offer.name" @click="requestPermit(offer)">Zatraži dozvolu</button></td>
          </tr></tbody>
        </table></div>
        <p v-if="requesting && !angler && site.permits.length" class="scope-label">Za zahtjev je potreban profil ribolovca; otvarate ga pri prvom zahtjevu.</p>
        <PermitRequestForm v-if="requesting && requested && angler" :key="attempt" :angler="angler" :offer="requested" :day="site.day"
          @cancel="requested = undefined" @requests="emit('requests')" @fees="showSection(fees)" @memberships="emit('memberships')" />
      </section>

      <section aria-labelledby="site-membership">
        <h4 id="site-membership" ref="fees" tabindex="-1">Godišnja članarina</h4>
        <p v-if="!site.membership.length" class="scope-label">Udruženje nije objavilo članarinu.</p>
        <div v-else class="table-scroll"><table class="site-fees">
          <caption class="sr-only">Godišnja članarina udruženja {{ site.name }}</caption>
          <thead><tr><th>Kategorija</th><th>Iznos</th><th>Važi od</th><th v-if="requesting"><span class="sr-only">Zahtjev</span></th></tr></thead>
          <tbody><tr v-for="price in site.membership" :key="price.categoryId">
            <td><strong>{{ price.name }}</strong></td><td>{{ amountLabel(price.amount) }}</td><td>{{ calendarDate(price.validFrom) }}</td>
            <td v-if="requesting && Number(price.validFrom.slice(0, 4)) > Number(site.day.slice(0, 4)) + 1"><small>Prijave još nisu otvorene.</small></td>
            <td v-else-if="requesting"><button type="button" class="secondary compact" :aria-label="'Zatraži članstvo u kategoriji ' + price.name"
              @click="join(price)">Zatraži članstvo</button></td>
          </tr></tbody>
        </table></div>
        <small v-if="site.membership.length">Članarina važi za kalendarsku godinu, od 01.01. do 31.12. Iznos za odabranu godinu vidjet ćete prije slanja.</small>
        <MembershipRequestForm v-if="requesting && joining && angler" :key="attempt" :angler="angler" :price="joining" :day="site.day"
          @cancel="joining = undefined" @memberships="emit('memberships')" />
      </section>
    </article>
  </section>
</template>
