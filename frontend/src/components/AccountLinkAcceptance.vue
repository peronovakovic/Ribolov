<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError, dateLabel } from '../shared/api/admin'
import { accountLinkRequest, clearAccountLink } from '../shared/api/people'
import type { AccountLinkPreview } from '../shared/api/people'

const props = defineProps<{ token: string; signedIn: boolean }>()
const emit = defineEmits<{ finished: [] }>()
const details = ref<AccountLinkPreview>()
const linked = ref(false)
const error = ref('')
const busy = ref(false)
const reauthenticate = ref(false)

function failure(cause: unknown) {
  error.value = cause instanceof Error ? cause.message : 'Poziv nije dostupan.'
  reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
}
// Opening the link only shows what it would connect; the account is connected by the button below.
async function preview() {
  busy.value = true; error.value = ''
  try { details.value = await accountLinkRequest<AccountLinkPreview>('preview', props.token) }
  catch (cause) { failure(cause) }
  finally { busy.value = false }
}
async function accept() {
  if (busy.value) return
  busy.value = true; error.value = ''
  try { await accountLinkRequest('accept', props.token); clearAccountLink(); linked.value = true }
  catch (cause) { failure(cause) }
  finally { busy.value = false }
}
function close() { clearAccountLink(); emit('finished') }
onMounted(() => { if (props.signedIn) void preview() })
</script>

<template>
  <section class="workspace" aria-labelledby="account-link-heading">
    <h2 id="account-link-heading">Povezivanje naloga s evidencijom ribolovca</h2>
    <template v-if="linked">
      <p role="status" class="admin-notice">Vaš nalog je povezan s evidencijom <strong>{{ details?.firstName }} {{ details?.lastName }}</strong> u organizaciji {{ details?.organization }}.</p>
      <button class="primary compact" @click="close">Nastavi</button>
    </template>
    <template v-else>
      <template v-if="!signedIn">
        <p>Prijavite se ili napravite nalog s adresom na koju je poslan poziv. Potrebni su potvrđena adresa e-pošte i drugi faktor prijave.</p>
        <a class="primary compact" href="/oauth2/authorization/keycloak">Prijavi se za povezivanje</a>
      </template>
      <div v-if="error" class="admin-notice error" role="alert">
        <p>{{ error }}</p><a v-if="reauthenticate" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
        <button v-else class="text-button" :disabled="busy" @click="preview">Provjeri ponovo</button>
      </div>
      <p v-if="busy" role="status">Provjera poziva…</p>
      <template v-if="details">
        <p>{{ details.organization }} vas poziva da ovaj korisnički nalog povežete s evidencijom osobe <strong>{{ details.firstName }} {{ details.lastName }}</strong>.</p>
        <p>Poziv važi do {{ dateLabel(details.expiresAt) }}. Ako ovo niste vi, ne povezujte nalog: zatvorite poziv i javite se udruženju.</p>
        <button class="primary compact" :disabled="busy" @click="accept">Poveži moj nalog</button>
      </template>
      <button class="secondary compact" :disabled="busy" @click="close">Zatvori poziv</button>
    </template>
  </section>
</template>
