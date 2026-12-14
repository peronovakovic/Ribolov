import { apiRequest } from './admin'
import type { ObligationState, PaymentMethod } from './billing'
import { calendarDate } from './people'
import type { Duration, Purpose } from './permits'

/** SUBMITTED to APPROVED to ISSUED; a submitted request may be REJECTED, and a submitted or unpaid approved one CANCELLED. */
export type RequestStatus = 'SUBMITTED' | 'APPROVED' | 'ISSUED' | 'REJECTED' | 'CANCELLED'
/** ON_DATE starts at midnight of the first day; AT_ISSUE, for a permit from today, starts when it is issued. */
export type StartMode = 'ON_DATE' | 'AT_ISSUE'
export interface RequestPerson { id: string; firstName: string; lastName: string; birthDate: string }
/** The product as the version the request was entered under: its name, duration and coverage. */
export interface RequestProduct { id: string; versionId: string; name: string; purpose: Purpose; duration: Duration; membershipRequired: boolean
  areas: { id: string; name: string }[] }
/**
 * `firstDay` and `lastDay` are business dates, the last day included; `endsAt` is the instant after it. `payment` is the
 * state of the obligation, null before approval. `amount` is a decimal string in BAM. `permitRevoked` says that the permit
 * issued on the request was revoked; the request stays ISSUED.
 */
export interface PermitRequestView { id: string; version: number; person: RequestPerson; product: RequestProduct; status: RequestStatus
  startMode: StartMode; firstDay: string; lastDay: string; endsAt: string; amount: string; payment: ObligationState | null
  paymentDueAt: string | null; permitNumber: string | null; permitRevoked: boolean; submittedAt: string }
export interface PermitPayment { id: string; method: PaymentMethod; amount: string; collectedOn: string; reference: string; note: string | null
  recordedBy: string; recordedAt: string; reversedAt: string | null; reversedBy: string | null; reversalReason: string | null }
export interface Settlement { state: ObligationState; dueDate: string; decisionReason: string | null; payments: PermitPayment[] }
/** The issued permit; the holder is the name at the time of issue. The revocation fields are null while it is not revoked. */
export interface IssuedPermit { id: string; number: string; holder: string; startsAt: string; endsAt: string; issuedAt: string; issuedBy: string
  revokedAt: string | null; revokedBy: string | null; revocationReason: string | null }
/** `blockers` say why a submitted request cannot be approved, or an approved one issued, right now. */
export interface PermitRequestDetails { request: PermitRequestView; submittedBy: string; approvedBy: string | null; approvedAt: string | null
  closedBy: string | null; closedAt: string | null; closeReason: string | null; exemptionBasis: string | null; terms: string | null
  settlement: Settlement | null; permit: IssuedPermit | null; blockers: string[] }
/** What a request would be before it is entered. */
export interface Quote { person: RequestPerson; product: RequestProduct; startMode: StartMode; firstDay: string; lastDay: string; endsAt: string
  amount: string; exemptionBasis: string | null; terms: string | null }

export const requestStatuses: Record<RequestStatus, string> = { SUBMITTED: 'Podnesen', APPROVED: 'Odobren', ISSUED: 'Dozvola izdata',
  REJECTED: 'Odbijen', CANCELLED: 'Otkazan' }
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
