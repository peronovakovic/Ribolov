import { apiRequest } from './admin'
import type { PermitBan, PermitLink, PermitView } from './issuedPermits'
import type { IdentityStatus } from './people'
import type { ObligationState } from './billing'
import type { MembershipStatus } from './membership'
import type { RefundStatus, RequestProduct, RequestStatus, StartMode } from './permitRequests'

/** The person as the association keeps them now; a permit carries the holder's name at issue. */
export interface PortalHolder { firstName: string; lastName: string; birthDate: string; identityStatus: IdentityStatus }
/**
 * One permit of the angler, with its issuer and terms. `bans` are those in its coverage from now, or from its start, to
 * its end, for a permit that is valid or has not started.
 */
export interface OwnPermit { permit: PermitView; issuer: string; terms: string | null; revocationReason: string | null
  replaces: PermitLink | null; replacedBy: PermitLink | null; bans: PermitBan[] }
/** `holder` is null while the account represents no person, and then there are no permits. */
export interface OwnPermits { holder: PortalHolder | null; permits: OwnPermit[]; checkedAt: string }

/** DOZ-13: the angler's own permits, the latest issued first, for the angler role `context`. */
export function loadOwnPermits(context: string, signal?: AbortSignal): Promise<OwnPermits> {
  return apiRequest<OwnPermits>('/api/v1/portal/permits', context, '', 'GET', undefined, signal)
}

/** What a person states about themselves; the association confirms the identity later. */
export interface NewProfile { firstName: string; lastName: string; birthDate: string; residenceCountry: string; phone: string | null }
export interface Profile { firstName: string; lastName: string; birthDate: string; residenceCountry: string; email: string | null
  phone: string | null; identityStatus: IdentityStatus }
/** `lastDay` is sent only for a permit of a chosen range of days. */
export interface OwnPeriod { productId: string; firstDay: string; lastDay: string | null }
/** What the angler's request would be, before it is sent. */
export interface OwnQuote { organizationId: string; organizationName: string; product: RequestProduct; startMode: StartMode; firstDay: string
  lastDay: string; endsAt: string; amount: string; exemptionBasis: string | null; terms: string | null; identityStatus: IdentityStatus }
/** One request of the angler; `paymentInstructions` is there only while the payment is awaited and the association wrote it. */
export interface OwnRequest { id: string; version: number; organizationId: string; organizationName: string; product: RequestProduct
  status: RequestStatus; startMode: StartMode; firstDay: string; lastDay: string; endsAt: string; amount: string
  payment: ObligationState | null; paymentDueAt: string | null; paymentInstructions: string | null; contactEmail: string | null
  contactPhone: string | null; permitNumber: string | null; refund: RefundStatus | null; submittedAt: string; approvedAt: string | null
  expiredAt: string | null; closedAt: string | null; closeReason: string | null; terms: string | null; withdrawable: boolean }
/** `identityStatus` is null while the account has no angler profile. */
export interface OwnRequests { identityStatus: IdentityStatus | null; requests: OwnRequest[] }

/** Opens the angler profile of the signed-in account, which gets the angler role by it, so no role is named here. */
export function openProfile(profile: NewProfile): Promise<Profile> {
  return apiRequest<Profile>('/api/v1/portal/profile', null, '', 'POST', profile)
}
export function loadOwnRequests(context: string, signal?: AbortSignal): Promise<OwnRequests> {
  return apiRequest<OwnRequests>('/api/v1/portal/permit-requests', context, '', 'GET', undefined, signal)
}
export function loadOwnRequest(context: string, id: string, signal: AbortSignal): Promise<OwnRequest> {
  return apiRequest<OwnRequest>('/api/v1/portal/permit-requests', context, '/' + encodeURIComponent(id), 'GET', undefined, signal)
}
export function previewOwnRequest(context: string, period: OwnPeriod, signal?: AbortSignal): Promise<OwnQuote> {
  return apiRequest<OwnQuote>('/api/v1/portal/permit-requests', context, '/preview', 'POST', period, signal)
}
export function sendOwnRequest(context: string, period: OwnPeriod, productVersionId: string): Promise<OwnRequest> {
  return apiRequest<OwnRequest>('/api/v1/portal/permit-requests', context, '', 'POST', { ...period, productVersionId })
}
export function withdrawOwnRequest(context: string, request: Pick<OwnRequest, 'id' | 'version'>): Promise<OwnRequest> {
  return apiRequest<OwnRequest>('/api/v1/portal/permit-requests', context, '/' + encodeURIComponent(request.id) + '/withdraw', 'POST', { version: request.version })
}

