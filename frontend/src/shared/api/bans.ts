import { apiRequest } from './admin'
import { shiftDate } from './membership'
import { calendarDate } from './people'
import { businessDay } from './permits'
import type { CoverageArea } from './permits'

export type BanState = 'SCHEDULED' | 'ACTIVE' | 'ENDED' | 'LIFTED' | 'WITHDRAWN'
/**
 * Moments are UTC instants. `endsAt` is the planned end, null until further notice. `effectiveUntil` is when the ban
 * stops having effect: when it was lifted, its planned end, or the end of the association's jurisdiction over the area.
 */
export interface FishingBan { id: string; version: number; area: { id: string; name: string }; state: BanState; startsAt: string
  endsAt: string | null; effectiveUntil: string | null; endsWithJurisdiction: boolean; reason: string; createdBy: string; createdAt: string
  liftedAt: string | null; liftedBy: string | null; liftReason: string | null }
/** An area the association manages now or later, with the periods of that jurisdiction as instants. */
export type BanArea = CoverageArea

export const banStates: Record<BanState, string> = { SCHEDULED: 'Zakazana', ACTIVE: 'Na snazi', ENDED: 'Istekla', LIFTED: 'Ukinuta',
  WITHDRAWN: 'Povučena prije početka' }

export function banRequest<T>(context: string, path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  return apiRequest<T>('/api/v1/fishing-bans', context, path, method, body, signal)
}

function localTime(instant: string): string {
  return new Intl.DateTimeFormat('en-GB', { timeZone: 'Europe/Sarajevo', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(new Date(instant))
}
/** A ban starting at local midnight starts with that day; any other start reads with its time. */
export function startLabel(instant: string): string {
  const time = localTime(instant)
  return calendarDate(businessDay(instant)) + (time === '00:00' ? '' : ' u ' + time)
}
/** A ban ending at local midnight lasts through the day before; any other end reads with its time. */
export function endLabel(instant: string | null): string {
  if (!instant) return 'do daljnjeg'
  const time = localTime(instant)
  return time === '00:00' ? 'zaključno s ' + calendarDate(shiftDate(businessDay(instant), -1)) : 'do ' + calendarDate(businessDay(instant)) + ' u ' + time
}
export function periodLabel(ban: Pick<FishingBan, 'startsAt' | 'endsAt'>): string {
  return 'od ' + startLabel(ban.startsAt) + ' ' + endLabel(ban.endsAt)
}
