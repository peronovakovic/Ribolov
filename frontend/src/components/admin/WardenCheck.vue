<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { ApiError, dateLabel } from '../../shared/api/admin'
import { coverages, issuedPermitsRequest, permitStates, verdicts } from '../../shared/api/issuedPermits'
import type { PermitBan, PermitCheck } from '../../shared/api/issuedPermits'
import type { Inspection, InspectionSubject, NumberSource } from '../../shared/api/inspections'
import { calendarDate, identityStatuses } from '../../shared/api/people'
import { readScannedCode, readTypedNumber } from '../../shared/permitQr'
import { cameraAvailable, cameraProblem, scanQr } from '../../shared/qrScanner'
import type { QrScan } from '../../shared/qrScanner'
import InspectionForm from './InspectionForm.vue'
import InspectionList from './InspectionList.vue'

// PRO-01 and PRO-02 on the water: the warden chooses its area, scans the permit's QR or types its number and sees the
// verdict for that area now. The check is online and records nothing (PRO-03); the warden then saves the inspection (KON-01),
// also when no permit was shown.
const props = defineProps<{ context: AccessContext }>()
const emit = defineEmits<{ busy: [value: boolean] }>()
const areaKey = 'ribolov.warden-area.' + props.context.id
const areas = computed(() => props.context.areas)
const remembered = localStorage.getItem(areaKey)
const areaId = ref(areas.value.some(area => area.id === remembered) ? remembered! : areas.value.length === 1 ? areas.value[0]!.id : '')
const number = ref('')
const busy = ref(false)
const scanning = ref(false)
const error = ref('')
const reauthenticate = ref(false)
const missing = ref('')
const missingNumber = ref('')
const result = ref<PermitCheck>()
const view = ref<'check' | 'list'>('check')
const source = ref<NumberSource>('TYPED')
const withoutPermit = ref(false)
const checking = ref(false)
const saved = ref<Inspection>()
const video = ref<HTMLVideoElement>()
const camera = cameraAvailable()
let scan: QrScan | undefined
// Only "valid" is positive; every other verdict means that this person may not fish here now.
const positive = computed(() => result.value?.verdict === 'VALID')
const renamed = computed(() => !!result.value
  && result.value.permit.holder !== result.value.permit.person.firstName + ' ' + result.value.permit.person.lastName)

/** What the form records after the check; undefined when no permit of the system was shown. */
const subject = computed<InspectionSubject | undefined>(() => result.value
  ? { areaId: areaId.value, document: 'PERMIT', number: result.value.permit.number, numberSource: source.value, checkedAt: result.value.checkedAt, verdict: result.value.verdict }
  : missing.value ? { areaId: areaId.value, document: 'UNKNOWN_NUMBER', number: missingNumber.value, numberSource: source.value, checkedAt: null, verdict: null } : undefined)

watch(areaId, value => { if (value) localStorage.setItem(areaKey, value); clear() })

function clear() { error.value = ''; reauthenticate.value = false; missing.value = ''; result.value = undefined
  withoutPermit.value = false; saved.value = undefined }
async function startScan() {
  if (busy.value || scanning.value) return
  clear()
  if (!areaId.value) { error.value = 'Prvo izaberite područje na kojem provjeravate dozvole.'; return }
  scanning.value = true
  await nextTick()
  try {
    scan = await scanQr(video.value!, text => {
      scan = undefined
      scanning.value = false
      const reading = readScannedCode(text)
      if ('number' in reading) { number.value = reading.number; void check('QR') }
      else error.value = reading.problem
    })
  } catch (cause) {
    scan = undefined
    scanning.value = false
    error.value = cameraProblem(cause)
  }
}
function stopScan() { scan?.stop(); scan = undefined; scanning.value = false }
async function check(read: NumberSource = 'TYPED') {
  if (busy.value) return
  clear()
  source.value = read
  if (!areaId.value) { error.value = 'Prvo izaberite područje na kojem provjeravate dozvole.'; return }
  const reading = readTypedNumber(number.value)
  if (!('number' in reading)) { error.value = reading.problem; return }
  number.value = reading.number
  stopScan()
  checking.value = busy.value = true; emit('busy', true)
  try {
    result.value = await issuedPermitsRequest<PermitCheck>(props.context.id,
      '/check?number=' + encodeURIComponent(reading.number) + '&areaId=' + encodeURIComponent(areaId.value))
  } catch (cause) {
    // An unknown number, or a permit of another association, is a finding on the water, not a failure of the page.
    if (cause instanceof ApiError && cause.status === 404) { missing.value = cause.message; missingNumber.value = reading.number }
    else {
      error.value = cause instanceof Error ? cause.message : 'Provjera nije uspjela.'
      reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
    }
  } finally { checking.value = busy.value = false; emit('busy', false) }
}
function next() { number.value = ''; clear(); if (camera) void startScan() }
function noPermit() { stopScan(); number.value = ''; clear(); withoutPermit.value = true }
function open(value: 'check' | 'list') { stopScan(); view.value = value }
function banLine(item: PermitBan): string {
  return item.area.name + ' · od ' + dateLabel(item.from) + (item.until ? ' do ' + dateLabel(item.until) : ' do daljnjeg') + ' · ' + item.reason
}
onBeforeUnmount(stopScan)
</script>

