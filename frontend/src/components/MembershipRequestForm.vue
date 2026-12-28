<script setup lang="ts">
import { ref, watch } from 'vue'
import type { AccessContext } from '../shared/api/access'
import { ApiError } from '../shared/api/admin'
import { amountLabel, shiftDate } from '../shared/api/membership'
import { calendarDate } from '../shared/api/people'
import { previewMembership, requestMembership } from '../shared/api/portal'
import type { MembershipQuote } from '../shared/api/portal'
import type { SiteMembershipPrice } from '../shared/api/site'
import { useRequestFocus } from '../shared/useRequestFocus'

const props = defineProps<{ angler: AccessContext; price: SiteMembershipPrice; day: string }>()
const emit = defineEmits<{ cancel: []; memberships: [] }>()
const current = Number(props.day.slice(0, 4))
const year = ref(props.price.validFrom.slice(0, 4) > props.day.slice(0, 4) ? current + 1 : current)
const note = ref('')
const quote = ref<MembershipQuote>()
const sent = ref(false)
const busy = ref(false)
const error = ref('')
const reauthenticate = ref(false)
const panel = useRequestFocus(sent, quote)
watch(year, () => { quote.value = undefined; error.value = '' })

async function submit() {
  if (busy.value) return
  const selection = { categoryId: props.price.categoryId, year: year.value }
  busy.value = true; error.value = ''; reauthenticate.value = false
  try {
    if (!quote.value) quote.value = await previewMembership(props.angler.id, selection)
    else {
      await requestMembership(props.angler.id, selection, quote.value, note.value)
      sent.value = true
    }
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409) quote.value = undefined
    error.value = cause instanceof Error ? cause.message : 'Zahtjev nije poslan.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { busy.value = false }
}
</script>

<template>
  <section ref="panel" tabindex="-1" class="editor angler-form" aria-label="Zahtjev za članstvo">
    <template v-if="sent">
      <h3>Zahtjev za članstvo je poslan</h3>
      <p role="status">Odgovor udruženja i stanje članarine za {{ year }}. godinu možete pratiti u pregledu članstava.</p>
      <div class="editor-actions">
        <button type="button" class="primary compact" @click="emit('memberships')">Moja članstva</button>
        <button type="button" class="secondary compact" @click="emit('cancel')">Zatvori</button>
      </div>
    </template>
    <form v-else @submit.prevent="submit">
      <fieldset :disabled="busy">
        <h3>Zahtjev za članstvo · {{ price.name }}</h3>
        <label>Godina članstva
          <select v-model="year" required>
            <option v-for="option in [current, current + 1]" :key="option" :value="option">{{ option }}.</option>
          </select>
        </label>
        <label>Napomena udruženju (neobavezno)<textarea v-model="note" rows="2" maxlength="1000"></textarea></label>
        <div v-if="quote" class="own-quote" role="status">
          <dl>
            <div><dt>Udruženje</dt><dd>{{ quote.organizationName }}</dd></div>
            <div><dt>Kategorija</dt><dd>{{ quote.category }}</dd></div>
            <div><dt>Period</dt><dd>{{ calendarDate(quote.startDate) }} – {{ calendarDate(shiftDate(quote.endDate, -1)) }}</dd></div>
            <div><dt>Članarina</dt><dd><strong>{{ amountLabel(quote.amount) }}</strong></dd></div>
          </dl>
          <p>Udruženje odlučuje o zahtjevu. Nakon odobrenja provjerite članarinu pod „Moja članstva”.</p>
        </div>
        <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
          <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
          <button v-else type="button" class="text-button" @click="emit('memberships')">Moja članstva</button>
        </div>
        <div class="editor-actions">
          <button class="primary compact">{{ busy ? 'Sačekajte…' : quote ? 'Pošalji zahtjev' : 'Provjeri iznos članarine' }}</button>
          <button type="button" class="secondary compact" @click="emit('cancel')">Odustani</button>
        </div>
      </fieldset>
    </form>
  </section>
</template>
