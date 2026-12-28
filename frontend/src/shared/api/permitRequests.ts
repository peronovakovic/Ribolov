import { apiRequest } from './admin'
import type { ObligationState, PaymentMethod } from './billing'
import { calendarDate, type IdentityStatus } from './people'
import type { Duration, Purpose } from './permits'

/**
 * SUBMITTED to APPROVED to ISSUED; a submitted request may be REJECTED, and a submitted or unpaid approved one CANCELLED.
 * An approved one that was not paid by its due time is EXPIRED: it is issued if the payment was made in time and only
 * recorded later. One whose money was returned is CLOSED_WITHOUT_ISSUE.
 */
export type RequestStatus = 'SUBMITTED' | 'APPROVED' | 'ISSUED' | 'REJECTED' | 'CANCELLED' | 'EXPIRED' | 'CLOSED_WITHOUT_ISSUE'
/** Who entered the request: the association's staff, or the angler in the portal. */
export type RequestChannel = 'STAFF' | 'PORTAL'
/** UPL-07: a refund is REQUESTED, then APPROVED and EXECUTED, or REJECTED. */
export type RefundStatus = 'REQUESTED' | 'APPROVED' | 'EXECUTED' | 'REJECTED'
/** ON_DATE starts at midnight of the first day; AT_ISSUE, for a permit from today, starts when it is issued. */
export type StartMode = 'ON_DATE' | 'AT_ISSUE'
export interface RequestPerson { id: string; firstName: string; lastName: string; birthDate: string }
/** The product as the version the request was entered under: its name, duration and coverage. */
export interface RequestProduct { id: string; versionId: string; name: string; purpose: Purpose; duration: Duration; membershipRequired: boolean
  areas: { id: string; name: string }[] }
/**
 * `firstDay` and `lastDay` are business dates, the last day included; `endsAt` is the instant after it. `payment` is the
 * state of the obligation, null before approval. `amount` is a decimal string in BAM. `permitNumber` is the latest permit
 * of the request and `permitRevoked` says that it was revoked; the request stays ISSUED. `refund` is the state of the
 * latest refund of its payment, null if none was asked.
 */
export interface PermitRequestView { id: string; version: number; person: RequestPerson; product: RequestProduct; status: RequestStatus
  startMode: StartMode; firstDay: string; lastDay: string; endsAt: string; amount: string; payment: ObligationState | null
  paymentDueAt: string | null; permitNumber: string | null; permitRevoked: boolean; refund: RefundStatus | null; submittedAt: string
  channel: RequestChannel; expiredAt: string | null }
export interface PermitPayment { id: string; method: PaymentMethod; amount: string; collectedOn: string; reference: string; note: string | null
  recordedBy: string; recordedAt: string; reversedAt: string | null; reversedBy: string | null; reversalReason: string | null }
/** The full refund of a payment; the decision and payout fields are null until that step. paidOn is a business date. */
export interface Refund { id: string; version: number; paymentId: string; amount: string; status: RefundStatus; reason: string
  requestedBy: string; requestedAt: string; decidedBy: string | null; decidedAt: string | null; rejectionReason: string | null
  method: PaymentMethod | null; paidOn: string | null; reference: string | null; executedBy: string | null; executedAt: string | null }
export interface Settlement { state: ObligationState; dueDate: string; decisionReason: string | null; payments: PermitPayment[]; refunds: Refund[] }
/** The issued permit; the holder is the name at the time of issue. The revocation fields are null while it is not revoked. */
export interface IssuedPermit { id: string; number: string; holder: string; startsAt: string; endsAt: string; issuedAt: string; issuedBy: string
  revokedAt: string | null; revokedBy: string | null; revocationReason: string | null }
/**
 * `permit` is the latest permit of the request and `earlierPermits` the ones it replaced, newest first. `blockers` say why
 * a submitted request cannot be approved, or an approved one issued, right now. `possibleDuplicates` are other people of
 * the association with the same name and birth date as an applicant who opened the profile in the portal.
 */
export interface PermitRequestDetails { request: PermitRequestView; submittedBy: string; approvedBy: string | null; approvedAt: string | null
  closedBy: string | null; closedAt: string | null; closeReason: string | null; exemptionBasis: string | null; terms: string | null
  settlement: Settlement | null; permit: IssuedPermit | null; earlierPermits: IssuedPermit[]; blockers: string[]
  identityStatus: IdentityStatus; possibleDuplicates: RequestPerson[] }
/** A paid request without a permit; `paidOn` is the business date of the payment, null for a free one. */
export interface Unissued { request: PermitRequestView; paidOn: string | null; daysWaiting: number; blockers: string[] }
/** What a request would be before it is entered. */
export interface Quote { person: RequestPerson; product: RequestProduct; startMode: StartMode; firstDay: string; lastDay: string; endsAt: string
  amount: string; exemptionBasis: string | null; terms: string | null }

export const requestStatuses: Record<RequestStatus, string> = { SUBMITTED: 'Podnesen', APPROVED: 'Odobren', ISSUED: 'Dozvola izdata',
  REJECTED: 'Odbijen', CANCELLED: 'Otkazan', EXPIRED: 'Istekao', CLOSED_WITHOUT_ISSUE: 'Zatvoren bez izdavanja' }
export const refundStatuses: Record<RefundStatus, string> = { REQUESTED: 'Povrat zatražen', APPROVED: 'Povrat odobren',
  EXECUTED: 'Povrat izvršen', REJECTED: 'Povrat odbijen' }
export const paymentStates: Record<ObligationState, string> = { UNSETTLED: 'Čeka uplatu', SETTLED: 'Plaćeno', EXEMPTED: 'Besplatna', CLOSED: 'Zatvoreno' }

/** `operationKey` is sent with a payment, so that a repeated submission returns the payment already recorded. */
export function permitRequestsRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal, operationKey?: string): Promise<T> {
  return apiRequest<T>('/api/v1/permit-requests', context, path, method, body, signal, operationKey ? { 'Idempotency-Key': operationKey } : {})
}
/** A permit from today starts when it is issued; a later one at midnight of its first day. The last day is included. */
export function requestPeriod(item: Pick<PermitRequestView, 'startMode' | 'firstDay' | 'lastDay'>): string {
  const days = item.firstDay === item.lastDay ? calendarDate(item.firstDay) : calendarDate(item.firstDay) + ' – ' + calendarDate(item.lastDay)
  return item.startMode === 'AT_ISSUE' ? days + ', od izdavanja' : days
}
