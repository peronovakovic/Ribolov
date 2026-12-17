import { ref } from 'vue'

// Who the signed-in user acts as: themselves, privately, or one of their roles in an organization, such as the
// administrator of an association. The account menu in the top right corner shows it and switches it.
export interface Identity { id: string; name: string; detail: string; emblem: string | null; initials: string }

/** The roles the user can act in; acting privately is always possible besides them. */
export const identities = ref<Identity[]>([])
/** The id of the chosen role, or '' when the user acts privately. */
export const activeIdentity = ref('')

const STORED = 'ribolov.identity'
export const PERSONAL = 'person'
/** The choice made last on this device: a role's id, {@link PERSONAL}, or null. */
export function storedIdentity(): string | null {
  try { return localStorage.getItem(STORED) } catch { return null }
}
export function storeIdentity(id: string) {
  try { localStorage.setItem(STORED, id || PERSONAL) } catch { /* The choice is then kept only until the page is reloaded. */ }
}
