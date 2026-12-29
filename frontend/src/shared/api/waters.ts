import type { SiteAction, SiteBan, SiteOffer } from './site'

export const waterKinds = { RIVER: 'Rijeka', LAKE: 'Jezero', REVIR: 'Revir', OTHER: 'Ostalo' }
export type WaterKind = keyof typeof waterKinds
export interface Location { latitude: number | null; longitude: number | null }
export interface AreaGuide extends Location {
  version: number | null; title: string; kind: WaterKind | null; directions: string | null; rules: string | null; published: boolean
}
export interface Water extends Location { id: string; title: string; kind: WaterKind; area: string; association: string }
export interface WaterPage { items: Water[]; page: number; hasNext: boolean }
export interface WaterDetail {
  water: Water; directions: string | null; rules: string; associationId: string; contactEmail: string | null
  contactPhone: string | null; checkedAt: string; bans: SiteBan[]; permits: SiteOffer[]
}

export interface ForecastDay {
  day: string; low: number | null; high: number | null; windMax: number | null
  rainMm: number | null; sunrise: string | null; sunset: string | null
}
export interface Gauge {
  source: 'RHMZ' | 'SAVA'; river: string; name: string; distanceKm: number | null
  at: string; levelCm: number; previousAt: string | null; previousCm: number | null; waterC: number | null; delayed: boolean
}
export interface Conditions {
  weather: { at: string; temperature: number; wind: number | null; direction: number | null; days: ForecastDay[] } | null
  stations: Gauge[]; suggested: number | null; unavailable: Gauge['source'][]
}

export async function publicWaters<T>(suffix: string, signal: AbortSignal): Promise<T> {
  const response = await fetch('/api/v1/public/waters' + suffix, { signal, cache: 'no-store', credentials: 'omit' })
  if (response.status === 404) throw new Error('Ova voda više nije dostupna u javnom pregledu.')
  if (!response.ok) throw new Error('Pregled voda trenutno nije dostupan.')
  return response.json()
}

// Only the selected offer crosses the login redirect. Every request is previewed and confirmed after sign-in.
const intent = 'ribolov.water.permit'
export function rememberOffer(action: SiteAction) {
  sessionStorage.setItem(intent, JSON.stringify({ ...action, until: Date.now() + 30 * 60_000 }))
}
export function takeOffer(): SiteAction | undefined {
  try {
    const raw = sessionStorage.getItem(intent)
    if (!raw) return
    sessionStorage.removeItem(intent)
    const action = JSON.parse(raw)
    const uuid = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/i
    if (action.kind === 'permit' && action.until > Date.now() && uuid.test(action.associationId) && uuid.test(action.id))
      return { kind: 'permit', associationId: action.associationId, id: action.id }
  } catch { /* Storage can be unavailable in private browsing. */ }
}
