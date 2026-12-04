import type { Role } from './access'
import { apiRequest } from './admin'

export type IdentityStatus = 'UNVERIFIED' | 'VERIFIED'
export type VerificationMethod = 'ID_CARD' | 'PASSPORT' | 'DRIVING_LICENCE' | 'OTHER'
/** `birthDate` is a calendar date (YYYY-MM-DD), never an instant; `residenceCountry` is ISO 3166-1 alpha-2 or null when unknown. */
export interface Person { id: string; version: number; firstName: string; lastName: string; birthDate: string; residenceCountry: string | null; email: string | null; phone: string | null; identityStatus: IdentityStatus }
export interface IdentityCheck { id: string; method: VerificationMethod; verifiedAt: string; verifiedBy: string; note: string | null }
export interface PersonDetails { person: Person; registeredAt: string; registeredBy: string; verifications: IdentityCheck[] }
export interface PersonEvent { id: string; occurredAt: string; action: string; actor: string; actorRole: Role; reason: string | null; previousFirstName: string | null; previousLastName: string | null; previousBirthDate: string | null }

export const identityStatuses: Record<IdentityStatus, string> = { UNVERIFIED: 'Nije potvrđen', VERIFIED: 'Potvrđen' }
export const verificationMethods: Record<VerificationMethod, string> = { ID_CARD: 'Lična karta', PASSPORT: 'Pasoš', DRIVING_LICENCE: 'Vozačka dozvola', OTHER: 'Drugi način' }
export const personActions: Record<string, string> = { PERSON_REGISTERED: 'Unos osobe', PERSON_UPDATED: 'Izmjena podataka', IDENTITY_VERIFIED: 'Potvrda identiteta' }

export function peopleRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/people', context, path, method, body, signal)
}
/** Formats a calendar date without passing through a time zone, so the day never shifts. */
export function calendarDate(value: string | null): string {
  const parts = value?.match(/^(\d{4})-(\d{2})-(\d{2})$/)
  return parts ? `${parts[3]}.${parts[2]}.${parts[1]}.` : '—'
}
