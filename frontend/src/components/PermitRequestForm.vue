<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRequestFocus } from '../shared/useRequestFocus'
import type { AccessContext } from '../shared/api/access'
import { ApiError } from '../shared/api/admin'
import { amountLabel } from '../shared/api/membership'
import { requestPeriod } from '../shared/api/permitRequests'
import { previewOwnRequest, sendOwnRequest } from '../shared/api/portal'
import type { OwnQuote } from '../shared/api/portal'
import type { SiteOffer } from '../shared/api/site'

// DOZ-04: the angler asks for a permit of the association's price list. The server computes the price and the period and
// checks the conditions; the request is sent only after the angler has seen them.
const props = defineProps<{ angler: AccessContext; offer: SiteOffer; day: string }>()
const emit = defineEmits<{ cancel: []; requests: []; memberships: []; fees: [] }>()
const start = props.offer.validFrom > props.day ? props.offer.validFrom : props.day
const nextYear = String(Number(props.day.slice(0, 4)) + 1)
const fields = reactive({ firstDay: start, lastDay: start, nextYear: start.slice(0, 4) === nextYear })
const quote = ref<OwnQuote>()
const sent = ref(false)
const panel = useRequestFocus(sent, quote)
const busy = ref(false)
const error = ref('')
const reauthenticate = ref(false)
const period = computed(() => ({ productId: props.offer.productId,
  firstDay: props.offer.duration === 'CALENDAR_YEAR' ? (fields.nextYear ? nextYear + '-01-01' : props.day) : fields.firstDay,
  lastDay: props.offer.duration === 'DATE_RANGE' ? fields.lastDay : null }))
// Another period makes the shown price stale.
watch(period, () => { quote.value = undefined; error.value = '' })

async function submit() {
  if (busy.value) return
  busy.value = true; error.value = ''; reauthenticate.value = false
  try {
    if (!quote.value) quote.value = await previewOwnRequest(props.angler.id, period.value)
    else { await sendOwnRequest(props.angler.id, period.value, quote.value.product.versionId); sent.value = true }
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 409) quote.value = undefined
    error.value = cause instanceof Error ? cause.message : 'Zahtjev nije poslan.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { busy.value = false }
}
</script>

<template>
  <section ref="panel" tabindex="-1" class="editor angler-form" aria-label="Zahtjev za dozvolu">
    <template v-if="sent">
      <h3>Zahtjev je poslan</h3>
      <p role="status">Udruženje pregleda zahtjev za dozvolu „{{ offer.name }}“. Kada ga odobri, pod „Moji zahtjevi“ vidite iznos, rok i
        uputstvo za uplatu.</p>
      <div class="editor-actions"><button type="button" class="primary compact" @click="emit('requests')">Prati zahtjev</button>
        <button type="button" class="secondary compact" @click="emit('cancel')">Zatvori</button></div>
    </template>
    <form v-else @submit.prevent="submit">
      <fieldset :disabled="busy">
        <h3>Zahtjev za dozvolu: {{ offer.name }}</h3>
        <fieldset v-if="offer.duration === 'CALENDAR_YEAR'" class="period-choice">
          <legend>Godina</legend>
          <label class="checkbox"><input v-model="fields.nextYear" type="radio" :value="false" name="own-permit-year"> Ova godina, od izdavanja do 31.12.{{ day.slice(0, 4) }}.</label>
          <label class="checkbox"><input v-model="fields.nextYear" type="radio" :value="true" name="own-permit-year"> Sljedeća godina, od 01.01.{{ nextYear }}.</label>
        </fieldset>
        <div v-else class="form-columns">
          <label>{{ offer.duration === 'DAY' ? 'Dan ribolova' : 'Prvi dan' }}<input v-model="fields.firstDay" type="date" required :min="start">
            <small>Dozvola za današnji dan važi od izdavanja.</small></label>
          <label v-if="offer.duration === 'DATE_RANGE'">Posljednji dan<input v-model="fields.lastDay" type="date" required :min="fields.firstDay">
            <small v-if="offer.maxDays">Najviše {{ offer.maxDays }} dana, zaključno s ovim danom.</small></label>
        </div>
        <div v-if="quote" class="own-quote" role="status">
          <dl>
            <div><dt>Udruženje</dt><dd>{{ quote.organizationName }}</dd></div>
            <div><dt>Period</dt><dd>{{ requestPeriod(quote) }}</dd></div>
            <div><dt>Područja</dt><dd>{{ quote.product.areas.map(area => area.name).join(', ') }}</dd></div>
            <div><dt>Cijena</dt><dd>{{ Number(quote.amount) === 0 ? 'Besplatna' : amountLabel(quote.amount) }}
              <small v-if="Number(quote.amount) === 0 && quote.exemptionBasis">{{ quote.exemptionBasis }}</small></dd></div>
          </dl>
          <p v-if="quote.terms"><strong>Uslovi:</strong> {{ quote.terms }}</p>
          <p v-if="quote.identityStatus !== 'VERIFIED'">Vaš identitet još nije potvrđen. Udruženje ga provjerava prije odobrenja i može
            zatražiti da pokažete lični dokument.</p>
          <p>Zahtjev nije dozvola: u ribolov možete tek kada je dozvola izdata.</p>
        </div>
        <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
          <div v-if="offer.membershipRequired && !reauthenticate" class="editor-actions">
            <button type="button" class="secondary compact" @click="emit('fees')">Članarina ovog udruženja</button>
            <button type="button" class="text-button" @click="emit('memberships')">Moja članstva</button>
          </div>
          <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a></div>
        <div class="editor-actions">
          <button class="primary compact">{{ busy ? 'Sačekajte…' : quote ? 'Pošalji zahtjev' : 'Prikaži cijenu i period' }}</button>
          <button type="button" class="secondary compact" @click="emit('cancel')">Odustani</button>
        </div>
      </fieldset>
    </form>
  </section>
</template>
