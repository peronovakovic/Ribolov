import { apiRequest } from './admin'
import { shiftDate } from './membership'
import { calendarDate } from './people'

export type Purpose = 'STANDARD' | 'TOURIST'
export type Duration = 'DAY' | 'DATE_RANGE' | 'CALENDAR_YEAR'
export type VersionState = 'DRAFT' | 'UPCOMING' | 'CURRENT' | 'PAST'
export type ProductState = 'DRAFT' | 'UPCOMING' | 'OFFERED' | 'NOT_OFFERED' | 'RETIRED'
/**
 * Dates are business dates in Europe/Sarajevo (YYYY-MM-DD). `validUntil` and `effectiveUntil` are the first days that
 * are no longer offered, null when open-ended; `effectiveUntil` also ends where the next published version starts.
 * `price` is a decimal string in BAM; a free permit (0.00) names the basis of the exemption.
 */
export interface ProductVersion { id: string; version: number; state: VersionState; name: string; purpose: Purpose; membershipRequired: boolean
  price: string; exemptionBasis: string | null; duration: Duration; maxDays: number | null; validFrom: string; validUntil: string | null
  effectiveUntil: string | null; terms: string | null; areas: { id: string; name: string }[]; createdBy: string; createdAt: string
  publishedBy: string | null; publishedAt: string | null }
/** Published versions by their first day, then the draft, which only the administrator sees. */
export interface PermitProduct { id: string; version: number; name: string; state: ProductState; createdAt: string; createdBy: string
  retiredAt: string | null; retiredBy: string | null; versions: ProductVersion[] }
/** An area the association manages now or later, with the periods of that jurisdiction as instants. */
export interface CoverageArea { id: string; name: string; jurisdictions: { validFrom: string; validUntil: string | null }[] }

export const purposes: Record<Purpose, string> = { STANDARD: 'Standardna', TOURIST: 'Turistička' }
export const durations: Record<Duration, string> = { DAY: 'Dnevna', DATE_RANGE: 'Za raspon datuma', CALENDAR_YEAR: 'Za kalendarsku godinu' }
export const versionStates: Record<VersionState, string> = { DRAFT: 'Nacrt', UPCOMING: 'Najavljena', CURRENT: 'Važi danas', PAST: 'Istekla' }
export const productStates: Record<ProductState, string> = { DRAFT: 'Nacrt', UPCOMING: 'Najavljen', OFFERED: 'U prodaji', NOT_OFFERED: 'Nije u ponudi',
  RETIRED: 'Povučen iz prodaje' }

export function permitRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/permit-products', context, path, method, body, signal)
}
/** The business date of an instant, by which offers start and end. */
export function businessDay(instant: Date | string): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Europe/Sarajevo', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date(instant))
}
export function durationLabel(version: Pick<ProductVersion, 'duration' | 'maxDays'>): string {
  return version.duration === 'DATE_RANGE' ? 'Za raspon do ' + version.maxDays + ' dana' : durations[version.duration]
}
/** The periods in which the association manages an area; the last day is the one before a period ends, because periods end at the start of a day. */
export function jurisdictionNote(area: Pick<CoverageArea, 'jurisdictions'>, today: string): string {
  return 'Nadležnost udruženja ' + area.jurisdictions.map(item => {
    const first = businessDay(item.validFrom), last = item.validUntil ? shiftDate(businessDay(item.validUntil), -1) : ''
    return (first > today ? 'od ' + calendarDate(first) + ' ' : '') + (last ? 'do ' + calendarDate(last) : 'bez krajnjeg roka')
  }).join('; ')
}
/** An offer reads as its first and last day; the API keeps the first day that is no longer offered. */
export function offerLabel(firstDay: string, end: string | null): string {
  return 'od ' + calendarDate(firstDay) + (end ? ' do ' + calendarDate(shiftDate(end, -1)) : ', bez krajnjeg roka')
}
