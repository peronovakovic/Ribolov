<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ApiError } from '../shared/api/admin'
import { businessToday } from '../shared/api/billing'
import { openProfile } from '../shared/api/portal'
import { countryOptions } from '../shared/countries'

// OSO-02: a person opens the angler profile without an invitation. The data is what they state about themselves; the
// association confirms the identity before it approves the first permit.
const emit = defineEmits<{ opened: [] }>()
const fields = reactive({ firstName: '', lastName: '', birthDate: '', residenceCountry: 'BA', phone: '' })
const today = businessToday()
const busy = ref(false)
const error = ref('')
const reauthenticate = ref(false)

async function submit() {
  if (busy.value) return
  busy.value = true; error.value = ''; reauthenticate.value = false
  try {
    await openProfile({ firstName: fields.firstName, lastName: fields.lastName, birthDate: fields.birthDate,
      residenceCountry: fields.residenceCountry, phone: fields.phone || null })
    emit('opened')
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : 'Profil nije otvoren.'
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
  } finally { busy.value = false }
}
</script>

<template>
  <form class="editor angler-form" aria-label="Profil ribolovca" @submit.prevent="submit">
    <fieldset :disabled="busy">
      <h3>Otvorite profil ribolovca</h3>
      <p>Za članstvo ili dozvolu potreban je profil ribolovca. Morate imati najmanje 18 godina.
        Unesite podatke iz ličnog dokumenta. Udruženje ih provjerava prije odobravanja dozvole.</p>
      <p>Ako vas je udruženje već upisalo u svoju evidenciju, zatražite od njega poziv za povezivanje naloga umjesto novog profila.</p>
      <div class="form-columns">
        <label>Ime<input v-model="fields.firstName" required maxlength="100" autocomplete="given-name"></label>
        <label>Prezime<input v-model="fields.lastName" required maxlength="100" autocomplete="family-name"></label>
      </div>
      <div class="form-columns">
        <label>Datum rođenja<input v-model="fields.birthDate" type="date" required min="1900-01-01" :max="today" autocomplete="bday"></label>
        <label>Država prebivališta<select v-model="fields.residenceCountry" required>
          <option v-for="item in countryOptions" :key="item.code" :value="item.code">{{ item.name }}</option></select>
          <small>Prebivalište, ne državljanstvo.</small></label>
      </div>
      <label>Telefon<input v-model="fields.phone" type="tel" maxlength="50" autocomplete="tel"><small>Nije obavezan. Udruženje ga koristi samo u vezi s vašim zahtjevima.</small></label>
      <div v-if="error" class="admin-notice error" role="alert"><p>{{ error }}</p>
        <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a></div>
      <div class="editor-actions"><button class="primary compact">{{ busy ? 'Otvaranje…' : 'Otvori profil' }}</button></div>
    </fieldset>
  </form>
</template>
