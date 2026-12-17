<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref } from 'vue'
import AccountLinkAcceptance from './components/AccountLinkAcceptance.vue'
import InvitationAcceptance from './components/InvitationAcceptance.vue'
import { captureInvitation } from './shared/api/invitations'
import { captureAccountLink } from './shared/api/people'
import AdminWorkspace from './components/admin/AdminWorkspace.vue'
import AccountMenu from './components/AccountMenu.vue'
import { loadSession, logout } from './shared/api/session'
import type { SessionView } from './shared/api/session'

const invitationToken = ref(captureInvitation())
function invitationFinished() { invitationToken.value = ''; void refresh() }
const accountLinkToken = ref(captureAccountLink())
function accountLinkFinished() { accountLinkToken.value = ''; void refresh() }
const session = ref<SessionView | null>(null)
const loading = ref(true)
const error = ref('')
// The association's own heading takes the place of the page header while an organization is chosen.
const workspaceHeader = ref(false)

async function refresh() {
  loading.value = true
  error.value = ''
  try { session.value = await loadSession() }
  catch (cause) { error.value = cause instanceof Error ? cause.message : 'Pokušajte ponovo.' }
  finally { loading.value = false }
}
async function signOut() {
  error.value = ''
  try { await logout() }
  catch (cause) { error.value = cause instanceof Error ? cause.message : 'Odjava nije uspjela.' }
}
function invitationLinkChanged() { invitationToken.value = captureInvitation(); accountLinkToken.value = captureAccountLink() }
onMounted(() => { window.addEventListener('hashchange', invitationLinkChanged); void refresh() })
onBeforeUnmount(() => window.removeEventListener('hashchange', invitationLinkChanged))
</script>

<template>
  <div class="page">
    <header v-if="!workspaceHeader" class="header">
      <a class="brand" href="/" aria-label="Ribolov početna">Ribolov<span>Republika Srpska</span></a>
      <div v-if="session" class="account">
        <AccountMenu :user-name="session.displayName" :account-url="session.accountUrl" @sign-out="signOut" />
      </div>
    </header>
    <main :class="{ 'signed-in': session }">
      <template v-if="!session">
        <p class="eyebrow">Portal sportskog ribolova</p>
        <h1>Vaš prostor za ribolov</h1>
        <p class="intro">Članstvo, dozvole i ribolovna područja na jednom mjestu.</p>
      </template>
      <div v-if="loading" role="status" class="notice">Provjera prijave…</div>
      <div v-else-if="error" role="alert" class="notice">
        <p>{{ error }}</p><button class="secondary" @click="refresh">Pokušaj ponovo</button>
      </div>
      <a v-else-if="!session" class="primary" href="/oauth2/authorization/keycloak">Prijavite se</a>
      <InvitationAcceptance v-if="invitationToken && !loading" :token="invitationToken" :signed-in="!!session" @finished="invitationFinished" />
      <AccountLinkAcceptance v-if="accountLinkToken && !invitationToken && !loading" :token="accountLinkToken" :signed-in="!!session" @finished="accountLinkFinished" />
      <AdminWorkspace v-if="session && !loading && !error && !invitationToken && !accountLinkToken" :user-name="session.displayName"
        :account-url="session.accountUrl"
        @sign-out="signOut" @identity="workspaceHeader = $event" @vue:unmounted="workspaceHeader = false" />
      <div class="areas" aria-label="Oblasti portala">
        <article><span>01</span><h2>Članstvo</h2><p>Evidencija članstva i članske kartice.</p></article>
        <article><span>02</span><h2>Dozvole</h2><p>Zahtjevi i pregled ribolovnih dozvola.</p></article>
        <article><span>03</span><h2>Područja</h2><p>Vode, reviri i pravila ribolova.</p></article>
      </div>
    </main>
    <footer>Ribolov · Portal u pripremi</footer>
  </div>
</template>