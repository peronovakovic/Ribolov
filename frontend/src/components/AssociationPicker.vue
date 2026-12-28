<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { loadSiteAssociations } from '../shared/api/site'
import type { SiteAssociation } from '../shared/api/site'

// The association of a post: opening the field shows every active association, and typing narrows them to those whose
// name contains what was typed, anywhere in it and regardless of case and diacritics ("vr" finds "Vrbas"). Only an
// association picked from the list counts; typed text alone chooses nothing.
const props = defineProps<{ associations: SiteAssociation[]; disabled?: boolean; describedby?: string; inputId?: string }>()
const model = defineModel<string>({ required: true })
const emit = defineEmits<{ picked: [association: SiteAssociation] }>()
const text = ref('')
const open = ref(false)
const active = ref(0)
const root = ref<HTMLElement>()
const searched = ref<SiteAssociation[]>()
let request: AbortController | undefined
let timer: number | undefined
// The site lists at most 200 associations; beyond that the server searches the rest.
const FULL_LIST = 200

const fold = (value: string) => value.toLocaleLowerCase('sr').replace(/đ/g, 'dj').normalize('NFD').replace(/[̀-ͯ]/g, '')
const shown = computed(() => {
  const term = fold(text.value.trim())
  const source = searched.value ?? props.associations
  return term ? source.filter(item => fold(item.name).includes(term)) : source
})

watch(text, value => {
  window.clearTimeout(timer)
  if (props.associations.length < FULL_LIST || !value.trim()) { searched.value = undefined; return }
  timer = window.setTimeout(async () => {
    request?.abort(); request = new AbortController()
    try { searched.value = await loadSiteAssociations(value.trim(), request.signal) } catch { /* the loaded list stays */ }
  }, 250)
})
// Typing clears the choice but keeps the text; a choice made from outside shows its name.
watch(model, id => { if (id) text.value = props.associations.find(item => item.id === id)?.name ?? text.value })

function show() { if (!props.disabled) { open.value = true; active.value = 0 } }
function typed() {
  model.value = ''
  open.value = true; active.value = 0
}
function pick(item: SiteAssociation) {
  model.value = item.id
  emit('picked', item)
  text.value = item.name
  open.value = false
}
function key(event: KeyboardEvent) {
  if (event.key === 'ArrowDown') { event.preventDefault(); if (!open.value) show(); else active.value = Math.min(active.value + 1, shown.value.length - 1); scroll() }
  else if (event.key === 'ArrowUp') { event.preventDefault(); active.value = Math.max(active.value - 1, 0); scroll() }
  else if (event.key === 'Enter' && open.value) { event.preventDefault(); const item = shown.value[active.value]; if (item) pick(item) }
  else if (event.key === 'Escape' && open.value) { event.preventDefault(); event.stopPropagation(); open.value = false }
}
function scroll() { requestAnimationFrame(() => root.value?.querySelector('[aria-selected="true"]')?.scrollIntoView({ block: 'nearest' })) }
function outside(event: MouseEvent) { if (!root.value?.contains(event.target as Node)) close() }
// Leaving the field without picking keeps the chosen association, or empties the text when there is none.
function close() {
  open.value = false
  const chosen = props.associations.find(item => item.id === model.value) ?? searched.value?.find(item => item.id === model.value)
  text.value = chosen?.name ?? ''
}
document.addEventListener('mousedown', outside)
onBeforeUnmount(() => { document.removeEventListener('mousedown', outside); request?.abort(); window.clearTimeout(timer) })
</script>

<template>
  <div ref="root" class="association-picker">
    <input :id="inputId" v-model="text" type="text" role="combobox" autocomplete="off" aria-autocomplete="list" aria-controls="post-association-list"
      :aria-expanded="open" :aria-activedescendant="open && shown[active] ? 'post-association-' + shown[active].id : undefined"
      :aria-describedby="describedby" :disabled="disabled" placeholder="Kucajte ili odaberite udruženje…"
      @focus="show" @click="show" @input="typed" @keydown="key">
    <ul v-show="open" id="post-association-list" class="association-options" role="listbox" aria-label="Udruženja">
      <li v-for="(item, index) in shown" :id="'post-association-' + item.id" :key="item.id" role="option"
        :aria-selected="index === active" :class="{ chosen: item.id === model }"
        @mousedown.prevent="pick(item)" @mousemove="active = index">{{ item.name }}</li>
      <li v-if="!shown.length" class="association-empty" aria-disabled="true">Nema udruženja čiji naziv sadrži „{{ text.trim() }}”.</li>
    </ul>
  </div>
</template>
