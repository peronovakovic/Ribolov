<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ApiError } from '../shared/api/admin'
import { loadMembershipCard } from '../shared/api/portal'
import type { MembershipCardData } from '../shared/api/portal'
import MembershipCard from './MembershipCard.vue'

const props = defineProps<{ context: string; id: string }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
const card = ref<MembershipCardData>()
const busy = ref(false)
const error = ref('')
const downloadError = ref(false)
const downloading = ref(false)
const reauthenticate = ref(false)
let request: AbortController | undefined
let timer: ReturnType<typeof setInterval> | undefined

// Never substitute data from a previous season or a cached card when verification fails.
async function refresh(action?: 'print' | 'pdf') {
  if (busy.value || !dialog.value?.open) return
  const current = request = new AbortController()
  busy.value = true
  downloading.value = action === 'pdf'
  if (action) downloadError.value = false
  error.value = ''
  reauthenticate.value = false
  try {
    const snapshot = await loadMembershipCard(props.context, props.id, current.signal)
    if (current.signal.aborted || !dialog.value?.open) return
    card.value = snapshot
    if (action === 'pdf') {
      try {
        const { downloadMembershipCard } = await import('../shared/portalPdf')
        if (dialog.value?.open) await downloadMembershipCard(snapshot, current.signal)
      } catch {
        if (!current.signal.aborted) downloadError.value = true
      }
    } else if (action === 'print') {
      await nextTick()
      if (dialog.value?.open) window.print()
    }
  } catch (cause) {
    if (current.signal.aborted) return
    card.value = undefined
    reauthenticate.value = cause instanceof ApiError && cause.reauthenticate
    error.value = cause instanceof Error ? cause.message : 'Provjera članstva nije uspjela.'
  } finally {
    if (!current.signal.aborted) { busy.value = false; downloading.value = false }
  }
}

function checkVisible() {
  if (document.visibilityState === 'visible' && !error.value) void refresh()
}
onMounted(() => {
  dialog.value?.showModal()
  void refresh()
  // Suspend polling in the background and verify again when the user returns to the card.
  document.addEventListener('visibilitychange', checkVisible)
  window.addEventListener('focus', checkVisible)
  timer = setInterval(checkVisible, 10_000)
})
onBeforeUnmount(() => {
  request?.abort()
  clearInterval(timer)
  document.removeEventListener('visibilitychange', checkVisible)
  window.removeEventListener('focus', checkVisible)
})
</script>

<template>
  <dialog ref="dialog" class="member-dialog" aria-label="Članska kartica" @close="emit('close')" @click.self="dialog?.close()">
    <div class="card-panel">
      <div class="card-toolbar">
        <button type="button" class="text-button" :disabled="busy" @click="refresh()">Osvježi</button>
        <button type="button" class="text-button" autofocus @click="dialog?.close()">Zatvori
          <svg width="18" height="18" viewBox="0 0 18 18" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
            <path d="m4 4 10 10M4 14 14 4"/>
          </svg>
        </button>
      </div>
      <p v-if="busy && !card" role="status">Provjera članstva…</p>
      <div v-if="error" class="admin-notice error" role="alert">
        <p>{{ error }}</p>
        <a v-if="reauthenticate" class="primary compact" href="/oauth2/authorization/keycloak">Obnovi prijavu</a>
        <button v-else type="button" class="secondary compact" @click="refresh()">Pokušaj ponovo</button>
      </div>
      <template v-if="card">
        <MembershipCard :card="card" />
        <p v-if="downloadError" class="error-text" role="alert">PDF nije pripremljen. Pokušajte ponovo.</p>
        <div class="document-actions">
          <button type="button" class="primary compact" :disabled="busy" @click="refresh('pdf')">
            {{ downloading ? 'Priprema PDF-a…' : 'Preuzmi PDF' }}
          </button>
          <button type="button" class="secondary compact" :disabled="busy" @click="refresh('print')">Štampaj karticu</button>
        </div>
        <Teleport to="body">
          <div class="print-sheet"><MembershipCard :card="card" /></div>
        </Teleport>
      </template>
    </div>
  </dialog>
</template>

<style scoped>
.member-dialog{width:min(460px,calc(100vw - 24px));max-height:calc(100dvh - 24px);border:0;border-radius:18px;
  background:#f6f5f0;color:#153e32;padding:0;box-shadow:0 20px 58px #071b1460;overscroll-behavior:contain}
.member-dialog::backdrop{background:rgba(9,36,30,.68)}
.card-panel{padding:8px 18px 18px}
.card-toolbar{display:flex;align-items:center;justify-content:space-between;margin-bottom:6px}
.card-toolbar button{display:inline-flex;align-items:center;justify-content:center;gap:6px;min-height:44px}
.card-toolbar button{text-decoration:none;font-weight:600}
.document-actions{margin-top:16px}
@media(max-width:400px){.card-panel{padding:4px 12px 12px}.document-actions{margin-top:12px}}
@media print{.member-dialog,.member-dialog::backdrop{display:none!important}}
</style>
