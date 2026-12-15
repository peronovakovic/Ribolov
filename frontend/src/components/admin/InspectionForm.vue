<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { AccessContext } from '../../shared/api/access'
import { ApiError } from '../../shared/api/admin'
import { newOperationKey } from '../../shared/api/billing'
import { documents, findings, inspectionsRequest, irregularities } from '../../shared/api/inspections'
import type { Finding, Inspection, InspectionDocument, InspectionSubject, Irregularity, SaveInspection } from '../../shared/api/inspections'

// KON-01 to KON-03: the warden confirms what it found. Without a subject the person showed no permit of the system.
const props = defineProps<{ context: AccessContext; areaId: string; subject?: InspectionSubject }>()
const emit = defineEmits<{ busy: [value: boolean]; saved: [inspection: Inspection] }>()
// One identifier for every attempt to save this form, so a repeated one never makes a second inspection (SIN-02).
const id = newOperationKey()
const shown = ref<InspectionDocument>(props.subject?.document ?? 'NOT_PRESENTED')
const valid = computed(() => props.subject?.verdict === 'VALID')
// UI-03: a valid permit without an irregularity is saved with one click.
const finding = ref<Finding | ''>(valid.value ? 'NO_IRREGULARITY' : '')
const irregularity = ref<Irregularity | ''>('')
const note = ref('')
const busy = ref(false)
const error = ref('')
const reauthenticate = ref(false)
const explained = computed(() => valid.value && finding.value === 'NO_IRREGULARITY')
const noteLabel = computed(() => finding.value === 'IRREGULARITY' ? 'Opis nepravilnosti'
  : finding.value === 'INCONCLUSIVE' ? 'Zašto nalaz nije moguće potvrditi' : explained.value ? 'Napomena (nije obavezna)' : 'Objašnjenje')

watch(finding, value => { if (value !== 'IRREGULARITY') irregularity.value = '' })

async function save() {
  if (busy.value || !finding.value) return
  busy.value = true; emit('busy', true); error.value = ''; reauthenticate.value = false
  const subject = props.subject ?? { areaId: props.areaId, document: shown.value, number: null, numberSource: null, checkedAt: null, verdict: null }
  const request: SaveInspection = { id, ...subject, finding: finding.value, irregularity: irregularity.value || null, note: note.value.trim() || null }
  try { emit('saved', await inspectionsRequest<Inspection>(props.context.id, '', 'POST', request)) }
  catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Kontrola nije sačuvana.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { busy.value = false; emit('busy', false) }
}
</script>

<template>
  <section class="editor inspection-form" aria-label="Zapis kontrole">
    <form @submit.prevent="save">
      <fieldset :disabled="busy">
        <h3>Zapis kontrole</h3>
        <fieldset v-if="!subject" class="period-choice">
          <legend>Šta je predočeno</legend>
          <label v-for="item in (['NOT_PRESENTED', 'OLD_DOCUMENT'] as const)" :key="item" class="checkbox">
            <input v-model="shown" type="radio" name="inspection-document" :value="item"> {{ documents[item] }}</label>
        </fieldset>
        <fieldset class="period-choice">
          <legend>Nalaz</legend>
          <label v-for="(name, item) in findings" :key="item" class="checkbox">
            <input v-model="finding" type="radio" name="inspection-finding" required :value="item"> {{ name }}</label>
        </fieldset>
        <label v-if="finding === 'IRREGULARITY'">Vrsta nepravilnosti
          <select v-model="irregularity" required><option value="" disabled>Izaberite vrstu</option>
            <option v-for="(name, item) in irregularities" :key="item" :value="item">{{ name }}</option></select>
          <small>Ovo je vaš nalaz na terenu, a ne utvrđen prekršaj.</small>
        </label>
        <label v-if="finding">{{ noteLabel }}<textarea v-model="note" rows="3" maxlength="1000" :required="!explained"></textarea>
          <small v-if="subject?.document !== 'PERMIT'">Ne upisujte ime, broj ličnog dokumenta ni druge lične podatke osobe.</small>
        </label>
        <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
          <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a></div>
        <button class="primary" :disabled="!finding">{{ busy ? 'Čuvanje…' : 'Sačuvaj kontrolu' }}</button>
        <small>Sačuvana kontrola se ne mijenja; ispravka se dodaje kao dopuna.</small>
      </fieldset>
    </form>
  </section>
</template>
