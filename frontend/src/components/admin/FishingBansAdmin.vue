<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { roleNames } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import { banRequest, banStates, endLabel, periodLabel, startLabel } from '../../shared/api/bans'
import type { BanArea, FishingBan } from '../../shared/api/bans'
import { calendarDate } from '../../shared/api/people'
import { businessDay, jurisdictionNote } from '../../shared/api/permits'

const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
type Form = '' | 'create' | 'confirm' | 'lift'
const isAdministrator = computed(() => props.context.role === 'ASSOCIATION_ADMIN')
const bans = ref<FishingBan[]>([])
const loading = ref(true)
const busy = ref(false)
const error = ref('')
const success = ref('')
const reauthenticate = ref(false)
const form = ref<Form>('')
const target = ref<FishingBan>()
const areas = ref<BanArea[]>([])
const areasLoading = ref(false)
const fields = reactive({ areaId: '', startNow: true, firstDay: '', untilFurtherNotice: true, lastDay: '', reason: '', liftReason: '' })
const today = businessDay(new Date())
const chosenArea = computed(() => areas.value.find(item => item.id === fields.areaId))
// The period as it will read once published; a ban starting today starts at publication.
const plannedPeriod = computed(() => {
  const first = fields.startNow || !fields.firstDay || fields.firstDay === today ? 'objave' : calendarDate(fields.firstDay)
  return 'od ' + first + ' ' + (fields.untilFurtherNotice || !fields.lastDay ? 'do daljnjeg' : 'zaključno s ' + calendarDate(fields.lastDay))
})
const liftable = (ban: FishingBan) => ban.state === 'ACTIVE' || ban.state === 'SCHEDULED'
/** Dates end with a dot, which then also ends the sentence. */
const sentence = (text: string) => text.endsWith('.') ? text : text + '.'
let controller: AbortController | undefined

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Radnja nije uspjela.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
function reset() { error.value = ''; success.value = ''; reauthenticate.value = false }
async function load() {
  controller?.abort()
  controller = new AbortController()
  const current = controller
  loading.value = true; error.value = ''; reauthenticate.value = false
  try {
    const data = await banRequest<FishingBan[]>(props.context.id, '', 'GET', undefined, current.signal)
    if (!current.signal.aborted) bans.value = data
  } catch (cause) { if (!current.signal.aborted) failure(cause) }
  finally { if (!current.signal.aborted) loading.value = false }
}
async function refresh() { form.value = ''; await load() }
async function createForm() {
  reset(); target.value = undefined
  Object.assign(fields, { areaId: '', startNow: true, firstDay: today, untilFurtherNotice: true, lastDay: '', reason: '' })
  form.value = 'create'
  areasLoading.value = true
  try {
    areas.value = await banRequest<BanArea[]>(props.context.id, '/areas')
    if (areas.value.length === 1) fields.areaId = areas.value[0].id
  } catch (cause) { failure(cause) }
  finally { areasLoading.value = false }
}
/** Publishing is a critical action, so the form first shows what will be published and its consequence. */
function review() { error.value = ''; form.value = 'confirm' }
function liftForm(ban: FishingBan) { reset(); target.value = ban; fields.liftReason = ''; form.value = 'lift' }
function cancel() { error.value = ''; reauthenticate.value = false; form.value = form.value === 'confirm' ? 'create' : '' }
async function publish() {
  if (busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false
  try {
    const published = await banRequest<FishingBan>(props.context.id, '', 'POST', { areaId: fields.areaId,
      firstDay: fields.startNow ? null : fields.firstDay, lastDay: fields.untilFurtherNotice ? null : fields.lastDay, reason: fields.reason })
    success.value = published.state === 'SCHEDULED' ? sentence('Zabrana je objavljena i važi od ' + startLabel(published.startsAt))
      : 'Zabrana je objavljena i odmah važi.'
    form.value = ''
    await load()
  } catch (cause) { failure(cause); form.value = 'create' }
  finally { busy.value = false; emit('busy', false) }
}
async function lift() {
  const ban = target.value
  if (!ban || busy.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false
  try {
    const result = await banRequest<FishingBan>(props.context.id, '/' + ban.id + '/lifting', 'POST', { version: ban.version, reason: fields.liftReason })
    success.value = result.state === 'WITHDRAWN' ? 'Zakazana zabrana je povučena i neće važiti.' : 'Zabrana je ukinuta i više ne važi.'
    form.value = ''
    await load()
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
onMounted(() => { void load() })
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <section aria-label="Zabrane ribolova">
    <p class="scope-label">{{ roleNames[context.role] }} · {{ context.organization?.name }}</p>
    <div v-if="error" class="admin-notice error" role="alert">
      <p>{{ error }}</p>
      <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="busy" @click="refresh">Osvježi zabrane</button>
    </div>
    <p v-if="success" class="admin-notice" role="status">{{ success }}</p>
    <div class="admin-toolbar">
      <p>{{ isAdministrator ? 'Potpuna zabrana važi za cijelo područje i blokira nove zahtjeve za dozvole u svom periodu. Objavljena zabrana se ne mijenja; može se samo ukinuti.'
        : 'Prikazane su zabrane ribolova udruženja. Objavljuje ih i ukida administrator udruženja.' }}</p>
      <button v-if="isAdministrator" class="primary compact" :disabled="busy" @click="createForm">Nova zabrana</button>
    </div>

    <section v-if="form" class="editor" aria-label="Zabrana ribolova">
      <form v-if="form === 'create'" @submit.prevent="review">
        <fieldset :disabled="busy">
          <h3>Nova zabrana ribolova</h3>
          <p>Zabrana se odnosi na područje kojim udruženje upravlja na prvi dan zabrane, i važi dok njime upravlja.</p>
          <label>Područje
            <select v-model="fields.areaId" required :disabled="areasLoading">
              <option value="" disabled>{{ areasLoading ? 'Učitavanje područja…' : 'Izaberite područje' }}</option>
              <option v-for="area in areas" :key="area.id" :value="area.id">{{ area.name }}</option>
            </select>
            <small v-if="chosenArea">{{ jurisdictionNote(chosenArea, today) }}</small>
            <small v-else-if="!areasLoading && !areas.length">Udruženje nema područja u nadležnosti. Nadležnost dodjeljuje sistemski administrator.</small>
          </label>
          <div class="form-columns">
            <fieldset class="period-choice">
              <legend>Početak</legend>
              <label class="checkbox"><input v-model="fields.startNow" type="radio" :value="true" name="ban-start"> Odmah po objavi</label>
              <label class="checkbox"><input v-model="fields.startNow" type="radio" :value="false" name="ban-start"> Od izabranog dana</label>
              <label v-if="!fields.startNow">Prvi dan zabrane<input v-model="fields.firstDay" type="date" required :min="today">
                <small>Zabrana počinje u ponoć tog dana.</small></label>
            </fieldset>
            <fieldset class="period-choice">
              <legend>Kraj</legend>
              <label class="checkbox"><input v-model="fields.untilFurtherNotice" type="radio" :value="true" name="ban-end"> Do daljnjeg</label>
              <label class="checkbox"><input v-model="fields.untilFurtherNotice" type="radio" :value="false" name="ban-end"> Zaključno s izabranim danom</label>
              <label v-if="!fields.untilFurtherNotice">Posljednji dan zabrane<input v-model="fields.lastDay" type="date" required
                :min="fields.startNow ? today : fields.firstDay"></label>
            </fieldset>
          </div>
          <label>Razlog zabrane<textarea v-model="fields.reason" required maxlength="1000" rows="3"></textarea>
            <small>Na primjer mrijest, zagađenje ili niski vodostaj, uz oznaku odluke ako postoji.</small></label>
          <div class="editor-actions"><button class="primary compact" :disabled="!fields.areaId">Pregledaj objavu</button>
            <button type="button" class="secondary compact" @click="cancel">Odustani</button></div>
        </fieldset>
      </form>
      <form v-else-if="form === 'confirm'" @submit.prevent="publish">
        <fieldset :disabled="busy">
          <h3>Objava zabrane · {{ chosenArea?.name }}</h3>
          <p>Ribolov je zabranjen na cijelom području {{ chosenArea?.name }} {{ sentence(plannedPeriod) }} Razlog: {{ fields.reason.trim() }}</p>
          <p>Zabrana blokira nove zahtjeve za dozvole koje obuhvataju ovo područje u tom periodu. Već izdate dozvole ostaju, ali provjera na terenu
            prikazuje da ribolov nije dozvoljen. Objavljena zabrana se ne mijenja; može se samo ukinuti.</p>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Objavljivanje…' : 'Potvrdi objavu' }}</button>
            <button type="button" class="secondary compact" @click="cancel">Nazad</button></div>
        </fieldset>
      </form>
      <form v-else-if="form === 'lift' && target" @submit.prevent="lift">
        <fieldset :disabled="busy">
          <h3>{{ target.state === 'SCHEDULED' ? 'Povlačenje zakazane zabrane' : 'Ukidanje zabrane' }} · {{ target.area.name }}</h3>
          <p>Zabrana {{ sentence(periodLabel(target)) }} Razlog: {{ target.reason }}</p>
          <p>{{ target.state === 'SCHEDULED' ? 'Povučena zabrana neće važiti.' : 'Zabrana prestaje odmah, a ribolov na području ponovo je dozvoljen.' }}
            Ovo se ne može poništiti; za novu zabranu objavljuje se nova.</p>
          <label>Razlog {{ target.state === 'SCHEDULED' ? 'povlačenja' : 'ukidanja' }}<textarea v-model="fields.liftReason" required maxlength="1000" rows="2"></textarea></label>
          <div class="editor-actions"><button class="primary compact">{{ busy ? 'Čuvanje…' : target.state === 'SCHEDULED' ? 'Potvrdi povlačenje' : 'Potvrdi ukidanje' }}</button>
            <button type="button" class="secondary compact" @click="cancel">Odustani</button></div>
        </fieldset>
      </form>
    </section>

    <p v-if="loading" role="status">Učitavanje zabrana…</p>
    <div v-else class="table-scroll">
      <table><caption class="sr-only">Zabrane ribolova izabranog udruženja</caption><thead><tr><th>Područje</th><th>Period</th><th>Stanje</th><th>Razlog</th><th>Radnje</th></tr></thead><tbody>
        <tr v-for="ban in bans" :key="ban.id" :class="{ 'ban-active': ban.state === 'ACTIVE' }">
          <td><strong>{{ ban.area.name }}</strong></td>
          <td>{{ periodLabel(ban) }}
            <small v-if="ban.endsWithJurisdiction && ban.effectiveUntil">Djeluje {{ endLabel(ban.effectiveUntil) }}, dok udruženje upravlja područjem.</small></td>
          <td>{{ banStates[ban.state] }}
            <small v-if="ban.liftedAt">{{ ban.state === 'WITHDRAWN' ? 'Povukao/la' : 'Ukinuo/la' }} {{ ban.liftedBy }}, {{ dateLabel(ban.liftedAt) }}: {{ ban.liftReason }}</small></td>
          <td>{{ ban.reason }}<small>Objavio/la {{ ban.createdBy }}, {{ dateLabel(ban.createdAt) }}</small></td>
          <td class="row-actions"><button v-if="isAdministrator && liftable(ban)" class="text-button" :disabled="busy" @click="liftForm(ban)">
            {{ ban.state === 'SCHEDULED' ? 'Povuci' : 'Ukini' }}</button></td></tr>
        <tr v-if="!bans.length"><td colspan="5">Udruženje nema objavljenih zabrana ribolova.</td></tr>
      </tbody></table>
    </div>
  </section>
</template>
