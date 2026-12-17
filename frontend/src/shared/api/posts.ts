import { ref } from 'vue'
import { ApiError } from './admin'

// The composer opens from the floating panel at the bottom, wherever the user is; the published post opens the site of its
// association.
export const composerOpen = ref(false)
export const publishedPost = ref<Post>()

export interface PostMedia { id: string; kind: 'IMAGE' | 'VIDEO'; contentType: string; size: number }
/** `own` marks the signed-in user's own post, which they may remove; `authorPhotoUpdatedAt` is null without a photo. */
export interface Post { id: string; associationId: string; associationName: string; authorId: string; authorName: string; authorPhotoUpdatedAt: string | null
  likes: number; liked: boolean; comments: number
  description: string
  createdAt: string; own: boolean; media: PostMedia[] }

export const POST_LIMITS = { files: 10, image: 5 * 1024 * 1024, video: 50 * 1024 * 1024, total: 100 * 1024 * 1024, description: 2000 }
export const POST_TYPES = ['image/png', 'image/jpeg', 'image/webp', 'video/mp4', 'video/webm', 'video/quicktime']

// Posts are read and published without a selected role; the administrator of the marked association removes one in
// their role.
export const POST_PAGE = 50
/**
 * Without `associationId` the posts of every association, for the home page; with `mine` only the user's own, for their
 * profile. `before` continues with earlier ones.
 */
/** The search of associations and users, open in the workspace. */
export const searchOpen = ref(false)
/** Users shown on the site whose name holds the search, at most twenty. */
export async function searchAuthors(search: string, signal?: AbortSignal): Promise<Author[]> {
  return (await send('/api/v1/posts/authors?search=' + encodeURIComponent(search), { signal })).json() as Promise<Author[]>
}
/** How many of the user's own posts are shown, for their profile. */
export async function loadOwnPostCount(): Promise<number> {
  return ((await send('/api/v1/posts/mine/count', {})).json() as Promise<{ posts: number }>).then(body => body.posts)
}
/** The associations whose member a user shown on the site is today; empty for a guest. */
export async function loadMemberships(userId: string, signal?: AbortSignal): Promise<{ id: string; name: string }[]> {
  return (await send('/api/v1/profiles/' + encodeURIComponent(userId) + '/memberships', { signal })).json() as Promise<{ id: string; name: string }[]>
}
/** The public profile of an author open in the workspace; their own name opens the user's own profile instead. */
export const authorOpen = ref<{ id: string; name: string } | null>(null)
/** The public profile of a user with shown posts or comments. */
export interface Author { id: string; name: string; photoUpdatedAt: string | null; posts: number }
export async function loadAuthor(id: string, signal?: AbortSignal): Promise<Author> {
  return (await send('/api/v1/posts/authors/' + encodeURIComponent(id), { signal })).json() as Promise<Author>
}
export function authorProfilePhotoUrl(author: Author): string | null {
  return author.photoUpdatedAt
    ? '/api/v1/posts/authors/' + encodeURIComponent(author.id) + '/photo?v=' + encodeURIComponent(author.photoUpdatedAt) : null
}
export async function loadPosts(filter: { associationId?: string | null; authorId?: string | null; mine?: boolean; before?: string }, signal?: AbortSignal): Promise<Post[]> {
  const query = new URLSearchParams()
  if (filter.associationId) query.set('association', filter.associationId)
  if (filter.authorId) query.set('author', filter.authorId)
  if (filter.mine) query.set('mine', 'true')
  if (filter.before) query.set('before', filter.before)
  const response = await send('/api/v1/posts' + (query.size ? '?' + query : ''), { signal })
  return response.json() as Promise<Post[]>
}
/** The association is required: a post is not published without it. */
export async function publishPost(associationId: string, description: string, files: File[]): Promise<Post> {
  const form = new FormData()
  form.append('association', associationId)
  form.append('description', description)
  for (const file of files) form.append('files', file, file.name)
  const response = await send('/api/v1/posts', { method: 'POST', headers: await csrf(), body: form })
  return response.json() as Promise<Post>
}
/** Without `context` the author removes their own post; with it, the administrator of the association, with a reason. */
export async function removePost(id: string, context?: string, reason?: string): Promise<void> {
  const headers: Record<string, string> = { ...(await csrf()), 'Content-Type': 'application/json' }
  if (context) headers['X-Access-Context'] = context
  await send('/api/v1/posts/' + encodeURIComponent(id) + '/removal', { method: 'POST', headers, body: JSON.stringify({ reason: reason ?? null }) })
}
/** `own` marks the signed-in user's own comment, which they may remove. */
export interface PostComment { id: string; authorId: string; authorName: string; authorPhotoUpdatedAt: string | null; text: string; createdAt: string; own: boolean }
export const COMMENT_MAX = 1000

