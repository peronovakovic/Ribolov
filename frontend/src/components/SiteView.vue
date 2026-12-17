<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { dateLabel } from '../shared/api/admin'
import { amountLabel } from '../shared/api/membership'
import { calendarDate } from '../shared/api/people'
import { durations } from '../shared/api/permits'
import { loadSite, loadSiteAssociations, siteEmblemUrl } from '../shared/api/site'
import type { Site, SiteAssociation, SiteBan, SiteOffer } from '../shared/api/site'
import PostFeed from './PostFeed.vue'
import { publishedPost } from '../shared/api/posts'

// The web site of an association, as every signed-in user sees it. Nothing is changed here: the association changes its
// data in the administration.
// The administrator of an association removes posts from its site in their role: `moderation` maps an association to
// the role context in which its administrator acts.
const props = defineProps<{ preferredId?: string | null; moderation?: Record<string, string> }>()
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
    const preferred = associations.value.find(item => item.id === (publishedPost.value?.associationId ?? props.preferredId))
    selectedId.value = preferred?.id ?? (associations.value.length === 1 ? associations.value[0].id : '')
    if (!selectedId.value) loading.value = false
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Udruženja nisu dostupna.'
    loading.value = false
  }
}
async function open(id: string) {
  request?.abort()
  site.value = undefined; brokenEmblem.value = false
  if (!id) return
  request = new AbortController()
  loading.value = true; error.value = ''
  try { site.value = await loadSite(id, request.signal) }
  catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') return
    error.value = cause instanceof Error ? cause.message : 'Stranica udruženja nije dostupna.'
  } finally { loading.value = false }
}
watch(selectedId, open)
// A post just published opens the site of its association.
watch(publishedPost, post => { if (post && associations.value.some(item => item.id === post.associationId)) selectedId.value = post.associationId })
onMounted(loadList)
onBeforeUnmount(() => request?.abort())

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

      <PostFeed :association-id="site.id" :association-name="site.name" :moderator-context="moderation?.[site.id] ?? null" />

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
        <h4 id="site-permits">Cjenovnik dozvola</h4>
        <p v-if="!site.permits.length" class="scope-label">Udruženje trenutno nema dozvola u ponudi.</p>
        <div v-else class="table-scroll"><table>
          <caption class="sr-only">Cjenovnik dozvola udruženja {{ site.name }}</caption>
          <thead><tr><th>Dozvola</th><th>Trajanje</th><th>Područja</th><th>Cijena</th></tr></thead>
          <tbody><tr v-for="offer in site.permits" :key="offer.productId">
            <td><strong>{{ offer.name }}</strong>
              <small v-if="offer.membershipRequired">Samo za članove udruženja</small>
              <small v-if="offerPeriod(offer, site.day)">{{ offerPeriod(offer, site.day) }}</small>
              <small v-if="offer.terms">{{ offer.terms }}</small></td>
            <td>{{ durationLabel(offer) }}</td>
            <td>{{ offer.areas.map(area => area.name).join(', ') || '—' }}</td>
            <td>{{ Number(offer.price) === 0 ? 'Besplatna' : amountLabel(offer.price) }}
              <small v-if="Number(offer.price) === 0 && offer.exemptionBasis">{{ offer.exemptionBasis }}</small></td>
          </tr></tbody>
        </table></div>
      </section>

      <section aria-labelledby="site-membership">
        <h4 id="site-membership">Godišnja članarina</h4>
        <p v-if="!site.membership.length" class="scope-label">Udruženje nije objavilo članarinu.</p>
        <div v-else class="table-scroll"><table>
          <caption class="sr-only">Godišnja članarina udruženja {{ site.name }}</caption>
          <thead><tr><th>Kategorija</th><th>Iznos</th><th>Važi od</th></tr></thead>
          <tbody><tr v-for="price in site.membership" :key="price.categoryId">
            <td><strong>{{ price.name }}</strong></td><td>{{ amountLabel(price.amount) }}</td><td>{{ calendarDate(price.validFrom) }}</td>
          </tr></tbody>
        </table></div>
        <small>Članarina važi za kalendarsku godinu, od 01.01. do 31.12.</small>
      </section>
    </article>
  </section>
</template>
