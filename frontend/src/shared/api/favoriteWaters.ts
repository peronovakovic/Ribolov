import { apiRequest } from './admin'

const base = '/api/v1/portal/favorite-waters'

export function loadFavoriteWaters(context: string, signal: AbortSignal) {
  return apiRequest<string[]>(base, context, '', 'GET', undefined, signal)
}

export function setFavoriteWater(context: string, area: string, favorite: boolean) {
  return apiRequest<void>(base, context, '/' + encodeURIComponent(area), favorite ? 'PUT' : 'DELETE')
}
