import { apiRequest } from './admin'
import type { PermitBan, PermitLink, PermitView } from './issuedPermits'
import type { IdentityStatus } from './people'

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
