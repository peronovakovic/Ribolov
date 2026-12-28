import { apiRequest } from './admin'
import { calendarDate } from './people'
import { portalTime } from './portal'

export const notices = { CLOSED_SEASON: 'Lovostaj', SEASON_OPENING: 'Otvaranje sezone', COMPETITION: 'Takmičenje' }
export const kinds = { ...notices, BAN: 'Potpuna zabrana' }
export type NoticeKind = keyof typeof notices
export interface Notice {
  id: string; version: number; kind: NoticeKind; title: string; firstDay: string; lastDay: string
  startsAt: string | null; details: string | null
}
export interface Entry extends Omit<Notice, 'version' | 'kind' | 'lastDay'> {
  kind: keyof typeof kinds; lastDay: string | null; until: string | null
  areaId: string; area: string; association: string
}
export interface FishingMonth { month: string; today: string; items: Entry[] }

export function loadCalendar(month: string, signal: AbortSignal) {
  return apiRequest<FishingMonth>('/api/v1/site/calendar', null, month ? '?month=' + encodeURIComponent(month) : '', 'GET', undefined, signal)
}

export function eventPeriod(event: Entry | Notice) {
  if (event.kind === 'BAN' && event.startsAt)
    return portalTime(event.startsAt) + (event.until ? ' – ' + portalTime(event.until) : ' · do daljnjeg')
  if (event.startsAt) return portalTime(event.startsAt)
  return calendarDate(event.firstDay) + (event.lastDay === event.firstDay ? '' : ' – ' + calendarDate(event.lastDay))
}