/** Likes a post, or takes the like back; returns how many likes it has now. */
export async function likePost(id: string, like: boolean): Promise<{ likes: number; liked: boolean }> {
  const response = await send('/api/v1/posts/' + encodeURIComponent(id) + '/like', { method: like ? 'PUT' : 'DELETE', headers: await csrf() })
  return response.json() as Promise<{ likes: number; liked: boolean }>
}
export async function loadComments(postId: string): Promise<PostComment[]> {
  return (await send('/api/v1/posts/' + encodeURIComponent(postId) + '/comments', {})).json() as Promise<PostComment[]>
}
export async function addComment(postId: string, text: string): Promise<PostComment> {
  const response = await send('/api/v1/posts/' + encodeURIComponent(postId) + '/comments', { method: 'POST',
    headers: { ...(await csrf()), 'Content-Type': 'application/json' }, body: JSON.stringify({ text }) })
  return response.json() as Promise<PostComment>
}
/** Without `context` the author removes their own comment; with it, the administrator of the post's association. */
export async function removeComment(postId: string, commentId: string, context?: string): Promise<void> {
  const headers: Record<string, string> = await csrf()
  if (context) headers['X-Access-Context'] = context
  await send('/api/v1/posts/' + encodeURIComponent(postId) + '/comments/' + encodeURIComponent(commentId) + '/removal', { method: 'POST', headers })
}
export function commentPhotoUrl(postId: string, comment: PostComment): string | null {
  return comment.authorPhotoUpdatedAt ? '/api/v1/posts/' + encodeURIComponent(postId) + '/comments/' + encodeURIComponent(comment.id)
    + '/author-photo?v=' + encodeURIComponent(comment.authorPhotoUpdatedAt) : null
}
/** A user who likes a post; `own` marks the signed-in user. */
export interface Liker { id: string; name: string; photoUpdatedAt: string | null; own: boolean }
export async function loadLikers(postId: string): Promise<Liker[]> {
  return (await send('/api/v1/posts/' + encodeURIComponent(postId) + '/likes', {})).json() as Promise<Liker[]>
}
export function likerPhotoUrl(liker: Liker): string | null {
  return liker.photoUpdatedAt
    ? '/api/v1/posts/authors/' + encodeURIComponent(liker.id) + '/photo?v=' + encodeURIComponent(liker.photoUpdatedAt) : null
}
/** "1 sviđanje", "21 sviđanje", otherwise "sviđanja". */
export function likesLabel(count: number): string {
  return count + (count % 10 === 1 && count % 100 !== 11 ? ' sviđanje' : ' sviđanja')
}
export function authorPhotoUrl(post: Post): string | null {
  return post.authorPhotoUpdatedAt
    ? '/api/v1/posts/' + encodeURIComponent(post.id) + '/author-photo?v=' + encodeURIComponent(post.authorPhotoUpdatedAt) : null
}
export function postMediaUrl(post: Post, media: PostMedia): string {
  return '/api/v1/posts/' + encodeURIComponent(post.id) + '/media/' + encodeURIComponent(media.id)
}

async function csrf(): Promise<Record<string, string>> {
  const response = await send('/api/v1/csrf', {})
  const token = await response.json()
  if (typeof token.headerName !== 'string' || typeof token.token !== 'string') throw new Error('Zaštita zahtjeva nije dostupna. Osvježite stranicu.')
  return { [token.headerName]: token.token }
}
async function send(input: string, init: RequestInit): Promise<Response> {
  let response: Response
  try { response = await fetch(input, { ...init, credentials: 'same-origin', cache: 'no-store', headers: { Accept: 'application/json', ...init.headers } }) }
  catch (cause) {
    if (init.signal?.aborted) throw cause
    throw new ApiError('Veza sa serverom nije uspjela. Provjerite mrežu i pokušajte ponovo.', 0)
  }
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}))
    throw new ApiError(typeof problem.detail === 'string' ? problem.detail
      : response.status === 401 ? 'Sesija je istekla. Prijavite se ponovo.'
      : response.status === 413 ? 'Post može imati ukupno najviše 100 MB, a video najviše 50 MB.'
      : 'Zahtjev nije uspio. Pokušajte ponovo.', response.status, response.status === 401, problem)
  }
  return response
}

export function sizeLabel(bytes: number): string {
  return bytes >= 1024 * 1024 ? (bytes / 1024 / 1024).toFixed(1).replace('.', ',') + ' MB' : Math.max(1, Math.round(bytes / 1024)) + ' KB'
}
