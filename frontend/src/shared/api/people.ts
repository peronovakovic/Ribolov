import type { Role } from './access'
import { ApiError, apiRequest } from './admin'

export type IdentityStatus = 'UNVERIFIED' | 'VERIFIED'
export type VerificationMethod = 'ID_CARD' | 'PASSPORT' | 'DRIVING_LICENCE' | 'OTHER'
/** `birthDate` is a calendar date (YYYY-MM-DD), never an instant; `residenceCountry` is ISO 3166-1 alpha-2 or null when unknown. */
export interface Person { id: string; version: number; firstName: string; lastName: string; birthDate: string; residenceCountry: string | null; email: string | null; phone: string | null; identityStatus: IdentityStatus }
export interface IdentityCheck { id: string; method: VerificationMethod; verifiedAt: string; verifiedBy: string; note: string | null }
/** The current link to a portal account; staff never see which account it is. */
export interface AccountLink { id: string; version: number; linkedAt: string }
export type AccountInvitationStatus = 'PENDING' | 'ACCEPTED' | 'REVOKED' | 'EXPIRED'
export interface AccountInvitation { id: string; version: number; email: string; createdAt: string; expiresAt: string; status: AccountInvitationStatus; sentAt: string | null; attempts: number; deliveryFailure: string | null }
/** `invitation` is the latest account invitation of this association for the person, in any state. */
export interface PersonDetails { person: Person; registeredAt: string; registeredBy: string; verifications: IdentityCheck[]; account: AccountLink | null; invitation: AccountInvitation | null }
/** `actor` is null when the person acted with their own account. */
export interface PersonEvent { id: string; occurredAt: string; action: string; actor: string | null; actorRole: Role; reason: string | null; previousFirstName: string | null; previousLastName: string | null; previousBirthDate: string | null }
export interface AccountLinkPreview { organization: string; firstName: string; lastName: string; expiresAt: string }
/** The code sent to the invited address; a new one may be requested from `resendAfter`. */
export interface AccountLinkCode { expiresAt: string; resendAfter: string }

export const identityStatuses: Record<IdentityStatus, string> = { UNVERIFIED: 'Nije potvrđen', VERIFIED: 'Potvrđen' }
export const verificationMethods: Record<VerificationMethod, string> = { ID_CARD: 'Lična karta', PASSPORT: 'Pasoš', DRIVING_LICENCE: 'Vozačka dozvola', OTHER: 'Drugi način' }
export const personActions: Record<string, string> = { PERSON_REGISTERED: 'Unos osobe', PERSON_UPDATED: 'Izmjena podataka', IDENTITY_VERIFIED: 'Potvrda identiteta',
  ACCOUNT_INVITED: 'Poziv za povezivanje naloga', ACCOUNT_INVITATION_REVOKED: 'Opoziv poziva za nalog', ACCOUNT_LINKED: 'Nalog povezan', ACCOUNT_UNLINKED: 'Prekid veze s nalogom' }
export const accountInvitationStatuses: Record<AccountInvitationStatus, string> = { PENDING: 'na čekanju', ACCEPTED: 'prihvaćen', REVOKED: 'opozvan', EXPIRED: 'istekao' }

export function peopleRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/people', context, path, method, body, signal)
}
/** Formats a calendar date without passing through a time zone, so the day never shifts. */
export function calendarDate(value: string | null): string {
  const parts = value?.match(/^(\d{4})-(\d{2})-(\d{2})$/)
  return parts ? `${parts[3]}.${parts[2]}.${parts[1]}.` : '—'
}

/** For the invited person: the link is sent in the request body together with a CSRF token. */
export async function accountLinkRequest<T>(action: 'preview' | 'code' | 'accept', token: string, code?: string): Promise<T> {
  const csrfResponse = await fetch('/api/v1/csrf', { credentials: 'same-origin', cache: 'no-store' })
  if (!csrfResponse.ok) throw new ApiError('Obnovite prijavu.', csrfResponse.status, true)
  const csrf = await csrfResponse.json()
  if (typeof csrf.headerName !== 'string' || typeof csrf.token !== 'string') throw new Error('Zaštita zahtjeva nije dostupna.')
  const response = await fetch('/api/v1/account-invitations/' + action, { method: 'POST', credentials: 'same-origin', cache: 'no-store',
    headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token }, body: JSON.stringify(code === undefined ? { token } : { token, code }) })
  const data = await response.json().catch(() => ({}))
  if (!response.ok) throw new ApiError(typeof data.detail === 'string' ? data.detail
    : 'Poziv nije dostupan. Provjerite prijavljeni nalog i važenje poziva.', response.status, data.reauthenticate === true || response.status === 401)
  return data as T
}
// The link is removed from the address at once and kept only in this tab while the sign-in redirects away.
const accountLinkKey = 'ribolov.pending-account-link'
export function captureAccountLink(): string {
  const token = new URLSearchParams(location.hash.slice(1)).get('account')
  if (token !== null) {
    history.replaceState(null, '', location.pathname + location.search)
    if (/^[0-9a-f-]{36}\.[A-Za-z0-9_-]{43}$/.test(token)) { sessionStorage.setItem(accountLinkKey, token); return token }
    sessionStorage.removeItem(accountLinkKey)
    return ''
  }
  return sessionStorage.getItem(accountLinkKey) ?? ''
}
export function clearAccountLink() { sessionStorage.removeItem(accountLinkKey) }