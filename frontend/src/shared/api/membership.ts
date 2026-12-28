import type { Role } from './access'
import { apiRequest } from './admin'

export type MembershipStatus = 'REQUESTED' | 'APPROVED' | 'SUSPENDED' | 'REJECTED' | 'CANCELLED' | 'TERMINATED'
export type Validity = 'UPCOMING' | 'CURRENT' | 'EXPIRED'
/**
 * A price applies to memberships whose period starts on `validFrom` or later, until `validUntil`, the day the next
 * price takes over (null for the latest one). Dates are calendar dates (YYYY-MM-DD); `amount` is a decimal string in BAM.
 * `used` means that a membership was requested under this price, so the amount is final.
 */
export interface Fee { id: string; version: number; validFrom: string; validUntil: string | null; amount: string; used: boolean; createdBy: string; createdAt: string }
/** `exemptionAllowed` means that the administrator may exempt members of the category from paying the fee. */
/** `regular`: "Redovni član", which every association has and never retires. */
export interface Category { id: string; version: number; name: string; retiredAt: string | null; exemptionAllowed: boolean; regular: boolean; fees: Fee[] }
/** The period is [startDate, endDate): `endDate` is the first day that is not covered. `fee` is the amount the request was made under. */
export interface Membership { id: string; version: number; person: { id: string; firstName: string; lastName: string; birthDate: string }
  category: { id: string; name: string }; startDate: string; endDate: string; status: MembershipStatus; validity: Validity; fee: string }
/** `previousStatus` is null for the request itself. */
export interface MembershipChange { id: string; occurredAt: string; previousStatus: MembershipStatus | null; newStatus: MembershipStatus; actor: string; actorRole: Role; reason: string | null }
/** The member's JMBG and identity card number come only with one membership, never in a list. */
export interface MembershipDetails { membership: Membership; note: string | null; requestedAt: string; requestedBy: string; history: MembershipChange[]; nationalId: string | null; identityCardNumber: string | null; memberNumber: string | null }

export const membershipStatuses: Record<MembershipStatus, string> = { REQUESTED: 'Zahtjev', APPROVED: 'Odobreno', SUSPENDED: 'Suspendovano',
  REJECTED: 'Odbijeno', CANCELLED: 'Otkazano', TERMINATED: 'Prekinuto' }

export function membershipRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/memberships', context, path, method, body, signal)
}
export function categoryRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/membership-categories', context, path, method, body, signal)
}
/** Moves a calendar date by whole days without passing through a time zone; an invalid date gives an empty string. */
export function shiftDate(value: string, days: number): string {
  const parts = value.match(/^(\d{4})-(\d{2})-(\d{2})$/)
  if (!parts) return ''
  const moved = new Date(Date.UTC(Number(parts[1]), Number(parts[2]) - 1, Number(parts[3]) + days))
  return Number.isNaN(moved.getTime()) ? '' : moved.toISOString().slice(0, 10)
}
/**
 * The price list version of a period [firstDay, end): the one in force on its first day or, when the category had no
 * price yet, the first one introduced during the period. Prices arrive ordered by their start.
 */
export function feeOn(category: Category, firstDay: string, end: string): Fee | undefined {
  return [...category.fees].reverse().find(fee => fee.validFrom <= firstDay) ?? category.fees.find(fee => fee.validFrom < end)
}
/** An amount is typed with a decimal comma or point and sent with a point. */
export function amountInput(value: string): string { return value.trim().replace(',', '.') }
export function amountLabel(value: string): string { return value.replace('.', ',') + ' KM' }
/** The current year by the business date, not by the device time zone. */
export function businessYear(): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Europe/Sarajevo', year: 'numeric' }).format(new Date())
}