<template>
  <section class="warden" aria-label="Provjera dozvole na terenu">
    <p class="scope-label">Ribočuvar · {{ context.organization?.name }}</p>
    <div v-if="!areas.length" class="admin-notice error" role="alert">
      <p>Trenutno nemate dodijeljeno područje, pa ne možete provjeravati dozvole. Obratite se administratoru udruženja, pa osvježite ovlaštenja.</p>
    </div>
    <template v-else>
      <nav class="admin-tabs" aria-label="Rad ribočuvara">
        <button type="button" :class="{ active: view === 'check' }" :aria-current="view === 'check' ? 'page' : undefined" :disabled="busy" @click="open('check')">Provjera</button>
        <button type="button" :class="{ active: view === 'list' }" :aria-current="view === 'list' ? 'page' : undefined" :disabled="busy" @click="open('list')">Moje kontrole</button>
      </nav>
      <InspectionList v-if="view === 'list'" :context="context" @busy="busy = $event; emit('busy', $event)" />
      <div v-show="view === 'check'" class="warden-view">
        <label>Područje kontrole
          <select v-model="areaId" :disabled="busy || scanning"><option value="" disabled>Izaberite područje</option>
            <option v-for="area in areas" :key="area.id" :value="area.id">{{ area.name }}</option></select>
        </label>

        <div v-if="scanning" class="scanner">
          <video ref="video" muted playsinline aria-label="Slika s kamere"></video>
          <p role="status">Usmjerite kameru na QR kod dozvole, na papiru ili na ekranu telefona.</p>
          <button type="button" class="secondary" @click="stopScan">Zatvori kameru</button>
        </div>
        <button v-else-if="camera" type="button" class="primary warden-scan" :disabled="busy || !areaId" @click="startScan">Skeniraj QR dozvole</button>

        <form class="warden-number" @submit.prevent="check()">
          <label>Broj dozvole<input v-model="number" maxlength="40" placeholder="2026-000123" autocomplete="off" inputmode="numeric" :disabled="busy"></label>
          <button class="secondary" :disabled="busy || !areaId">{{ checking ? 'Provjera…' : 'Provjeri broj' }}</button>
        </form>
        <small v-if="!camera">Ovaj preglednik ne daje stranici kameru, pa se broj s dozvole unosi ručno.</small>
        <button v-if="!withoutPermit && !result && !missing" type="button" class="text-button warden-none" :disabled="busy || !areaId" @click="noPermit">Kontrola bez dozvole ili sa starim dokumentom</button>

        <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
          <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a></div>

        <div v-if="missing" class="check-result negative warden-result" role="status" aria-live="polite">
          <p class="check-verdict"><strong>Nije pronađena</strong><span>{{ missing }} Provjerite broj; dozvola drugog udruženja ovdje se ne prikazuje.</span></p>
        </div>

        <div v-if="result" class="check-result warden-result" :class="positive ? 'positive' : 'negative'" role="status" aria-live="polite">
          <p class="check-verdict"><strong>{{ verdicts[result.verdict] }}</strong><span>{{ result.message }}</span></p>
          <ul class="history-list">
            <li><strong>{{ result.permit.holder }}</strong>
              <span>Rođen/a {{ calendarDate(result.permit.person.birthDate) }} · identitet: {{ identityStatuses[result.permit.person.identityStatus].toLowerCase() }}</span>
              <span v-if="renamed">U evidenciji sada: {{ result.permit.person.firstName }} {{ result.permit.person.lastName }}</span>
              <span>Uporedite ime i datum rođenja s ličnim dokumentom ribolovca.</span></li>
            <li><strong>Dozvola {{ result.permit.number }} · {{ permitStates[result.permit.state] }}</strong>
              <span>{{ result.permit.product.name }}</span>
              <span>Od {{ dateLabel(result.permit.startsAt) }} do {{ dateLabel(result.permit.endsAt) }}</span>
              <span v-if="result.permit.revokedAt">Opozvana {{ dateLabel(result.permit.revokedAt) }} · Razlog: {{ result.revocationReason }}</span></li>
            <li><strong>{{ result.area?.name }}</strong><span>{{ coverages[result.coverage] }}</span>
              <span>Dozvola pokriva: {{ result.permit.product.areas.map(area => area.name).join(', ') }}</span></li>
            <li v-if="result.bans.length"><strong>Zabrana ribolova</strong><span v-for="item in result.bans" :key="item.area.id + item.from">{{ banLine(item) }}</span></li>
            <li><strong>Provjereno na mreži</strong><span>Podaci servera od {{ dateLabel(result.checkedAt) }}</span></li>
          </ul>
        </div>

        <p v-if="saved" class="admin-notice" role="status">Kontrola je sačuvana {{ dateLabel(saved.recordedAt) }}. Pronaći ćete je među svojim kontrolama.</p>
        <InspectionForm v-else-if="subject || withoutPermit" :key="(subject?.checkedAt ?? '') + (subject?.number ?? '')" :context="context" :area-id="areaId"
          :subject="subject" @busy="busy = $event; emit('busy', $event)" @saved="saved = $event" />
        <button v-if="result || missing || withoutPermit" type="button" class="secondary" :disabled="busy" @click="next">Nova provjera</button>
      </div>
    </template>
  </section>
</template>
