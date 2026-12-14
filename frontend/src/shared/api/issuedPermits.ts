import { apiRequest } from './admin'
import type { IdentityStatus } from './people'
import type { Duration } from './permits'

/** DOZ-10: the state of a permit now. A revoked permit is REVOKED whatever its period; the others follow from the period. */
export type PermitState = 'UPCOMING' | 'VALID' | 'EXPIRED' | 'REVOKED'
/** PRO-01: the outcome of a check for the chosen area and moment. */
export type Verdict = 'VALID' | 'VALID_AREA_NOT_CHOSEN' | 'NOT_COVERED' | 'FISHING_BANNED' | 'NOT_YET_VALID' | 'EXPIRED' | 'REVOKED'
export type Coverage = 'COVERED' | 'NOT_COVERED' | 'NOT_CHOSEN'
export interface PermitArea { id: string; name: string }
/** The person as kept now, for identification; `holder` of the permit is the name at issue. */
export interface PermitPerson { id: string; firstName: string; lastName: string; birthDate: string; identityStatus: IdentityStatus }
export interface PermitProductView { id: string; versionId: string; name: string; duration: Duration; areas: PermitArea[] }
/** The period is [startsAt, endsAt); `amount` is a decimal string in BAM. */
export interface PermitView { id: string; number: string; state: PermitState; holder: string; person: PermitPerson; product: PermitProductView
  startsAt: string; endsAt: string; amount: string; issuedAt: string; revokedAt: string | null }
/** A permit of the same chain of replacements (DOZ-12). */
export interface PermitLink { id: string; number: string }
/** `replaces` is the permit this one replaced, `replacedBy` the one that replaced it. */
export interface PermitDetails { permit: PermitView; requestId: string; issuedBy: string; revokedBy: string | null; revocationReason: string | null
  terms: string | null; replaces: PermitLink | null; replacedBy: PermitLink | null }
/** `until` is null while a ban lasts until further notice. */
export interface PermitBan { area: PermitArea; from: string; until: string | null; reason: string }
/**
 * The document with its state now, the verdict for `area` at `at` with its explanation, the coverage, the bans in effect
 * then, and `checkedAt`, the time of the server's data. Without an area the bans are those in the coverage of the permit.
 */
export interface PermitCheck { permit: PermitView; revokedBy: string | null; revocationReason: string | null; at: string; area: PermitArea | null
  verdict: Verdict; message: string; coverage: Coverage; bans: PermitBan[]; checkedAt: string }

export const permitStates: Record<PermitState, string> = { UPCOMING: 'Buduća', VALID: 'Važeća', EXPIRED: 'Istekla', REVOKED: 'Opozvana' }
export const verdicts: Record<Verdict, string> = { VALID: 'Važi', VALID_AREA_NOT_CHOSEN: 'Aktivna, lokacija nije potvrđena',
  NOT_COVERED: 'Ne pokriva područje', FISHING_BANNED: 'Ribolov zabranjen', NOT_YET_VALID: 'Još ne važi', EXPIRED: 'Istekla', REVOKED: 'Opozvana' }
export const coverages: Record<Coverage, string> = { COVERED: 'Područje je obuhvaćeno dozvolom', NOT_COVERED: 'Područje nije obuhvaćeno dozvolom',
  NOT_CHOSEN: 'Područje nije izabrano' }

export function issuedPermitsRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/permits', context, path, method, body, signal)
}
