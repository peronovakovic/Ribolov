import type { Role } from './access'
import { apiRequest } from './admin'
import type { MembershipStatus } from './membership'

/** UNSETTLED is owed, SETTLED is paid in full, EXEMPTED and CLOSED are decisions of the association administrator. */
export type ObligationState = 'UNSETTLED' | 'SETTLED' | 'EXEMPTED' | 'CLOSED'
export type PaymentMethod = 'CASH' | 'BANK_TRANSFER'
/**
 * The membership fee owed for one approved membership. `amount` is a decimal string in BAM; dates are calendar dates.
 * The membership period is [startDate, endDate). `activeMembership` means that today the membership is approved, its period
 * runs and the fee is paid or the member is exempted.
 */
export interface Obligation { id: string; version: number; person: { id: string; firstName: string; lastName: string; birthDate: string }
  membership: { id: string; category: string; startDate: string; endDate: string; status: MembershipStatus }
  amount: string; dueDate: string; state: ObligationState; overdue: boolean; exemptionAllowed: boolean; activeMembership: boolean }
/** A reversed payment keeps its data; the reversal fields are null otherwise. */
export interface Payment { id: string; version: number; method: PaymentMethod; amount: string; collectedOn: string; reference: string; note: string | null
  recordedBy: string; recordedByRole: Role; recordedAt: string; reversedAt: string | null; reversedBy: string | null; reversalReason: string | null }
/** The decision fields are null unless the administrator exempted the member or closed the obligation. */
export interface ObligationDetails { obligation: Obligation; createdAt: string; decidedAt: string | null; decidedBy: string | null
  decisionReason: string | null; payments: Payment[] }

export const obligationStates: Record<ObligationState, string> = { UNSETTLED: 'Neizmirena', SETTLED: 'Izmirena', EXEMPTED: 'Oslobođen plaćanja', CLOSED: 'Zatvorena' }
export const paymentMethods: Record<PaymentMethod, string> = { CASH: 'Gotovina', BANK_TRANSFER: 'Bankovni prenos' }

/** `operationKey` is sent with a payment, so that a repeated submission returns the payment already recorded. */
export function obligationRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal, operationKey?: string): Promise<T> {
  return apiRequest<T>('/api/v1/obligations', context, path, method, body, signal, operationKey ? { 'Idempotency-Key': operationKey } : {})
}
/** A new key for one payment form; the browser offers `randomUUID` only on HTTPS and localhost, so random bytes are the fallback. */
export function newOperationKey(): string {
  if (typeof crypto.randomUUID === 'function') return crypto.randomUUID()
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 0x0f) | 0x40; bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
  return hex.slice(0, 8) + '-' + hex.slice(8, 12) + '-' + hex.slice(12, 16) + '-' + hex.slice(16, 20) + '-' + hex.slice(20)
}
/** The current day by the business date, not by the device time zone. */
export function businessToday(): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Europe/Sarajevo', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date())
}
