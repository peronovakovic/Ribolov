import { apiRequest } from './admin'
import type { Verdict } from './issuedPermits'

/**
 * What the person showed (KON-03). PERMIT is a permit the system knows, UNKNOWN_NUMBER a number that the association has
 * not issued, OLD_DOCUMENT a paper permit from before the system.
 */
export type InspectionDocument = 'PERMIT' | 'UNKNOWN_NUMBER' | 'OLD_DOCUMENT' | 'NOT_PRESENTED'
export type NumberSource = 'QR' | 'TYPED'
export type Finding = 'NO_IRREGULARITY' | 'IRREGULARITY' | 'INCONCLUSIVE'
export type Irregularity = 'NO_VALID_PERMIT' | 'ANOTHERS_PERMIT' | 'PLACE_NOT_ALLOWED' | 'GEAR_OR_METHOD' | 'CATCH' | 'OTHER'
export type SupplementKind = 'SUPPLEMENT' | 'ADMINISTRATIVE_NOTE'
/** `author` is null for a warden, who does not see the staff accounts of the association. */
export interface InspectionSupplement { id: string; kind: SupplementKind; author: string | null; text: string; addedAt: string }
/** `number` is what the person showed, also when the association has not issued it. A saved inspection never changes. */
export interface Inspection { id: string; recordedAt: string; inspector: string; area: { id: string; name: string }; locationMethod: 'MANUAL'
  document: InspectionDocument; number: string | null; numberSource: NumberSource | null; permit: { id: string; number: string; holder: string } | null
  verdict: Verdict | null; checkedAt: string | null; finding: Finding; irregularity: Irregularity | null; note: string | null
  supplements: InspectionSupplement[] }
/** What an inspection is about, as the check left it. `verdict` and `checkedAt` repeat the answer of the server exactly. */
export interface InspectionSubject { areaId: string; document: InspectionDocument; number: string | null; numberSource: NumberSource | null
  checkedAt: string | null; verdict: Verdict | null }
export interface SaveInspection extends InspectionSubject { id: string; finding: Finding; irregularity: Irregularity | null; note: string | null }

export const documents: Record<InspectionDocument, string> = { PERMIT: 'Provjerena dozvola', UNKNOWN_NUMBER: 'Broj nije pronađen u evidenciji',
  OLD_DOCUMENT: 'Stari papirni dokument', NOT_PRESENTED: 'Dozvola nije predočena' }
export const findings: Record<Finding, string> = { NO_IRREGULARITY: 'Bez nepravilnosti', IRREGULARITY: 'Uočena nepravilnost',
  INCONCLUSIVE: 'Nije moguće potvrditi' }
export const irregularities: Record<Irregularity, string> = { NO_VALID_PERMIT: 'Ribolov bez važeće dozvole', ANOTHERS_PERMIT: 'Tuđa ili izmijenjena dozvola',
  PLACE_NOT_ALLOWED: 'Ribolov u zabrani ili van područja dozvole', GEAR_OR_METHOD: 'Nedozvoljen pribor ili način ribolova',
  CATCH: 'Ulov: vrsta, mjera ili količina', OTHER: 'Drugo' }
export const supplementKinds: Record<SupplementKind, string> = { SUPPLEMENT: 'Dopuna ribočuvara', ADMINISTRATIVE_NOTE: 'Napomena administratora' }

export function inspectionsRequest<T>(context: string, path = '', method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/inspections', context, path, method, body, signal)
}
