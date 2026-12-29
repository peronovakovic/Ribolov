<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import AccountLinkAcceptance from './components/AccountLinkAcceptance.vue'
import InvitationAcceptance from './components/InvitationAcceptance.vue'
import { captureInvitation } from './shared/api/invitations'
import { captureAccountLink } from './shared/api/people'
import AdminWorkspace from './components/admin/AdminWorkspace.vue'
import PublicWaters from './components/PublicWaters.vue'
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
// The signed-in application brings its own bar, with the search and its parts, in place of the page header.
const workspaceShown = computed(() => !!session.value && !loading.value && !error.value && !invitationToken.value && !accountLinkToken.value)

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
  <div id="app-bar"></div>
  <div class="page" :class="{ publicPage: !session && !invitationToken && !accountLinkToken }">
    <header v-if="!workspaceShown" class="header">
      <a class="brand" href="/" aria-label="Ribolov početna">Ribolov</a>
      <a v-if="!loading && !session && !invitationToken && !accountLinkToken" class="login-link" href="/oauth2/authorization/keycloak">
        <svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" aria-hidden="true">
          <circle cx="12" cy="8" r="4"/><path d="M4 21a8 7 0 0 1 16 0"/>
        </svg>Prijavite se
      </a>
      <div v-if="session" class="account">
        <AccountMenu :user-name="session.displayName" :account-url="session.accountUrl" @sign-out="signOut" />
      </div>
    </header>
    <main :class="{ 'signed-in': session }">
      <template v-if="!session && (invitationToken || accountLinkToken)">
        <p class="eyebrow">Portal sportskog ribolova</p>
        <h1>Vaš prostor za ribolov</h1>
        <p class="intro">Članstvo, dozvole i ribolovna područja na jednom mjestu.</p>
      </template>
      <div v-if="loading" role="status" class="notice">Provjera prijave…</div>
      <div v-else-if="error" role="alert" class="notice">
        <p>{{ error }}</p><button class="secondary" @click="refresh">Pokušaj ponovo</button>
      </div>
      <PublicWaters v-else-if="!session && !invitationToken && !accountLinkToken" />
      <a v-else-if="!session" class="primary" href="/oauth2/authorization/keycloak">Prijavite se</a>
      <InvitationAcceptance v-if="invitationToken && !loading" :token="invitationToken" :signed-in="!!session" @finished="invitationFinished" />
      <AccountLinkAcceptance v-if="accountLinkToken && !invitationToken && !loading" :token="accountLinkToken" :signed-in="!!session" @finished="accountLinkFinished" />
      <AdminWorkspace v-if="session && workspaceShown" :user-name="session.displayName"
        :account-url="session.accountUrl"
        @sign-out="signOut" />
    </main>
    <footer>Ribolov · Portal sportskog ribolova</footer>
  </div>
</template>

<style scoped>
.publicPage{max-width:1240px}
.publicPage .header{padding:22px 0;border:0}
.publicPage .brand{font-family:Georgia,serif;letter-spacing:-1.8px;font-size:33px;color:#133f34}
.publicPage main{padding:0 0 20px}
.login-link{display:flex;align-items:center;gap:8px;padding:10px 18px;min-height:44px;border:1px solid #789384;border-radius:24px;text-decoration:none;font-size:14px;font-weight:650}
.login-link:hover{background:#e5eee4}
@media(max-width:720px){.publicPage{padding:0 14px}.publicPage .header{padding:14px 3px}.publicPage .brand{font-size:29px}}
</style>