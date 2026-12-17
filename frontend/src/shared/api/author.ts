import { profileOpen } from './profile'
import { authorOpen, searchOpen } from './posts'

/** Opens the public profile of the author of a post or comment; one's own name opens one's own profile. */
export function openAuthor(author: { id: string; name: string }, own: boolean) {
  window.scrollTo({ top: 0 })
  searchOpen.value = false
  if (own) { authorOpen.value = null; profileOpen.value = true; return }
  profileOpen.value = false
  authorOpen.value = { id: author.id, name: author.name }
}
