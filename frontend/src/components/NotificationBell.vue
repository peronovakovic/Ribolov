<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { loadInbox, markNotificationsRead, portalTime } from '../shared/api/portal'
import type { Inbox, NotificationKind, PortalNotification } from '../shared/api/portal'

type Destination = 'requests' | 'own' | 'memberships' | 'water'
const props = defineProps<{ context: string }>()
const emit = defineEmits<{ open: [destination: Destination, id: string] }>()
const labels: Record<NotificationKind, [string, Destination]> = {
  REQUEST_APPROVED: ['Zahtjev za dozvolu je odobren', 'requests'],
  REQUEST_REJECTED: ['Zahtjev za dozvolu je odbijen', 'requests'],
  REQUEST_EXPIRED: ['Istekao je rok za uplatu dozvole', 'requests'],
  PERMIT_PAID: ['Uplata za dozvolu je evidentirana', 'requests'],
  PERMIT_ISSUED: ['Dozvola je izdata', 'own'],
  PERMIT_REVOKED: ['Dozvola je opozvana', 'own'],
  PERMIT_EXPIRED: ['Dozvola je istekla', 'own'],
  MEMBERSHIP_APPROVED: ['Zahtjev za članstvo je odobren', 'memberships'],
  MEMBERSHIP_REJECTED: ['Zahtjev za članstvo je odbijen', 'memberships'],
  MEMBERSHIP_PAID: ['Uplata članarine je evidentirana', 'memberships'],
  BAN_PUBLISHED: ['Objavljena je zabrana ribolova', 'water'],
  BAN_LIFTED: ['Ukinuta je zabrana ribolova', 'water'],
  BAN_WITHDRAWN: ['Povučena je najavljena zabrana ribolova', 'water'],
}
const root = ref<HTMLElement>()
const toggle = ref<HTMLButtonElement>()
const panel = ref<HTMLElement>()
const open = ref(false)
const inbox = ref<Inbox>()
const unread = computed(() => inbox.value?.unread ?? 0)
const error = ref('')
const saving = ref(false)
let timer: number
let request: AbortController | undefined

async function refresh() {
  if (saving.value || document.hidden) return
  request?.abort()
  const current = request = new AbortController()
  try {
    const data = await loadInbox(props.context, current.signal)
    if (!current.signal.aborted) { inbox.value = data; error.value = '' }
  } catch {
    if (!current.signal.aborted) {
      inbox.value = undefined
      error.value = 'Obavještenja trenutno nisu dostupna.'
    }
  }
}
function close(focus = false) {
  open.value = false
  if (focus) toggle.value?.focus()
}
async function show() {
  if (open.value) return close()
  open.value = true
  void refresh()
  await nextTick()
  panel.value?.focus()
}
async function read(item?: PortalNotification) {
  if (saving.value) return
  const ids = (item ? [item] : inbox.value?.items ?? []).filter(entry => !entry.read).map(entry => entry.id)
  if (ids.length) {
    request?.abort()
    const current = request = new AbortController()
    saving.value = true
    try {
      const updated = await markNotificationsRead(props.context, ids, current.signal)
      if (current.signal.aborted) return
      inbox.value = updated
      error.value = ''
    } catch {
      if (!current.signal.aborted) error.value = 'Nije sačuvano da ste pročitali obavještenja.'
      return
    } finally { saving.value = false }
  }
  if (!open.value) return
  if (item) {
    close()
    emit('open', labels[item.kind][1], item.targetId)
  } else panel.value?.focus()
}
function outside(event: Event) {
  if (open.value && !root.value?.contains(event.target as Node)) close()
}
onMounted(() => {
  void refresh()
  timer = window.setInterval(refresh, 60000)
  document.addEventListener('visibilitychange', refresh)
  document.addEventListener('click', outside)
  document.addEventListener('focusin', outside)
})
onBeforeUnmount(() => {
  request?.abort()
  window.clearInterval(timer)
  document.removeEventListener('visibilitychange', refresh)
  document.removeEventListener('click', outside)
  document.removeEventListener('focusin', outside)
})
</script>

