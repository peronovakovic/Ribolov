import { apiRequest } from './admin'
import { ref } from 'vue'

/** `memberOf` is empty for a guest; `photoUpdatedAt` is null while there is no photo. */
export interface OwnProfile { name: string; photoUpdatedAt: string | null; memberOf: { id: string; name: string }[] }

// The profile is the user's own and is read without a selected role.
export function loadOwnProfile(signal?: AbortSignal): Promise<OwnProfile> {
  return apiRequest<OwnProfile>('/api/v1/me/profile', '', '', 'GET', undefined, signal)
}
/** `image` is the Base64 of a PNG, JPEG or WebP file of at most 256 KB; null removes the photo. */
export function changeOwnPhoto(image: string | null): Promise<OwnProfile> {
  return apiRequest<OwnProfile>('/api/v1/me/photo', '', '', 'PUT', { image })
}
export function ownPhotoUrl(profile: OwnProfile): string | null {
  return profile.photoUpdatedAt ? '/api/v1/me/photo?v=' + encodeURIComponent(profile.photoUpdatedAt) : null
}

// The profile opens from the account menu, which stands in the page header or in the association's heading.
export const profileOpen = ref(false)
// The user's own profile, for their photo next to their name; loaded once and kept current by the profile page.
export const ownProfile = ref<OwnProfile>()
let loadingProfile: Promise<void> | undefined
export function ensureOwnProfile(): Promise<void> {
  loadingProfile ??= loadOwnProfile().then(profile => { ownProfile.value = profile }).catch(() => { loadingProfile = undefined })
  return loadingProfile
}
