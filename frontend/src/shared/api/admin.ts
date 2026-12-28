import type { Role } from './access'
export type OrganizationType = 'MINISTRY' | 'FEDERATION' | 'ASSOCIATION'
export interface Organization { id: string; version: number; name: string; type: OrganizationType; status: string; contactEmail: string | null; contactPhone: string | null; parent: { id: string; name: string } | null; emblemUpdatedAt?: string | null; paymentInstructions?: string | null }
export interface User { id: string; version: number; subject: string; displayName: string; active: boolean }
export interface Assignment { id: string; version: number; user: { id: string; displayName: string }; organization: { id: string; name: string } | null; role: Role; validFrom: string; validUntil: string | null; revokedAt: string | null }
export interface AuditEvent { id: string; occurredAt: string; action: string; actor: string; organization: string | null; targetUser: string | null; role: Role | null; reason: string; area: string | null }
export interface Jurisdiction { id: string; organization: { id: string; name: string }; validFrom: string; validUntil: string | null; basis: string }
export type TerritoryStatus = 'ACTIVE' | 'SCHEDULED' | 'EXPIRED' | 'REVOKED' | 'ROLE_INACTIVE' | 'NO_JURISDICTION'
/** A warden whose authorization for the area is current or scheduled; an area may have several. */
export interface AreaWarden { authorizationId: string; version: number; warden: { id: string; displayName: string }; organization: { id: string; name: string }; validFrom: string; validUntil: string | null; status: TerritoryStatus }
export interface Area { id: string; version: number; name: string; jurisdiction: Jurisdiction | null; wardens?: AreaWarden[] }
export interface TerritoryAuthorization { id: string; version: number; assignmentId: string; warden: { id: string; displayName: string }; organization: { id: string; name: string }; area: { id: string; name: string }; validFrom: string; validUntil: string | null; revokedAt: string | null; status: TerritoryStatus }
export interface Affiliation { id: string; parent: { id: string; name: string }; validFrom: string; validUntil: string | null }
export interface Page<T> { items: T[]; page: number; hasNext: boolean }
export const organizationTypes: Record<OrganizationType, string> = { MINISTRY: 'Ministarstvo', FEDERATION: 'Savez', ASSOCIATION: 'Udruženje' }
export class ApiError extends Error {
  /** `problem` is the server's problem document, for errors that carry more than a message. */
  constructor(message: string, public status: number, public reauthenticate = false, public problem: Record<string, unknown> = {}) { super(message) }
}
export function adminRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/admin', context, path, method, body, signal)
}
/**
 * Every request names the selected role, except those of an account that has none yet (`context` null); writes fetch a CSRF token first and are never retried automatically.
 * `extra` adds headers such as the operation key of a payment.
 */
export async function apiRequest<T>(base: string, context: string | null, path: string, method = 'GET', body?: unknown, signal?: AbortSignal,
  extra: Record<string, string> = {}): Promise<T> {
  const headers: Record<string, string> = { ...extra, ...(context === null ? {} : { 'X-Access-Context': context }), Accept: 'application/json' }
  if (method !== 'GET') {
    const csrfResponse = await send('/api/v1/csrf', { credentials: 'same-origin', cache: 'no-store', signal })
    if (!csrfResponse.ok) throw new ApiError('Sesija je istekla. Prijavite se ponovo.', csrfResponse.status, true)
    const csrf = await csrfResponse.json()
    if (typeof csrf.headerName !== 'string' || typeof csrf.token !== 'string') throw new Error('Zaštita zahtjeva nije dostupna. Osvježite stranicu.')
    headers[csrf.headerName] = csrf.token
    headers['Content-Type'] = 'application/json'
  }
  const response = await send(base + path, { method, headers, credentials: 'same-origin', cache: 'no-store',
    body: body === undefined ? undefined : JSON.stringify(body), signal })
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}))
    throw new ApiError(typeof problem.detail === 'string' ? problem.detail
      : response.status === 401 ? 'Sesija je istekla. Prijavite se ponovo.'
      : response.status === 403 ? 'Pristup je odbijen. Osvježite ovlaštenja ili obnovite prijavu.'
      : 'Zahtjev nije uspio. Provjerite podatke i pokušajte ponovo.', response.status, problem.reauthenticate === true || response.status === 401, problem)
  }
  if (response.status === 204) return undefined as T
  return response.json() as Promise<T>
}
/** A request that never got a response says so in the user's language; a cancelled one stays cancelled. */
async function send(input: string, init: RequestInit): Promise<Response> {
  try { return await fetch(input, init) }
  catch (cause) {
    if (init.signal?.aborted) throw cause
    throw new ApiError('Veza sa serverom nije uspjela. Provjerite mrežu i pokušajte ponovo.', 0)
  }
}
export function dateLabel(value: string | null): string {
  return value ? new Date(value).toLocaleString('sr-Latn-BA', { dateStyle: 'medium', timeStyle: 'short' }) : 'Bez krajnjeg roka'
}
/** Converts a datetime-local value in the device time zone to a UTC instant; an empty field means "not set". */
export function instantOrNull(value: string): string | null {
  if (!value) return null
  const result = new Date(value)
  if (Number.isNaN(result.getTime())) throw new Error('Datum nije ispravan.')
  return result.toISOString()
}
