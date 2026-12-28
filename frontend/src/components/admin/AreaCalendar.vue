<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { adminRequest, ApiError } from '../../shared/api/admin'
import { eventPeriod, notices } from '../../shared/api/calendar'
import type { Notice, NoticeKind } from '../../shared/api/calendar'

const props = defineProps<{ context: string; jurisdiction: string; area: string }>()
const emit = defineEmits<{ close: []; busy: [value: boolean] }>()
const url = '/jurisdictions/' + props.jurisdiction + '/events'
const schedule = ref<{ today: string; items: Notice[] }>()
const kind = ref<NoticeKind>('CLOSED_SEASON')
const title = ref('')
const details = ref('')
const first = ref('')
const last = ref('')
const time = ref('')
const reason = ref('')
const busy = ref(false)
const error = ref('')
const message = ref('')
const renew = ref(false)
const removing = ref<Notice>()
const controller = new AbortController()

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Kalendar nije dostupan.'
  renew.value = cause instanceof ApiError && cause.reauthenticate
}
async function load() {
  error.value = ''
  schedule.value = undefined
  removing.value = undefined
  try { schedule.value = await adminRequest(props.context, url, 'GET', undefined, controller.signal) }
  catch (cause) { if (!controller.signal.aborted) failure(cause) }
}
function choose(entry?: Notice) {
  removing.value = entry
  reason.value = ''
  error.value = ''
  message.value = ''
}
async function submit() {
  if (busy.value || !schedule.value) return
  busy.value = true
  emit('busy', true)
  message.value = ''
  error.value = ''
  try {
    if (removing.value) {
      const event = removing.value
      await adminRequest(props.context, url + '/' + event.id + '/withdraw', 'POST', { version: event.version, reason: reason.value })
      schedule.value.items = schedule.value.items.filter(item => item.id !== event.id)
      removing.value = undefined
      message.value = 'Događaj je povučen s kalendara.'
    } else {
      const notice = { kind: kind.value, title: title.value.trim(), firstDay: first.value,
        lastDay: kind.value === 'CLOSED_SEASON' ? last.value : first.value,
        time: kind.value === 'COMPETITION' ? time.value : null, details: details.value.trim() || null }
      const saved = await adminRequest<Notice>(props.context, url, 'POST', { notice, reason: reason.value })
      schedule.value.items = [...schedule.value.items, saved].sort((a, b) => a.firstDay.localeCompare(b.firstDay))
      title.value = first.value = last.value = time.value = details.value = ''
      message.value = 'Događaj je objavljen u kalendaru.'
    }
    reason.value = ''
  } catch (cause) { failure(cause) }
  finally { busy.value = false; emit('busy', false) }
}
onMounted(load)
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <div class="area-calendar">
    <div class="admin-toolbar">
      <h3>Kalendar · {{ area }}</h3>
      <button type="button" class="text-button" :disabled="busy" @click="emit('close')">Zatvori kalendar</button>
    </div>
    <div v-if="error" class="admin-notice error" role="alert">{{ error }}
      <a v-if="renew" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
      <button v-else class="text-button" :disabled="busy" @click="load">Osvježi kalendar</button>
    </div>
    <p v-if="message" class="admin-notice" role="status">{{ message }}</p>
    <p v-if="!schedule && !error" role="status">Učitavanje kalendara…</p>
    <template v-if="schedule">
      <p>Objave vide prijavljeni korisnici. Potpune zabrane unesite u odjeljku za zabrane ribolova. Kalendar sam po sebi ne mijenja uslove izdavanja dozvola.</p>
      <ul v-if="schedule.items.length" class="events">
        <li v-for="item in schedule.items" :key="item.id">
          <div><strong>{{ notices[item.kind] }} · {{ item.title }}</strong><small>{{ eventPeriod(item) }}</small>{{ item.details }}</div>
          <button class="text-button" :disabled="busy || !!removing" @click="choose(item)">Povuci događaj</button>
        </li>
      </ul>
      <p v-else>Još nema najavljenih događaja na ovom području.</p>
      <form @submit.prevent="submit">
        <fieldset :disabled="busy">
          <template v-if="removing">
            <h4>Povući događaj „{{ removing.title }}”?</h4>
            <p>Ova promjena neće ukloniti ranije preuzete podsjetnike.</p>
          </template>
          <template v-else>
            <h4>Novi događaj</h4>
            <div class="form-columns">
              <label>Vrsta događaja<select v-model="kind" required>
                <option v-for="(label, id) in notices" :key="id" :value="id">{{ label }}</option>
              </select></label>
              <label>{{ kind === 'COMPETITION' ? 'Naziv takmičenja' : 'Vrsta ribe' }}<input v-model="title" required maxlength="160"></label>
            </div>
            <div class="form-columns">
              <label>{{ kind === 'CLOSED_SEASON' ? 'Prvi dan lovostaja' : 'Datum događaja' }}
                <input v-model="first" type="date" required :min="kind === 'CLOSED_SEASON' ? undefined : schedule.today"></label>
              <label v-if="kind === 'CLOSED_SEASON'">Posljednji dan lovostaja (uključen)
                <input v-model="last" type="date" required :min="first > schedule.today ? first : schedule.today"></label>
              <label v-if="kind === 'COMPETITION'">Početak po vremenu u Sarajevu<input v-model="time" type="time" required></label>
            </div>
            <label>Opis za ribolovce<textarea v-model="details" rows="2" maxlength="1000" placeholder="Mjesto okupljanja, pravila ili upute"></textarea></label>
          </template>
          <label>Razlog promjene (interno)<textarea v-model="reason" required rows="2" maxlength="1000"></textarea></label>
          <div class="editor-actions">
            <button class="primary compact">{{ busy ? 'Čuvanje…' : removing ? 'Potvrdi povlačenje' : 'Objavi događaj' }}</button>
            <button v-if="removing" type="button" class="secondary compact" @click="choose()">Odustani</button>
          </div>
        </fieldset>
      </form>
    </template>
  </div>
</template>

<style scoped>
.events{margin:12px 0;padding:0;list-style:none;max-height:300px;overflow:auto}
.events li{padding:12px 0;display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:8px;border-bottom:1px solid #d4e3db;overflow-wrap:anywhere;font-size:14px}
.events small{display:block;color:#476256;margin:4px 0}
h4{margin:12px 0 0;font-size:18px}
</style>
