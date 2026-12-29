import type { ObjectDirective } from 'vue'

// The list is loaded asynchronously. Reveal a target in a folded history before moving focus to it.
export const vPortalTarget: ObjectDirective<HTMLElement, boolean> = {
  mounted(element, { value }) {
    if (!value) return
    const history = element.closest('details')
    if (history) history.open = true
    element.tabIndex = -1
    element.focus({ preventScroll: true })
    element.scrollIntoView({ block: 'start' })
  }
}
