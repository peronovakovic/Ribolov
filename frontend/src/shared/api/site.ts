import { apiRequest } from './admin'
import type { Duration } from './permits'

/** An active association on the web site; `emblemUpdatedAt` is null while it has no emblem. */
export interface SiteAssociation { id: string; name: string; emblemUpdatedAt: string | null }
/** `until` is null while a ban lasts until further notice. */
export interface SiteBan { from: string; until: string | null; reason: string }
/** An area managed now, or from `managedFrom` when the association takes it over later. */
export interface SiteArea { id: string; name: string; managedFrom: string | null; bans: SiteBan[] }
/** The version offered today, or the next one; `price` in BAM with two decimals, zero for a free permit. */
export interface SiteOffer { productId: string; name: string; duration: Duration; maxDays: number | null; price: string
  exemptionBasis: string | null; membershipRequired: boolean; validFrom: string; validUntil: string | null; terms: string | null
  areas: { id: string; name: string }[] }
/** The membership price in force today, or the next one. */
export interface SiteMembershipPrice { categoryId: string; name: string; amount: string; validFrom: string }
export type SiteAction = { associationId: string; kind: 'permit' | 'membership'; id: string }
export interface Site { id: string; name: string; contactEmail: string | null; contactPhone: string | null; emblemUpdatedAt: string | null
  day: string; areas: SiteArea[]; permits: SiteOffer[]; membership: SiteMembershipPrice[] }

// The site is read without a selected role: any signed-in user sees it, and nothing on it is changed.
export function loadSiteAssociations(search = '', signal?: AbortSignal): Promise<SiteAssociation[]> {
  return apiRequest<SiteAssociation[]>('/api/v1/site/associations', '', search ? '?search=' + encodeURIComponent(search) : '', 'GET', undefined, signal)
}
export function loadSite(id: string, signal?: AbortSignal): Promise<Site> {
  return apiRequest<Site>('/api/v1/site/associations/', '', encodeURIComponent(id), 'GET', undefined, signal)
}
export function siteEmblemUrl(association: { id: string; emblemUpdatedAt: string | null }): string | null {
  return association.emblemUpdatedAt
    ? '/api/v1/site/associations/' + encodeURIComponent(association.id) + '/emblem?v=' + encodeURIComponent(association.emblemUpdatedAt) : null
}
