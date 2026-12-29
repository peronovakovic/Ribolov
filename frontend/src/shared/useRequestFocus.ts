import { onMounted, ref, watch } from 'vue'
import type { Ref } from 'vue'

// The form follows the whole price list, which can be several screens tall on a phone.
export function useRequestFocus(sent: Ref<boolean>, quote: Ref<unknown>) {
  const panel = ref<HTMLElement>()
  function reveal() {
    panel.value?.focus({ preventScroll: true })
    panel.value?.scrollIntoView({ block: 'start' })
  }
  onMounted(reveal)
  watch(sent, reveal, { flush: 'post' })
  watch(quote, value => {
    if (!value || !panel.value) return
    const actions = panel.value.querySelector('.editor-actions')
    if (actions && actions.getBoundingClientRect().bottom > window.innerHeight - 80)
      panel.value.querySelector('.own-quote')?.scrollIntoView({ block: 'start' })
  }, { flush: 'post' })
  return panel
}