export interface OwnMembership {
  id: string; version: number; organizationId: string; organizationName: string; category: string
  startDate: string; endDate: string; status: MembershipStatus; active: boolean; amount: string
  payment: ObligationState | null; dueDate: string | null; paidOn: string | null; contactEmail: string | null
  contactPhone: string | null; canVisit: boolean; withdrawable: boolean; memberNumber: string | null
}
export type CardStatus = 'ACTIVE' | 'INACTIVE' | 'UPCOMING' | 'EXPIRED' | 'SUSPENDED' | 'TERMINATED'
export const cardStatusLabels: Record<CardStatus, string> = {
  ACTIVE: 'Aktivno', INACTIVE: 'Neaktivno', UPCOMING: 'Još nije počelo',
  EXPIRED: 'Isteklo', SUSPENDED: 'Suspendovano', TERMINATED: 'Prekinuto'
}
export interface MembershipCardData {
  holder: string; organizationName: string; memberNumber: string; category: string
  startDate: string; endDate: string; status: CardStatus; generatedAt: string
}
export interface OwnMemberships { hasProfile: boolean; today: string; memberships: OwnMembership[] }
export interface MembershipSelection { categoryId: string; year: number }
export interface MembershipQuote {
  organizationName: string; category: string; startDate: string; endDate: string; feeId: string; feeVersion: number; amount: string
}
type MembershipResult = Pick<OwnMembership, 'id' | 'version' | 'status'>
const memberships = '/api/v1/portal/memberships'
export function loadOwnMemberships(context: string, signal: AbortSignal) {
  return apiRequest<OwnMemberships>(memberships, context, '', 'GET', undefined, signal)
}
export function loadMembershipCard(context: string, id: string, signal: AbortSignal) {
  return apiRequest<MembershipCardData>(memberships, context, '/' + encodeURIComponent(id) + '/card', 'GET', undefined, signal)
}
export function previewMembership(context: string, selection: MembershipSelection) {
  return apiRequest<MembershipQuote>(memberships, context, '/preview', 'POST', selection)
}
export function requestMembership(context: string, selection: MembershipSelection, quote: MembershipQuote, note: string) {
  return apiRequest<MembershipResult>(memberships, context, '', 'POST',
    { ...selection, feeId: quote.feeId, feeVersion: quote.feeVersion, note: note.trim() || null })
}
export function withdrawMembership(context: string, item: OwnMembership) {
  return apiRequest<MembershipResult>(memberships, context, '/' + encodeURIComponent(item.id) + '/withdraw', 'POST', { version: item.version })
}

const sarajevo = new Intl.DateTimeFormat('sr-Latn-BA', { timeZone: 'Europe/Sarajevo', dateStyle: 'medium', timeStyle: 'short' })
export function portalTime(value: string): string { return sarajevo.format(new Date(value)) }

export type NotificationKind = 'REQUEST_APPROVED' | 'REQUEST_REJECTED' | 'REQUEST_EXPIRED' | 'PERMIT_PAID'
  | 'PERMIT_ISSUED' | 'PERMIT_REVOKED' | 'PERMIT_EXPIRED' | 'MEMBERSHIP_APPROVED' | 'MEMBERSHIP_REJECTED' | 'MEMBERSHIP_PAID'
  | 'BAN_PUBLISHED' | 'BAN_LIFTED' | 'BAN_WITHDRAWN'
export interface PortalNotification {
  id: string; kind: NotificationKind; targetId: string; organizationName: string; subject: string; occurredAt: string; read: boolean
}
export interface Inbox { unread: number; items: PortalNotification[] }
const notifications = '/api/v1/portal/notifications'
export function loadInbox(context: string, signal: AbortSignal) {
  return apiRequest<Inbox>(notifications, context, '', 'GET', undefined, signal)
}
export function markNotificationsRead(context: string, ids: string[], signal: AbortSignal) {
  return apiRequest<Inbox>(notifications, context, '/read', 'POST', { ids }, signal)
}
