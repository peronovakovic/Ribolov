import { apiRequest } from './admin'

interface Measurements {
  caughtOn: string
  species: string
  spot: string
  latitude: number | null
  longitude: number | null
  weightKg: number | null
  lengthCm: number | null
  released: boolean
  note: string | null
}
export interface CatchItem extends Measurements {
  id: string
  version: number
  photos: string[]
}
export interface CatchInput extends Measurements {
  version: number | null
  keepPhotos: string[]
  newPhotos: string[]
}
export interface Journal {
  today: string
  years: number[]
  stats: { count: number; released: number; speciesCount: number; totalKg: number | null; heaviestKg: number | null; longestCm: number | null }
  items: CatchItem[]
  page: number
  hasNext: boolean
}

const base = '/api/v1/portal/catches'
export function loadJournal(context: string, year: string, page: number, signal: AbortSignal) {
  return apiRequest<Journal>(base, context, '?page=' + page + (year ? '&year=' + encodeURIComponent(year) : ''), 'GET', undefined, signal)
}
export function saveCatch(context: string, id: string | undefined, data: CatchInput) {
  return apiRequest<CatchItem>(base, context, id ? '/' + encodeURIComponent(id) : '', id ? 'PUT' : 'POST', data)
}
export function deleteCatch(context: string, item: CatchItem) {
  return apiRequest<{ id: string }>(base, context, '/' + encodeURIComponent(item.id) + '?version=' + item.version, 'DELETE')
}
export async function fetchPhoto(context: string, entry: string, id: string, signal: AbortSignal) {
  const response = await fetch(base + '/' + encodeURIComponent(entry) + '/photos/' + encodeURIComponent(id), {
    credentials: 'same-origin', cache: 'no-store', headers: { 'X-Access-Context': context }, signal,
  })
  if (!response.ok || response.headers.get('content-type') !== 'image/jpeg') throw new Error('Fotografija nije dostupna.')
  return response.blob()
}

// Resize locally, apply the camera orientation and send pixels only.
export async function preparePhoto(file: File) {
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type) || file.size > 15 * 1024 * 1024)
    throw new Error('Izaberite JPEG, PNG ili WebP fotografiju do 15 MB.')
  const source = await createImageBitmap(file).catch(() => { throw new Error('Ovu fotografiju nije moguće otvoriti.') })
  try {
    const canvas = document.createElement('canvas')
    const scale = Math.min(1, 1440 / Math.max(source.width, source.height))
    canvas.width = Math.max(1, Math.round(scale * source.width))
    canvas.height = Math.max(1, Math.round(scale * source.height))
    const ctx = canvas.getContext('2d')
    if (!ctx) throw new Error('Obrada fotografije nije dostupna.')
    ctx.fillStyle = '#fff'
    ctx.fillRect(0, 0, canvas.width, canvas.height)
    ctx.drawImage(source, 0, 0, canvas.width, canvas.height)
    for (const quality of [0.86, 0.72, 0.55]) {
      const jpeg = canvas.toDataURL('image/jpeg', quality).split(',')[1]
      if (jpeg && jpeg.length <= 1398100) return jpeg
    }
    throw new Error('Fotografija je prevelika. Izaberite manju sliku.')
  } finally { source.close() }
}