<template>
  <div ref="root" class="notification-bell" @keydown.esc.prevent="close(true)">
    <button ref="toggle" type="button" class="bell" :aria-expanded="open" :aria-controls="open ? 'inbox' : undefined"
      :aria-label="unread ? 'Obavještenja, nepročitanih ' + unread : 'Obavještenja'" @click="show">
      <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M18.5 10a6.5 6.5 0 0 0-13 0c0 5-2.5 5-2.5 7.5h18C21 15 18.5 15 18.5 10ZM12 2v1.5M9.5 20a3 3 0 0 0 5 0"/></svg>
      <span v-if="unread" class="bell-count" aria-hidden="true">{{ unread }}</span>
    </button>
    <section v-if="open" id="inbox" ref="panel" class="inbox" aria-labelledby="inbox-title" tabindex="-1">
      <div class="inbox-heading">
        <h2 id="inbox-title">Obavještenja</h2>
        <button type="button" aria-label="Zatvori obavještenja" @click="close(true)">
          <svg viewBox="0 0 24 24" aria-hidden="true"><path d="m6 6 12 12M6 18 18 6"/></svg>
        </button>
      </div>
      <p v-if="error" class="inbox-message" role="alert">{{ error }}
        <button type="button" class="text-button" @click="refresh">Osvježi</button>
      </p>
      <p v-else-if="!inbox" class="inbox-message" role="status">Učitavanje obavještenja…</p>
      <p v-else-if="!inbox.items.length" class="inbox-message" role="status">Još nemate obavještenja.</p>
      <template v-if="inbox?.items.length">
        <div class="inbox-actions">
          <span role="status">{{ unread ? 'Nepročitanih ' + unread : 'Sve je pročitano' }}</span>
          <button v-if="unread" type="button" class="text-button" :disabled="saving" @click="read()">Označi sve kao pročitano</button>
        </div>
        <ul>
          <li v-for="item in inbox.items" :key="item.id">
            <button type="button" class="notification" :class="{ unread: !item.read }" :disabled="saving" @click="read(item)">
              <span v-if="!item.read" class="sr-only">Nepročitano</span>
              <strong>{{ labels[item.kind][0] }}</strong>
              <span>{{ item.subject }}</span>
              <span>{{ item.organizationName }}</span>
              <time :datetime="item.occurredAt">{{ portalTime(item.occurredAt) }}</time>
            </button>
          </li>
        </ul>
      </template>
    </section>
  </div>
</template>

<style scoped>
.notification-bell{position:relative}
.bell,.inbox-heading button{display:grid;place-items:center;position:relative;width:44px;height:44px;border:0;border-radius:50%;color:inherit;background:#2a5f4f}
.bell:hover,.bell[aria-expanded=true]{background:#38735e}
svg{width:23px;height:23px;fill:none;stroke:currentColor;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
.bell-count{position:absolute;right:-5px;top:-4px;min-width:21px;padding:0 5px;background:#ffbb77;border-radius:14px;border:2px solid #174b3c;color:#18372f;font-size:12px;font-weight:750;line-height:18px}
.inbox{position:absolute;right:0;top:calc(100% + 9px);z-index:22;width:min(384px,calc(100vw - 20px));max-height:min(650px,calc(100dvh - 80px));display:flex;flex-direction:column;background:#fffefb;color:#18372f;border:1px solid #cbd5c9;border-radius:14px;box-shadow:0 10px 32px #0b281f38;overflow:hidden;outline:0}
.inbox-heading,.inbox-actions{display:flex;justify-content:space-between;align-items:center;gap:6px;padding:10px 12px 0 18px}
.inbox-heading h2{margin:0;font-size:21px;letter-spacing:-.4px}
.inbox-heading button{background:transparent;width:38px;height:38px}
.inbox-actions{padding:0 14px 10px 18px;font-size:13px;flex-wrap:wrap;color:#53695d;min-height:38px}
.inbox-message{padding:10px 18px 20px;margin:0;font-size:14px;line-height:1.5}
.inbox ul{list-style:none;margin:0;padding:0;overflow-y:auto;overscroll-behavior:contain}
.notification{width:100%;display:grid;position:relative;gap:2px;padding:13px 18px 13px 32px;border:0;border-top:1px solid #dfe5da;background:transparent;text-align:left;color:#41574e;font-size:13px;line-height:1.4;overflow-wrap:anywhere}
.notification strong{color:#18372f;font-size:15px;font-weight:550}
.notification time{color:#576c60;font-size:12px;margin-top:3px}
.notification.unread{background:#edf5ee}
.notification.unread::before{content:"";position:absolute;top:20px;left:13px;width:9px;height:9px;background:#137653;border-radius:50%}
.notification.unread strong{font-weight:720}
.inbox-heading button:hover,.notification:hover{background:#e1eee3}
@media(max-width:860px){.inbox{position:fixed;top:61px;right:10px}}
</style>
