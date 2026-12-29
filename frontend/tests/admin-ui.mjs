import { chromium } from 'playwright'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import jsQRModule from 'jsqr'
import { encode } from 'uqr'

const uuid = n => '00000000-0000-4000-8000-' + String(n).padStart(12, '0')
const sys = uuid(1), association = uuid(2), orgId = uuid(3), userId = uuid(4)
const date = '2026-11-23T10:00:00Z'
const org = { id: orgId, version: 0, name: 'Udruženje Vrbas', type: 'ASSOCIATION', status: 'ACTIVE', parent: null, contactEmail: 'vrbas@example.test', contactPhone: null }
const contexts = [{ id: sys, role: 'SYSTEM_ADMIN', organization: null, validFrom: date, validUntil: null, areas: [] },
  { id: association, role: 'ASSOCIATION_ADMIN', organization: { id: orgId, name: org.name }, validFrom: date, validUntil: null, areas: [] }]
const areaId = uuid(30), wardenRole = uuid(7)
const wardenContexts = [{ id: wardenRole, role: 'WARDEN', organization: { id: orgId, name: org.name }, validFrom: date, validUntil: null,
  areas: [{ id: areaId, name: 'Vrbas – gornji tok', validUntil: null }] }]
const wardens = [{ id: wardenRole, version: 0, user: { id: uuid(8), displayName: 'Čuvar Marko' }, organization: { id: orgId, name: org.name }, role: 'WARDEN', validFrom: date, validUntil: null, revokedAt: null },
  { id: uuid(40), version: 0, user: { id: uuid(41), displayName: 'Čuvar Petar' }, organization: { id: orgId, name: org.name }, role: 'WARDEN', validFrom: date, validUntil: null, revokedAt: null }]
// The permit a warden checks on the water, by its number and by its QR on the fake camera.
const wardenPermit = { id: uuid(700), number: '2026-000777', state: 'VALID', holder: 'Jelena Kovačević',
  person: { id: uuid(701), firstName: 'Jelena', lastName: 'Kovačević', birthDate: '1992-01-27', identityStatus: 'VERIFIED' },
  product: { id: uuid(702), versionId: uuid(703), name: 'Godišnja dozvola', duration: 'CALENDAR_YEAR', areas: [{ id: areaId, name: 'Vrbas – gornji tok' }] },
  startsAt: date, endsAt: '2026-12-31T23:00:00Z', amount: '120.00', issuedAt: date, revokedAt: null }
// The angler's own permits in the portal: before the account is linked to a person, and after it, with a current permit
// under a ban and an earlier one replaced under a corrected name.
const anglerRole = uuid(710)
const anglerContexts = [{ id: anglerRole, role: 'ANGLER', organization: null, validFrom: date, validUntil: null, areas: [] }]
let anglerLinked = false
let revokedOnDownload = false
const notices = []
let inboxFailure = false
let readFailure = false
function addNotice(n, kind, targetId, subject) {
  notices.unshift({ id: uuid(n), kind, targetId, subject, organizationName: org.name, occurredAt: date, read: false })
}
// A newcomer has an account without any role until they open the angler profile themselves.
let ownProfile = null
const portalPersonId = uuid(1800)
const portalMemberships = []
let cardUnavailable = false
let cardReads = 0
const ownPermits = () => contextMode === 'newcomer' ? { holder: ownProfile && (({ firstName, lastName, birthDate }) => ({ firstName, lastName, birthDate,
  identityStatus: people.find(person => person.id === portalPersonId).identityStatus }))(ownProfile), permits: [], checkedAt: date } : anglerLinked ? {
  holder: { firstName: 'Jelena', lastName: 'Kovačević', birthDate: '1992-01-27', identityStatus: 'VERIFIED' },
  permits: [
    { permit: revokedOnDownload ? { ...wardenPermit, state: 'REVOKED', revokedAt: date } : wardenPermit,
      issuer: org.name, terms: 'Ribolov s obale.', revocationReason: revokedOnDownload ? 'Naknadni opoziv' : null, replaces: { id: uuid(711), number: '2026-000700' },
      replacedBy: null, bans: [{ area: { id: areaId, name: 'Vrbas – gornji tok' }, from: date, until: null, reason: 'Mrijest mladice' }] },
    { permit: { ...wardenPermit, id: uuid(711), number: '2026-000700', state: 'REVOKED', holder: 'Jelena Kovač', revokedAt: date },
      issuer: org.name, terms: 'Ribolov s obale.', revocationReason: 'Ispravka prezimena', replaces: null,
      replacedBy: { id: uuid(700), number: wardenPermit.number }, bans: [] }],
  checkedAt: date } : { holder: null, permits: [], checkedAt: date }
const decodeQr = jsQRModule.default ?? jsQRModule
/** Draws the QR shown on the page, as a camera would see it, and decodes it here. */
const readQr = async (page, selector) => {
  const size = 400
  const pixels = await page.locator(selector).evaluate(async (svg, size) => {
    const image = new Image()
    image.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(new XMLSerializer().serializeToString(svg))
    await image.decode()
    const canvas = document.createElement('canvas')
    canvas.width = canvas.height = size
    const context = canvas.getContext('2d')
    context.fillStyle = '#fff'; context.fillRect(0, 0, size, size); context.drawImage(image, 0, 0, size, size)
    return Array.from(context.getImageData(0, 0, size, size).data)
  }, size)
  return decodeQr(Uint8ClampedArray.from(pixels), size, size)?.data
}
/** A Y4M video of a QR code, which Chrome plays as its fake camera. */
const writeQrVideo = async (path, text) => {
  const { data, size } = encode(text, { ecc: 'M', border: 0 })
  const width = 640, height = 480, module = 10, quiet = 4, side = (size + 2 * quiet) * module
  const left = (width - side) / 2, top = (height - side) / 2, luma = Buffer.alloc(width * height, 235)
  for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) if (data[y][x]) for (let dy = 0; dy < module; dy++) {
    const start = (top + (quiet + y) * module + dy) * width + left + (quiet + x) * module
    luma.fill(16, start, start + module)
  }
  const frame = Buffer.concat([Buffer.from('FRAME\n'), luma, Buffer.alloc(width * height / 2, 128)])
  await writeFile(path, Buffer.concat([Buffer.from(`YUV4MPEG2 W${width} H${height} F10:1 Ip A1:1 C420jpeg\n`), frame, frame]))
}
let areas = [], territories = [], contextMode = 'admin'
// Inspections saved by the warden, the latest first; the first attempt to save one may lose its answer on the way.
const inspections = []
let loseAnswer = false
const operator = uuid(9)
contexts.push({ id: operator, role: 'OPERATOR', organization: { id: orgId, name: org.name }, validFrom: date, validUntil: null, areas: [] })
let people = [], personEvents = []
const personView = ({ checks, account, invitation, ...person }) => person
const personDetails = person => ({ person: personView(person), registeredAt: date, registeredBy: 'Test operater', verifications: person.checks,
  account: person.account, invitation: person.invitation })
const accountInvitationId = uuid(60), accountLink = accountInvitationId + '.' + 'B'.repeat(43)
const personEvent = (action, extra = {}) => personEvents.unshift({ id: uuid(80 + personEvents.length), occurredAt: date, action, actor: 'Test operater', actorRole: 'OPERATOR',
  reason: null, previousFirstName: null, previousLastName: null, previousBirthDate: null, ...extra })
// Every association has "Redovni član" from its start, without a price.
let categories = [{ id: uuid(99), version: 0, name: 'Redovni član', retiredAt: null, exemptionAllowed: false, regular: true, fees: [] }], memberships = [], obligations = [], dropPaymentResponse = false
// The member's JMBG and identity card number come only with one membership, never in a list.
const membershipView = ({ note, history, nationalId, identityCardNumber, ...item }) => item
const membershipDetails = item => ({ membership: membershipView(item), note: item.note, requestedAt: date, requestedBy: 'Test administrator', history: item.history,
  nationalId: item.nationalId ?? null, identityCardNumber: item.identityCardNumber ?? null })
const obligationView = item => {
  const membership = memberships.find(candidate => candidate.id === item.membershipId), category = categories.find(candidate => candidate.id === membership.category.id)
  const state = item.outcome ?? (item.payments.some(payment => !payment.reversedAt) ? 'SETTLED' : 'UNSETTLED')
  return { id: item.id, version: item.version, person: membership.person, membership: { id: membership.id, category: membership.category.name,
    startDate: membership.startDate, endDate: membership.endDate, status: membership.status }, amount: item.amount, dueDate: membership.startDate, state,
    overdue: false, exemptionAllowed: category.exemptionAllowed, activeMembership: membership.status === 'APPROVED' && (state === 'SETTLED' || state === 'EXEMPTED') }
}
const obligationDetails = item => ({ obligation: obligationView(item), createdAt: date, decidedAt: item.decidedAt ?? null, decidedBy: item.decidedBy ?? null,
  decisionReason: item.decisionReason ?? null, payments: item.payments.map(({ key, ...payment }) => payment) })
let ownPhoto = null, ownMember = false
const journalRows = [], catchPhotos = new Map(), catchUploads = []
const favoriteIds = []
let favoriteUnavailable = false, failFavoriteRemoval = false, favoriteBanLifted = false
const PIXEL = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII='
let sitePosts = null
const postComments = {}
const businessToday = new Intl.DateTimeFormat('en-CA', { timeZone: 'Europe/Sarajevo', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date())
const shiftDay = (value, days) => { const day = new Date(value + 'T00:00:00Z'); day.setUTCDate(day.getUTCDate() + days); return day.toISOString().slice(0, 10) }
const dayLabel = value => value.slice(8, 10) + '.' + value.slice(5, 7) + '.' + value.slice(0, 4) + '.'
// The association manages Pliva until plivaEnd, so an offer there may last until the day before.
const plivaEnd = shiftDay(businessToday, 120), plivaLast = shiftDay(plivaEnd, -1)
const eventMonth = shiftDay(businessToday.slice(0, 7) + '-01', 32).slice(0, 7)
const calendarNotices = []
const permitAreas = [{ id: uuid(31), name: 'Vrbas – donji tok', jurisdictions: [{ validFrom: date, validUntil: null }] },
  { id: uuid(32), name: 'Pliva', jurisdictions: [{ validFrom: date, validUntil: plivaEnd + 'T10:00:00Z' }] }]
let permitProducts = []
// Bans keep instants; a day starts at midnight in Sarajevo. The association manages Pliva until plivaEnd, so a ban there has effect until then.
const sarajevoMidnight = day => {
  const utc = new Date(day + 'T00:00:00Z')
  const hour = Number(new Intl.DateTimeFormat('en-GB', { timeZone: 'Europe/Sarajevo', hour: '2-digit', hourCycle: 'h23' }).format(utc))
  return new Date(utc.getTime() - hour * 3600000).toISOString()
}
let fishingBans = []
const banView = item => {
  const now = new Date().toISOString(), limit = item.area.id === uuid(32) ? sarajevoMidnight(plivaEnd) : null
  const end = item.liftedAt ? (item.liftedAt > item.startsAt ? item.liftedAt : item.startsAt) : item.endsAt
  const effectiveUntil = limit && (!end || limit < end) ? limit : end
  const state = item.liftedAt && item.liftedAt <= item.startsAt ? 'WITHDRAWN' : now < item.startsAt ? 'SCHEDULED'
    : !effectiveUntil || now < effectiveUntil ? 'ACTIVE' : item.liftedAt ? 'LIFTED' : 'ENDED'
  return { ...item, state, effectiveUntil, endsWithJurisdiction: effectiveUntil !== null && effectiveUntil === limit && effectiveUntil !== end }
}
// Bans in effect first, then the scheduled ones, then the rest; each group from the latest start, as the server does.
const banOrder = { ACTIVE: 0, SCHEDULED: 1 }
const banList = () => fishingBans.map(banView).sort((a, b) => (banOrder[a.state] ?? 2) - (banOrder[b.state] ?? 2) || b.startsAt.localeCompare(a.startsAt))
// A request keeps the person and the product version it was entered with; the period follows the duration, as the server computes it.
let permitRequests = []
const permitNumbers = {}
const requestQuote = body => {
  const person = people.find(item => item.id === body.personId), product = permitProducts.find(item => item.id === body.productId)
  const version = product.versions.filter(item => item.publishedAt).at(-1)
  assert.match(body.firstDay, /^\d{4}-\d{2}-\d{2}$/, 'A request names its first day as a calendar date')
  assert.ok(body.firstDay >= businessToday, 'A permit is never backdated')
  assert.equal(version.duration === 'DATE_RANGE', body.lastDay !== null, 'Only a range of days names its last day')
  if (version.duration === 'CALENDAR_YEAR') assert.ok(body.firstDay === businessToday || body.firstDay.endsWith('-01-01'), 'A yearly permit starts today or on the first of January')
  const lastDay = version.duration === 'DAY' ? body.firstDay : version.duration === 'CALENDAR_YEAR' ? body.firstDay.slice(0, 4) + '-12-31' : body.lastDay
  return { person: { id: person.id, firstName: person.firstName, lastName: person.lastName, birthDate: person.birthDate },
    product: { id: product.id, versionId: version.id, name: version.name, purpose: version.purpose, duration: version.duration, membershipRequired: version.membershipRequired,
      areas: version.areas }, startMode: body.firstDay === businessToday ? 'AT_ISSUE' : 'ON_DATE', firstDay: body.firstDay, lastDay,
    endsAt: sarajevoMidnight(shiftDay(lastDay, 1)), amount: version.price, exemptionBasis: version.exemptionBasis, terms: version.terms }
}
const requestView = item => ({ id: item.id, version: item.version, person: item.person, product: item.product, status: item.status, startMode: item.startMode,
  firstDay: item.firstDay, lastDay: item.lastDay, endsAt: item.endsAt, amount: item.amount, payment: item.payment, paymentDueAt: item.paymentDueAt,
  permitNumber: item.permit?.number ?? null, permitRevoked: Boolean(item.permit?.revokedAt), refund: item.refunds.at(-1)?.status ?? null,
  submittedAt: item.submittedAt, channel: item.channel ?? 'STAFF', expiredAt: item.expiredAt ?? null })
// The angler sees the same request without the staff who worked on it, and the payment instructions only while it waits for a payment.
const ownRequestView = item => ({ id: item.id, version: item.version, organizationId: orgId, organizationName: org.name, product: item.product, status: item.status,
  startMode: item.startMode, firstDay: item.firstDay, lastDay: item.lastDay, endsAt: item.endsAt, amount: item.amount, payment: item.payment,
  paymentDueAt: item.paymentDueAt, paymentInstructions: item.status === 'APPROVED' && item.payment !== 'SETTLED' ? org.paymentInstructions ?? null : null,
  contactEmail: org.contactEmail, contactPhone: org.contactPhone ?? null, permitNumber: item.permit?.number ?? null, refund: item.refunds.at(-1)?.status ?? null,
  submittedAt: item.submittedAt, approvedAt: item.approvedAt, expiredAt: item.expiredAt ?? null, closedAt: item.closedAt, closeReason: item.closeReason,
  terms: item.terms, withdrawable: item.status === 'SUBMITTED' && item.channel === 'PORTAL' })
// DOZ-06: only a payment received by the due day lets an expired request end in a permit.
const paidLate = item => item.payments.some(payment => payment.collectedOn > item.paymentDueAt.slice(0, 10))
// The payment term passes on the server, which closes the request by itself.
const expireRequest = item => Object.assign(item, { status: 'EXPIRED', version: item.version + 1, expiredAt: new Date().toISOString(),
  paymentDueAt: shiftDay(businessToday, -1) + 'T10:00:00Z' })
// Issued permits are those of the requests above, each request with its latest permit and the ones it replaced; their state at
// a moment follows the period, and a revocation takes precedence.
const issued = () => permitRequests.flatMap(item => item.permit ? [item.permit, ...item.earlier].map(permit => ({ ...item, permit })) : [])
const permitStateAt = (permit, moment) => permit.revokedAt && moment >= permit.revokedAt ? 'REVOKED' : moment < permit.startsAt ? 'UPCOMING'
  : moment < permit.endsAt ? 'VALID' : 'EXPIRED'
// The person as kept now, as the server shows it next to the name on the permit.
const keptPerson = id => (({ firstName, lastName, birthDate, identityStatus }) => ({ id, firstName, lastName, birthDate, identityStatus }))(people.find(person => person.id === id))
const issuedView = item => ({ id: item.permit.id, number: item.permit.number, state: permitStateAt(item.permit, new Date().toISOString()), holder: item.permit.holder,
  person: keptPerson(item.person.id),
  product: { id: item.product.id, versionId: item.product.versionId, name: item.product.name, duration: item.product.duration, areas: item.product.areas },
  startsAt: item.permit.startsAt, endsAt: item.permit.endsAt, amount: item.amount, issuedAt: item.permit.issuedAt, revokedAt: item.permit.revokedAt })
const permitLink = permit => permit ? { id: permit.id, number: permit.number } : null
const issuedDetails = item => ({ permit: issuedView(item), requestId: item.id, issuedBy: item.permit.issuedBy, revokedBy: item.permit.revokedBy,
  revocationReason: item.permit.revocationReason, terms: item.terms,
  replaces: permitLink(issued().map(entry => entry.permit).find(permit => permit.id === item.permit.replacesId)),
  replacedBy: permitLink(issued().map(entry => entry.permit).find(permit => permit.replacesId === item.permit.id)) })
const requestPermit = ({ replacesId, ...permit }) => permit
// A refund holds the payment while it is requested, approved or executed.
const openRefund = item => item.refunds.find(refund => refund.status !== 'REJECTED')
// Of the checks the server repeats before each step, the mock keeps the identity check and the refund, which the scenario exercises.
const requestDetails = item => ({ request: requestView(item), submittedBy: item.submittedBy, approvedBy: item.approvedBy, approvedAt: item.approvedAt,
  closedBy: item.closedBy, closedAt: item.closedAt, closeReason: item.closeReason, exemptionBasis: item.exemptionBasis, terms: item.terms,
  settlement: item.payment ? { state: item.payment, dueDate: item.paymentDueAt.slice(0, 10), decisionReason: item.payment === 'EXEMPTED' ? item.exemptionBasis : item.closeReason,
    payments: item.payments.map(({ key, ...payment }) => payment), refunds: item.refunds } : null,
  permit: item.permit && requestPermit(item.permit), earlierPermits: item.earlier.map(requestPermit),
  identityStatus: people.find(person => person.id === item.person.id).identityStatus, possibleDuplicates: item.possibleDuplicates ?? [],
  blockers: [...['SUBMITTED', 'APPROVED', 'EXPIRED'].includes(item.status) && people.find(person => person.id === item.person.id).identityStatus !== 'VERIFIED'
    ? ['Identitet osobe nije provjeren. Provjerite ga u podacima o osobi.'] : [],
    ...item.status === 'EXPIRED' && item.payment === 'SETTLED' && paidLate(item) ? ['Uplata je primljena poslije roka. Dozvola se ne izdaje, nego se uplata vraća.'] : [],
    ...item.status === 'EXPIRED' && item.payment === 'UNSETTLED'
      ? ['Rok za uplatu je istekao. Dozvola se može izdati samo ako je uplata primljena do ' + dayLabel(item.paymentDueAt) + '.'] : [],
    ...['APPROVED', 'EXPIRED'].includes(item.status) && openRefund(item) ? ['Za uplatu je zatražen ili izvršen povrat, pa se dozvola ne izdaje.'] : []] })
// Published versions with their state and the day the next one takes over, then the draft for the administrator, as the server does.
const permitView = (item, staff) => {
  const published = item.versions.filter(version => version.publishedAt).sort((a, b) => a.validFrom.localeCompare(b.validFrom))
  const versions = published.map((version, index) => {
    const next = published[index + 1]?.validFrom ?? null
    const effectiveUntil = version.validUntil && (!next || version.validUntil < next) ? version.validUntil : next
    return { ...version, effectiveUntil, state: version.validFrom > businessToday ? 'UPCOMING' : !effectiveUntil || businessToday < effectiveUntil ? 'CURRENT' : 'PAST' }
  })
  if (staff === association) item.versions.filter(version => !version.publishedAt).forEach(version => versions.push({ ...version, state: 'DRAFT', effectiveUntil: version.validUntil }))
  const state = item.retiredAt ? 'RETIRED' : versions.some(version => version.state === 'CURRENT') ? 'OFFERED'
    : versions.some(version => version.state === 'UPCOMING') ? 'UPCOMING' : published.length ? 'NOT_OFFERED' : 'DRAFT'
  const name = (versions.find(version => version.state === 'CURRENT') ?? versions.find(version => version.state === 'UPCOMING') ?? versions[0]).name
  return { id: item.id, version: item.version, name, state, createdAt: date, createdBy: 'Test administrator', retiredAt: item.retiredAt,
    retiredBy: item.retiredAt ? 'Test administrator' : null, versions }
}
const calls = [], errors = []
let responseMode = 'ok', created = [], invitations = [], assignments = [{ id: uuid(6), version: 0, user: { id: userId, displayName: 'Novi operater' }, organization: { id: orgId, name: org.name }, role: 'OPERATOR', validFrom: date, validUntil: null, revokedAt: null }], browser
const server = spawn(process.execPath, ['node_modules/vite/bin/vite.js', '--configLoader', 'native', '--host', '127.0.0.1', '--port', '4173', '--strictPort'], { stdio: ['ignore', 'pipe', 'pipe'] })
let serverLog = ''
server.stdout.on('data', b => { serverLog += b })
server.stderr.on('data', b => { serverLog += b })
const checkText = async (page, text) => { await page.getByText(text, { exact: true }).first().waitFor() }
// The home page opens first; the work of the role is the tab after it.
// The role to act in is chosen in the account menu in the top right corner, which then shows its organization.
const chooseIdentity = async (page, id) => {
  await page.locator('.account-toggle').click()
  await page.locator('[role="menuitemradio"][data-identity="' + id + '"]').click()
}
const identityChoices = async page => {
  await page.locator('.account-toggle').click()
  const names = await page.getByRole('menu', { name: 'Moj nalog' }).getByRole('menuitemradio').allInnerTexts()
  await page.keyboard.press('Escape')
  return names.map(name => name.replace(/\s+/g, ' ').trim())
}
const toWork = async page => {
  // A phone hides the tabs while there is only one, before a role is chosen.
  await page.locator('.workspace-tabs button').first().waitFor({ state: 'attached' })
  if (!await page.locator('.organization-identity').count()) {
    await page.locator('.account-toggle').click()
    const roles = page.getByRole('menuitemradio')
    if (await roles.count() > 1) { await roles.nth(1).click(); await page.locator('.organization-identity').waitFor() }
    else await page.keyboard.press('Escape')
  }
  const tab = page.locator('.workspace-tabs button').nth(1)
  await tab.waitFor()
  await tab.click()
}
try {
  let ready = false
  for (let i = 0; i < 120; i++) {
    if (server.exitCode !== null) throw new Error(serverLog)
    try { ready = (await fetch('http://127.0.0.1:4173')).ok } catch {}
    if (ready) break
    await new Promise(resolve => setTimeout(resolve, 250))
  }
  assert.ok(ready, serverLog)
  const cameraVideo = resolve('../.cache/warden-qr.y4m')
  await mkdir(resolve('../.cache'), { recursive: true })
  await writeQrVideo(cameraVideo, 'RIBOLOV:DOZ:1:' + wardenPermit.number)
  browser = await chromium.launch({ headless: true, executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH,
    args: ['--use-fake-ui-for-media-stream', '--use-fake-device-for-media-stream', '--use-file-for-fake-video-capture=' + cameraVideo] })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 }, timezoneId: 'Europe/Sarajevo', permissions: ['camera'] })
  const downloads = []
  page.on('download', file => downloads.push(file.suggestedFilename()))
  async function downloadPdf(container, name) {
    const [file] = await Promise.all([
      page.waitForEvent('download'),
      container.getByRole('button', { name: 'Preuzmi PDF', exact: true }).click(),
    ])
    assert.equal(file.suggestedFilename(), name)
    const path = resolve('../.cache', name)
    await file.saveAs(path)
    const pdf = await readFile(path)
    assert.equal(pdf.subarray(0, 5).toString(), '%PDF-')
    assert.ok(pdf.subarray(-16).includes('%%EOF'))
  }
  page.on('pageerror', e => errors.push(e.message))
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    try {
    const req = route.request(), url = new URL(req.url()), path = url.pathname
    const respond = (data, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(data) })
    if (path === '/api/v1/session' && contextMode === 'visitor') return respond({}, 401)
    if (path.startsWith('/api/v1/portal/favorite-waters')) {
      assert.equal(req.headers()['x-access-context'], anglerRole)
      if (req.method() === 'GET') return respond(favoriteIds)
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const id = path.split('/').at(-1)
      assert.ok([uuid(31), uuid(34)].includes(id))
      if (req.method() === 'PUT') {
        assert.equal(id, uuid(31))
        if (!favoriteIds.includes(id)) favoriteIds.unshift(id)
      } else {
        assert.equal(req.method(), 'DELETE')
        if (failFavoriteRemoval) {
          failFavoriteRemoval = false
          return respond({ detail: 'Uklanjanje nije uspjelo.' }, 409)
        }
        const index = favoriteIds.indexOf(id)
        if (index >= 0) favoriteIds.splice(index, 1)
      }
      return route.fulfill({ status: 204 })
    }
    if (path.startsWith('/api/v1/public/waters')) {
      assert.equal(req.method(), 'GET')
      assert.ok(!req.headers()['x-access-context'])
      const waters = [
        { id: uuid(31), title: 'Vrbas', kind: 'RIVER', area: 'Vrbas – donji tok', association: org.name, latitude: 44.73, longitude: 17.17 },
        { id: uuid(32), title: 'Jezero Bočac', kind: 'LAKE', area: 'Bočac', association: org.name, latitude: 44.5, longitude: 17.14 },
        { id: uuid(33), title: 'Revir Pliva', kind: 'REVIR', area: 'Pliva', association: 'Udruženje Pliva', latitude: null, longitude: null },
      ]
      if (path === '/api/v1/public/waters') {
        const term = url.searchParams.get('search').toLowerCase()
        const kind = url.searchParams.get('kind')
        return respond({ page: 0, hasNext: false, items: waters.filter(water =>
          (!kind || water.kind === kind) && water.title.toLowerCase().includes(term)) })
      }
      const day = businessToday
      if (path.endsWith('/conditions')) {
        assert.equal(url.search, '', 'Only a published area ID is needed')
        const item = waters.find(w => path === '/api/v1/public/waters/' + w.id + '/conditions')
        if (item.kind === 'LAKE') return respond({ weather: null, stations: [], suggested: null, unavailable: ['SAVA', 'RHMZ'] })
        const weather = { at: day + 'T13:15:00', temperature: 9.4, wind: 8, direction: 135,
          days: [0, 1, 2].map(i => ({ day: shiftDay(day, i), sunrise: '07:2' + i, sunset: '16:1' + i,
            low: 1 - i, high: 10 + i, windMax: 17 + i, rainMm: [0, 3.5, null][i] })) }
        const stations = [
          { source: 'RHMZ', name: 'Banja Luka', river: 'Vrbas', levelCm: 173, at: day + 'T13:00:00',
            distanceKm: 4.8, delayed: false, waterC: 10.3, previousAt: null, previousCm: null },
          { source: 'SAVA', name: 'HS Bugojno na Vrbasu', river: 'Vrbas', levelCm: 42.7, at: day + 'T08:00:00',
            distanceKm: 88.3, delayed: true, waterC: null, previousAt: day + 'T07:00:00', previousCm: 41.5 },
        ]
        return respond({ weather: item.latitude == null ? null : weather,
          stations: item.latitude == null ? stations.map(s => ({ ...s, distanceKm: null })) : stations,
          suggested: item.latitude == null ? null : 0, unavailable: [] })
      }
      const water = waters.find(item => path.endsWith(item.id))
      if (!water || (favoriteUnavailable && water.id === uuid(31))) return respond({}, 404)
      return respond({ water, associationId: orgId, contactEmail: org.contactEmail, contactPhone: '051 123 456', checkedAt: date,
        directions: 'Pristup sa lijeve obale.', rules: 'Dozvoljen je ribolov jednim štapom.',
        bans: favoriteBanLifted ? [] : [{ from: date, until: null, reason: 'Mrijest' }],
        permits: [{ productId: uuid(270), name: 'Dnevna dozvola', duration: 'DAY', maxDays: null, price: '15.00',
          exemptionBasis: null, membershipRequired: false, validFrom: day, validUntil: null, terms: 'Ribolov s obale.',
          areas: [{ id: uuid(31), name: 'Vrbas – donji tok' }] }] })
    }
    if (path === '/api/v1/site/calendar') {
      assert.equal(req.method(), 'GET')
      assert.ok(!req.headers()['x-access-context'])
      const month = url.searchParams.get('month') || businessToday.slice(0, 7)
      const base = { areaId, area: 'Vrbas – gornji tok', association: org.name, startsAt: null, until: null, details: null }
      const items = [
        { ...base, kind: 'CLOSED_SEASON', id: uuid(8910), title: 'Pastrmka', firstDay: month + '-03', lastDay: month + '-12',
          until: sarajevoMidnight(month + '-13'), details: 'Zaštita ribe u vrijeme mrijesta.' },
        { ...base, kind: 'SEASON_OPENING', id: uuid(8911), title: 'Pastrmka', firstDay: month + '-13', lastDay: month + '-13',
          until: sarajevoMidnight(month + '-14') },
        { ...base, kind: 'COMPETITION', id: uuid(8912), title: 'Kup Vrbasa', firstDay: month + '-17', lastDay: month + '-17',
          startsAt: month + '-17T08:00:00Z', until: sarajevoMidnight(month + '-18'),
          details: 'Prijave kod mosta, do početka takmičenja.\nPonesite člansku kartu.' },
        { ...base, kind: 'BAN', id: uuid(8913), title: 'Potpuna zabrana ribolova', areaId: uuid(33), area: 'Pliva',
          association: 'Udruženje Pliva', firstDay: month + '-20', lastDay: null, startsAt: sarajevoMidnight(month + '-20'), details: 'Poribljavanje' },
      ]
      return respond({ today: businessToday, month, items: items.filter(e => !e.lastDay || e.lastDay >= businessToday) })
    }
    if (path.startsWith('/api/v1/admin/jurisdictions/') && path.includes('/events')) {
      assert.equal(req.headers()['x-access-context'], association)
      if (req.method() === 'GET') return respond({ today: businessToday, items: calendarNotices })
      assert.equal(req.method(), 'POST')
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON()
      assert.ok(body.reason.trim())
      if (path.endsWith('/withdraw')) {
        assert.equal(body.version, calendarNotices[0].version)
        assert.ok(path.endsWith('/' + calendarNotices[0].id + '/withdraw'))
        return respond(calendarNotices.shift())
      }
      const { notice } = body
      assert.equal(notice.kind, 'COMPETITION')
      assert.equal(notice.time, '09:30')
      assert.equal(notice.firstDay, notice.lastDay)
      assert.equal(notice.firstDay, eventMonth + '-17')
      const saved = { ...notice, id: uuid(8950), version: 0, startsAt: notice.firstDay + 'T08:30:00Z' }
      calendarNotices.push(saved)
      return respond(saved)
    }
    if (path.startsWith('/api/v1/admin/jurisdictions/') && path.endsWith('/guide')) {
      assert.equal(req.headers()['x-access-context'], association)
      if (req.method() === 'GET') return respond({ title: 'Vrbas', kind: null, rules: null, directions: null, published: false,
        latitude: null, longitude: null, version: null })
      assert.equal(req.method(), 'PUT')
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const edit = req.postDataJSON()
      assert.equal(edit.guide.published, true)
      assert.equal(edit.guide.kind, 'RIVER')
      assert.equal(edit.guide.latitude, 44.73)
      return respond({ ...edit.guide, version: 0 })
    }
    if (path === '/api/v1/session') return respond({ subject: 'admin', displayName: 'Test administrator', accountUrl: 'https://identity.example.test/realms/ribolov/account' })
    if (path.startsWith('/api/v1/me/')) {
      // The personal profile is the user's own: read without a role; only the photo is changed.
      assert.ok(!req.headers()['x-access-context'], 'The profile is read without a role')
      calls.push({ method: req.method(), resource: path.replace('/api/v1/', ''), context: '', body: req.method() === 'PUT' ? req.postDataJSON() : undefined })
      if (path === '/api/v1/me/photo' && req.method() === 'GET')
        return ownPhoto ? route.fulfill({ status: 200, contentType: 'image/png', body: Buffer.from(ownPhoto, 'base64') }) : route.fulfill({ status: 404 })
      if (path === '/api/v1/me/photo') {
        assert.equal(req.method(), 'PUT'); assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
        ownPhoto = req.postDataJSON().image
      }
      return respond({ name: ownMember ? 'Marko Šarić-Ilić' : 'Test administrator', photoUpdatedAt: ownPhoto ? date : null,
        memberOf: ownMember ? [{ id: orgId, name: org.name }] : [] })
    }
    if (path.startsWith('/api/v1/profiles/')) {
      assert.ok(!req.headers()['x-access-context'], 'A profile is read without a role')
      calls.push({ method: 'GET', resource: 'profiles/memberships', context: '' })
      return respond(path.split('/')[4] === uuid(1600) ? [{ id: orgId, name: org.name }] : [])
    }
    if (path === '/api/v1/csrf') return respond({ headerName: 'X-CSRF-TOKEN', parameterName: '_csrf', token: 'test-csrf' })
    if (path === '/api/v1/access-contexts') return respond(contextMode === 'warden' ? wardenContexts : contextMode === 'angler' ? anglerContexts
      : contextMode === 'newcomer' ? ownProfile ? anglerContexts : [] : contexts)
    if (path === '/api/v1/site/catch-ranking') {
      assert.equal(req.method(), 'GET')
      assert.ok(!req.headers()['x-access-context'])
      const metric = url.searchParams.get('metric') === 'LENGTH' ? 'lengthCm' : 'weightKg'
      const species = url.searchParams.get('species'), month = url.searchParams.get('month')
      const entries = [
        { angler: 'Lejla Hadžić', species: 'Šaran', month: '2024-08', weightKg: 5.8, lengthCm: 68, own: false },
        { angler: 'Ivan Petrović', species: 'Smuđ', month: '2024-07', weightKg: 5.8, lengthCm: 84, own: false },
        { angler: 'Ana Jović', species: 'Pastrmka', month: '2024-07', weightKg: 0.8, lengthCm: null, own: false },
        ...journalRows.filter(item => item.ranked).map(item => ({
          angler: 'Marko Marić', species: item.species, month: item.caughtOn.slice(0, 7),
          weightKg: item.weightKg, lengthCm: item.lengthCm, own: true,
        })),
      ]
      const rows = entries.filter(i => i[metric] != null && (!species || i.species === species) && (!month || i.month === month))
        .sort((a, b) => b[metric] - a[metric])
      const items = rows.map(i => ({ ...i, place: 1 + rows.findIndex(row => row[metric] === i[metric]) }))
      return respond({ items, total: items.length, species: ['Pastrmka', 'Smuđ', 'Šaran'],
        months: ['2024-08', '2024-07'], page: 0, hasNext: false })
    }
    if (path.startsWith('/api/v1/portal/catches')) {
      assert.equal(req.headers()['x-access-context'], anglerRole)
      const rest = path.slice('/api/v1/portal/catches'.length)
      if (req.method() === 'GET') {
        if (rest) {
          const photo = catchPhotos.get(rest.split('/').at(-1))
          assert.ok(photo)
          return route.fulfill({ status: 200, contentType: 'image/jpeg', body: Buffer.from(photo, 'base64') })
        }
        const year = url.searchParams.get('year')
        const items = journalRows.filter(i => !year || i.caughtOn.startsWith(year))
        const weights = items.filter(i => i.weightKg != null).map(i => i.weightKg)
        const lengths = items.filter(i => i.lengthCm != null).map(i => i.lengthCm)
        return respond({ today: businessToday, participantName: 'Marko Marić', items, page: 0, hasNext: false,
          years: [...new Set(journalRows.map(i => Number(i.caughtOn.slice(0, 4))))],
          stats: { count: items.length, released: items.filter(i => i.released).length,
            speciesCount: new Set(items.map(i => i.species)).size,
            totalKg: weights.length ? weights.reduce((sum, kg) => sum + kg) : null,
            heaviestKg: weights.length ? Math.max(...weights) : null, longestCm: lengths.length ? Math.max(...lengths) : null } })
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      if (rest.endsWith('/ranking')) {
        assert.equal(req.method(), 'PUT')
        const row = journalRows.find(i => '/' + i.id + '/ranking' === rest)
        const { ranked } = req.postDataJSON()
        assert.deepEqual(req.postDataJSON(), { version: row.version, ranked: !!ranked })
        row.version++
        row.ranked = ranked
        return respond({ version: row.version, ranked })
      }
      const existing = journalRows.find(i => '/' + i.id === rest)
      if (req.method() === 'DELETE') {
        assert.equal(String(existing.version), url.searchParams.get('version'))
        journalRows.splice(journalRows.indexOf(existing), 1)
        return respond({ id: existing.id })
      }
      const { keepPhotos, newPhotos, ...fields } = req.postDataJSON()
      assert.equal(req.method(), existing ? 'PUT' : 'POST')
      assert.equal(fields.version, existing?.version ?? null)
      assert.ok(keepPhotos.every(id => existing.photos.includes(id)))
      const photos = [...keepPhotos]
      for (const data of newPhotos) {
        assert.ok(data.startsWith('/9j/'), 'The browser only uploads JPEG')
        const id = uuid(8200 + catchPhotos.size)
        catchPhotos.set(id, data)
        photos.push(id)
      }
      const item = { ...fields, photos, ranked: false, id: existing?.id ?? uuid(8100 + journalRows.length), version: existing ? existing.version + 1 : 0 }
      if (existing) journalRows.splice(journalRows.indexOf(existing), 1, item)
      else journalRows.unshift(item)
      return respond(item, existing ? 200 : 201)
    }
    if (path === '/api/v1/portal/notifications' || path === '/api/v1/portal/notifications/read') {
      assert.equal(req.headers()['x-access-context'], anglerRole)
      if (path.endsWith('/read')) {
        assert.equal(req.method(), 'POST')
        assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
        if (readFailure) return respond({}, 503)
        const { ids } = req.postDataJSON()
        assert.ok(ids.length && ids.every(id => notices.some(item => item.id === id)))
        for (const notice of notices) if (ids.includes(notice.id)) notice.read = true
      } else {
        assert.equal(req.method(), 'GET')
        if (inboxFailure) return respond({}, 503)
      }
      return respond({ unread: notices.filter(item => !item.read).length, items: notices })
    }
    if (path === '/api/v1/portal/permits') {
      // DOZ-13: the angler reads their own permits in their own angler role, and changes nothing.
      assert.equal(req.method(), 'GET')
      assert.equal(req.headers()['x-access-context'], anglerRole, 'The portal acts in the angler role')
      calls.push({ method: 'GET', resource: 'portal/permits', context: anglerRole })
      return respond(ownPermits())
    }
    if (path === '/api/v1/portal/profile') {
      // OSO-02: the account opens its own profile; it has no role to name yet.
      assert.equal(req.method(), 'POST'); assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      assert.ok(!req.headers()['x-access-context'], 'A profile is opened without a role')
      const body = req.postDataJSON()
      calls.push({ method: 'POST', resource: 'portal/profile', context: '', body })
      if (ownProfile) return respond({ detail: 'Vaš profil ribolovca već postoji.' }, 409)
      ownProfile = body
      people.push({ id: portalPersonId, version: 0, ...body, email: 'novi@example.test', identityStatus: 'UNVERIFIED', checks: [], account: null, invitation: null })
      return respond({ ...body, email: 'novi@example.test', identityStatus: 'UNVERIFIED' }, 201)
    }
    if (path === '/api/v1/portal/memberships' || path.startsWith('/api/v1/portal/memberships/')) {
      assert.equal(req.headers()['x-access-context'], anglerRole)
      const rest = path.slice('/api/v1/portal/memberships'.length)
      if (req.method() === 'GET') {
        if (rest.endsWith('/card')) {
          const season = portalMemberships.find(item => rest === '/' + item.id + '/card')
          assert.ok(season?.memberNumber)
          cardReads++
          if (cardUnavailable) return respond({ detail: 'Kartica trenutno nije dostupna.' }, 503)
          return respond({ memberNumber: season.memberNumber, holder: ownProfile.firstName + ' ' + ownProfile.lastName,
            organizationName: season.organizationName, category: season.category, startDate: season.startDate, endDate: season.endDate,
            status: season.status === 'SUSPENDED' ? 'SUSPENDED' : season.active ? 'ACTIVE' : 'INACTIVE', generatedAt: new Date().toISOString() })
        }
        assert.equal(rest, '')
        return respond({ hasProfile: !!ownProfile, today: businessToday, memberships: portalMemberships })
      }
      assert.equal(req.method(), 'POST')
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON()
      calls.push({ method: req.method(), resource: 'portal/memberships' + rest, context: anglerRole, body })
      if (rest.endsWith('/withdraw')) {
        const item = portalMemberships.find(candidate => rest === '/' + candidate.id + '/withdraw')
        assert.deepEqual(body, { version: item.version })
        assert.equal(item.withdrawable, true)
        Object.assign(item, { version: item.version + 1, status: 'CANCELLED', withdrawable: false })
        return respond({ id: item.id, version: item.version, status: item.status })
      }
      assert.equal(body.categoryId, uuid(400))
      assert.ok(Number.isInteger(body.year))
      const quote = { organizationName: org.name, category: 'Redovni član', startDate: body.year + '-01-01',
        endDate: (body.year + 1) + '-01-01', feeId: uuid(402), feeVersion: 2, amount: '50.00' }
      if (rest === '/preview') return respond(quote)
      assert.equal(rest, '')
      assert.deepEqual(body, { categoryId: uuid(400), year: body.year, feeId: quote.feeId, feeVersion: quote.feeVersion, note: 'Prvo članstvo' })
      const result = { id: uuid(1810), version: 0, status: 'REQUESTED' }
      portalMemberships.push({ ...result, ...quote, organizationId: org.id, active: false, payment: null, dueDate: null, paidOn: null,
        contactEmail: null, contactPhone: null, canVisit: true, withdrawable: true })
      return respond(result, 201)
    }
    if (path === '/api/v1/portal/permit-requests' || path.startsWith('/api/v1/portal/permit-requests/')) {
      assert.equal(req.headers()['x-access-context'], anglerRole, 'The portal acts in the angler role')
      const rest = path.slice('/api/v1/portal/permit-requests'.length), own = permitRequests.filter(item => item.person.id === portalPersonId)
      if (req.method() === 'GET') {
        if (contextMode === 'angler') return respond({ detail: 'Zahtjevi privremeno nedostupni.' }, 503)
        if (rest) {
          const item = own.find(candidate => '/' + candidate.id === rest)
          assert.ok(item)
          return respond(ownRequestView(item))
        }
        return respond(contextMode === 'newcomer' ? { identityStatus: people.find(person => person.id === portalPersonId).identityStatus, requests: own.map(ownRequestView).reverse() }
          : { identityStatus: anglerLinked ? 'VERIFIED' : null, requests: [] })
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON()
      calls.push({ method: req.method(), resource: 'portal/permit-requests' + rest, context: anglerRole, body })
      if (rest.endsWith('/withdraw')) {
        const item = own.find(candidate => rest === '/' + candidate.id + '/withdraw')
        assert.equal(body.version, item.version, 'A withdrawal carries the version of the request that was shown')
        assert.equal(item.status, 'SUBMITTED', 'Only an undecided request is withdrawn')
        Object.assign(item, { status: 'CANCELLED', version: item.version + 1, closedBy: 'Test administrator', closedAt: new Date().toISOString(), closeReason: 'Zahtjev je povukao podnosilac.' })
        return respond(ownRequestView(item))
      }
      const { person, ...quote } = requestQuote({ ...body, personId: portalPersonId })
      if (rest === '/preview') return respond({ organizationId: orgId, organizationName: org.name, ...quote, identityStatus: people.find(item => item.id === portalPersonId).identityStatus })
      assert.equal(rest, '')
      const item = { id: uuid(280 + permitRequests.length), version: 0, person, ...quote, status: 'SUBMITTED', channel: 'PORTAL', payment: null, paymentDueAt: null,
        submittedAt: new Date().toISOString(), submittedBy: person.firstName + ' ' + person.lastName, approvedBy: null, approvedAt: null, closedBy: null, closedAt: null,
        closeReason: null, payments: [], permit: null, earlier: [], refunds: [],
        possibleDuplicates: [{ id: uuid(1801), firstName: person.firstName, lastName: person.lastName, birthDate: person.birthDate }] }
      permitRequests.push(item)
      return respond(ownRequestView(item), 201)
    }
    if (path === '/api/v1/posts' || path.startsWith('/api/v1/posts/')) {
      // Posts are read and published without a role; the association administrator removes one in their role.
      sitePosts ??= [{ id: uuid(1500), associationId: orgId, associationName: org.name, authorId: uuid(1600), authorName: 'Ana Marić', authorPhotoUpdatedAt: date, description: 'Klen sa Vrbasa',
        createdAt: date, own: false, likes: 2, liked: false, comments: 1, media: [{ id: uuid(1501), kind: 'IMAGE', contentType: 'image/png', size: 68 }] },
        { id: uuid(1502), associationId: uuid(990), associationName: 'Udruženje Una', authorId: uuid(1601), authorName: 'Nikola Jovanović', authorPhotoUpdatedAt: null, description: 'Smuđ na Uni',
          createdAt: date, own: false, likes: 0, liked: false, comments: 0, media: [{ id: uuid(1503), kind: 'IMAGE', contentType: 'image/png', size: 68 }] }]
      // The public profile of an author: name, photo and how many posts are shown.
      if (path === '/api/v1/posts/authors') {
        const wanted = (url.searchParams.get('search') ?? '').toLowerCase()
        calls.push({ method: 'GET', resource: 'posts/authors/search', context: '', query: url.search })
        const shown = new Map(sitePosts.map(post => [post.authorId, { id: post.authorId, name: post.authorName, photoUpdatedAt: post.authorPhotoUpdatedAt,
          posts: sitePosts.filter(item => item.authorId === post.authorId).length }]))
        return respond([...shown.values()].filter(user => wanted && user.name.toLowerCase().includes(wanted)))
      }
      if (path === '/api/v1/posts/mine/count') return respond({ posts: sitePosts.filter(post => post.own).length })
      if (path.startsWith('/api/v1/posts/authors/')) {
        if (path.endsWith('/photo')) return route.fulfill({ status: 200, contentType: 'image/png', body: Buffer.from(PIXEL, 'base64') })
        const authorId = path.split('/')[5]
        const theirs = sitePosts.filter(post => post.authorId === authorId)
        calls.push({ method: 'GET', resource: 'posts/authors', context: req.headers()['x-access-context'] ?? '' })
        if (!theirs.length) return route.fulfill({ status: 404, contentType: 'application/json', body: '{"detail":"Profil nije dostupan."}' })
        return respond({ id: authorId, name: theirs[0].authorName, photoUpdatedAt: theirs[0].authorPhotoUpdatedAt, posts: theirs.length })
      }
      if (path.endsWith('/author-photo') || path.includes('/media/')) return route.fulfill({ status: 200, contentType: 'image/png', body: Buffer.from(PIXEL, 'base64') })
      // Likes and comments are given without a role; the administrator of the association removes a comment in their role.
      const postId = path.split('/')[4]
      if (path.endsWith('/likes')) {
        const post = sitePosts.find(item => item.id === postId)
        const likers = [{ id: uuid(1603), name: 'Marko Petrović', photoUpdatedAt: date, own: false }, { id: uuid(1601), name: 'Nikola Jovanović', photoUpdatedAt: null, own: false }]
        return respond([...(post.liked ? [{ id: uuid(1602), name: 'Test administrator', photoUpdatedAt: null, own: true }] : []), ...likers].slice(0, post.likes))
      }
      if (path.endsWith('/like')) {
        assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
        const post = sitePosts.find(item => item.id === postId)
        const like = req.method() === 'PUT'
        if (like !== post.liked) { post.likes += like ? 1 : -1; post.liked = like }
        calls.push({ method: req.method(), resource: 'posts/like', context: '' })
        return respond({ likes: post.likes, liked: post.liked })
      }
      if (path.includes('/comments')) {
        postComments[postId] ??= postId === uuid(1500) ? [{ id: uuid(1530), authorId: uuid(1603), authorName: 'Marko Petrović', authorPhotoUpdatedAt: null, text: 'Svaka čast!', createdAt: date, own: false }] : []
        if (req.method() === 'GET') return respond(postComments[postId])
        assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
        if (path.endsWith('/removal')) {
          const commentId = path.split('/')[6]
          calls.push({ method: 'POST', resource: 'posts/comments/removal', context: req.headers()['x-access-context'] ?? '' })
          postComments[postId] = postComments[postId].filter(item => item.id !== commentId)
          return route.fulfill({ status: 204 })
        }
        const comment = { id: uuid(1540 + postComments[postId].length), authorId: uuid(1602), authorName: 'Test administrator', authorPhotoUpdatedAt: null,
          text: req.postDataJSON().text, createdAt: date, own: true }
        calls.push({ method: 'POST', resource: 'posts/comments', context: req.headers()['x-access-context'] ?? '', body: req.postDataJSON() })
        postComments[postId].push(comment)
        return respond(comment, 201)
      }
      if (req.method() === 'GET') {
        assert.ok(!req.headers()['x-access-context'], 'Posts are read without a role')
        const query = new URL(req.url()).searchParams
        const association = query.get('association')
        calls.push({ method: 'GET', resource: 'posts', context: '', query: new URL(req.url()).search })
        return respond(sitePosts.filter(post => (!association || post.associationId === association) && (query.get('mine') !== 'true' || post.own)
          && (!query.get('author') || post.authorId === query.get('author'))))
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      if (path === '/api/v1/posts') {
        assert.ok(!req.headers()['x-access-context'], 'A post is published without a role')
        const form = await new Response(req.postDataBuffer(), { headers: { 'Content-Type': req.headers()['content-type'] } }).formData()
        const association = form.get('association')
        assert.ok(association, 'A post is published only with an association')
        const files = form.getAll('files')
        assert.deepEqual([...new Set(form.keys())], ['association', 'description', 'files'])
        if (contextMode === 'angler') {
          for (const file of files) catchUploads.push({ name: file.name, data: Buffer.from(await file.arrayBuffer()) })
        }
        const post = { id: uuid(1510 + sitePosts.length), associationId: association, associationName: association === orgId ? org.name : 'Udruženje Una',
          authorId: uuid(1602), authorName: 'Test administrator', authorPhotoUpdatedAt: null, description: form.get('description').replaceAll('\r\n', '\n'), createdAt: date, own: true, likes: 0, liked: false, comments: 0,
          media: files.map((file, index) => ({ id: uuid(1520 + index), kind: file.type.startsWith('video/') ? 'VIDEO' : 'IMAGE', contentType: file.type, size: file.size })) }
        calls.push({ method: 'POST', resource: 'posts', context: '', body: { association, description: post.description, files: files.map(file => file.name) } })
        sitePosts.unshift(post)
        return respond(post, 201)
      }
      const id = path.split('/')[4]
      calls.push({ method: 'POST', resource: 'posts/removal', context: req.headers()['x-access-context'] ?? '', body: req.postDataJSON() })
      sitePosts = sitePosts.filter(post => post.id !== id)
      return route.fulfill({ status: 204 })
    }
    if (path.startsWith('/api/v1/site/')) {
      // The web site of associations is read by every signed-in user without a role, and nothing on it is changed.
      assert.equal(req.method(), 'GET', 'The web site only reads')
      assert.ok(!req.headers()['x-access-context'], 'The web site is read without a role')
      calls.push({ method: 'GET', resource: path.replace('/api/v1/', ''), context: '' })
      if (path === '/api/v1/site/associations') return respond([{ id: orgId, name: org.name, emblemUpdatedAt: null },
        { id: uuid(990), name: 'Udruženje Una', emblemUpdatedAt: null }].filter(item => item.name.toLowerCase().includes((url.searchParams.get('search') ?? '').toLowerCase())))
      const day = businessToday
      if (path === '/api/v1/site/associations/' + orgId) return respond({ id: orgId, name: org.name, contactEmail: org.contactEmail, contactPhone: '051 123 456',
        emblemUpdatedAt: null, day,
        areas: [{ id: uuid(31), name: 'Vrbas – donji tok', managedFrom: null, bans: [{ from: date, until: null, reason: 'Mrijest' }] },
          { id: uuid(32), name: 'Pliva', managedFrom: null, bans: [] }],
        permits: [{ productId: uuid(270), name: 'Dnevna dozvola', duration: 'DAY', maxDays: null, price: '15.00', exemptionBasis: null,
            membershipRequired: false, validFrom: day, validUntil: null, terms: 'Ribolov s obale.', areas: [{ id: uuid(31), name: 'Vrbas – donji tok' }] },
          { productId: uuid(272), name: 'Dječja dozvola', duration: 'CALENDAR_YEAR', maxDays: null, price: '0.00', exemptionBasis: 'Djeca do 14 godina',
            membershipRequired: true, validFrom: day, validUntil: null, terms: null, areas: [{ id: uuid(31), name: 'Vrbas – donji tok' }] }],
        membership: [{ categoryId: uuid(400), name: 'Redovni član', amount: '50.00', validFrom: day.slice(0, 4) + '-01-01' }] })
      if (path === '/api/v1/site/associations/' + uuid(990)) return respond({ id: uuid(990), name: 'Udruženje Una', contactEmail: null, contactPhone: null,
        emblemUpdatedAt: null, day, areas: [], permits: [], membership: [] })
      return respond({ detail: 'Udruženje nije dostupno.' }, 404)
    }
    if(path.startsWith('/api/v1/invitations/')) {
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      assert.equal(req.postDataJSON().token, uuid(20)+'.'+'A'.repeat(43))
      calls.push({ resource: path, body: req.postDataJSON() })
      return respond(path.endsWith('/preview') ? { role:'OPERATOR', organization:org.name, expiresAt:date, validUntil:null } : { assignmentId:uuid(21), role:'OPERATOR', organization:org.name })
    }
    if (path.startsWith('/api/v1/account-invitations/')) {
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      assert.equal(req.postDataJSON().token, accountLink, 'The link travels in the body')
      calls.push({ resource: path, body: req.postDataJSON() })
      const person = people.find(item => item.invitation?.id === accountInvitationId)
      if (path.endsWith('/code')) return respond({ expiresAt: date, resendAfter: date })
      if (path.endsWith('/accept') && req.postDataJSON().code !== '482913') return respond({ detail: 'Kod nije ispravan. Preostalo pokušaja: 4.' }, 400)
      if (path.endsWith('/accept')) {
        person.account = { id: uuid(61), version: 0, linkedAt: date }
        person.invitation = { ...person.invitation, status: 'ACCEPTED' }
        personEvent('ACCOUNT_LINKED', { actor: null, actorRole: 'ANGLER' })
      }
      return respond({ organization: org.name, firstName: person.firstName, lastName: person.lastName, expiresAt: person.invitation.expiresAt })
    }
    if (path === '/api/v1/people' || path.startsWith('/api/v1/people/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/people'.length)
      assert.ok([association, operator].includes(staff), 'People are kept by association staff only')
      if (req.method() === 'GET') {
        if (rest === '') return respond({ items: people.map(personView), page: 0, hasNext: false })
        if (rest.endsWith('/events')) {
          assert.equal(staff, association, 'Only the administrator reads the audit of people')
          return respond({ items: personEvents, page: 0, hasNext: false })
        }
        return respond(personDetails(people.find(person => '/' + person.id === rest)))
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON()
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource: 'people' + rest, context: staff, body })
      if (rest === '') {
        const same = people.filter(person => person.firstName === body.firstName && person.lastName === body.lastName && person.birthDate === body.birthDate)
        if (same.length && !body.confirmedDistinct) return respond({ detail: 'U evidenciji udruženja već postoji osoba s istim imenom, prezimenom i datumom rođenja.', candidates: same.map(personView) }, 409)
        const { confirmedDistinct, ...data } = body
        const item = { id: uuid(50 + people.length), version: 0, ...data, identityStatus: 'UNVERIFIED', checks: [], account: null, invitation: null }
        people.push(item); personEvent('PERSON_REGISTERED')
        return respond(personDetails(item), 201)
      }
      const person = people.find(item => rest.startsWith('/' + item.id))
      if (rest.endsWith('/account-invitations')) {
        assert.equal(body.version, person.version)
        assert.equal(person.identityStatus, 'VERIFIED', 'An account is offered only after the identity check')
        assert.equal(person.account, null)
        person.invitation = { id: accountInvitationId, version: 0, email: body.email.trim().toLowerCase(), createdAt: date, expiresAt: '2026-11-25T10:00:00Z',
          status: 'PENDING', sentAt: null, attempts: 0, deliveryFailure: null }
        personEvent('ACCOUNT_INVITED')
        return respond(personDetails(person), 201)
      }
      if (/\/account-invitations\/[^/]+\/revoke$/.test(rest)) {
        assert.equal(body.version, person.invitation.version)
        person.invitation = { ...person.invitation, version: person.invitation.version + 1, status: 'REVOKED' }
        personEvent('ACCOUNT_INVITATION_REVOKED')
        return respond(personDetails(person))
      }
      if (rest.endsWith('/account/unlink')) {
        assert.equal(staff, association, 'Only the administrator ends an account link')
        assert.equal(body.version, person.account.version)
        assert.ok(body.reason)
        person.account = null
        personEvent('ACCOUNT_UNLINKED', { reason: body.reason })
        return respond(personDetails(person))
      }
      assert.equal(body.version, person.version, 'Writes carry the version that was shown')
      if (rest.endsWith('/identity-verifications')) {
        person.version++; person.identityStatus = 'VERIFIED'
        person.checks.unshift({ id: uuid(70 + person.checks.length), method: body.method, verifiedAt: date, verifiedBy: 'Test operater', note: body.note })
        personEvent('IDENTITY_VERIFIED')
        return respond(personDetails(person))
      }
      assert.ok(body.reason, 'A change of personal data states its reason')
      const identityChanged = person.firstName !== body.firstName || person.lastName !== body.lastName || person.birthDate !== body.birthDate
      personEvent('PERSON_UPDATED', { reason: body.reason, ...(identityChanged ? { previousFirstName: person.firstName, previousLastName: person.lastName, previousBirthDate: person.birthDate } : {}) })
      const { version, reason, ...data } = body
      Object.assign(person, data, { version: person.version + 1, identityStatus: identityChanged ? 'UNVERIFIED' : person.identityStatus })
      return respond(personDetails(person))
    }
    if (path === '/api/v1/membership-categories' || path.startsWith('/api/v1/membership-categories/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/membership-categories'.length)
      assert.ok([association, operator].includes(staff), 'The price list is read by association staff only')
      if (req.method() === 'GET') return respond(categories)
      assert.equal(staff, association, 'Only the administrator keeps categories and the price list')
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON()
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource: 'membership-categories' + rest, context: staff, body })
      if (rest === '') {
        const item = { id: uuid(100 + categories.length), version: 0, name: body.name, retiredAt: null, exemptionAllowed: body.exemptionAllowed === true, regular: false, fees: [] }
        categories.push(item)
        return respond(item, 201)
      }
      const category = categories.find(item => rest.startsWith('/' + item.id))
      if (rest.endsWith('/retire')) {
        assert.equal(body.version, category.version)
        category.version++; category.retiredAt = date
        return respond(category)
      }
      if (rest.endsWith('/exemption')) {
        assert.equal(body.version, category.version)
        assert.equal(body.allowed, !category.exemptionAllowed)
        category.version++; category.exemptionAllowed = body.allowed
        return respond(category)
      }
      assert.match(body.amount, /^\d{1,8}(\.\d{1,2})?$/, 'An amount is sent with a decimal point')
      if (rest.endsWith('/fees')) {
        assert.match(body.validFrom, /^\d{4}-\d{2}-\d{2}$/, 'A price starts on a calendar date')
        category.fees.push({ id: uuid(110 + category.fees.length), version: 0, validFrom: body.validFrom, validUntil: null, amount: Number(body.amount).toFixed(2),
          used: false, createdBy: 'Test administrator', createdAt: date })
        return respond(category, 201)
      }
      const fee = category.fees.find(item => rest.endsWith('/fees/' + item.id))
      assert.equal(body.version, fee.version)
      assert.ok(body.reason, 'A corrected amount states its reason')
      assert.equal(fee.used, false, 'A price that a request refers to is final')
      fee.version++; fee.amount = Number(body.amount).toFixed(2)
      return respond(category)
    }
    if (path === '/api/v1/memberships' || path.startsWith('/api/v1/memberships/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/memberships'.length)
      assert.ok([association, operator].includes(staff), 'Memberships are kept by association staff only')
      if (req.method() === 'GET') {
        const status = url.searchParams.get('status'), person = url.searchParams.get('person'), year = url.searchParams.get('year')
        if (rest === '') return respond({ items: memberships.filter(item => (!status || item.status === status) && (!person || item.person.id === person)
          && (!year || (item.startDate < (Number(year) + 1) + '-01-01' && item.endDate > year + '-01-01'))).map(membershipView), page: 0, hasNext: false })
        return respond(membershipDetails(memberships.find(item => '/' + item.id === rest)))
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON()
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource: 'memberships' + rest, context: staff, body })
      const author = staff === association ? { actor: 'Test administrator', actorRole: 'ASSOCIATION_ADMIN' } : { actor: 'Test operater', actorRole: 'OPERATOR' }
      if (rest === '') {
        const person = people.find(item => item.id === body.personId), category = categories.find(item => item.id === body.categoryId)
        const fee = category.fees.findLast(item => item.validFrom <= body.startDate)
        assert.ok(body.endDate > body.startDate)
        fee.used = true
        const item = { id: uuid(120 + memberships.length), version: 0, person: { id: person.id, firstName: person.firstName, lastName: person.lastName, birthDate: person.birthDate },
          category: { id: category.id, name: category.name }, startDate: body.startDate, endDate: body.endDate, status: 'REQUESTED', validity: 'CURRENT', fee: fee.amount,
          note: body.note, nationalId: body.nationalId, identityCardNumber: body.identityCardNumber,
          history: [{ id: uuid(140), occurredAt: date, previousStatus: null, newStatus: 'REQUESTED', ...author, reason: null }] }
        memberships.push(item)
        return respond(membershipDetails(item), 201)
      }
      const item = memberships.find(candidate => rest === '/' + candidate.id + '/status')
      assert.equal(body.version, item.version, 'Writes carry the version that was shown')
      if (item.status !== 'REQUESTED') assert.equal(staff, association, 'Only the administrator changes an approved membership')
      item.history.push({ id: uuid(140 + item.history.length), occurredAt: date, previousStatus: item.status, newStatus: body.status, ...author, reason: body.reason })
      // Approving a request opens its fee obligation in the same step.
      if (item.status === 'REQUESTED' && body.status === 'APPROVED') obligations.push({ id: uuid(160 + obligations.length), version: 0, membershipId: item.id, amount: item.fee, payments: [] })
      item.status = body.status; item.version++
      return respond(membershipDetails(item))
    }
    if (path === '/api/v1/obligations' || path.startsWith('/api/v1/obligations/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/obligations'.length)
      assert.ok([association, operator].includes(staff), 'Fees are kept by association staff only')
      if (req.method() === 'GET') {
        // The membership list asks for the fees of a whole page at once, repeating the membership parameter.
        const state = url.searchParams.get('state'), wanted = url.searchParams.getAll('membership')
        if (rest === '') return respond({ items: obligations.map(obligationView).filter(item => (!state || item.state === state) && (!wanted.length || wanted.includes(item.membership.id))), page: 0, hasNext: false })
        return respond(obligationDetails(obligations.find(item => '/' + item.id === rest)))
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON(), key = req.headers()['idempotency-key']
      calls.push({ method: req.method(), resource: 'obligations' + rest, context: staff, body, key })
      const item = obligations.find(candidate => rest.startsWith('/' + candidate.id + '/'))
      if (rest.endsWith('/payments')) {
        assert.match(key ?? '', /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/, 'A payment carries its operation key')
        assert.match(body.amount, /^\d{1,8}(\.\d{1,2})?$/, 'An amount is sent with a decimal point')
        // The same key returns the payment already recorded, as the server does.
        if (item.payments.some(payment => payment.key === key)) return respond(obligationDetails(item))
        if (obligationView(item).state !== 'UNSETTLED') return respond({ detail: 'Članarina je već plaćena. Osvježite pregled.' }, 409)
        const author = staff === association ? { recordedBy: 'Test administrator', recordedByRole: 'ASSOCIATION_ADMIN' } : { recordedBy: 'Test operater', recordedByRole: 'OPERATOR' }
        item.payments.push({ id: uuid(170 + item.payments.length), version: 0, key, method: body.method, amount: Number(body.amount).toFixed(2), collectedOn: body.collectedOn,
          reference: body.reference, note: body.note, ...author, recordedAt: date, reversedAt: null, reversedBy: null, reversalReason: null })
        // The payment is written, but the response is lost on the way back.
        if (dropPaymentResponse) { dropPaymentResponse = false; return route.abort('failed') }
        return respond(obligationDetails(item), 201)
      }
      assert.equal(staff, association, 'Only the administrator reverses a payment or decides on a fee')
      assert.ok(body.reason, 'A reversal or a decision states its reason')
      if (rest.endsWith('/reversal')) {
        const payment = item.payments.find(candidate => rest.endsWith('/payments/' + candidate.id + '/reversal'))
        assert.equal(body.version, payment.version)
        Object.assign(payment, { version: payment.version + 1, reversedAt: date, reversedBy: 'Test administrator', reversalReason: body.reason })
        return respond(obligationDetails(item))
      }
      assert.equal(body.version, item.version, 'A decision carries the version that was shown')
      Object.assign(item, { version: item.version + 1, outcome: rest.endsWith('/exemption') ? 'EXEMPTED' : 'CLOSED', decidedAt: date, decidedBy: 'Test administrator', decisionReason: body.reason })
      return respond(obligationDetails(item))
    }
    if (path === '/api/v1/permit-products' || path.startsWith('/api/v1/permit-products/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/permit-products'.length)
      assert.ok([association, operator].includes(staff), 'The permit catalog is read by association staff only')
      // A product that was never published does not exist for operators.
      const visible = item => staff === association || item.versions.some(version => version.publishedAt)
      if (req.method() === 'GET') {
        if (rest === '') return respond(permitProducts.filter(visible).map(item => permitView(item, staff)))
        if (rest === '/areas') { assert.equal(staff, association, 'Only the administrator chooses the coverage'); return respond(permitAreas) }
        const item = permitProducts.find(candidate => '/' + candidate.id === rest)
        return item && visible(item) ? respond(permitView(item, staff)) : respond({ detail: 'Proizvod nije dostupan.' }, 404)
      }
      assert.equal(staff, association, 'Only the administrator keeps the permit catalog')
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON() ?? {}
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource: 'permit-products' + rest, context: staff, body })
      const offer = () => {
        assert.match(body.price, /^\d{1,8}(\.\d{1,2})?$/, 'A price is sent with a decimal point')
        assert.match(body.validFrom, /^\d{4}-\d{2}-\d{2}$/, 'An offer starts on a calendar date')
        assert.ok(body.validUntil === null || body.validUntil > body.validFrom, 'An offer ends on the first day that is no longer offered')
        assert.equal(Number(body.price) === 0, body.exemptionBasis !== null, 'Only a free permit names the basis of the exemption')
        assert.equal(body.duration === 'DATE_RANGE', body.maxDays !== null, 'Only a date range has a number of days')
        assert.ok(Array.isArray(body.areaIds), 'The chosen areas are always sent, none meaning every area managed for the whole offer')
        const { version, areaIds, ...data } = body
        const covered = area => area.id !== uuid(32) || (body.validUntil !== null && body.validUntil <= plivaEnd)
        return { ...data, price: Number(body.price).toFixed(2),
          areas: permitAreas.filter(area => areaIds.length ? areaIds.includes(area.id) : covered(area)).map(({ id, name }) => ({ id, name })) }
      }
      const addVersion = (item, data) => item.versions.push({ id: uuid(200 + 10 * permitProducts.indexOf(item) + item.versions.length), version: 0, ...data,
        createdBy: 'Test administrator', createdAt: date, publishedBy: null, publishedAt: null })
      if (rest === '') {
        const item = { id: uuid(190 + permitProducts.length), version: 0, retiredAt: null, versions: [] }
        permitProducts.push(item); addVersion(item, offer())
        return respond(permitView(item, staff), 201)
      }
      const item = permitProducts.find(candidate => rest.startsWith('/' + candidate.id + '/'))
      const draft = item.versions.find(version => !version.publishedAt)
      if (rest.endsWith('/retire')) {
        assert.equal(body.version, item.version, 'Retiring carries the version of the product that was shown')
        item.version++; item.retiredAt = date
        return respond(permitView(item, staff))
      }
      if (rest.endsWith('/publication')) {
        assert.equal(body.version, draft.version, 'Publishing carries the version of the draft that was shown')
        if (draft.areas.some(area => area.id === uuid(32)) && (!draft.validUntil || draft.validUntil > plivaEnd)) return respond({ detail: 'Nadležnost udruženja nad područjem „Pliva” '
          + 'prestaje prije kraja ponude. Posljednji dan ponude može biti najkasnije ' + dayLabel(plivaLast) + ', ili uklonite područje.' }, 409)
        Object.assign(draft, { publishedAt: date, publishedBy: 'Test administrator' })
        return respond(permitView(item, staff))
      }
      if (req.method() === 'POST') {
        assert.equal(draft, undefined, 'A product has one draft at a time')
        const { id, version, publishedAt, publishedBy, createdAt, createdBy, ...data } = item.versions.filter(candidate => candidate.publishedAt).at(-1)
        addVersion(item, { ...data, validFrom: data.validFrom < businessToday ? businessToday : shiftDay(data.validFrom, 1) })
        return respond(permitView(item, staff), 201)
      }
      assert.equal(body.version, draft.version, 'Saving carries the version of the draft that was shown')
      Object.assign(draft, offer(), { version: draft.version + 1 })
      return respond(permitView(item, staff))
    }
    if (path === '/api/v1/fishing-bans' || path.startsWith('/api/v1/fishing-bans/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/fishing-bans'.length)
      assert.ok([association, operator].includes(staff), 'Bans are read by association staff only')
      if (req.method() === 'GET') {
        if (rest === '') return respond(banList())
        assert.equal(rest, '/areas')
        assert.equal(staff, association, 'Only the administrator chooses the area of a ban')
        return respond(permitAreas)
      }
      assert.equal(staff, association, 'Only the administrator publishes and lifts bans')
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON() ?? {}
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource: 'fishing-bans' + rest, context: staff, body })
      assert.ok(body.reason?.trim(), 'Publishing and lifting state a reason')
      const now = new Date().toISOString()
      if (rest === '') {
        for (const day of [body.firstDay, body.lastDay]) assert.ok(day === null || /^\d{4}-\d{2}-\d{2}$/.test(day), 'A ban is published by calendar days')
        assert.ok(body.firstDay === null || body.firstDay >= businessToday, 'A ban is never backdated')
        assert.ok(body.lastDay === null || body.lastDay >= (body.firstDay ?? businessToday), 'The last day is not before the first one')
        const area = permitAreas.find(item => item.id === body.areaId)
        if (area.id === uuid(32) && body.firstDay >= plivaEnd) return respond({ detail: 'Udruženje ne upravlja područjem „Pliva” na prvi dan zabrane. Izaberite drugi početak.' }, 409)
        const item = { id: uuid(250 + fishingBans.length), version: 0, area: { id: area.id, name: area.name },
          startsAt: body.firstDay && body.firstDay > businessToday ? sarajevoMidnight(body.firstDay) : now,
          endsAt: body.lastDay ? sarajevoMidnight(shiftDay(body.lastDay, 1)) : null, reason: body.reason.trim(), createdBy: 'Test administrator', createdAt: now,
          liftedAt: null, liftedBy: null, liftReason: null }
        fishingBans.push(item)
        return respond(banView(item), 201)
      }
      const item = fishingBans.find(candidate => rest === '/' + candidate.id + '/lifting')
      assert.equal(body.version, item.version, 'Lifting carries the version of the ban that was shown')
      Object.assign(item, { version: item.version + 1, liftedAt: now, liftedBy: 'Test administrator', liftReason: body.reason.trim() })
      return respond(banView(item))
    }
    if (path === '/api/v1/permit-requests' || path.startsWith('/api/v1/permit-requests/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/permit-requests'.length)
      assert.ok([association, operator].includes(staff), 'Permit requests are kept by association staff only')
      if (req.method() === 'GET') {
        if (rest === '') {
          const search = (url.searchParams.get('search') ?? '').toLowerCase(), status = url.searchParams.get('status')
          return respond({ items: permitRequests.filter(item => (!status || item.status === status)
            && (item.person.firstName + ' ' + item.person.lastName).toLowerCase().includes(search)).map(requestView).reverse(), page: 0, hasNext: false })
        }
        // UPL-05: paid requests without a permit, the longest waiting first.
        if (rest === '/unissued') return respond(permitRequests.filter(item => ['APPROVED', 'EXPIRED'].includes(item.status) && item.payment === 'SETTLED')
          .map(item => ({ request: requestView(item), paidOn: item.payments.at(-1).collectedOn,
            daysWaiting: Math.round((Date.parse(businessToday) - Date.parse(item.payments.at(-1).collectedOn)) / 86400000), blockers: requestDetails(item).blockers })))
        const item = permitRequests.find(candidate => '/' + candidate.id === rest)
        return item ? respond(requestDetails(item)) : respond({ detail: 'Zahtjev nije dostupan.' }, 404)
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON() ?? {}, key = req.headers()['idempotency-key']
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource: 'permit-requests' + rest, context: staff, body, key })
      const actor = staff === association ? 'Test administrator' : 'Test operater', now = new Date().toISOString()
      if (rest === '' || rest === '/preview') {
        const quote = requestQuote(body)
        const open = permitRequests.some(item => ['SUBMITTED', 'APPROVED'].includes(item.status) && item.person.id === quote.person.id
          && item.product.id === quote.product.id && item.firstDay <= quote.lastDay && quote.firstDay <= item.lastDay)
        if (open) return respond({ detail: 'Za osobu već postoji otvoren zahtjev za ovu dozvolu u tom periodu.' }, 409)
        if (rest === '/preview') return respond(quote)
        const item = { id: uuid(280 + permitRequests.length), version: 0, ...quote, status: 'SUBMITTED', payment: null, paymentDueAt: null, submittedAt: now,
          submittedBy: actor, approvedBy: null, approvedAt: null, closedBy: null, closedAt: null, closeReason: null, payments: [], permit: null,
          earlier: [], refunds: [] }
        permitRequests.push(item)
        return respond(requestDetails(item), 201)
      }
      const item = permitRequests.find(candidate => rest.startsWith('/' + candidate.id + '/'))
      // Numbers run per year of issue, as the server keeps them.
      const issue = () => {
        const year = businessToday.slice(0, 4)
        permitNumbers[year] = (permitNumbers[year] ?? 0) + 1
        item.permit = { id: uuid(300 + permitRequests.indexOf(item)), number: year + '-' + String(permitNumbers[year]).padStart(6, '0'),
          holder: item.person.firstName + ' ' + item.person.lastName, startsAt: item.startMode === 'AT_ISSUE' ? now : sarajevoMidnight(item.firstDay),
          endsAt: item.endsAt, issuedAt: now, issuedBy: actor, revokedAt: null, revokedBy: null, revocationReason: null }
        Object.assign(item, { status: 'ISSUED', version: item.version + 1 })
      }
      // UPL-07: every refund step is the administrator's; the request carries its version, a decision that of the refund.
      if (rest.includes('/refunds')) {
        assert.equal(staff, association, 'Only the administrator keeps refunds')
        if (rest.endsWith('/refunds')) {
          assert.equal(body.version, item.version, 'A refund request carries the version of the request that was shown')
          assert.ok(body.reason?.trim(), 'A refund states a reason')
          assert.ok(['APPROVED', 'EXPIRED', 'ISSUED'].includes(item.status) && item.payment === 'SETTLED' && !openRefund(item), 'A paid request is refunded once')
          item.refunds.push({ id: uuid(350 + item.refunds.length), version: 0, paymentId: item.payments.at(-1).id, amount: item.amount, status: 'REQUESTED',
            reason: body.reason.trim(), requestedBy: actor, requestedAt: now, decidedBy: null, decidedAt: null, rejectionReason: null, method: null,
            paidOn: null, reference: null, executedBy: null, executedAt: null })
          return respond(requestDetails(item))
        }
        const refund = item.refunds.find(candidate => rest.startsWith('/' + item.id + '/refunds/' + candidate.id + '/'))
        assert.equal(body.version, refund.version, 'A refund step carries the version of the refund that was shown')
        if (rest.endsWith('/approval') || rest.endsWith('/rejection')) {
          assert.equal(refund.status, 'REQUESTED', 'Only a requested refund is decided')
          const approved = rest.endsWith('/approval')
          if (!approved) assert.ok(body.reason?.trim(), 'A rejection states a reason')
          // ODL-14: approval revokes the permit in force with the reason of the refund.
          if (approved && item.permit && !item.permit.revokedAt)
            Object.assign(item.permit, { revokedAt: now, revokedBy: actor, revocationReason: refund.reason })
          Object.assign(refund, { status: approved ? 'APPROVED' : 'REJECTED', version: refund.version + 1, decidedBy: actor, decidedAt: now,
            rejectionReason: approved ? null : body.reason.trim() })
          return respond(requestDetails(item))
        }
        assert.ok(rest.endsWith('/execution'))
        assert.equal(refund.status, 'APPROVED', 'Only an approved refund is paid out')
        assert.ok(['CASH', 'BANK_TRANSFER'].includes(body.method) && body.paidOn <= businessToday && body.reference?.trim(), 'A payout names how, when and its reference')
        Object.assign(refund, { status: 'EXECUTED', version: refund.version + 1, method: body.method, paidOn: body.paidOn, reference: body.reference.trim(),
          executedBy: actor, executedAt: now })
        // The obligation closes; a request without a permit is closed without issue.
        Object.assign(item, { payment: 'CLOSED' }, ['APPROVED', 'EXPIRED'].includes(item.status)
          ? { status: 'CLOSED_WITHOUT_ISSUE', version: item.version + 1, closedBy: actor, closedAt: now, closeReason: refund.reason } : {})
        return respond(requestDetails(item))
      }
      if (rest.endsWith('/payments')) {
        assert.match(key ?? '', /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/, 'A payment carries its operation key')
        // The same key returns the payment already recorded, as the server does.
        if (item.payments.some(payment => payment.key === key)) return respond(requestDetails(item))
        assert.equal(item.payment, 'UNSETTLED', 'Only an approved, unpaid request takes a payment')
        assert.equal(body.amount, item.amount, 'A permit is paid in full, with a decimal point')
        assert.match(body.collectedOn, /^\d{4}-\d{2}-\d{2}$/)
        item.payments.push({ id: uuid(310 + item.payments.length), key, method: body.method, amount: body.amount, collectedOn: body.collectedOn,
          reference: body.reference, note: body.note, recordedBy: actor, recordedAt: now, reversedAt: null, reversedBy: null, reversalReason: null })
        item.payment = 'SETTLED'
        // The payment is written, but the response is lost on the way back.
        if (dropPaymentResponse) { dropPaymentResponse = false; return route.abort('failed') }
        return respond(requestDetails(item), 201)
      }
      if (rest.endsWith('/permit')) {
        // Issuing again returns the permit already issued.
        if (item.status !== 'ISSUED') {
          assert.ok((item.status === 'APPROVED' || (item.status === 'EXPIRED' && !paidLate(item))) && ['SETTLED', 'EXEMPTED'].includes(item.payment) && !openRefund(item),
            'A permit is issued once it is paid, and paid on time')
          issue()
        }
        return respond(requestDetails(item))
      }
      assert.equal(body.version, item.version, 'A decision carries the version of the request that was shown')
      if (rest.endsWith('/approval')) {
        assert.equal(item.status, 'SUBMITTED')
        assert.equal(people.find(person => person.id === item.person.id).identityStatus, 'VERIFIED', 'A request is approved after the identity check')
        const limit = Date.parse(item.startMode === 'ON_DATE' ? sarajevoMidnight(item.firstDay) : item.endsAt)
        Object.assign(item, { status: 'APPROVED', version: item.version + 1, approvedBy: actor, approvedAt: now,
          payment: Number(item.amount) === 0 ? 'EXEMPTED' : 'UNSETTLED', paymentDueAt: new Date(Math.min(Date.now() + 48 * 3600000, limit)).toISOString() })
        // A free permit is issued at once.
        if (item.payment === 'EXEMPTED') issue()
        return respond(requestDetails(item))
      }
      assert.ok(body.reason?.trim(), 'Rejecting and cancelling state a reason')
      if (rest.endsWith('/rejection')) assert.equal(item.status, 'SUBMITTED', 'Only a submitted request is rejected')
      else assert.ok(item.status === 'SUBMITTED' || (['APPROVED', 'EXPIRED'].includes(item.status) && item.payment === 'UNSETTLED'), 'Only an unpaid request is cancelled')
      Object.assign(item, { status: rest.endsWith('/rejection') ? 'REJECTED' : 'CANCELLED', version: item.version + 1, closedBy: actor, closedAt: now,
        closeReason: body.reason.trim(), payment: item.payment && 'CLOSED' })
      return respond(requestDetails(item))
    }
    if (path === '/api/v1/inspections' || path.startsWith('/api/v1/inspections/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/inspections'.length), now = new Date().toISOString(), warden = staff === wardenRole
      assert.ok(warden || staff === association, 'Inspections are open to their warden and to the administrator of the association')
      // A warden does not see the accounts of the association's staff.
      const seen = item => ({ ...item, supplements: item.supplements.map(entry => ({ ...entry, author: warden ? null : entry.author })) })
      if (req.method() === 'GET') {
        calls.push({ method: 'GET', resource: 'inspections', context: staff, body: Object.fromEntries(url.searchParams) })
        const wanted = url.searchParams.get('finding')
        return respond({ items: inspections.filter(item => !wanted || item.finding === wanted).map(seen), page: 0, hasNext: false })
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = JSON.parse(req.postData())
      calls.push({ method: req.method(), resource: 'inspections' + rest, context: staff, body })
      assert.match(body.id, /^[0-9a-f-]{36}$/)
      if (rest === '') {
        assert.ok(warden, 'Only a warden saves an inspection')
        assert.equal(body.areaId, areaId)
        const earlier = inspections.find(item => item.id === body.id)
        if (earlier) return respond(seen(earlier))
        assert.ok(body.note || (body.finding === 'NO_IRREGULARITY' && body.verdict === 'VALID'), 'Everything but a valid permit is explained')
        assert.equal(body.finding === 'IRREGULARITY', body.irregularity !== null)
        const { id, areaId: _, number, ...data } = body
        const item = { id, recordedAt: now, inspector: 'Čuvar Marko', area: { id: areaId, name: 'Vrbas – gornji tok' }, locationMethod: 'MANUAL', ...data, number,
          permit: data.document === 'PERMIT' ? { id: wardenPermit.id, number, holder: wardenPermit.holder } : null,
          checkedAt: data.document === 'UNKNOWN_NUMBER' ? now : data.checkedAt, supplements: [] }
        inspections.unshift(item)
        if (loseAnswer) { loseAnswer = false; return route.abort('connectionreset') }
        return respond(seen(item), 201)
      }
      const item = inspections.find(candidate => rest === '/' + candidate.id + '/supplements')
      assert.ok(item && body.text.trim())
      item.supplements.push({ id: body.id, kind: warden ? 'SUPPLEMENT' : 'ADMINISTRATIVE_NOTE', author: warden ? 'Čuvar Marko' : 'Test administrator',
        text: body.text.trim(), addedAt: now })
      return respond(seen(item), 201)
    }
    if (path === '/api/v1/permits' || path.startsWith('/api/v1/permits/')) {
      const staff = req.headers()['x-access-context'], rest = path.slice('/api/v1/permits'.length), now = new Date().toISOString()
      if (staff === wardenRole) {
        // PRO-02: a warden only checks a permit, in its own area and for now.
        const query = Object.fromEntries(url.searchParams)
        calls.push({ method: req.method(), resource: 'permits' + rest, context: staff, body: query })
        assert.ok(req.method() === 'GET' && rest === '/check', 'A warden only checks a permit')
        assert.equal(query.areaId, areaId, 'A warden checks in its own area')
        assert.ok(!Object.hasOwn(query, 'at'), 'A warden checks for now')
        if (query.number !== wardenPermit.number) return respond({ detail: 'Dozvola s tim brojem nije pronađena među dozvolama udruženja.' }, 404)
        return respond({ permit: wardenPermit, revokedBy: null, revocationReason: null, at: now, area: { id: areaId, name: 'Vrbas – gornji tok' },
          verdict: 'VALID', message: 'Dozvola važi za izabrano područje i vrijeme.', coverage: 'COVERED', bans: [], checkedAt: now })
      }
      assert.ok([association, operator].includes(staff), 'Issued permits are kept by association staff only')
      if (req.method() === 'GET') {
        if (rest === '') {
          const search = (url.searchParams.get('search') ?? '').toLowerCase(), state = url.searchParams.get('state')
          assert.ok(state === null || ['UPCOMING', 'VALID', 'EXPIRED', 'REVOKED'].includes(state))
          // A search with a digit looks for a number, any other for the name, as the server does.
          return respond({ items: issued().filter(item => (!state || permitStateAt(item.permit, now) === state) && (/\d/.test(search)
            ? item.permit.number.startsWith(search.replace(/[^0-9-]/g, '')) : (item.person.firstName + ' ' + item.person.lastName).toLowerCase().includes(search)))
            .reverse().map(issuedView), page: 0, hasNext: false })
        }
        if (rest === '/areas') return respond(permitAreas.map(({ id, name }) => ({ id, name })).sort((a, b) => a.name.localeCompare(b.name)))
        if (rest === '/check') {
          const query = Object.fromEntries(url.searchParams), number = (query.number ?? '').trim()
          calls.push({ method: 'GET', resource: 'permits/check', context: staff, body: query })
          if (!/^\d{4}-\d{6}$/.test(number)) return respond({ detail: 'Unesite broj dozvole u obliku GGGG-NNNNNN, na primjer 2026-000123.' }, 400)
          const item = issued().find(candidate => candidate.permit.number === number)
          if (!item) return respond({ detail: 'Dozvola s tim brojem nije pronađena među dozvolama udruženja.' }, 404)
          const area = query.areaId ? permitAreas.find(candidate => candidate.id === query.areaId) : null, moment = query.at ?? now
          const coverage = !area ? 'NOT_CHOSEN' : item.product.areas.some(candidate => candidate.id === area.id) ? 'COVERED' : 'NOT_COVERED'
          // Bans in effect at the moment in the chosen area, or anywhere in the coverage without one.
          const bans = fishingBans.map(banView).filter(ban => (area ? ban.area.id === area.id : item.product.areas.some(candidate => candidate.id === ban.area.id))
            && ban.startsAt <= moment && (!ban.effectiveUntil || moment < ban.effectiveUntil))
          const state = permitStateAt(item.permit, moment)
          const verdict = state === 'REVOKED' ? 'REVOKED' : state === 'UPCOMING' ? 'NOT_YET_VALID' : state === 'EXPIRED' ? 'EXPIRED'
            : coverage === 'NOT_COVERED' ? 'NOT_COVERED' : coverage === 'NOT_CHOSEN' ? 'VALID_AREA_NOT_CHOSEN' : bans.length ? 'FISHING_BANNED' : 'VALID'
          const message = { VALID: 'Dozvola važi za izabrano područje i vrijeme.', VALID_AREA_NOT_CHOSEN: 'Dozvola je aktivna; važenje na lokaciji nije potvrđeno.',
            NOT_COVERED: 'Dozvola ne pokriva izabrano područje „' + area?.name + '”.', FISHING_BANNED: 'Ribolov je zabranjen na ovoj lokaciji. Razlog: ' + bans[0]?.reason,
            NOT_YET_VALID: 'Dozvola još ne važi.', EXPIRED: 'Dozvola je istekla.', REVOKED: 'Dozvola je opozvana. Razlog: ' + item.permit.revocationReason }[verdict]
            // A replaced permit names the one that replaced it, as the server does.
            + (issuedDetails(item).replacedBy ? '. Zamijenjena je dozvolom ' + issuedDetails(item).replacedBy.number + '.' : '')
          return respond({ permit: issuedView(item), revokedBy: item.permit.revokedBy, revocationReason: item.permit.revocationReason, at: moment,
            area: area && { id: area.id, name: area.name }, verdict, message, coverage,
            bans: bans.map(ban => ({ area: ban.area, from: ban.startsAt, until: ban.effectiveUntil, reason: ban.reason })), checkedAt: now })
        }
        const item = issued().find(candidate => '/' + candidate.permit.id === rest)
        return item ? respond(issuedDetails(item)) : respond({ detail: 'Dozvola nije dostupna.' }, 404)
      }
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON() ?? {}
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource: 'permits' + rest, context: staff, body })
      assert.equal(staff, association, 'Only the administrator revokes or replaces a permit')
      // DOZ-12: the replacement revokes the permit and issues a new one on the same request under the name kept now.
      const replaced = issued().find(candidate => rest === '/' + candidate.permit.id + '/replacement')
      if (replaced) {
        assert.ok(body.reason?.trim(), 'A replacement states a reason')
        const person = keptPerson(replaced.person.id), holder = person.firstName + ' ' + person.lastName, old = replaced.permit
        if (old.revokedAt) return respond({ detail: 'Dozvola je već opozvana.' }, 409)
        assert.ok(['UPCOMING', 'VALID'].includes(permitStateAt(old, now)) && person.identityStatus === 'VERIFIED' && holder !== old.holder,
          'Only a permit in force is replaced, under a corrected and checked name')
        const request = permitRequests.find(candidate => candidate.id === replaced.id), year = businessToday.slice(0, 4)
        permitNumbers[year] += 1
        Object.assign(old, { revokedAt: now, revokedBy: 'Test administrator', revocationReason: body.reason.trim() })
        request.earlier.unshift(old)
        request.permit = { id: uuid(340 + request.earlier.length), number: year + '-' + String(permitNumbers[year]).padStart(6, '0'), holder,
          startsAt: old.startsAt > now ? old.startsAt : now, endsAt: old.endsAt, issuedAt: now, issuedBy: 'Test administrator', revokedAt: null, revokedBy: null,
          revocationReason: null, replacesId: old.id }
        return respond(issuedDetails({ ...request, permit: request.permit }))
      }
      const item = issued().find(candidate => rest === '/' + candidate.permit.id + '/revocation')
      assert.ok(body.reason?.trim(), 'A revocation states a reason')
      if (item.permit.revokedAt) return respond({ detail: 'Dozvola je već opozvana.' }, 409)
      assert.ok(['UPCOMING', 'VALID'].includes(permitStateAt(item.permit, now)), 'An ended permit is not revoked')
      Object.assign(item.permit, { revokedAt: now, revokedBy: 'Test administrator', revocationReason: body.reason.trim() })
      return respond(issuedDetails(item))
    }
    assert.ok(path.startsWith('/api/v1/admin/'), path)
    const context = req.headers()['x-access-context']
    assert.ok([sys, association].includes(context), 'Every administrative request selects an active context')
    const resource = path.replace('/api/v1/admin/', '')
    if (req.method() !== 'GET') {
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON()
      assert.ok(resource.startsWith('invitations') || body.reason, 'Every administrative change except an invitation and its revocation states its reason')
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource, context, body })
      if (responseMode === 'stale-login') return respond({ detail: 'Obnovite prijavu za ovu promjenu.', reauthenticate: true }, 403)
      if (responseMode === 'conflict') return respond({ detail: 'Podaci su promijenjeni. Osvježite pregled.' }, 409)
      if (resource === 'organizations') {
        const parent = created.find(item => item.id === body.parentId)
        const item = { ...org, ...body, id: uuid(550 + created.length), version: 0, parent: parent ? { id: parent.id, name: parent.name } : null }
        created.push(item)
        return respond(item, 201)
      }
      if (resource === 'invitations') {
        // The association invites its staff; the system level invites the administrator of an association.
        // The association also invites another of its administrators.
        assert.ok(body.role === 'ASSOCIATION_ADMIN' ? [sys, association].includes(context) : context === association)
        assert.equal(body.organizationId,orgId)
        const item={id:uuid(600+invitations.length),version:0,...body,organization:org.name,createdAt:date,expiresAt:date,status:'PENDING',sentAt:null,attempts:0,deliveryFailure:null}
        invitations.push(item)
        return respond(item,201)
      }
      if(resource.startsWith('invitations/') && resource.endsWith('/revoke')){
        const index=Math.max(0,invitations.findIndex(item=>resource==='invitations/'+item.id+'/revoke'))
        invitations[index]={...invitations[index],version:1,status:'REVOKED'}
        return respond(invitations[index])
      }
      if (resource === 'areas') {
        assert.equal(context, sys, 'Only the system level records areas')
        const item = { id: areaId, version: 0, name: body.name, jurisdiction: null }
        areas.push(item)
        return respond(item, 201)
      }
      if (/^areas\/[^/]+\/jurisdiction$/.test(resource)) {
        assert.equal(context, sys, 'Only the system level assigns jurisdiction')
        assert.equal(body.organizationId, orgId)
        assert.ok(body.basis)
        areas[0] = { ...areas[0], version: areas[0].version + 1, jurisdiction: { id: uuid(31), organization: { id: orgId, name: org.name }, validFrom: date, validUntil: null, basis: body.basis } }
        return respond(areas[0])
      }
      if (resource === 'territories') {
        assert.equal(context, association, 'Only the association administrator authorizes wardens')
        assert.equal(body.areaId, areaId)
        const warden = wardens.find(w => w.id === body.assignmentId)
        assert.ok(warden, 'A warden of the association is chosen')
        const item = { id: uuid(32 + territories.length * 10), version: 0, assignmentId: warden.id, warden: warden.user, organization: { id: orgId, name: org.name },
          area: { id: areaId, name: areas[0].name }, validFrom: date, validUntil: body.validUntil, revokedAt: null, status: 'ACTIVE' }
        territories.push(item)
        return respond(item, 201)
      }
      if (resource.startsWith('territories/') && resource.endsWith('/revoke')) {
        assert.equal(context, association)
        const index = territories.findIndex(t => resource === 'territories/' + t.id + '/revoke')
        assert.equal(body.version, territories[index].version)
        territories[index] = { ...territories[index], version: 1, revokedAt: date, status: 'REVOKED' }
        return respond(territories[index])
      }
      if (resource === 'roles') {
        assert.equal(context, association)
        assert.equal(body.organizationId, orgId)
        const item = { id: uuid(6), version: 0, user: { id: userId, displayName: 'Novi operater' }, organization: { id: orgId, name: org.name },
          role: body.role, validFrom: date, validUntil: null, revokedAt: null }
        assignments.push(item)
        return respond(item, 201)
      }
      if (resource.endsWith('/revoke')) {
        assignments[0] = { ...assignments[0], version: 1, revokedAt: date }
        return respond(assignments[0])
      }
      if (resource === 'organizations/' + orgId && req.method() === 'PUT') {
        assert.equal(body.version, org.version, 'An edit carries the version that was shown')
        const { reason, ...data } = body
        return respond(Object.assign(org, data, { version: org.version + 1 }))
      }
      return respond({ ...org, ...body, version: 1 })
    }
    if (/^areas\/[^/]+\/jurisdictions$/.test(resource)) return respond(areas[0].jurisdiction ? [areas[0].jurisdiction] : [])
    if (resource === 'wardens') assert.equal(context, association)
    // Areas carry the wardens whose authorization has been neither revoked nor ended, several per area.
    const items = resource === 'areas' ? areas.map(a => ({ ...a, wardens: territories.filter(t => t.area.id === a.id && !t.revokedAt)
        .map(t => ({ authorizationId: t.id, version: t.version, warden: t.warden, organization: t.organization, validFrom: t.validFrom, validUntil: t.validUntil, status: t.status })) }))
      : resource === 'wardens' ? wardens : resource === 'territories' ? territories
      : resource === 'organizations' ? context === sys ? [org, ...created] : [org]
      : resource === 'users' ? [{ id: userId, version: 0, subject: 'operator-subject', displayName: 'Novi operater', active: true }]
      : resource === 'roles' ? assignments : resource === 'invitations' ? invitations : []
    return respond({ items, page: 0, hasNext: false })
    } catch (error) { errors.push(String(error)); await route.fulfill({status: 500, body: '{}'}) }
  })
  // Visitors can find an area and check the rules before signing in. No external map service is needed for this test.
  contextMode = 'visitor'
  await page.route('https://tile.openstreetmap.org/**', route => route.abort())
  await page.route('**/oauth2/authorization/keycloak', async route => {
    contextMode = 'angler'
    await route.fulfill({ status: 302, headers: { location: '/' } })
  }, { times: 1 })
  await page.goto('http://127.0.0.1:4173')
  const publicGuide = page.locator('.waters-guide')
  await publicGuide.getByRole('heading', { name: 'Gdje na ribolov?' }).waitFor()
  await publicGuide.getByText('Vrbas', { exact: true }).waitFor()
  await publicGuide.locator('.water-pin').first().waitFor()
  await page.screenshot({ path: '../.cache/public-waters.png', fullPage: true })
  await publicGuide.getByRole('button', { name: 'Jezera' }).click()
  await publicGuide.getByText('Jezero Bočac', { exact: true }).waitFor()
  assert.equal(await publicGuide.locator('.water-row').count(), 1)
  const conditions = publicGuide.getByRole('region', { name: 'Vrijeme i vodostaj' })
  await publicGuide.locator('.water-row').first().click()
  await checkText(conditions, 'Prognoza trenutno nije dostupna.')
  await checkText(conditions, 'Trenutno nema dostupnih mjerenja u posljednja 24 sata.')
  await checkText(publicGuide, 'Mrijest')
  await publicGuide.getByText('← Nazad na rezultate').click()
  await publicGuide.getByRole('searchbox').fill('nepoznata')
  await checkText(publicGuide, 'Nema voda za ovu pretragu')
  await publicGuide.getByText('Prikaži sve vode').click()
  await publicGuide.getByText('Vrbas', { exact: true }).waitFor()
  await page.setViewportSize({ width: 360, height: 800 })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await publicGuide.getByText('Revir Pliva', { exact: true }).click()
  await checkText(conditions, 'Za prognozu nedostaju koordinate pristupa vodi.')
  assert.equal(await conditions.getByRole('combobox').inputValue(), '-1')
  await publicGuide.getByText('← Nazad na rezultate').click()
  await page.screenshot({ path: '../.cache/public-waters-mobile.png', fullPage: true })
  await publicGuide.getByText('Prikaži kartu').click()
  await publicGuide.locator('.water-pin').first().click()
  await checkText(publicGuide, 'Dozvoljen je ribolov jednim štapom.')
  await checkText(publicGuide, 'Mrijest')
  await checkText(publicGuide, '15,00 KM')
  await checkText(publicGuide, '051 123 456')
  await checkText(conditions, '9,4 °C')
  await checkText(conditions, '8 km/h JI')
  await checkText(conditions, '173 cm')
  await checkText(conditions, '07:20')
  await checkText(conditions, '16:12')
  assert.equal(await conditions.locator('tbody tr').count(), 5)
  assert.deepEqual(await conditions.locator('tbody tr').nth(2).locator('td').allTextContents(), ['0', '3,5', '—'])
  await conditions.screenshot({ path: '../.cache/conditions-mobile.png' })
  await conditions.getByRole('combobox').selectOption('1')
  await checkText(conditions, '42,7 cm')
  await checkText(conditions, 'Mjerenje je starije od tri sata.')
  assert.match(await conditions.innerText(), /Porast za 1,2 cm/)
  await conditions.getByRole('button', { name: 'Osvježi' }).click()
  await checkText(conditions, '42,7 cm')
  await page.setViewportSize({ width: 320, height: 780 })
  assert.ok(await conditions.evaluate(el => el.scrollWidth <= el.clientWidth))
  await page.setViewportSize({ width: 1350, height: 1000 })
  await conditions.getByRole('combobox').selectOption('0')
  await conditions.screenshot({ path: '../.cache/conditions-desktop.png' })
  await page.setViewportSize({ width: 360, height: 800 })
  console.log('PASS: three-day forecast, gauge selection, trends, missing coordinates and unavailable data')
  await page.screenshot({ path: '../.cache/public-water-detail.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  assert.equal(await publicGuide.getByText('Dodaj u omiljene').count(), 0)
  await publicGuide.getByText('Prijavi se za dozvolu').click()
  await page.getByRole('heading', { name: 'Zahtjev za dozvolu: Dnevna dozvola' }).waitFor()
  assert.equal(calls.filter(call => call.method === 'POST').length, 0, 'No submission on login')
  // The private search can return to an association that is already open.
  await page.locator('.angler-form').getByRole('button', { name: 'Odustani' }).click()
  await page.getByRole('button', { name: 'Pretraga', exact: true }).click()
  await page.getByText('Pretraži ribolovne vode i revire', { exact: false }).click()
  await publicGuide.getByText('Vrbas', { exact: true }).click()
  await checkText(conditions, '173 cm')
  const openFavoriteHome = () => page.getByRole('navigation', { name: 'Brza navigacija' }).getByRole('button', { name: 'Početna' }).click()
  const savedPanel = page.locator('.favorites')
  await publicGuide.getByText('Dodaj u omiljene').click()
  await checkText(publicGuide, 'Ukloni iz omiljenih')
  await openFavoriteHome()
  await checkText(savedPanel, 'Zabrana na snazi')
  await checkText(savedPanel, '9,4 °C')
  await checkText(savedPanel, '173 cm')
  assert.ok(await savedPanel.evaluate(el => el.scrollWidth <= el.clientWidth))
  await page.mouse.move(2, 2)
  await savedPanel.evaluate(el => el.scrollIntoView({ block: 'center', behavior: 'instant' }))
  await savedPanel.screenshot({ path: '../.cache/favorites-mobile.png' })
  await page.setViewportSize({ width: 1340, height: 940 })
  await savedPanel.screenshot({ path: '../.cache/favorites-desktop.png' })
  await page.setViewportSize({ width: 360, height: 800 })
  await savedPanel.locator('button.open').click()
  await checkText(publicGuide, 'Ukloni iz omiljenih')
  await publicGuide.getByText('← Nazad na rezultate').click()
  await checkText(publicGuide, 'Vrbas')
  // Other devices can save more areas, one of which is no longer published.
  favoriteIds.push(uuid(32), uuid(33), uuid(34))
  await openFavoriteHome()
  await checkText(savedPanel, '1 / 2')
  await checkText(savedPanel, '173 cm')
  await checkText(savedPanel, 'Nema svježih mjerenja.')
  await checkText(savedPanel, 'Nema koordinata za prognozu.')
  assert.equal(await savedPanel.locator('.favorite').count(), 3)
  await savedPanel.getByText('Sljedeća').click()
  await checkText(savedPanel, '2 / 2')
  await checkText(savedPanel, 'Ova voda više nije dostupna u javnom pregledu.')
  await savedPanel.getByText('Ukloni iz omiljenih').click()
  await checkText(savedPanel, '173 cm')
  assert.equal(await savedPanel.locator('.pagination').count(), 0)
  assert.deepEqual(favoriteIds, [uuid(31), uuid(32), uuid(33)])
  await savedPanel.getByRole('button', { name: 'Vrbas', exact: true }).click()
  await checkText(publicGuide, 'Ukloni iz omiljenih')
  favoriteIds.splice(1)
  await openFavoriteHome()
  await checkText(savedPanel, '173 cm')
  failFavoriteRemoval = true
  await savedPanel.getByText('Ukloni iz omiljenih').click()
  await checkText(savedPanel, 'Uklanjanje nije uspjelo.')
  assert.deepEqual(favoriteIds, [uuid(31)])
  favoriteUnavailable = true
  await savedPanel.getByText('Osvježi podatke').click()
  await checkText(savedPanel, 'Ova voda više nije dostupna u javnom pregledu.')
  assert.equal(await savedPanel.locator('.brief').count(), 0)
  await savedPanel.getByText('Ukloni iz omiljenih').click()
  await checkText(savedPanel, 'Dodajte vodu iz vodiča za brzi pregled prognoze, vodostaja i zabrana.')
  favoriteUnavailable = false
  await savedPanel.getByText('Pronađi vodu').click()
  await publicGuide.getByText('Vrbas', { exact: true }).click()
  await checkText(publicGuide, 'Dodaj u omiljene')
  // Search overlays the still-mounted home feed. A change in the guide must be visible on return.
  await publicGuide.getByText('Dodaj u omiljene').click()
  await checkText(publicGuide, 'Ukloni iz omiljenih')
  await openFavoriteHome()
  await checkText(savedPanel, '173 cm')
  const waterBell = page.locator('.notification-bell .bell')
  const waterInbox = page.locator('#inbox')
  addNotice(1920, 'BAN_PUBLISHED', uuid(31), 'Vrbas')
  await waterBell.click()
  await checkText(waterInbox, 'Nepročitanih 1')
  await waterInbox.getByText('Objavljena je zabrana ribolova').click()
  await checkText(publicGuide, 'Zabrana ribolova je na snazi')
  await checkText(publicGuide, 'Ukloni iz omiljenih')
  assert.ok(notices[0].read)
  // The detail is already open. The lifting must fetch the current guide for that same area again.
  favoriteBanLifted = true
  addNotice(1921, 'BAN_LIFTED', uuid(31), 'Vrbas')
  addNotice(1922, 'BAN_WITHDRAWN', uuid(32), 'Jezero Bočac')
  await waterBell.click()
  await checkText(waterInbox, 'Nepročitanih 2')
  await checkText(waterInbox, 'Povučena je najavljena zabrana ribolova')
  assert.ok(await waterInbox.evaluate(el => el.scrollWidth <= el.clientWidth))
  await waterInbox.screenshot({ path: '../.cache/ban-notifications-mobile.png' })
  await waterInbox.getByText('Ukinuta je zabrana ribolova').click()
  await checkText(publicGuide, 'Nema objavljenih potpunih zabrana za ovo područje.')
  await checkText(publicGuide, 'Ukloni iz omiljenih')
  assert.equal(await page.locator('.bell-count').innerText(), '1')
  await waterBell.click()
  await waterInbox.getByText('Označi sve kao pročitano').click()
  await checkText(waterInbox, 'Sve je pročitano')
  assert.ok(notices.every(item => item.read))
  await waterInbox.getByRole('button', { name: 'Zatvori obavještenja' }).click()
  favoriteBanLifted = false
  notices.length = 0
  console.log('PASS: favorite ban publication, lifting with refreshed detail, withdrawal and separate receipts')
  await publicGuide.getByText('Ukloni iz omiljenih').click()
  await checkText(publicGuide, 'Dodaj u omiljene')
  assert.deepEqual(favoriteIds, [])
  console.log('PASS: private favorites, pagination, home conditions and bans, detail, removal failure and withdrawn water')
  await publicGuide.getByText('Zatraži dozvolu', { exact: true }).click()
  await page.getByRole('heading', { name: 'Zahtjev za dozvolu: Dnevna dozvola' }).waitFor()
  assert.equal(calls.filter(call => call.method === 'POST').length, 0, 'Opening an offer again only shows the form')
  console.log('PASS: public water search, map, rules, bans, contact, prices and return to the permit after sign-in and private search')
  await page.locator('.workspace-tabs').getByText('Dnevnik ulova').click()
  const journal = page.locator('.journal')
  await checkText(journal, 'Zabilježite prvi ulov')
  await journal.getByRole('button', { name: 'Novi ulov' }).click()
  const catchForm = journal.locator('.catch-form')
  await page.setViewportSize({ width: 360, height: 1400 })
  await page.screenshot({ path: '../.cache/catch-form.png', fullPage: true })
  await page.setViewportSize({ width: 360, height: 800 })
  await catchForm.getByLabel('Vrsta ribe').fill('Pastrmka')
  await catchForm.getByLabel('Datum ulova').fill('2024-07-03')
  await catchForm.getByLabel('Mjesto ulova').fill('Vrbas, lijeva obala')
  await catchForm.getByText('Koordinate mjesta (opcionalno)').click()
  await catchForm.getByLabel('Geografska širina').fill('44,71')
  await catchForm.getByLabel('Težina (kg)').fill('1,250')
  await catchForm.getByLabel('Dužina (cm)').fill('47,5')
  await catchForm.getByLabel('Vraćena u vodu').check()
  await catchForm.getByLabel('Bilješka (opcionalno)').fill('Na varalicu, rano ujutro.')
  await catchForm.getByRole('button', { name: 'Sačuvaj ulov' }).click()
  await checkText(catchForm, 'Provjerite obje koordinate ili ih ostavite prazne.')
  assert.equal(journalRows.length, 0)
  await catchForm.getByLabel('Geografska dužina').fill('17,24')
  await catchForm.getByLabel('Fotografije (do 3)').setInputFiles(['riba', 'voda'].map(name =>
    ({ name: name + '.png', mimeType: 'image/png', buffer: Buffer.from(PIXEL, 'base64') })))
  await catchForm.locator('img').nth(1).waitFor()
  await catchForm.getByRole('button', { name: 'Sačuvaj ulov' }).click()
  await checkText(journal, 'Ulov je sačuvan.')
  await checkText(journal.locator('article'), '1,25 kg')
  await checkText(journal.locator('.statistics'), '47,5 cm')
  assert.equal(journalRows[0].latitude, 44.71)
  assert.equal(journalRows[0].photos.length, 2)
  await journal.getByRole('button', { name: 'Otvori fotografije za Pastrmka' }).click()
  const gallery = journal.getByRole('dialog')
  await gallery.locator('img').waitFor()
  await gallery.getByText('Sljedeća').click()
  await checkText(gallery, '2 / 2')
  await gallery.getByText('Zatvori').click()
  // Sharing copies only the reviewed text and chosen media. The private entry stays in the journal.
  const openShare = async () => {
    await journal.getByRole('button', { name: 'Podijeli ulov' }).click()
    await share.getByRole('heading', { name: 'Podijeli ulov' }).waitFor()
    assert.equal(await share.getByRole('button', { name: 'Pregledaj objavu' }).isEnabled(), false)
    assert.equal(await share.getByLabel('Bez lokacije').isChecked(), true)
    const input = share.getByRole('combobox', { name: 'Ribolovačko udruženje' })
    await input.fill('una')
    await share.getByRole('option', { name: 'Udruženje Una' }).click()
  }
  const share = page.locator('.share-dialog')
  const previewCatch = async () => {
    await share.getByRole('button', { name: 'Pregledaj objavu' }).click()
    await share.getByRole('heading', { name: 'Pregled objave' }).waitFor()
    return share.locator('.post-description').innerText()
  }
  const toJournal = async () => {
    await page.locator('.workspace-tabs').getByText('Dnevnik ulova').click()
    await checkText(journal.locator('article'), 'Pastrmka')
  }
  const removeShared = async () => {
    const first = page.locator('.posts.home .post').first()
    await first.getByRole('button', { name: 'Ukloni', exact: true }).click()
    await first.getByRole('button', { name: 'Ukloni post', exact: true }).click()
    await checkText(page, 'Post je uklonjen.')
  }
  await openShare()
  await share.getByLabel('Fotografija 2').waitFor()
  assert.equal(await share.locator('input[type=checkbox]:checked').count(), 0)
  await share.getByLabel('Opis mjesta i GPS koordinate').check()
  assert.match(await previewCatch(), /Vrbas, lijeva obala\nGPS · 44\.71, 17\.24/)
  await share.getByText('Nazad', { exact: true }).click()
  await share.getByLabel('Samo opis mjesta').check()
  const spotOnly = await previewCatch()
  assert.ok(spotOnly.includes('Vrbas, lijeva obala') && !spotOnly.includes('44.71'))
  await share.getByText('Odustani', { exact: true }).click()
  assert.equal(catchUploads.length, 0, 'Preview and cancellation do not publish')
  await openShare()
  await share.getByLabel('Fotografija 2').check()
  await share.getByLabel('Opis mjesta i GPS koordinate').check()
  const preciseText = await previewCatch()
  assert.ok(preciseText.includes('GPS · 44.71, 17.24') && !preciseText.includes('rano ujutro'))
  await share.getByText('Nazad', { exact: true }).click()
  await share.getByLabel('Bez lokacije').check()
  await share.getByLabel('Poruka (opcionalno)').fill('Bistro svima!')
  const safeText = await previewCatch()
  assert.match(safeText, /Pastrmka.*1,25 kg.*47,5 cm.*Vraćena u vodu.*03.07.2024.\nBistro svima!/)
  assert.doesNotMatch(safeText, /Vrbas|44\.71|17\.24|rano ujutro/)
  assert.equal(await share.locator('.sample img').count(), 1)
  await share.getByRole('button', { name: 'Objavi ulov' }).click()
  await checkText(page, 'Post je objavljen.')
  assert.equal(await page.locator('.workspace-tabs button.active').innerText(), 'Početna')
  assert.equal(await page.locator('.posts.home .post-description').first().innerText(), safeText)
  assert.equal(catchUploads.length, 1)
  assert.equal(catchUploads[0].name, 'ulov-2.jpg')
  assert.equal(catchUploads[0].data.toString('base64'), catchPhotos.get(journalRows[0].photos[1]))
  assert.equal(journalRows[0].photos.length, 2)
  await removeShared()
  await toJournal()
  assert.equal(journalRows[0].note, 'Na varalicu, rano ujutro.')
  assert.equal(journalRows[0].version, 0)
  await openShare()
  await share.getByLabel('Opis mjesta i GPS koordinate').check()
  await share.getByLabel('Fotografija 2').check()
  assert.equal(await previewCatch(), preciseText)
  await share.getByRole('button', { name: 'Objavi ulov' }).click()
  await checkText(page, 'Post je objavljen.')
  assert.equal(await page.locator('.posts.home .post-description').first().innerText(), preciseText)
  assert.equal(catchUploads.length, 2)
  await removeShared()
  await page.getByRole('button', { name: 'Ribolovački kalendar', exact: true }).click()
  const cal = page.getByRole('dialog', { name: 'Ribolovački kalendar' })
  const previousMonth = cal.getByRole('button', { name: 'Prethodni mjesec' })
  assert.equal(await previousMonth.isDisabled(), true)
  await cal.getByRole('button', { name: 'Sljedeći mjesec' }).click()
  await checkText(cal, 'Događaji · 4')
  assert.equal(await previousMonth.isDisabled(), false)
  await page.setViewportSize({ width: 1320, height: 960 })
  await page.screenshot({ path: '../.cache/calendar-desktop.png' })
  await page.setViewportSize({ width: 360, height: 950 })
  assert.ok(await cal.evaluate(el => el.scrollWidth <= el.clientWidth))
  await page.screenshot({ path: '../.cache/calendar-mobile.png' })
  await cal.getByRole('combobox', { name: 'Područje' }).selectOption(areaId)
  await checkText(cal, 'Događaji · 3')
  await cal.getByLabel('Vrsta događaja').selectOption('CLOSED_SEASON')
  await checkText(cal, 'Događaji · 1')
  await cal.locator('.grid button').nth(11).click()
  await checkText(cal.locator('article'), 'Pastrmka')
  await cal.locator('.grid button').nth(12).click()
  await checkText(cal, 'Nema objavljenih događaja za ovaj izbor.')
  await cal.getByText('Cijeli mjesec').click()
  await cal.getByLabel('Vrsta događaja').selectOption('COMPETITION')
  await checkText(cal, 'Kup Vrbasa')
  await cal.getByText('Dodaj podsjetnik').click()
  await cal.getByLabel('Podsjeti me').selectOption({ label: 'Sat prije početka' })
  const [ics] = await Promise.all([page.waitForEvent('download'), cal.getByText('Preuzmi podsjetnik (.ics)').click()])
  const rawIcs = await readFile(await ics.path(), 'utf8')
  assert.ok(rawIcs.split('\r\n').every(line => Buffer.byteLength(line) <= 75))
  const contentIcs = rawIcs.replaceAll('\r\n ', '')
  assert.ok(contentIcs.includes('DTSTART:' + eventMonth.replace('-', '') + '17T080000Z'))
  assert.ok(contentIcs.includes('TRIGGER;VALUE=DATE-TIME:' + eventMonth.replace('-', '') + '17T070000Z'))
  assert.ok(contentIcs.includes('Prijave kod mosta\\, do početka takmičenja.\\nPonesite člansku kartu.'))
  assert.ok(contentIcs.endsWith('END:VALARM\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n'))
  await cal.getByLabel('Vrsta događaja').selectOption('CLOSED_SEASON')
  await cal.getByText('Dodaj podsjetnik').click()
  const [closure] = await Promise.all([page.waitForEvent('download'), cal.getByText('Preuzmi podsjetnik (.ics)').click()])
  assert.ok((await readFile(await closure.path(), 'utf8')).includes('DTEND;VALUE=DATE:' + eventMonth.replace('-', '') + '13'))
  assert.deepEqual(downloads.splice(0), ['ribolov-' + eventMonth + '-17.ics', 'ribolov-' + eventMonth + '-03.ics'])
  await cal.getByRole('button', { name: 'Zatvori kalendar' }).click()
  await page.setViewportSize({ width: 360, height: 800 })
  console.log('PASS: month and day calendar, area and type filters, timed and inclusive all-day reminders')
  // Sharing a post and entering the leaderboard are independent choices.
  const rankingDialog = page.getByRole('dialog', { name: 'Rang-lista ulova' })
  const openRanking = () => page.getByRole('button', { name: 'Rang-lista ulova', exact: true }).click()
  const closeRanking = () => rankingDialog.getByRole('button', { name: 'Zatvori rang-listu' }).click()
  await openRanking()
  await checkText(rankingDialog, 'Najteži ulovi · 3')
  assert.equal(await rankingDialog.locator('li.own').count(), 0)
  await closeRanking()
  await toJournal()
  const rankChoice = page.locator('dialog.rank-choice')
  const enterRanking = () => journal.getByText('Prijavi na rang-listu', { exact: true }).click()
  const confirmEntry = async () => {
    await rankChoice.getByText('Potvrdi prijavu').click()
    await checkText(journal, 'Na rang-listi')
  }
  await enterRanking()
  const privateFields = /Vrbas|44\.71|17\.24|rano ujutro|03\.07|2024-07-03/
  assert.doesNotMatch(await rankChoice.innerText(), privateFields)
  assert.match(await rankChoice.innerText(), /Marko Marić/)
  await rankChoice.getByText('Odustani').click()
  assert.equal(journalRows[0].ranked, false)
  await enterRanking()
  await confirmEntry()
  await openRanking()
  await checkText(rankingDialog, 'Najteži ulovi · 4')
  await checkText(rankingDialog.locator('li.own'), 'Vaš ulov')
  assert.deepEqual(await rankingDialog.locator('.place').allTextContents(), ['1.', '1.', '3.', '4.'])
  assert.doesNotMatch(await rankingDialog.innerText(), privateFields)
  assert.equal(await rankingDialog.locator('img').count(), 0)
  await page.setViewportSize({ width: 360, height: 940 })
  assert.ok(await rankingDialog.evaluate(el => el.scrollWidth <= el.clientWidth))
  await page.screenshot({ path: '../.cache/rank-mobile.png' })
  await page.setViewportSize({ width: 1320, height: 950 })
  await page.screenshot({ path: '../.cache/rank-desktop.png' })
  await page.setViewportSize({ width: 360, height: 800 })
  await rankingDialog.getByRole('button', { name: 'Dužina' }).click()
  await checkText(rankingDialog, 'Najduži ulovi · 3')
  await checkText(rankingDialog.locator('li').first(), 'Ivan Petrović')
  await rankingDialog.getByLabel('Vrsta ribe').selectOption('Pastrmka')
  await checkText(rankingDialog, 'Najduži ulovi · 1')
  await checkText(rankingDialog.locator('li.own'), '1.')
  await rankingDialog.getByLabel('Mjesec ulova').selectOption('2024-08')
  await checkText(rankingDialog, 'Nema ulova za odabrane filtere.')
  await rankingDialog.getByText('Očisti filtere').click()
  await checkText(rankingDialog, 'Najduži ulovi · 3')
  await closeRanking()
  await journal.getByText('Povuci s rang-liste').click()
  await rankChoice.getByText('Potvrdi povlačenje').click()
  await checkText(journal, 'Ulov je povučen s rang-liste i ostaje u dnevniku.')
  assert.equal(journalRows[0].ranked, false)
  assert.equal(journalRows[0].photos.length, 2)
  await enterRanking()
  await confirmEntry()
  await journal.getByText('Uredi', { exact: true }).click()
  await catchForm.getByText(/Čuvanjem izmjena povlačite/).waitFor()
  await catchForm.getByText('Ukloni', { exact: true }).first().click()
  await catchForm.getByText('Ukloni', { exact: true }).click()
  await catchForm.getByLabel('Težina (kg)').fill('1,42')
  await catchForm.getByLabel('Geografska širina').clear()
  await catchForm.getByLabel('Geografska dužina').clear()
  await catchForm.getByRole('button', { name: 'Sačuvaj ulov' }).click()
  await checkText(journal.locator('article'), '1,42 kg')
  assert.equal(journalRows[0].photos.length, 0)
  assert.equal(journalRows[0].ranked, false)
  await journal.getByLabel('Godina ulova').selectOption('2024')
  await checkText(journal.locator('article'), 'Pastrmka')
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.setViewportSize({ width: 360, height: 1160 })
  await page.screenshot({ path: '../.cache/catch-journal-mobile.png', fullPage: true })
  await page.setViewportSize({ width: 1350, height: 920 })
  await page.screenshot({ path: '../.cache/catch-journal-desktop.png', fullPage: true })
  await page.setViewportSize({ width: 320, height: 640 })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  // The card is a real PNG even if there is no photo. Recheck the version before publishing.
  await openShare()
  await previewCatch()
  journalRows[0].version++
  await share.getByRole('button', { name: 'Objavi ulov' }).click()
  await share.getByRole('alert').waitFor()
  assert.equal(catchUploads.length, 2, 'Do not publish a stale entry')
  await share.getByText('Osvježi dnevnik').click()
  await checkText(journal.locator('article'), 'Pastrmka')
  await openShare()
  assert.equal(await share.locator('input[type=checkbox]').count(), 0)
  assert.equal(await share.getByLabel('Opis mjesta i GPS koordinate').count(), 0)
  await page.setViewportSize({ width: 360, height: 940 })
  await page.screenshot({ path: '../.cache/share-catch-options.png' })
  const cardText = await previewCatch()
  assert.doesNotMatch(cardText, /Vrbas|44\.71|17\.24|rano ujutro|Bistro/)
  const cardImage = share.getByAltText('Kartica ulova')
  await cardImage.evaluate(img => img.decode())
  assert.equal(await cardImage.evaluate(img => img.naturalWidth), 1200)
  assert.ok(await share.evaluate(el => el.scrollWidth <= el.clientWidth))
  await page.screenshot({ path: '../.cache/share-catch-preview.png' })
  await share.getByRole('button', { name: 'Objavi ulov' }).click()
  await checkText(page, 'Post je objavljen.')
  assert.equal(catchUploads.length, 3)
  assert.equal(catchUploads[2].name, 'ulov.png')
  assert.equal(catchUploads[2].data.subarray(1, 4).toString(), 'PNG')
  assert.equal(await page.locator('.posts.home .post-description').first().innerText(), cardText)
  await toJournal()
  assert.equal(journalRows.length, 1)
  await page.setViewportSize({ width: 360, height: 800 })
  await journal.getByText('Obriši', { exact: true }).click()
  await journal.getByText('Odustani', { exact: true }).click()
  assert.equal(journalRows.length, 1)
  await journal.getByText('Obriši', { exact: true }).click()
  await journal.getByText('Potvrdi brisanje').click()
  await checkText(journal, 'Zabilježite prvi ulov')
  assert.equal(journalRows.length, 0)
  await page.locator('.workspace-tabs button').first().click()
  await checkText(page.locator('.posts.home'), cardText)
  await removeShared()
  console.log('PASS: sharing a catch, location controls, selected photo, generated card, version check and independent removal')
  console.log('PASS: angler catch journal on a phone, photos, coordinates, statistics, edit and confirmed deletion')
  contextMode = 'admin'
  calls.length = 0
  await page.setViewportSize({ width: 1440, height: 1100 })
  await page.goto('http://127.0.0.1:4173')
  // After signing in every user lands on the home page: the posts of all users, of every association.
  const home = page.locator('.posts.home')
  await home.getByRole('heading', { name: 'Objave' }).waitFor()
  assert.equal(await page.locator('.workspace-tabs button').first().innerText(), 'Početna')
  assert.equal(await page.locator('.workspace-tabs button.active').innerText(), 'Početna', 'The home page is open after signing in')
  await home.getByText('Klen sa Vrbasa').waitFor()
  await home.getByText('Smuđ na Uni').waitFor()
  assert.equal(calls.find(call => call.resource === 'posts').query, '', 'The home page reads the posts of every association')
  // The name of an author opens their public profile: photo, name and their posts only; the house returns.
  await home.locator('.post').filter({ hasText: 'Klen sa Vrbasa' }).getByRole('button', { name: 'Ana Marić' }).click()
  const authorPage = page.locator('.author-profile')
  await authorPage.getByRole('heading', { name: 'Ana Marić' }).waitFor()
  await checkText(authorPage.locator('.profile-posts'), '1 objava')
  await checkText(authorPage.locator('.profile-membership'), 'Odobreno članstvo · ' + org.name)
  assert.deepEqual(await authorPage.locator('.profile-head > *').evaluateAll(items => items.map(item => item.className)), ['profile-photo', 'profile-facts'])
  assert.deepEqual(await authorPage.locator('.profile-facts > *').evaluateAll(items => items.map(item => item.tagName + '.' + item.className)),
    ['H2.', 'P.profile-posts', 'UL.profile-membership'])
  const head = await authorPage.locator('.profile-head').evaluate(el => [el.children[0].getBoundingClientRect(), el.children[1].getBoundingClientRect()].map(r => r.left))
  assert.ok(head[0] < head[1], 'The photo stands left of the name')
  assert.ok((await authorPage.locator('img.profile-photo').getAttribute('src')).startsWith('/api/v1/posts/authors/' + uuid(1600) + '/photo?v='))
  await authorPage.getByText('Klen sa Vrbasa').waitFor()
  assert.equal(await authorPage.getByText('Smuđ na Uni').count(), 0, 'Only the author’s posts are on their profile')
  assert.ok(calls.some(call => call.resource === 'posts' && call.query === '?author=' + uuid(1600)))
  assert.ok(!(await page.locator('.workspace-body').isVisible()), 'The profile takes the place of the tabs')
  assert.equal(await authorPage.getByRole('button', { name: 'Nazad' }).count(), 0, 'A profile has no back button')
  await page.getByRole('navigation', { name: 'Brza navigacija' }).getByRole('button', { name: 'Početna' }).click()
  await home.getByText('Smuđ na Uni').waitFor()
  // The floating house leads home from anywhere: from an author's profile and from another tab; it is marked there.
  const house = page.getByRole('navigation', { name: 'Brza navigacija' }).getByRole('button', { name: 'Početna' })
  assert.equal(await house.getAttribute('aria-current'), 'page')
  assert.equal(await page.locator('.floating-nav').evaluate(nav => getComputedStyle(nav).position), 'fixed', 'The house floats over the page')
  await home.locator('.post').filter({ hasText: 'Klen sa Vrbasa' }).getByRole('button', { name: 'Ana Marić' }).click()
  await authorPage.getByRole('heading', { name: 'Ana Marić' }).waitFor()
  assert.equal(await house.getAttribute('aria-current'), null)
  await house.click()
  await home.getByText('Smuđ na Uni').waitFor()
  assert.equal(await page.locator('.author-profile').count(), 0)
  await toWork(page)
  await house.click()
  await home.getByText('Klen sa Vrbasa').waitFor()
  assert.equal(await page.locator('.workspace-tabs button.active').innerText(), 'Početna')
  // The home page is laid out as on a social network: shortcuts, posts with a field above them that opens the composer.
  assert.equal(await page.locator('.app-bar').evaluate(bar => getComputedStyle(bar.parentElement).position), 'sticky', 'The bar stays at the top')
  assert.equal(await page.locator('header.header').count(), 0, 'The bar replaces the page header')
  await page.locator('.home-composer .home-prompt').click()
  await page.locator('.post-dialog').waitFor()
  await page.locator('.post-dialog').getByRole('button', { name: 'Odustani', exact: true }).click()
  await page.locator('.post-dialog').waitFor({ state: 'detached' })
  assert.equal(await page.locator('.home-permit').count(), 0, 'Without the role of an angler no permit is shown')
  const klen = home.locator('.post').filter({ hasText: 'Klen sa Vrbasa' })
  assert.ok(await klen.evaluate(post => post.querySelector('.post-description').getBoundingClientRect().bottom
    <= post.querySelector('.post-media').getBoundingClientRect().top), 'The text stands above the photo')
  await page.screenshot({ path: '../.cache/home-desktop.png' })
  await page.locator('.home-others').getByRole('button', { name: 'Udruženje Una' }).click()
  await page.locator('.posts.home').waitFor({ state: 'detached' })
  await page.locator('.workspace-tabs button').first().click()
  await page.locator('.app-bar .bar-search').click()
  await page.locator('.search-view').waitFor()
  assert.equal(await page.locator('.workspace-tabs button.active').count(), 0, 'The search is over the parts')
  await page.locator('.workspace-tabs button').first().click()
  await home.getByText('Klen sa Vrbasa').waitFor()
  assert.equal(await page.locator('.search-view').count(), 0, 'A part closes the search')
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: '../.cache/home-mobile.png' })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'The home page fits a phone')
  await page.setViewportSize({ width: 1440, height: 1100 })
  // The panel's last button, the user's photo or initials, opens their own profile; the house leaves it.
  const panel = page.getByRole('navigation', { name: 'Brza navigacija' })
  assert.deepEqual(await panel.getByRole('button').evaluateAll(buttons => buttons.map(button => button.getAttribute('aria-label'))),
    ['Početna', 'Pretraga', 'Dodaj post', 'Moj profil'])
  // The magnifier searches associations and users: an association opens its site, a user their profile.
  await panel.getByRole('button', { name: 'Pretraga' }).click()
  const search = page.locator('.search-view')
  assert.ok(await search.getByLabel('Pretraga').evaluate(input => input === document.activeElement), 'The search field takes the cursor')
  assert.equal(await panel.getByRole('button', { name: 'Pretraga' }).getAttribute('aria-current'), 'page')
  await search.getByLabel('Pretraga').fill('vrb')
  await search.getByRole('region', { name: 'Udruženja' }).getByText(org.name).waitFor()
  assert.equal(await search.getByRole('region', { name: 'Korisnici' }).count(), 0)
  await search.getByLabel('Pretraga').fill('mar')
  await search.getByRole('region', { name: 'Korisnici' }).getByText('Ana Marić').waitFor()
  await checkText(search, '1 objava')
  assert.ok(calls.some(call => call.resource === 'posts/authors/search' && call.query === '?search=mar'))
  await search.getByRole('button', { name: /Ana Marić/ }).click()
  await page.locator('.author-profile').getByRole('heading', { name: 'Ana Marić' }).waitFor()
  assert.equal(await page.locator('.search-view').count(), 0)
  await panel.getByRole('button', { name: 'Pretraga' }).click()
  await search.getByLabel('Pretraga').fill('una')
  await search.getByRole('button', { name: /Udruženje Una/ }).click()
  await page.locator('.site-header').getByText('Udruženje Una').waitFor()
  await search.getByLabel('Pretraga').waitFor({ state: 'detached' })
  await panel.getByRole('button', { name: 'Pretraga' }).click()
  await search.getByLabel('Pretraga').fill('nema takvog')
  await checkText(search, 'Nema rezultata za „nema takvog”.')
  await house.click()
  await home.getByText('Klen sa Vrbasa').waitFor()
  await panel.getByRole('button', { name: 'Moj profil' }).click()
  await page.locator('.profile-card').waitFor()
  assert.equal(await panel.getByRole('button', { name: 'Moj profil' }).getAttribute('aria-current'), 'page')
  assert.equal(await house.getAttribute('aria-current'), null)
  await house.click()
  await home.getByText('Klen sa Vrbasa').waitFor()
  assert.equal(await page.locator('.profile-card').count(), 0)
  await toWork(page)
  // The change history is hidden for now; the permit catalogue is called a price list.
  for (const role of [sys, association]) {
    await chooseIdentity(page, role)
    await checkText(page, org.name)
    assert.equal(await page.getByRole('button', { name: 'Historija promjena', exact: true }).count(), 0, 'The change history is hidden')
  }
  await page.getByRole('button', { name: 'Zahtjevi za dozvole', exact: true }).waitFor()
  await page.getByRole('button', { name: 'Cjenovnik dozvola', exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: 'Katalog dozvola', exact: true }).count(), 0)
  // The administration and the web site are the two parts of the application. The site of the chosen association is read
  // without a role and shows nothing that can be changed; another association is chosen from the list.
  await page.getByRole('button', { name: 'Administracija', exact: true }).waitFor()
  await page.getByRole('button', { name: 'Web site', exact: true }).click()
  const sitePage = page.locator('.site-page')
  await sitePage.getByRole('heading', { name: org.name }).waitFor()
  for (const text of ['vrbas@example.test', '051 123 456', 'Vrbas – donji tok', 'Zabrana ribolova:', 'Mrijest', 'Nema zabrane ribolova',
    'Dnevna dozvola', '15,00 KM', 'Ribolov s obale.', 'Besplatna', 'Djeca do 14 godina', 'Samo za članove udruženja', 'Redovni član', '50,00 KM'])
    assert.ok((await sitePage.innerText()).includes(text), 'The web site shows ' + text)
  assert.equal(await sitePage.locator(':scope > :not(.posts)').getByRole('button').count(), 0, 'Nothing on the web site is changed')
  // Posts: every user publishes one, and it is not published until a fishing association is chosen from the list. The
  // administrator of this association removes a post from its site with a reason, in their role.
  const posts = sitePage.locator('.posts')
  await posts.getByText('Klen sa Vrbasa').waitFor()
  // The posts come first on the site; under the photos stands the association, then the description.
  assert.deepEqual(await sitePage.evaluate(page => [...page.children].slice(0, 2).map(child => child.tagName + '.' + child.className)),
    ['HEADER.site-header', 'SECTION.posts'])
  assert.deepEqual(await posts.locator('.post').first().evaluate(post => [...post.children].map(child => child.className)),
    ['post-frame', 'post-actions', 'post-association', 'post-description', 'post-comments', 'editor-actions'])
  // The author stands over the photo with their small profile photo on the left; a pin marks the association.
  const firstPost = posts.locator('.post').first()
  assert.deepEqual(await firstPost.locator('.post-frame').evaluate(frame => [...frame.children].map(child => child.className)), ['post-author', 'post-media single'])
  assert.equal(await firstPost.locator('.post-author').evaluate(header => getComputedStyle(header).position), 'absolute', 'The author lies over the photo')
  assert.deepEqual(await firstPost.locator('.post-author > *').evaluateAll(items => items.map(item => item.tagName + '.' + item.className)),
    ['BUTTON.post-author-link', 'TIME.'])
  assert.deepEqual(await firstPost.locator('.post-author-link > *').evaluateAll(items => items.map(item => item.tagName + '.' + item.className)),
    ['IMG.post-avatar', 'STRONG.'])
  assert.ok((await firstPost.locator('img.post-avatar').getAttribute('src')).startsWith('/api/v1/posts/' + uuid(1500) + '/author-photo?v='))
  assert.equal(await firstPost.locator('.post-association > :first-child').evaluate(icon => icon.tagName.toLowerCase()), 'svg', 'A pin stands before the association')
  assert.equal(await posts.locator('.post-association').first().innerText(), org.name)
  // Likes: the heart likes the post and takes the like back; the count follows.
  assert.equal(await firstPost.locator('.post-like-count').innerText(), '2', 'The count stands beside the heart')
  assert.equal(await firstPost.locator('.post-actions > *').evaluateAll(items => items.map(item => item.className).join(' | ')),
    'post-icon post-like | post-count post-like-count | post-icon post-comment-icon | post-count post-comment-count')
  assert.equal(await firstPost.locator('.post-comment-count').innerText(), '1', 'The number of comments stands beside the bubble')
  await firstPost.getByRole('button', { name: 'Sviđa mi se', exact: true }).click()
  await firstPost.getByRole('button', { name: 'Ne sviđa mi se više' }).waitFor()
  assert.equal(await firstPost.locator('.post-like-count').innerText(), '3')
  assert.equal(await firstPost.locator('.post-like').getAttribute('aria-pressed'), 'true')
  await firstPost.getByRole('button', { name: 'Ne sviđa mi se više' }).click()
  await firstPost.getByRole('button', { name: 'Sviđa mi se', exact: true }).waitFor()
  assert.equal(await firstPost.locator('.post-like-count').innerText(), '2')
  // The count opens who likes the post; a name there opens their profile.
  await firstPost.getByRole('button', { name: '2 sviđanja, pogledaj ko' }).click()
  const likersDialog = page.getByRole('dialog', { name: 'Sviđanja' })
  await likersDialog.getByText('Marko Petrović').waitFor()
  assert.deepEqual(await likersDialog.locator('.liker strong').allInnerTexts(), ['Marko Petrović', 'Nikola Jovanović'])
  assert.deepEqual(await likersDialog.locator('.liker > :first-child').evaluateAll(items => items.map(item => item.tagName)), ['IMG', 'SPAN'])
  await likersDialog.getByRole('button', { name: 'Zatvori' }).click()
  await likersDialog.waitFor({ state: 'detached' })
  assert.deepEqual(calls.filter(call => call.resource === 'posts/like').map(call => call.method), ['PUT', 'DELETE'])
  // Comments: they open on request, a new one is added at the end, and the administrator removes another's in their role.
  await firstPost.getByRole('button', { name: 'Pogledaj komentare (1)' }).click()
  await firstPost.locator('.comment').getByText('Svaka čast!').waitFor()
  await firstPost.getByLabel('Komentar', { exact: true }).fill('Lijep klen')
  await firstPost.getByRole('button', { name: 'Objavi', exact: true }).click()
  await firstPost.locator('.comment').getByText('Lijep klen').waitFor()
  assert.equal(await firstPost.locator('.post-comment-count').innerText(), '2', 'A new comment counts at once')
  assert.deepEqual(await firstPost.locator('.comment-author').allInnerTexts(), ['Marko Petrović', 'Test administrator'])
  assert.equal(await firstPost.getByLabel('Komentar', { exact: true }).inputValue(), '')
  assert.deepEqual(calls.find(call => call.resource === 'posts/comments').body, { text: 'Lijep klen' })
  await firstPost.locator('.comment').first().getByRole('button', { name: 'Ukloni' }).click()
  await firstPost.locator('.comment').getByText('Svaka čast!').waitFor({ state: 'detached' })
  assert.equal(await firstPost.locator('.post-comment-count').innerText(), '1', 'A removed comment no longer counts')
  assert.ok(calls.find(call => call.resource === 'posts/comments/removal').context, 'Another user\u2019s comment is removed in the administrator role')
  await firstPost.getByRole('button', { name: 'Sakrij komentare' }).click()
  await posts.locator('.post img').first().waitFor()
  await posts.getByRole('button', { name: 'Ukloni', exact: true }).click()
  const removeButton = posts.getByRole('button', { name: 'Ukloni post', exact: true })
  assert.ok(await removeButton.isDisabled(), 'The administrator gives a reason')
  await posts.getByLabel('Razlog uklanjanja').fill('Fotografija nije s ribolova.')
  await removeButton.click()
  await checkText(page, 'Post je uklonjen.')
  assert.ok(calls.at(-1).context, 'The administrator removes a post in their role')
  assert.deepEqual(calls.at(-1).body, { reason: 'Fotografija nije s ribolova.' })
  await checkText(page, 'Još nema postova o udruženju ' + org.name + '.')
  // The floating panel adds a post, from wherever the user is; the header no longer has it.
  const addPost = page.getByRole('navigation', { name: 'Brza navigacija' }).getByRole('button', { name: 'Dodaj post', exact: true })
  assert.equal(await page.getByRole('button', { name: 'Dodaj post', exact: true }).count(), 1, 'Only the floating panel adds a post')
  assert.equal(await page.locator('.account-menu .add-post').count(), 0)
  assert.equal(await addPost.getAttribute('data-tooltip'), 'Dodaj post')
  await addPost.hover()
  await page.waitForFunction(() => getComputedStyle(document.querySelector('.floating-add'), '::after').opacity === '1')
  await addPost.click()
  const composer = page.getByRole('dialog').locator('.post-composer')
  const publishButton = composer.getByRole('button', { name: 'Objavi post', exact: true })
  assert.equal(await composer.getByLabel(/Ribolovačko udruženje/).inputValue(), '', 'No association is chosen in advance')
  await composer.getByLabel('Opis').fill('Šaran od 8 kg, Una kod Bihaća')
  await composer.getByLabel('Slike i video posta').setInputFiles([
    { name: 'saran.png', mimeType: 'image/png', buffer: Buffer.from(PIXEL, 'base64') },
    { name: 'ulov.mp4', mimeType: 'video/mp4', buffer: Buffer.from('000000186674797069736f6d', 'hex') }])
  await composer.locator('.post-previews li').nth(1).waitFor()
  assert.ok(await publishButton.isDisabled(), 'A post is not published without an association')
  await checkText(page, 'Da biste objavili post, označite udruženje.')
  assert.ok(!calls.some(call => call.method === 'POST' && call.resource === 'posts'))
  // Opening the field shows every association; typing narrows them by any part of the name, regardless of case and
  // diacritics. Typed text alone chooses nothing.
  const picker = composer.getByRole('combobox', { name: /Ribolovačko udruženje/ })
  await picker.click()
  const options = page.getByRole('listbox', { name: 'Udruženja' }).getByRole('option')
  assert.deepEqual(await options.allInnerTexts(), [org.name, 'Udruženje Una'], 'Every association is listed')
  await picker.fill('UDRUZENJE U')
  assert.deepEqual(await options.allInnerTexts(), ['Udruženje Una'])
  await picker.fill('una')
  assert.ok(await publishButton.isDisabled(), 'Typed text alone chooses no association')
  await picker.fill('zzz')
  await checkText(page, 'Nema udruženja čiji naziv sadrži „zzz”.')
  await picker.fill('un')
  assert.deepEqual(await options.allInnerTexts(), ['Udruženje Una'])
  await options.first().click()
  assert.equal(await picker.inputValue(), 'Udruženje Una')
  assert.equal(await page.getByRole('listbox', { name: 'Udruženja' }).isVisible(), false, 'Picking closes the list')
  // The keyboard picks too: down to the first match, Enter chooses it.
  await picker.fill('una'); await picker.press('Enter')
  assert.equal(await picker.inputValue(), 'Udruženje Una')
  await publishButton.click()
  // The published post comes first on the home page; its association opens that association's site.
  const homeFeed = page.locator('.posts.home')
  await checkText(page, 'Post je objavljen.')
  assert.equal(await page.locator('.workspace-tabs button.active').innerText(), 'Početna')
  assert.equal(await page.getByRole('dialog').count(), 0, 'The dialog closes')
  assert.ok(calls.some(call => call.resource === 'posts' && call.method === 'POST' && call.body.association === uuid(990)
    && call.body.description === 'Šaran od 8 kg, Una kod Bihaća' && call.body.files.join() === 'saran.png,ulov.mp4'))
  assert.equal(await homeFeed.locator('.post-description').first().innerText(), 'Šaran od 8 kg, Una kod Bihaća')
  await homeFeed.locator('.post').first().getByRole('button', { name: 'Udruženje Una', exact: true }).click()
  await sitePage.getByRole('heading', { name: 'Udruženje Una' }).waitFor()
  await posts.getByText('Šaran od 8 kg, Una kod Bihaća').waitFor()
  await posts.locator('.post video').waitFor()
  // The author removes their own post, without a role.
  await posts.getByRole('button', { name: 'Ukloni', exact: true }).click()
  await checkText(page, 'Ukloniti ovaj post?')
  await posts.getByRole('button', { name: 'Ukloni post', exact: true }).click()
  await checkText(page, 'Post je uklonjen.')
  assert.equal(calls.at(-1).context, '', 'The author removes their own post without a role')
  assert.equal(await page.locator('.admin-tabs').count(), 0, 'The web site shows no administration')
  await page.getByLabel('Udruženje', { exact: true }).selectOption({ label: 'Udruženje Una' })
  await sitePage.getByRole('heading', { name: 'Udruženje Una' }).waitFor()
  await checkText(page, 'Udruženje trenutno nema dozvola u ponudi.')
  await page.screenshot({ path: '../.cache/association-site.png', fullPage: true })
  await page.getByRole('button', { name: 'Administracija', exact: true }).click()
  await page.locator('.admin-tabs').waitFor()
  // The user's name opens their own menu. The personal profile shows the photo, the name and the association of membership,
  // or "Gost"; the photo is the user's own to change. The open records stay as they were.
  // The menu shows who the user acts as: the association of the chosen role, which they switch to themselves privately.
  assert.equal((await page.locator('.account-toggle').innerText()).replace(/\s+/g, ' ').trim().replace(' ▾', ''), 'UV ' + org.name)
  const choices = await identityChoices(page)
  assert.equal(choices[0], 'TA Test administrator Privatni profil')
  assert.ok(choices.includes('RS Sistemski nivo Administrator sistema'), choices.join(' / '))
  await chooseIdentity(page, 'person')
  await page.locator('.account-toggle', { hasText: 'Test administrator' }).waitFor()
  assert.equal(await page.locator('.organization-identity').count(), 0, 'Privately the user has no organization header')
  assert.deepEqual(await page.locator('.workspace-tabs button').allInnerTexts(), ['Početna'], 'Privately the user has no administration')
  await page.reload()
  await page.locator('.account-toggle', { hasText: 'Test administrator' }).waitFor()
  assert.equal(await page.locator('.organization-identity').count(), 0, 'The private choice stays after a reload')
  await chooseIdentity(page, association)
  await page.evaluate(() => sessionStorage.clear())
  await page.reload()
  await page.locator('.account-toggle', { hasText: 'Test administrator' }).waitFor()
  assert.equal(await page.locator('.organization-identity').count(), 0, 'A new sign-in starts privately')
  await chooseIdentity(page, association)
  await page.locator('.organization-identity').waitFor()
  // The panel follows the menu: acting as the association its last button shows the emblem and opens the association's page.
  const floating = page.getByRole('navigation', { name: 'Brza navigacija' })
  assert.equal(await floating.getByRole('button', { name: 'Moj profil' }).count(), 0)
  await floating.getByRole('button', { name: 'Profil udruženja' }).click()
  await page.locator('.site-header').getByText(org.name).waitFor()
  assert.equal(await floating.getByRole('button', { name: 'Profil udruženja' }).getAttribute('aria-current'), 'page')
  await chooseIdentity(page, 'person')
  await floating.getByRole('button', { name: 'Moj profil' }).waitFor()
  assert.equal(await floating.getByRole('button', { name: 'Profil udruženja' }).count(), 0)
  await chooseIdentity(page, association)
  await toWork(page)
  await page.locator('.admin-tabs').waitFor()
  await page.locator('.account-toggle').click()
  const menu = page.getByRole('menu', { name: 'Moj nalog' })
  assert.deepEqual(await menu.getByRole('menuitem').allInnerTexts(), ['Moj profil', 'Promjena lozinke', 'Odjava'])
  assert.equal(await menu.getByRole('menuitem', { name: 'Promjena lozinke' }).getAttribute('href'), 'https://identity.example.test/realms/ribolov/account')
  await page.keyboard.press('Escape')
  assert.equal(await menu.count(), 0, 'Escape closes the menu')
  await page.locator('.account-toggle').click()
  await menu.getByRole('menuitem', { name: 'Moj profil' }).click()
  await page.getByRole('heading', { name: 'Test administrator', level: 2 }).waitFor()
  await checkText(page, 'Gost')
  await page.locator('.profile-posts').filter({ hasText: / objav[ae]$/ }).waitFor()
  assert.equal(await page.locator('.admin-tabs').isVisible(), false, 'The profile stands in for the records')
  await page.getByLabel('Slika profila').setInputFiles({ name: 'ja.png', mimeType: 'image/png',
    buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64') })
  await checkText(page, 'Slika je sačuvana.')
  assert.equal(calls.at(-1).resource, 'me/photo')
  await page.locator('img.profile-photo').waitFor()
  ownMember = true
  await page.getByRole('button', { name: 'Ukloni sliku', exact: true }).click()
  await checkText(page, 'Slika je uklonjena.')
  assert.deepEqual(calls.at(-1).body, { image: null })
  await checkText(page, 'Odobreno članstvo · ' + org.name)
  // The profile lists the user's own posts, and only theirs.
  const mine = page.locator('.posts.mine')
  await mine.getByRole('heading', { name: 'Moje objave' }).waitFor()
  await checkText(page, 'Još niste ništa objavili. Objavu dodajete dugmetom „Dodaj post” na dnu ekrana.')
  assert.ok(calls.some(call => call.resource === 'posts' && call.query === '?mine=true'), 'The profile reads only the own posts of the user')
  assert.equal(await mine.getByText('Klen sa Vrbasa').count(), 0, 'Posts of others are not on the profile')
  await page.getByRole('navigation', { name: 'Brza navigacija' }).getByRole('button', { name: 'Početna' }).click()
  await toWork(page)
  await page.locator('.admin-tabs').waitFor()
  // The hidden tab stays in the code; a development build shows it on request, so the rest of the scenario still covers them.
  await page.evaluate(() => localStorage.setItem('ribolov.deferred-tabs', 'show'))
  await page.reload()
  await toWork(page)
  await chooseIdentity(page, sys)
  await checkText(page, org.name)
  await page.getByRole('button', { name: 'Nova organizacija', exact: true }).click()
  await page.getByLabel('Naziv', { exact: true }).fill('Testno ministarstvo')
  await page.locator('.editor').getByLabel('Tip').selectOption('MINISTRY')
  await page.getByLabel('Razlog promjene').fill('Početna registracija')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, 'Promjena je sačuvana.')
  await checkText(page, 'Testno ministarstvo')
  assert.equal(calls.at(-1).body.parentId, null)
  assert.equal(calls.at(-1).body.type, 'MINISTRY')
  // An association that belongs to no federation belongs directly to the ministry.
  const ministryId = created.at(-1).id
  await page.getByRole('button', { name: 'Nova organizacija', exact: true }).click()
  await page.getByLabel('Naziv', { exact: true }).fill('Udruženje bez saveza')
  await page.locator('.editor').getByLabel('Nadređena organizacija').selectOption({ label: 'Testno ministarstvo (Ministarstvo)' })
  await page.getByLabel('Razlog promjene').fill('Početna registracija')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, 'Promjena je sačuvana.')
  assert.equal(calls.at(-1).body.type, 'ASSOCIATION')
  assert.equal(calls.at(-1).body.parentId, ministryId)

  // The edit form of an association at the system level shows its administrators and invites a new one.
  const rolesRead = page.waitForRequest(request => request.url().includes('/api/v1/admin/roles') && request.url().includes('organization=' + orgId))
  await page.locator('tr').filter({ hasText: org.name }).getByRole('button', { name: 'Uredi', exact: true }).click()
  const admins = page.getByRole('region', { name: 'Administrator udruženja' })
  await rolesRead
  await checkText(admins, 'Udruženje još nema administratora.')
  await admins.getByLabel('Adresa e-pošte novog administratora').fill('predsjednik@vrbas.example.test')
  await admins.getByLabel('Razlog').fill('Izbor predsjednika')
  await admins.getByRole('button', { name: 'Pozovi administratora', exact: true }).click()
  await checkText(admins.locator('.admin-notice'), 'Poziv je poslan na predsjednik@vrbas.example.test. Uloga se aktivira kada korisnik prihvati poziv (važi 48 sati).')
  const invitation = calls.filter(call => call.resource === 'invitations' && call.method === 'POST').at(-1)
  assert.equal(invitation.context, sys)
  assert.deepEqual({ ...invitation.body }, { email: 'predsjednik@vrbas.example.test', role: 'ASSOCIATION_ADMIN', organizationId: orgId, validUntil: null, reason: 'Izbor predsjednika' })
  assert.equal(await admins.getByLabel('Adresa e-pošte novog administratora').inputValue(), '')
  await page.locator('.editor').getByRole('button', { name: 'Odustani', exact: true }).click()
  assert.equal(await admins.count(), 0)
  // UPL-02: the association's payment instructions are part of its record; anglers read them on an approved request.
  const instructions = 'Primalac: ' + org.name + '\nRačun: 000-000-00000000-00\nSvrha: dozvola, ime i prezime'
  await page.locator('tr').filter({ hasText: org.name }).getByRole('button', { name: 'Uredi', exact: true }).click()
  await page.getByLabel('Uputstvo za uplatu').fill(instructions)
  await page.getByLabel('Razlog promjene').fill('Uputstvo za ribolovce')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, 'Promjena je sačuvana.')
  assert.equal(calls.at(-1).method, 'PUT')
  assert.equal(calls.at(-1).body.paymentInstructions, instructions)
  assert.equal(org.paymentInstructions, instructions)

  await page.getByRole('button', { name: 'Područja', exact: true }).click()
  await page.getByRole('button', { name: 'Novo područje', exact: true }).click()
  await page.getByLabel('Naziv područja').fill('Vrbas – gornji tok')
  await page.getByLabel('Razlog promjene').fill('Evidencija nadležnosti')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, 'Vrbas – gornji tok')
  await checkText(page, 'Bez nadležnog udruženja')
  await page.getByRole('button', { name: 'Dodijeli nadležnost', exact: true }).click()
  await page.getByLabel('Nadležno udruženje').selectOption(orgId)
  await page.getByLabel('Osnov nadležnosti').fill('Rješenje 01/26')
  await page.getByLabel('Razlog promjene').fill('Potvrđena nadležnost')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, 'Osnov: Rješenje 01/26')
  assert.equal(calls.at(-1).body.version, 0)
  assert.equal(calls.at(-1).body.effectiveFrom, null, 'An empty start means immediately')
  assert.equal(calls.at(-1).body.validUntil, null)
  await page.getByRole('button', { name: 'Historija', exact: true }).click()
  await checkText(page, 'Osnov: Rješenje 01/26')
  await page.getByRole('button', { name: 'Zatvori', exact: true }).click()
  assert.equal(await page.getByRole('button', { name: 'Ovlaštenja ribočuvara', exact: true }).count(), 0, 'Wardens are shown with their areas')
  assert.equal(await page.getByRole('button', { name: 'Dodaj ribočuvara', exact: true }).count(), 0, 'The system level only reads responsible wardens')

  await chooseIdentity(page, association)
  await checkText(page, org.name)
  assert.equal(await page.getByRole('button', { name: 'Nova organizacija', exact: true }).count(), 0)
  assert.equal(await page.getByText('Testno ministarstvo', { exact: true }).count(), 0)
  // Accounts, roles and invitations belong to the system level; an association keeps its people as members.
  for (const name of ['Korisnici', 'Uloge', 'Pozivi'])
    assert.equal(await page.getByRole('button', { name, exact: true }).count(), 0, name + ' is not an association tab')

  await page.getByRole('button', { name: 'Područja', exact: true }).click()
  await checkText(page, 'Vrbas – gornji tok')
  assert.equal(await page.getByRole('button', { name: 'Novo područje', exact: true }).count(), 0)
  assert.equal(await page.getByRole('button', { name: 'Dodijeli nadležnost', exact: true }).count(), 0)
  assert.equal(await page.getByRole('button', { name: 'Ovlaštenja ribočuvara', exact: true }).count(), 0, 'Wardens are shown with their areas')
  await page.getByRole('button', { name: 'Javni portal', exact: true }).click()
  await page.getByLabel('Naziv vode ili revira').fill('Vrbas')
  await page.getByLabel('Vrsta', { exact: true }).selectOption('RIVER')
  await page.getByLabel('Geografska širina').fill('44.73')
  await page.getByLabel('Geografska dužina').fill('17.17')
  await page.getByLabel('Pravila ribolova').fill('Dozvoljen je ribolov jednim štapom.')
  await page.getByLabel('Objavi na javnom portalu').check()
  await page.getByLabel('Razlog promjene').fill('Objava podataka za posjetioce')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, 'Promjena je sačuvana.')
  console.log('PASS: association administrator publishes a guide for the current jurisdiction')
  await page.getByRole('button', { name: 'Kalendar', exact: true }).click()
  const calendarAdmin = page.locator('.area-calendar')
  await calendarAdmin.getByLabel('Vrsta događaja').selectOption('COMPETITION')
  await calendarAdmin.getByLabel('Naziv takmičenja').fill('Kup Vrbasa')
  await calendarAdmin.getByLabel('Datum događaja').fill(eventMonth + '-17')
  await calendarAdmin.getByLabel('Početak po vremenu u Sarajevu').fill('09:30')
  await calendarAdmin.getByLabel('Opis za ribolovce').fill('Prijave na obali')
  await calendarAdmin.getByLabel('Razlog promjene').fill('Program udruženja')
  await calendarAdmin.getByText('Objavi događaj').click()
  await checkText(calendarAdmin, 'Događaj je objavljen u kalendaru.')
  await checkText(calendarAdmin, 'Takmičenje · Kup Vrbasa')
  await calendarAdmin.getByText('Povuci događaj').click()
  await calendarAdmin.getByLabel('Razlog promjene').fill('Promjena termina')
  await calendarAdmin.getByText('Potvrdi povlačenje').click()
  await checkText(calendarAdmin, 'Događaj je povučen s kalendara.')
  assert.equal(calendarNotices.length, 0)
  await calendarAdmin.getByText('Zatvori kalendar').click()
  console.log('PASS: administrator publishes and withdraws a competition in the selected jurisdiction')
  // One area can have several responsible wardens; one already responsible is not offered again.
  for (const [warden, name] of [[wardenRole, 'Čuvar Marko'], [uuid(40), 'Čuvar Petar']]) {
    await page.getByRole('button', { name: 'Dodaj ribočuvara', exact: true }).click()
    await page.locator('.editor').getByLabel('Ribočuvar').selectOption(warden)
    await page.getByLabel('Razlog promjene').fill('Raspored za sezonu')
    await page.getByRole('button', { name: 'Dodijeli', exact: true }).click()
    await checkText(page, 'Promjena je sačuvana.')
    await page.locator('.warden-list').getByText(name).waitFor()
    assert.equal(calls.at(-1).body.areaId, areaId)
    assert.equal(calls.at(-1).body.validFrom, null)
  }
  assert.equal(await page.locator('.warden-list li').count(), 2)
  await Promise.all([page.waitForResponse(response => response.url().includes('/api/v1/admin/wardens')),
    page.getByRole('button', { name: 'Dodaj ribočuvara', exact: true }).click()])
  assert.equal(await page.locator('.editor').getByLabel('Ribočuvar').locator('option').count(), 1, 'Only the empty choice is left')
  await page.getByRole('button', { name: 'Odustani', exact: true }).click()
  await mkdir('../.cache',{recursive:true})
  await page.screenshot({path:'../.cache/territories-admin.png',fullPage:true})
  await page.getByRole('button', { name: 'Opozovi Čuvar Marko', exact: true }).click()
  await page.getByLabel('Razlog promjene').fill('Promjena rasporeda')
  await page.getByRole('button', { name: 'Potvrdi opoziv', exact: true }).click()
  await checkText(page, 'Promjena je sačuvana.')
  // The list reloads after the change: wait for it before counting.
  await page.locator('.warden-list').getByText('Čuvar Petar').waitFor()
  assert.equal(await page.locator('.warden-list li').count(), 1)

  // An operator works with the members of the association and has no administrative records; people have no tab of their own.
  await chooseIdentity(page, operator)
  await checkText(page, 'Nema članstava za ' + businessToday.slice(0, 4) + '. godinu.')
  assert.equal(await page.getByRole('button', { name: 'Organizacije', exact: true }).count(), 0)
  assert.equal(await page.getByRole('button', { name: 'Osobe', exact: true }).count(), 0, 'People are entered as members')
  assert.equal(calls.filter(call => call.context === operator).length, 0)
  await chooseIdentity(page, association)
  assert.equal(await page.getByRole('button', { name: 'Osobe', exact: true }).count(), 0, 'People are entered as members')

  // The administrator keeps categories and the price list; a request keeps the price of its first day.
  await page.getByRole('button', { name: 'Članstvo', exact: true }).click()
  await checkText(page, 'Nema članstava za ' + businessToday.slice(0, 4) + '. godinu.')
  await page.getByLabel('Godina članstva').selectOption('')
  await checkText(page, 'Udruženje još nema evidentiranih članstava.')
  await page.getByRole('button', { name: 'Kategorije i cjenovnik', exact: true }).click()
  // "Redovni član" is there from the start and is never retired; other categories are the association's choice.
  const regularRow = page.getByRole('row', { name: /Redovni član/ })
  await checkText(regularRow, 'Osnovna kategorija; postoji u svakom udruženju i ne povlači se')
  assert.equal(await regularRow.getByRole('button', { name: 'Povuci kategoriju' }).count(), 0)
  await page.getByRole('button', { name: 'Nova kategorija', exact: true }).click()
  await page.getByLabel('Naziv kategorije').fill('Penzioner')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await page.getByRole('row', { name: /Penzioner/ }).getByRole('button', { name: 'Povuci kategoriju' }).click()
  await page.getByRole('button', { name: 'Potvrdi povlačenje', exact: true }).click()
  await page.getByRole('row', { name: /Penzioner/ }).getByText(/^Povučena /).waitFor()
  await checkText(regularRow, 'Bez cijene; zahtjevi još nisu mogući.')
  await regularRow.getByRole('button', { name: 'Nova cijena', exact: true }).click()
  await page.getByLabel('Važi za periode koji počinju od').fill('2026-01-01')
  await page.getByLabel('Iznos (KM)').fill('120,5')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, '120,50 KM')
  assert.equal(calls.at(-1).body.amount, '120.5', 'A decimal comma is sent as a point')
  assert.equal(calls.at(-1).body.validFrom, '2026-01-01', 'A price starts on a calendar date')
  await page.getByRole('button', { name: 'Ispravi iznos', exact: true }).click()
  await page.getByLabel('Iznos (KM)').fill('120')
  await page.getByLabel('Razlog ispravke').fill('Pogrešan unos')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, '120,00 KM')
  assert.equal(calls.at(-1).method, 'PUT')
  await page.getByRole('button', { name: 'Nazad na članstva', exact: true }).click()
  // A new member who is not yet a person of the association is entered in the same form; the person is saved first.
  await page.getByRole('button', { name: 'Novi član', exact: true }).click()
  const fillMember = async () => {
    await page.getByRole('button', { name: 'Osobe nema, unesi novu', exact: true }).click()
    await page.getByLabel('Ime', { exact: true }).fill('Marko')
    await page.getByLabel('Prezime', { exact: true }).fill('Šarić')
    await page.getByLabel('Datum rođenja').fill('1990-05-17')
    assert.equal(await page.locator('.editor').getByLabel('Kategorija').inputValue(), categories[0].id, 'A new member is a regular member')
    await page.locator('.editor').getByLabel('Godina članstva').selectOption('2026')
  }
  await fillMember()
  await page.getByLabel('JMBG').fill('1705990100028')
  await page.getByLabel('Broj lične karte').fill('AB123456')
  await checkText(page, 'Godišnja članarina: 120,00 KM')
  await page.getByRole('button', { name: 'Sačuvaj člana', exact: true }).click()
  await checkText(page, 'Stanje: Zahtjev')
  const personCall = calls.at(-2), memberCall = calls.at(-1)
  assert.equal(personCall.resource, 'people')
  assert.deepEqual(personCall.body, { firstName: 'Marko', lastName: 'Šarić', birthDate: '1990-05-17', residenceCountry: 'BA', email: null, phone: null, confirmedDistinct: false })
  assert.equal(memberCall.body.personId, people[0].id)
  assert.equal(memberCall.body.startDate, '2026-01-01', 'A membership covers a calendar year')
  assert.equal(memberCall.body.endDate, '2027-01-01', 'The period is sent with the first day that is not covered')
  assert.equal(memberCall.body.nationalId, '1705990100028')
  assert.equal(memberCall.body.identityCardNumber, 'AB123456')
  await checkText(page, '1705990100028')
  await page.getByLabel('Godina članstva').selectOption('2026')
  await page.getByRole('cell', { name: '01.01.2026. – 31.12.2026.', exact: true }).waitFor()
  assert.equal(await page.locator('tr.row-unpaid').count(), 1, 'A request is not paid')
  await page.getByRole('cell', { name: 'Ne · zahtjev nije odobren', exact: true }).waitFor()
  // The same person entered again is not saved until staff decide; choosing the existing one offers the numbers given last time.
  await page.getByRole('button', { name: 'Novi član', exact: true }).click()
  await fillMember()
  await page.getByRole('button', { name: 'Sačuvaj člana', exact: true }).click()
  await page.getByRole('button', { name: 'Sačuvaj kao novu osobu', exact: true }).waitFor()
  assert.equal(people.length, 1, 'A possible duplicate is not saved before staff decide')
  await page.getByRole('button', { name: 'Izaberi ovu osobu', exact: true }).click()
  await page.waitForFunction(() => document.querySelector('input[maxlength="13"]')?.value === '1705990100028')
  assert.equal(await page.getByLabel('Broj lične karte').inputValue(), 'AB123456')
  await page.getByRole('button', { name: 'Odustani', exact: true }).click()
  // Identity checks and the account invitation are reached from the member's record.
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByRole('button', { name: 'Podaci o osobi', exact: true }).click()
  await checkText(page, 'Identitet još nije provjeren lično.')
  await page.getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await page.getByLabel('Način provjere').selectOption('PASSPORT')
  await page.locator('.editor form').getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await checkText(page, 'Identitet: Potvrđen')
  assert.equal(calls.at(-1).body.method, 'PASSPORT')
  await page.getByRole('button', { name: 'Pozovi na povezivanje naloga', exact: true }).click()
  await page.getByLabel('Adresa e-pošte za poziv').fill('Marko@Example.test')
  await page.getByRole('button', { name: 'Pošalji poziv', exact: true }).click()
  await checkText(page, 'Korisnički nalog: poziv na čekanju')
  await checkText(page, 'Čeka slanje')
  assert.equal(await page.getByRole('button', { name: 'Pozovi na povezivanje naloga', exact: true }).count(), 0, 'Only one invitation is open at a time')
  await page.getByRole('button', { name: 'Opozovi poziv', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi opoziv', exact: true }).click()
  await checkText(page, 'Korisnički nalog: nije povezan')
  await page.getByRole('button', { name: 'Uredi podatke', exact: true }).click()
  await page.getByLabel('Prezime', { exact: true }).fill('Šarić-Ilić')
  await page.getByLabel('Razlog promjene').fill('Promjena prezimena')
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, 'Identitet: Nije potvrđen')
  assert.equal(await page.getByRole('button', { name: 'Pozovi na povezivanje naloga', exact: true }).count(), 0, 'No account invitation before a new identity check')
  await page.locator('.editor').getByRole('button', { name: 'Historija promjena', exact: true }).click()
  await checkText(page, 'Unos osobe')
  await checkText(page, 'Razlog: Promjena prezimena')
  await page.locator('.editor').getByRole('button', { name: 'Nazad na osobu', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await page.locator('.editor form').getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await checkText(page, 'Identitet: Potvrđen')
  await page.getByRole('button', { name: 'Pozovi na povezivanje naloga', exact: true }).click()
  await page.getByLabel('Adresa e-pošte za poziv').fill('marko@example.test')
  await page.getByRole('button', { name: 'Pošalji poziv', exact: true }).click()
  await checkText(page, 'Korisnički nalog: poziv na čekanju')
  await mkdir('../.cache', { recursive: true })
  await page.screenshot({ path: '../.cache/people-admin.png', fullPage: true })
  await page.getByRole('button', { name: 'Nazad na članstvo', exact: true }).click()
  await checkText(page, 'Stanje: Zahtjev')
  await page.getByRole('button', { name: 'Odobri', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi odobrenje', exact: true }).click()
  await checkText(page, 'Stanje: Odobreno')
  assert.equal(calls.at(-1).body.status, 'APPROVED')
  assert.equal(calls.at(-1).body.reason, null, 'An approval needs no reason')
  // The administrator makes an approved member another administrator of the association, or a warden, by invitation.
  const memberRoles = page.getByRole('region', { name: 'Uloga u udruženju' })
  await memberRoles.getByRole('button', { name: 'Postavi za: administrator udruženja' }).click()
  await memberRoles.getByLabel('Adresa e-pošte za poziv').fill('marko@example.test')
  await memberRoles.getByLabel('Razlog').fill('Izabran za sekretara')
  await memberRoles.getByRole('button', { name: 'Pošalji poziv', exact: true }).click()
  await checkText(memberRoles, 'Poziv za ulogu „Administrator udruženja” poslan je na marko@example.test. Uloga se aktivira kada ga Marko Šarić prihvati (važi 48 sati).')
  let roleInvitation = calls.filter(call => call.resource === 'invitations' && call.method === 'POST').at(-1)
  assert.equal(roleInvitation.context, association)
  assert.deepEqual({ ...roleInvitation.body }, { email: 'marko@example.test', role: 'ASSOCIATION_ADMIN', organizationId: orgId, validUntil: null, reason: 'Izabran za sekretara' })
  await memberRoles.getByRole('button', { name: 'Postavi za: ribočuvar' }).click()
  assert.equal(await memberRoles.getByLabel('Uloga').inputValue(), 'WARDEN')
  await memberRoles.getByText('Ribočuvar provjerava dozvole na područjima koja mu dodijelite u kartici „Područja”').first().waitFor()
  // The reason is optional.
  await memberRoles.getByRole('button', { name: 'Pošalji poziv', exact: true }).click()
  await memberRoles.getByText('Poziv za ulogu „Ribočuvar” poslan je na marko@example.test.').first().waitFor()
  roleInvitation = calls.filter(call => call.resource === 'invitations' && call.method === 'POST').at(-1)
  assert.equal(roleInvitation.body.role, 'WARDEN')
  assert.equal(roleInvitation.body.reason, '', 'An invitation may be sent without a reason')
  // Both invitations wait to be accepted; one sent to a wrong address is revoked with a reason.
  const waiting = memberRoles.getByRole('list', { name: 'Pozivi na čekanju' })
  await waiting.getByText('Ribočuvar', { exact: false }).waitFor()
  assert.equal(await waiting.getByRole('button', { name: 'Opozovi poziv za marko@example.test' }).count(), 2)
  await waiting.getByRole('button', { name: 'Opozovi poziv za marko@example.test' }).last().click()
  // The reason of a revocation is optional too.
  await memberRoles.getByRole('button', { name: 'Potvrdi opoziv', exact: true }).click()
  await checkText(memberRoles, 'Poziv za marko@example.test je opozvan i više ne važi.')
  const revokeCall = calls.filter(call => call.resource.endsWith('/revoke') && call.resource.startsWith('invitations/')).at(-1)
  assert.equal(revokeCall.context, association)
  assert.deepEqual({ ...revokeCall.body }, { version: 0, reason: '' })
  assert.equal(await waiting.getByRole('button', { name: 'Opozovi poziv za marko@example.test' }).count(), 1, 'The revoked invitation leaves the list')
  await page.getByRole('button', { name: 'Kategorije i cjenovnik', exact: true }).click()
  await checkText(page, '120,00 KM')
  assert.equal(await page.getByRole('button', { name: 'Ispravi iznos', exact: true }).count(), 0, 'A price that a request refers to is final')
  await page.getByRole('button', { name: 'Nazad na članstva', exact: true }).click()
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByRole('button', { name: 'Suspenduj', exact: true }).click()
  await page.getByLabel('Razlog promjene').fill('Odluka uprave')
  await page.getByRole('button', { name: 'Potvrdi suspenziju', exact: true }).click()
  await checkText(page, 'Stanje: Suspendovano')
  assert.equal(calls.at(-1).body.version, 1, 'Writes carry the version that was shown')
  await page.getByText(/Odobreno → Suspendovano · Test administrator \(Administrator udruženja\) · Razlog: Odluka uprave/).waitFor()
  await mkdir('../.cache', { recursive: true })
  await page.screenshot({ path: '../.cache/membership-admin.png', fullPage: true })
  // Approving the request opened its fee. A payment whose response is lost is sent again with the same operation key and recorded once.
  await checkText(page, 'Članarina: 120,00 KM · Neizmirena')
  await page.getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await checkText(page, 'Članarina: Neizmirena')
  await page.getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  assert.equal(await page.getByLabel('Iznos (KM)').inputValue(), '120,00', 'The form offers the amount of the fee')
  assert.equal(await page.getByLabel('Datum naplate').inputValue(), businessToday)
  await page.getByLabel('Broj blagajničke potvrde').fill('B-17/2026')
  dropPaymentResponse = true
  await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await checkText(page, 'Veza sa serverom nije uspjela. Provjerite mrežu i pokušajte ponovo.')
  await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await checkText(page, 'Uplata je evidentirana.')
  await checkText(page, 'Članarina: Izmirena')
  const submissions = calls.filter(call => call.resource.endsWith('/payments'))
  assert.equal(submissions.length, 2)
  assert.equal(submissions[0].key, submissions[1].key, 'A repeated submission carries the same operation key')
  assert.equal(obligations[0].payments.length, 1, 'A repeated submission is recorded once')
  assert.deepEqual(submissions[1].body, { method: 'CASH', amount: '120.00', collectedOn: businessToday, reference: 'B-17/2026', note: null })
  await page.getByText(/120,00 KM · Gotovina · naplaćeno .* · potvrda B-17\/2026/).waitFor()
  // Only the administrator reverses a wrongly entered payment; it stays in the record, marked as reversed.
  await page.getByRole('button', { name: 'Storniraj', exact: true }).click()
  await page.getByLabel('Razlog', { exact: true }).fill('Pogrešan broj potvrde')
  await page.getByRole('button', { name: 'Potvrdi storno', exact: true }).click()
  await checkText(page, 'Članarina: Neizmirena')
  await page.locator('.payment-entry.reversed').waitFor()
  assert.equal(calls.at(-1).body.version, 0)
  assert.equal(await page.getByRole('button', { name: 'Oslobodi plaćanja', exact: true }).count(), 0, 'Only a category marked in advance allows an exemption')
  await page.screenshot({ path: '../.cache/fees-admin.png', fullPage: true })
  // The administrator marks the category in advance, so that its members may be exempted from paying.
  await page.getByRole('button', { name: 'Članstvo', exact: true }).click()
  await page.getByRole('button', { name: 'Kategorije i cjenovnik', exact: true }).click()
  await page.getByRole('button', { name: 'Dopusti oslobađanje', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi promjenu', exact: true }).click()
  await checkText(page, 'Dopušta oslobađanje od plaćanja')
  assert.equal(calls.at(-1).method, 'PUT')
  assert.equal(calls.at(-1).body.allowed, true)
  // An operator enters and decides on requests, reads the price list and does not change an approved membership.
  await chooseIdentity(page, operator)
  await page.getByRole('button', { name: 'Članstvo', exact: true }).click()
  await page.getByLabel('Stanje članstva').selectOption('REQUESTED')
  await page.getByRole('button', { name: 'Pretraži', exact: true }).click()
  await checkText(page, 'Nema članstava koja odgovaraju pretrazi.')
  await page.getByLabel('Stanje članstva').selectOption('')
  await page.getByRole('button', { name: 'Pretraži', exact: true }).click()
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await checkText(page, 'Odobreno članstvo mijenja administrator udruženja.')
  assert.equal(await page.getByRole('button', { name: 'Ukini suspenziju', exact: true }).count(), 0)
  assert.equal(await page.getByRole('button', { name: 'Prekini članstvo', exact: true }).count(), 0)
  await page.getByRole('button', { name: 'Kategorije i cjenovnik', exact: true }).click()
  await checkText(page, '120,00 KM')
  assert.equal(await page.getByRole('button', { name: 'Nova kategorija', exact: true }).count(), 0, 'Operators only read the price list')
  assert.equal(await page.getByRole('button', { name: 'Nova cijena', exact: true }).count(), 0)
  await page.screenshot({ path: '../.cache/membership-catalog.png', fullPage: true })
  await page.getByRole('button', { name: 'Nazad na članstva', exact: true }).click()
  await page.getByRole('button', { name: 'Novi član', exact: true }).click()
  await page.locator('.editor').getByLabel('Osoba').selectOption(people[0].id)
  await page.locator('.editor').getByLabel('Kategorija').selectOption(categories[0].id)
  await page.locator('.editor').getByLabel('Godina članstva').selectOption('2027')
  await page.getByRole('button', { name: 'Sačuvaj člana', exact: true }).click()
  await checkText(page, 'Stanje: Zahtjev')
  await page.getByRole('button', { name: 'Odbij', exact: true }).click()
  await page.getByLabel('Razlog promjene').fill('Nepotpuna dokumentacija')
  await page.getByRole('button', { name: 'Potvrdi odbijanje', exact: true }).click()
  await checkText(page, 'Stanje: Odbijeno')
  assert.equal(calls.at(-1).context, operator)
  assert.equal(calls.at(-1).body.reason, 'Nepotpuna dokumentacija')
  assert.equal(await page.getByRole('button', { name: 'Odobri', exact: true }).count(), 0, 'A closed request offers no further change')
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: '../.cache/membership-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Membership page fits a mobile viewport')
  await page.setViewportSize({ width: 1440, height: 1100 })
  // An operator records the payment of an unsettled fee, but neither reverses payments nor decides on fees.
  await page.getByRole('button', { name: 'Članarine', exact: true }).click()
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await checkText(page, 'Oslobađanje od plaćanja, zatvaranje obaveze i storno uplate odobrava administrator udruženja.')
  assert.equal(await page.getByRole('button', { name: 'Oslobodi plaćanja', exact: true }).count(), 0)
  assert.equal(await page.getByRole('button', { name: 'Zatvori obavezu', exact: true }).count(), 0)
  await page.getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await page.getByLabel('Način plaćanja').selectOption('BANK_TRANSFER')
  await page.getByLabel('Referenca transakcije s izvoda').fill('TX-2026-0042')
  await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await checkText(page, 'Članarina: Izmirena')
  assert.equal(calls.at(-1).context, operator)
  assert.equal(calls.at(-1).body.method, 'BANK_TRANSFER')
  assert.notEqual(calls.at(-1).key, submissions[0].key, 'A new payment form has a new operation key')
  assert.equal(await page.getByRole('button', { name: 'Storniraj', exact: true }).count(), 0, 'Only the administrator reverses a payment')
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: '../.cache/fees-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Fees page fits a mobile viewport')
  await page.setViewportSize({ width: 1440, height: 1100 })
  await chooseIdentity(page, association)
  // The administrator reverses the operator's payment, entered by mistake, and exempts the member instead.
  await page.getByRole('button', { name: 'Članarine', exact: true }).click()
  await page.getByLabel('Stanje članarine').selectOption('SETTLED')
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByRole('button', { name: 'Storniraj', exact: true }).click()
  await page.getByLabel('Razlog', { exact: true }).fill('Počasni član ne plaća članarinu')
  await page.getByRole('button', { name: 'Potvrdi storno', exact: true }).click()
  await checkText(page, 'Članarina: Neizmirena')
  await page.getByRole('button', { name: 'Oslobodi plaćanja', exact: true }).click()
  await page.getByLabel('Razlog', { exact: true }).fill('Počasni član')
  await page.getByRole('button', { name: 'Potvrdi oslobađanje', exact: true }).click()
  await checkText(page, 'Članarina: Oslobođen plaćanja')
  assert.equal(calls.at(-1).resource, 'obligations/' + obligations[0].id + '/exemption')
  assert.equal(calls.at(-1).body.version, 0, 'A decision carries the version of the fee that was shown')
  assert.equal(await page.getByRole('button', { name: 'Zatvori obavezu', exact: true }).count(), 0, 'A decided fee takes no further decision')
  assert.equal(await page.locator('.payment-entry.reversed').count(), 2, 'Reversed payments stay in the record')

  // The administrator prepares a permit as a draft, publishes it within the association's jurisdiction and prepares a new price.
  await page.getByRole('button', { name: 'Cjenovnik dozvola', exact: true }).click()
  await checkText(page, 'Udruženje još nema proizvoda dozvola.')
  await page.getByRole('button', { name: 'Novi proizvod', exact: true }).click()
  await page.getByLabel('Naziv dozvole').fill('Sedmodnevna dozvola')
  await page.getByLabel('Trajanje').selectOption('DATE_RANGE')
  await page.getByLabel('Najviše dana').fill('7')
  await page.getByLabel('Cijena (KM)').fill('0')
  await page.getByLabel('Osnov oslobađanja').waitFor()
  await page.getByLabel('Cijena (KM)').fill('35,50')
  assert.equal(await page.getByLabel('Osnov oslobađanja').count(), 0, 'Only a free permit asks for the basis of the exemption')
  await page.getByText('Nadležnost udruženja do ' + dayLabel(plivaLast), { exact: true }).waitFor()
  await checkText(page, 'Opciono. Ako ne izaberete nijedno, dozvola obuhvata sva područja u nadležnosti udruženja za cijelu ponudu.')
  await page.getByLabel('Uslovi korištenja').fill('Ribolov s obale, bez čamca.')
  // An association with a single area does not choose it: no choice covers every area managed for the whole offer.
  await page.getByRole('button', { name: 'Sačuvaj nacrt', exact: true }).click()
  await checkText(page, 'Nacrt je sačuvan. Operateri vide proizvod kada objavite verziju.')
  assert.deepEqual(calls.at(-1).body.areaIds, [])
  await checkText(page, 'Područja: Vrbas – donji tok')
  await page.getByRole('button', { name: 'Uredi nacrt', exact: true }).click()
  assert.ok(await page.getByLabel('Vrbas – donji tok').isChecked(), 'The draft shows the areas it covers')
  await page.getByLabel('Pliva').check()
  await page.screenshot({ path: '../.cache/permits-form.png', fullPage: true })
  await page.getByRole('button', { name: 'Sačuvaj nacrt', exact: true }).click()
  await checkText(page, 'Nacrt je sačuvan.')
  assert.deepEqual([calls.at(-1).body.price, calls.at(-1).body.validFrom, calls.at(-1).body.validUntil, calls.at(-1).body.exemptionBasis, calls.at(-1).body.maxDays],
    ['35.50', businessToday, null, null, 7])
  assert.deepEqual(calls.at(-1).body.areaIds, [uuid(31), uuid(32)])
  assert.equal(calls.at(-1).body.version, 0)
  await page.getByRole('button', { name: 'Objavi nacrt', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi objavu', exact: true }).click()
  await checkText(page, 'Nadležnost udruženja nad područjem „Pliva” prestaje prije kraja ponude. Posljednji dan ponude može biti najkasnije '
    + dayLabel(plivaLast) + ', ili uklonite područje.')
  await page.getByRole('button', { name: 'Odustani', exact: true }).click()
  await page.getByRole('button', { name: 'Uredi nacrt', exact: true }).click()
  await page.getByLabel('Posljednji dan ponude').fill(plivaLast)
  await page.getByRole('button', { name: 'Sačuvaj nacrt', exact: true }).click()
  await checkText(page, 'Nacrt je sačuvan.')
  assert.equal(calls.at(-1).body.validUntil, plivaEnd, 'The last day of the offer is sent as the first day that is no longer offered')
  assert.equal(calls.at(-1).body.version, 1, 'Saving carries the version of the draft that was shown')
  await page.getByRole('button', { name: 'Objavi nacrt', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi objavu', exact: true }).click()
  await checkText(page, 'Verzija je objavljena i više se ne mijenja.')
  assert.equal(calls.at(-1).body.version, 2, 'Publishing carries the version of the saved draft')
  await checkText(page, 'Sedmodnevna dozvola · U prodaji')
  await page.getByRole('button', { name: 'Nova verzija', exact: true }).click()
  await checkText(page, 'Nacrt nove verzije je pripremljen iz posljednje objavljene verzije.')
  assert.equal(await page.getByLabel('Prvi dan ponude').inputValue(), shiftDay(businessToday, 1), 'A new version starts after the published one')
  await page.getByLabel('Cijena (KM)').fill('40')
  await page.getByRole('button', { name: 'Sačuvaj nacrt', exact: true }).click()
  await checkText(page, 'Nacrt je sačuvan.')
  assert.equal(await page.locator('.version-list li').count(), 2)
  await page.screenshot({ path: '../.cache/permits-admin.png', fullPage: true })
  // An operator reads the published version only; drafts and catalog changes stay with the administrator.
  await chooseIdentity(page, operator)
  await page.getByRole('button', { name: 'Cjenovnik dozvola', exact: true }).click()
  await checkText(page, 'Prikazane su objavljene verzije. Katalog uređuje administrator udruženja.')
  assert.equal(await page.getByRole('button', { name: 'Novi proizvod', exact: true }).count(), 0)
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await checkText(page, 'Sedmodnevna dozvola · U prodaji')
  assert.equal(await page.locator('.version-list li').count(), 1, 'Operators do not see the draft')
  assert.equal(await page.getByRole('button', { name: 'Povuci iz prodaje', exact: true }).count(), 0)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: '../.cache/permits-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Permit catalog fits a mobile viewport')
  await page.setViewportSize({ width: 1440, height: 1100 })
  await chooseIdentity(page, association)
  await page.getByRole('button', { name: 'Cjenovnik dozvola', exact: true }).click()
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByRole('button', { name: 'Povuci iz prodaje', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi povlačenje', exact: true }).click()
  await checkText(page, 'Proizvod je povučen iz prodaje.')
  assert.equal(calls.at(-1).resource, 'permit-products/' + permitProducts[0].id + '/retire')
  assert.equal(calls.at(-1).body.version, 0, 'Retiring carries the version of the product that was shown')
  assert.equal(await page.getByRole('button', { name: 'Objavi nacrt', exact: true }).count(), 0, 'A retired product gets no new versions')
  assert.equal(calls.filter(call => call.resource.startsWith('permit-products') && call.context !== association).length, 0)

  // The administrator publishes bans on areas the association manages, reviewing each one first; a ban cannot start where the jurisdiction has ended.
  await page.getByRole('button', { name: 'Zabrane ribolova', exact: true }).click()
  await checkText(page, 'Udruženje nema objavljenih zabrana ribolova.')
  await page.getByRole('button', { name: 'Nova zabrana', exact: true }).click()
  await page.getByLabel('Područje').selectOption(uuid(32))
  await checkText(page, 'Nadležnost udruženja do ' + dayLabel(plivaLast))
  await page.getByLabel('Od izabranog dana').check()
  await page.getByLabel('Prvi dan zabrane').fill(plivaEnd)
  await page.getByLabel('Razlog zabrane').fill('Mrijest mladice')
  await page.getByRole('button', { name: 'Pregledaj objavu', exact: true }).click()
  await checkText(page, 'Objava zabrane · Pliva')
  await checkText(page, 'Ribolov je zabranjen na cijelom području Pliva od ' + dayLabel(plivaEnd) + ' do daljnjeg. Razlog: Mrijest mladice')
  await page.getByRole('button', { name: 'Potvrdi objavu', exact: true }).click()
  await checkText(page, 'Udruženje ne upravlja područjem „Pliva” na prvi dan zabrane. Izaberite drugi početak.')
  await page.getByLabel('Prvi dan zabrane').fill(shiftDay(businessToday, 10))
  await page.getByRole('button', { name: 'Pregledaj objavu', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi objavu', exact: true }).click()
  await checkText(page, 'Zabrana je objavljena i važi od ' + dayLabel(shiftDay(businessToday, 10)))
  assert.deepEqual(calls.at(-1).body, { areaId: uuid(32), firstDay: shiftDay(businessToday, 10), lastDay: null, reason: 'Mrijest mladice' })
  await checkText(page, 'Djeluje zaključno s ' + dayLabel(plivaLast) + ', dok udruženje upravlja područjem.')
  await page.getByRole('button', { name: 'Nova zabrana', exact: true }).click()
  await page.getByLabel('Područje').selectOption(uuid(31))
  await page.getByLabel('Zaključno s izabranim danom').check()
  await page.getByLabel('Posljednji dan zabrane').fill(shiftDay(businessToday, 12))
  await page.getByLabel('Razlog zabrane').fill('Zagađenje nakon izlivanja')
  await page.screenshot({ path: '../.cache/bans-form.png', fullPage: true })
  await page.getByRole('button', { name: 'Pregledaj objavu', exact: true }).click()
  await checkText(page, 'Ribolov je zabranjen na cijelom području Vrbas – donji tok od objave zaključno s ' + dayLabel(shiftDay(businessToday, 12))
    + ' Razlog: Zagađenje nakon izlivanja')
  await page.getByRole('button', { name: 'Potvrdi objavu', exact: true }).click()
  await checkText(page, 'Zabrana je objavljena i odmah važi.')
  assert.deepEqual(calls.at(-1).body, { areaId: uuid(31), firstDay: null, lastDay: shiftDay(businessToday, 12), reason: 'Zagađenje nakon izlivanja' })
  // The message appears before the list is read again.
  await page.locator('tr.ban-active').first().waitFor()
  assert.equal(await page.locator('tr.ban-active').count(), 1, 'The ban in effect is marked')
  assert.match(await page.locator('tbody tr').first().innerText(), /Vrbas – donji tok[\s\S]*Na snazi/, 'Bans in effect come first')
  await page.screenshot({ path: '../.cache/bans-admin.png', fullPage: true })
  // An operator reads the bans of the association and changes nothing.
  await chooseIdentity(page, operator)
  await page.getByRole('button', { name: 'Zabrane ribolova', exact: true }).click()
  await checkText(page, 'Prikazane su zabrane ribolova udruženja. Objavljuje ih i ukida administrator udruženja.')
  await page.locator('td', { hasText: 'Zagađenje nakon izlivanja' }).waitFor()
  for (const name of ['Nova zabrana', 'Ukini', 'Povuci']) assert.equal(await page.getByRole('button', { name, exact: true }).count(), 0, 'Operators only read bans')
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: '../.cache/bans-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Bans fit a mobile viewport')
  await page.setViewportSize({ width: 1440, height: 1100 })
  // The administrator lifts the ban in effect and withdraws the scheduled one; both stay in the record.
  await chooseIdentity(page, association)
  await page.getByRole('button', { name: 'Zabrane ribolova', exact: true }).click()
  await page.getByRole('button', { name: 'Ukini', exact: true }).click()
  await checkText(page, 'Ukidanje zabrane · Vrbas – donji tok')
  await page.getByLabel('Razlog ukidanja').fill('Voda je sanirana')
  await page.getByRole('button', { name: 'Potvrdi ukidanje', exact: true }).click()
  await checkText(page, 'Zabrana je ukinuta i više ne važi.')
  assert.equal(calls.at(-1).resource, 'fishing-bans/' + fishingBans[1].id + '/lifting')
  assert.deepEqual(calls.at(-1).body, { version: 0, reason: 'Voda je sanirana' })
  await page.getByRole('button', { name: 'Povuci', exact: true }).click()
  await checkText(page, 'Povlačenje zakazane zabrane · Pliva')
  await page.getByLabel('Razlog povlačenja').fill('Pogrešan datum')
  await page.getByRole('button', { name: 'Potvrdi povlačenje', exact: true }).click()
  await checkText(page, 'Zakazana zabrana je povučena i neće važiti.')
  assert.equal(calls.at(-1).resource, 'fishing-bans/' + fishingBans[0].id + '/lifting')
  await page.locator('td', { hasText: 'Povučena prije početka' }).waitFor()
  await page.locator('td', { hasText: 'Ukinuta' }).waitFor()
  for (const name of ['Ukini', 'Povuci']) assert.equal(await page.getByRole('button', { name, exact: true }).count(), 0, 'A lifted ban takes no further decision')
  assert.equal(calls.filter(call => call.resource.startsWith('fishing-bans') && call.context !== association).length, 0)

  // Two permits are on sale, prepared in the catalog directly: a paid day permit and a free yearly permit for children.
  // A child whose identity has not been checked yet is in the record next to Marko.
  const offered = (n, data) => permitProducts.push({ id: uuid(n), version: 0, retiredAt: null, versions: [{ id: uuid(n + 1), version: 1, purpose: 'STANDARD',
    membershipRequired: false, maxDays: null, validFrom: businessToday, validUntil: null, terms: null, areas: [{ id: uuid(31), name: 'Vrbas – donji tok' }],
    createdBy: 'Test administrator', createdAt: date, publishedBy: 'Test administrator', publishedAt: date, ...data }] })
  offered(270, { name: 'Dnevna dozvola', duration: 'DAY', price: '15.00', exemptionBasis: null, terms: 'Ribolov s obale.' })
  offered(272, { name: 'Godišnja dozvola za djecu', duration: 'CALENDAR_YEAR', price: '0.00', exemptionBasis: 'Djeca do 14 godina' })
  people.push({ id: uuid(59), version: 0, firstName: 'Ana', lastName: 'Kovač', birthDate: '2014-03-02', residenceCountry: 'BA', email: null, phone: null,
    identityStatus: 'UNVERIFIED', checks: [], account: null, invitation: null })
  const permitYear = businessToday.slice(0, 4), nextYear = String(Number(permitYear) + 1)
  assert.equal(people[0].identityStatus, 'VERIFIED')
  // An operator sells a day permit: the price, the period and the checks are shown first; then approval, payment and issue.
  await chooseIdentity(page, operator)
  await page.getByRole('button', { name: 'Zahtjevi za dozvole', exact: true }).click()
  await checkText(page, 'Udruženje još nema zahtjeva za dozvole.')
  await page.getByRole('button', { name: 'Novi zahtjev', exact: true }).click()
  await page.locator('.editor').getByLabel('Osoba').selectOption(people[0].id)
  await page.locator('.editor').getByLabel(/^Dozvola/).selectOption({ label: 'Dnevna dozvola' })
  assert.equal(await page.getByLabel('Dan ribolova').inputValue(), businessToday, 'A day permit is offered for today')
  assert.equal(await page.locator('.editor option', { hasText: 'Sedmodnevna dozvola' }).count(), 0, 'A retired product is not sold')
  await page.getByRole('button', { name: 'Izračunaj i provjeri', exact: true }).click()
  await checkText(page, 'Cijena: 15,00 KM')
  await checkText(page, dayLabel(businessToday) + ', od izdavanja')
  assert.equal(permitRequests.length, 0, 'The check enters nothing')
  await page.screenshot({ path: '../.cache/permit-request-form.png', fullPage: true })
  await page.getByRole('button', { name: 'Unesi zahtjev', exact: true }).click()
  await checkText(page, 'Zahtjev je unesen.')
  assert.deepEqual(calls.at(-1).body, { personId: people[0].id, productId: uuid(270), firstDay: businessToday, lastDay: null })
  // A second request for the same permit and day is refused before it is entered.
  await page.getByRole('button', { name: 'Novi zahtjev', exact: true }).click()
  await page.locator('.editor').getByLabel('Osoba').selectOption(people[0].id)
  await page.getByRole('button', { name: 'Izračunaj i provjeri', exact: true }).click()
  await checkText(page, 'Za osobu već postoji otvoren zahtjev za ovu dozvolu u tom periodu.')
  assert.equal(permitRequests.length, 1)
  await page.getByRole('button', { name: 'Odustani', exact: true }).click()
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByRole('button', { name: 'Odobri', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi odobravanje', exact: true }).click()
  await checkText(page, 'Zahtjev je odobren.')
  assert.deepEqual(calls.at(-1).body, { version: 0 })
  await checkText(page, 'Plaćanje: Čeka uplatu')
  assert.equal(await page.getByRole('button', { name: 'Izdaj dozvolu', exact: true }).count(), 0, 'An unpaid permit is not issued')
  // A payment whose response is lost is sent again with the same operation key and recorded once.
  await page.getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  assert.equal(await page.getByLabel('Iznos (KM)').inputValue(), '15,00', 'The form offers the price of the permit')
  await page.getByLabel('Broj blagajničke potvrde').fill('B-31/2026')
  dropPaymentResponse = true
  await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await checkText(page, 'Veza sa serverom nije uspjela. Provjerite mrežu i pokušajte ponovo.')
  await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await checkText(page, 'Uplata je evidentirana. Dozvola se sada može izdati.')
  const permitPayments = calls.filter(call => call.resource.startsWith('permit-requests/') && call.resource.endsWith('/payments'))
  assert.equal(permitPayments.length, 2)
  assert.equal(permitPayments[0].key, permitPayments[1].key, 'A repeated submission carries the same operation key')
  assert.equal(permitRequests[0].payments.length, 1, 'A repeated submission is recorded once')
  assert.deepEqual(permitPayments[1].body, { method: 'CASH', amount: '15.00', collectedOn: businessToday, reference: 'B-31/2026', note: null })
  await checkText(page, '15,00 KM · Gotovina · naplaćeno ' + dayLabel(businessToday) + ' · potvrda B-31/2026')
  assert.equal(await page.getByRole('button', { name: 'Otkaži', exact: true }).count(), 0, 'A paid request is not cancelled')
  await page.getByRole('button', { name: 'Izdaj dozvolu', exact: true }).click()
  await checkText(page, 'Dozvola ' + permitYear + '-000001 je izdata.')
  await checkText(page, 'Dozvola broj ' + permitYear + '-000001')
  await checkText(page, 'Nosilac Marko Šarić-Ilić')
  await page.locator('td', { hasText: 'Broj ' + permitYear + '-000001' }).waitFor()
  await page.screenshot({ path: '../.cache/permit-requests-admin.png', fullPage: true })
  // A request for a person whose identity has not been checked is entered, but approved only after the check.
  await page.getByRole('button', { name: 'Novi zahtjev', exact: true }).click()
  await page.locator('.editor').getByLabel('Osoba').selectOption(uuid(59))
  await page.locator('.editor').getByLabel(/^Dozvola/).selectOption({ label: 'Godišnja dozvola za djecu' })
  await page.getByLabel('Sljedeća godina, od 01.01.' + nextYear + '.').check()
  await page.getByRole('button', { name: 'Izračunaj i provjeri', exact: true }).click()
  await checkText(page, 'Besplatna dozvola: Djeca do 14 godina. Izdaje se odmah po odobravanju.')
  await checkText(page, '01.01.' + nextYear + '. – 31.12.' + nextYear + '.')
  await page.getByRole('button', { name: 'Unesi zahtjev', exact: true }).click()
  await checkText(page, 'Zahtjev je unesen.')
  assert.deepEqual(calls.at(-1).body, { personId: uuid(59), productId: uuid(272), firstDay: nextYear + '-01-01', lastDay: null })
  await checkText(page, 'Identitet osobe nije provjeren. Provjerite ga u podacima o osobi.')
  assert.ok(await page.getByRole('button', { name: 'Odobri', exact: true }).isDisabled(), 'A request is approved only after the identity check')
  // People have no tab of their own; the identity is checked from the request and the request opens again.
  await page.getByRole('button', { name: 'Podaci o osobi', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await page.getByLabel('Način provjere').selectOption('ID_CARD')
  await page.locator('.editor form').getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await checkText(page, 'Identitet: Potvrđen')
  await page.getByRole('button', { name: 'Nazad na zahtjev', exact: true }).click()
  await page.getByRole('button', { name: 'Odobri', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi odobravanje', exact: true }).click()
  await checkText(page, 'Zahtjev je odobren i besplatna dozvola ' + permitYear + '-000002 je izdata.')
  assert.equal(calls.filter(call => call.resource.endsWith('/payments') && call.resource.startsWith('permit-requests/' + uuid(281))).length, 0, 'A free permit takes no payment')
  // The administrator cancels an approved request that was not paid and rejects a submitted one; both keep their reason.
  await chooseIdentity(page, association)
  await page.getByRole('button', { name: 'Zahtjevi za dozvole', exact: true }).click()
  for (const decision of ['cancel', 'reject']) {
    await page.getByRole('button', { name: 'Novi zahtjev', exact: true }).click()
    await page.locator('.editor').getByLabel('Osoba').selectOption(people[0].id)
    await page.locator('.editor').getByLabel(/^Dozvola/).selectOption({ label: 'Dnevna dozvola' })
    await page.getByLabel('Dan ribolova').fill(shiftDay(businessToday, 3))
    await page.getByRole('button', { name: 'Izračunaj i provjeri', exact: true }).click()
    await page.getByRole('button', { name: 'Unesi zahtjev', exact: true }).click()
    await checkText(page, 'Zahtjev je unesen.')
    assert.equal(calls.at(-1).body.firstDay, shiftDay(businessToday, 3))
    if (decision === 'cancel') {
      await page.getByRole('button', { name: 'Odobri', exact: true }).click()
      await page.getByRole('button', { name: 'Potvrdi odobravanje', exact: true }).click()
      await checkText(page, 'Zahtjev je odobren.')
      await page.getByRole('button', { name: 'Otkaži', exact: true }).click()
    } else await page.getByRole('button', { name: 'Odbij', exact: true }).click()
    await page.getByLabel('Razlog', { exact: true }).fill(decision === 'cancel' ? 'Ribolovac je odustao' : 'Pogrešan dan')
    await page.getByRole('button', { name: decision === 'cancel' ? 'Potvrdi otkazivanje' : 'Potvrdi odbijanje', exact: true }).click()
    await checkText(page, decision === 'cancel' ? 'Zahtjev je otkazan.' : 'Zahtjev je odbijen.')
    assert.deepEqual(calls.at(-1).body, decision === 'cancel' ? { version: 1, reason: 'Ribolovac je odustao' } : { version: 0, reason: 'Pogrešan dan' })
  }
  await checkText(page, 'Stanje: Odbijen')
  assert.deepEqual(permitRequests.map(item => item.status), ['ISSUED', 'ISSUED', 'CANCELLED', 'REJECTED'])
  assert.equal(permitRequests[2].payment, 'CLOSED', 'Cancelling an approved request closes its obligation')
  await page.getByLabel('Stanje zahtjeva').selectOption('ISSUED')
  await page.waitForFunction(() => document.querySelectorAll('.table-scroll tbody tr').length === 2)
  assert.deepEqual(await page.locator('.table-scroll tbody tr td:nth-child(4)').allInnerTexts(),
    ['Dozvola izdata\nBroj ' + permitYear + '-000002', 'Dozvola izdata\nBroj ' + permitYear + '-000001'])
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: '../.cache/permit-requests-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Permit requests fit a mobile viewport')
  await page.setViewportSize({ width: 1440, height: 1100 })

  // The administrator checks Marko's day permit by its number: in its area, outside it, without an area and on a later day.
  const markoPermit = permitYear + '-000001'
  await page.getByRole('button', { name: 'Izdate dozvole', exact: true }).click()
  await page.locator('td', { hasText: markoPermit }).waitFor()
  assert.deepEqual(await page.locator('.table-scroll tbody tr td:nth-child(4)').allInnerTexts(), ['Buduća', 'Važeća'], 'Ana\'s permit starts next year')
  await page.getByRole('button', { name: 'Provjeri dozvolu', exact: true }).click()
  await page.getByLabel('Broj dozvole').fill(markoPermit)
  await page.locator('.editor').getByLabel(/^Područje/).selectOption({ label: 'Vrbas – donji tok' })
  const runCheck = async message => { await page.getByRole('button', { name: 'Provjeri', exact: true }).click(); await checkText(page, message) }
  await runCheck('Dozvola važi za izabrano područje i vrijeme.')
  assert.deepEqual(calls.at(-1).body, { number: markoPermit, areaId: uuid(31) })
  await checkText(page, 'Područje je obuhvaćeno dozvolom')
  await checkText(page, 'Nosilac Marko Šarić-Ilić')
  await checkText(page, 'Nema zabrane na izabranom području u to vrijeme.')
  await page.locator('.editor').getByLabel(/^Područje/).selectOption({ label: 'Pliva' })
  await runCheck('Dozvola ne pokriva izabrano područje „Pliva”.')
  await page.locator('.editor').getByLabel(/^Područje/).selectOption('')
  await runCheck('Dozvola je aktivna; važenje na lokaciji nije potvrđeno.')
  assert.deepEqual(calls.at(-1).body, { number: markoPermit })
  const tomorrow = shiftDay(businessToday, 1)
  await page.getByLabel('Vrijeme ribolova').fill(tomorrow + 'T10:00')
  await runCheck('Dozvola je istekla.')
  assert.equal(calls.at(-1).body.at, new Date(Date.parse(sarajevoMidnight(tomorrow)) + 10 * 3600000).toISOString(), 'The moment is sent as an instant')
  // A ban in effect in the chosen area makes fishing there forbidden, even with a valid permit.
  fishingBans.push({ id: uuid(259), version: 0, area: { id: uuid(31), name: 'Vrbas – donji tok' }, startsAt: new Date(Date.now() - 3600000).toISOString(), endsAt: null,
    reason: 'Mrijest', createdBy: 'Test administrator', createdAt: date, liftedAt: null, liftedBy: null, liftReason: null })
  await page.getByLabel('Vrijeme ribolova').fill('')
  await page.locator('.editor').getByLabel(/^Područje/).selectOption({ label: 'Vrbas – donji tok' })
  await runCheck('Ribolov je zabranjen na ovoj lokaciji. Razlog: Mrijest')
  await page.locator('.check-result span', { hasText: 'do daljnjeg · Mrijest' }).waitFor()
  await page.screenshot({ path: '../.cache/issued-permit-check.png', fullPage: true })
  // The administrator revokes the permit with a reason, after a confirmation that names it and its consequence.
  await page.getByRole('button', { name: 'Otvori dozvolu', exact: true }).click()
  await checkText(page, 'Dozvola broj ' + markoPermit + ' · Važeća')
  // DOZ-13: the document for printing carries the number and a QR of that number alone, without the date of birth;
  // printing shows the document only.
  await page.getByRole('button', { name: 'Dokument za štampu', exact: true }).click()
  await checkText(page, 'Dokument dozvole broj ' + markoPermit)
  const sheet = page.locator('#app .permit-document')
  assert.match(await sheet.innerText(), new RegExp(markoPermit + '[\\s\\S]*Marko Šarić-Ilić[\\s\\S]*Vrbas – donji tok'))
  assert.ok(!/Rođen|1990/.test(await sheet.innerText()), 'The document shows no date of birth')
  assert.equal(await readQr(page, '#app .permit-qr svg'), 'RIBOLOV:DOZ:1:' + markoPermit, 'The QR holds the kind of document and the number only')
  await page.emulateMedia({ media: 'print' })
  assert.equal(await page.locator('#app').isVisible(), false, 'Printing shows the document alone')
  assert.ok(await page.locator('.print-sheet .permit-document').isVisible())
  await page.screenshot({ path: '../.cache/permit-document-print.png', fullPage: true })
  await page.emulateMedia({ media: 'screen' })
  assert.equal(await page.locator('.print-sheet').isVisible(), false)
  await page.locator('.editor').getByRole('button', { name: 'Nazad', exact: true }).click()
  await checkText(page, 'Dozvola broj ' + markoPermit + ' · Važeća')
  await page.getByRole('button', { name: 'Opozovi dozvolu', exact: true }).click()
  await checkText(page, 'Opoziv dozvole broj ' + markoPermit + ' · Marko Šarić-Ilić')
  await page.getByText('Opoziv se ne može poništiti.', { exact: false }).waitFor()
  await page.getByLabel('Razlog opoziva').fill('Pogrešno ime na dozvoli')
  await page.getByRole('button', { name: 'Potvrdi opoziv', exact: true }).click()
  await checkText(page, 'Dozvola ' + markoPermit + ' je opozvana i više ne važi.')
  assert.deepEqual(calls.at(-1), { method: 'POST', resource: 'permits/' + uuid(300) + '/revocation', context: association, body: { reason: 'Pogrešno ime na dozvoli' } })
  await checkText(page, 'Dozvola broj ' + markoPermit + ' · Opozvana')
  await checkText(page, 'Razlog: Pogrešno ime na dozvoli')
  assert.equal(await page.getByRole('button', { name: 'Opozovi dozvolu', exact: true }).count(), 0, 'A revocation is never repeated or undone')
  await page.getByRole('button', { name: 'Provjeri', exact: true }).click()
  assert.equal(await page.getByLabel('Broj dozvole').inputValue(), markoPermit, 'The check starts from the open permit')
  await runCheck('Dozvola je opozvana. Razlog: Pogrešno ime na dozvoli')
  await page.locator('.check-verdict strong', { hasText: 'Opozvana' }).waitFor()
  await page.getByLabel('Stanje dozvole').selectOption('REVOKED')
  await page.waitForFunction(() => document.querySelectorAll('.table-scroll tbody tr').length === 1)
  assert.match(await page.locator('.table-scroll tbody tr').innerText(), new RegExp(markoPermit + '[\\s\\S]*Opozvana'))
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: '../.cache/issued-permits-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Issued permits fit a mobile viewport')
  await page.setViewportSize({ width: 1440, height: 1100 })
  // An operator checks permits but does not revoke them; the request shows that its permit was revoked.
  await chooseIdentity(page, operator)
  await page.getByRole('button', { name: 'Izdate dozvole', exact: true }).click()
  await page.getByRole('row', { name: /Ana Kovač/ }).getByRole('button', { name: 'Otvori', exact: true }).click()
  await checkText(page, 'Dozvola broj ' + permitYear + '-000002 · Buduća')
  await checkText(page, 'Dozvolu opoziva i zamjenjuje administrator udruženja.')
  assert.equal(await page.getByRole('button', { name: 'Opozovi dozvolu', exact: true }).count(), 0, 'An operator does not revoke permits')
  await page.getByRole('button', { name: 'Zahtjevi za dozvole', exact: true }).click()
  await page.locator('td', { hasText: 'Broj ' + markoPermit + ' · opozvana' }).waitFor()
  await page.getByRole('row').filter({ hasText: '· opozvana' }).getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByText('Razlog: Pogrešno ime na dozvoli', { exact: false }).waitFor()
  assert.equal(calls.filter(call => call.resource.startsWith('permits/') && call.method === 'POST' && call.context !== association).length, 0)
  await chooseIdentity(page, association)

  // DOZ-12: Ana's surname was corrected in the register. Her permit is replaced once her identity is checked again: the old
  // one is revoked and a new one, with a new number, carries the corrected name on the same request and payment.
  const anaPermit = permitYear + '-000002', anaReplacement = permitYear + '-000003'
  Object.assign(people.find(person => person.id === uuid(59)), { lastName: 'Kovačević', identityStatus: 'UNVERIFIED' })
  await page.getByRole('button', { name: 'Izdate dozvole', exact: true }).click()
  await page.getByRole('row', { name: /Ana Kovač/ }).getByRole('button', { name: 'Otvori', exact: true }).click()
  await checkText(page, 'U evidenciji sada: Ana Kovačević')
  assert.ok(await page.getByRole('button', { name: 'Zamijeni dozvolu', exact: true }).isDisabled(), 'A corrected name goes onto a permit after the identity check')
  await checkText(page, 'Ime je ispravljeno u evidenciji. Prije zamjene dozvole identitet osobe se ponovo provjerava u podacima o osobi.')
  people.find(person => person.id === uuid(59)).identityStatus = 'VERIFIED'
  await page.getByRole('button', { name: 'Zatvori', exact: true }).click()
  await page.getByRole('row', { name: /Ana Kovač/ }).getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByRole('button', { name: 'Zamijeni dozvolu', exact: true }).click()
  await checkText(page, 'Zamjena dozvole broj ' + anaPermit)
  await checkText(page, 'Ana Kovačević · identitet: potvrđen')
  await page.getByText('Zamjena se ne može poništiti.', { exact: false }).waitFor()
  await page.getByLabel('Razlog zamjene').fill('Ispravka prezimena')
  await page.getByRole('button', { name: 'Potvrdi zamjenu', exact: true }).click()
  await checkText(page, 'Dozvola ' + anaPermit + ' je opozvana i zamijenjena dozvolom ' + anaReplacement + ' na ime Ana Kovačević.')
  assert.deepEqual(calls.at(-1), { method: 'POST', resource: 'permits/' + uuid(301) + '/replacement', context: association, body: { reason: 'Ispravka prezimena' } })
  await checkText(page, 'Dozvola broj ' + anaReplacement + ' · Buduća')
  await checkText(page, 'Nosilac Ana Kovačević')
  await page.getByRole('button', { name: anaPermit, exact: true }).click()
  await checkText(page, 'Dozvola broj ' + anaPermit + ' · Opozvana')
  await checkText(page, 'Razlog: Ispravka prezimena')
  await page.getByRole('button', { name: anaReplacement, exact: true }).waitFor()
  assert.equal(await page.getByRole('button', { name: 'Zamijeni dozvolu', exact: true }).count(), 0, 'A revoked permit is not replaced')
  // The check of the old number names the new one.
  await page.getByRole('button', { name: 'Provjeri', exact: true }).click()
  await runCheck('Dozvola je opozvana. Razlog: Ispravka prezimena. Zamijenjena je dozvolom ' + anaReplacement + '.')
  await page.getByRole('button', { name: 'Zahtjevi za dozvole', exact: true }).click()
  await page.getByRole('row', { name: /Kovač Ana/ }).getByRole('button', { name: 'Otvori', exact: true }).click()
  await checkText(page, 'Dozvola broj ' + anaReplacement)
  await checkText(page, 'Broj ' + anaPermit + ' · nosilac Ana Kovač')
  assert.equal(permitRequests[1].payments.length, 0, 'A replacement takes no payment')

  // UPL-07 and ODL-14: the money for Marko's revoked day permit is returned. The administrator records the request, the
  // approval and the payout that was made; the obligation closes and the request stays issued.
  await page.getByRole('button', { name: 'Zatvori', exact: true }).click()
  await page.getByRole('row').filter({ hasText: 'Broj ' + markoPermit }).getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByRole('button', { name: 'Zatraži povrat', exact: true }).click()
  await page.getByText('Povrat se vodi za cijelu uplatu od 15,00 KM.', { exact: false }).waitFor()
  await page.getByLabel('Razlog povrata').fill('Ribolovac je odustao')
  await page.getByRole('button', { name: 'Zatraži povrat', exact: true }).click()
  await checkText(page, 'Povrat je zatražen.')
  assert.deepEqual(calls.at(-1), { method: 'POST', resource: 'permit-requests/' + permitRequests[0].id + '/refunds', context: association,
    body: { version: permitRequests[0].version, reason: 'Ribolovac je odustao' }, key: undefined })
  await checkText(page, 'Povrat zatražen · 15,00 KM · Razlog: Ribolovac je odustao')
  await page.getByRole('button', { name: 'Odobri povrat', exact: true }).click()
  await checkText(page, 'Zahtjev nema dozvolu koja važi, pa se odobravanjem ništa ne opoziva.')
  await page.getByRole('button', { name: 'Odobri povrat', exact: true }).click()
  await checkText(page, 'Povrat je odobren. Isplata se evidentira kada je novac vraćen.')
  const markoRefund = permitRequests[0].refunds[0]
  assert.deepEqual(calls.at(-1).resource, 'permit-requests/' + permitRequests[0].id + '/refunds/' + markoRefund.id + '/approval')
  assert.deepEqual(calls.at(-1).body, { version: 0 })
  await page.getByRole('button', { name: 'Evidentiraj isplatu', exact: true }).click()
  assert.equal(await page.getByLabel('Datum isplate').inputValue(), businessToday, 'The payout is offered for today')
  await page.getByLabel('Broj isplatnice').fill('I-7/2026')
  await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj isplatu', exact: true }).click()
  await checkText(page, 'Isplata je evidentirana i obaveza je zatvorena.')
  assert.deepEqual(calls.at(-1).body, { version: 1, method: 'CASH', paidOn: businessToday, reference: 'I-7/2026' })
  await checkText(page, 'Povrat izvršen · 15,00 KM · Razlog: Ribolovac je odustao')
  await page.getByText('Isplaćeno ' + dayLabel(businessToday) + ' · Gotovina · isplatnica I-7/2026', { exact: false }).waitFor()
  await checkText(page, 'Stanje: Dozvola izdata')
  await checkText(page, 'Plaćanje: Zatvoreno')
  assert.equal(await page.getByRole('button', { name: 'Zatraži povrat', exact: true }).count(), 0, 'A payment is refunded once')
  // A paid request without a permit: while its money is asked back the permit is not issued, a rejected refund frees the
  // payment again, and after the payout of a new refund the request is closed without issue.
  await page.getByRole('button', { name: 'Novi zahtjev', exact: true }).click()
  await page.locator('.editor').getByLabel('Osoba').selectOption(people[0].id)
  await page.locator('.editor').getByLabel(/^Dozvola/).selectOption({ label: 'Dnevna dozvola' })
  await page.getByLabel('Dan ribolova').fill(shiftDay(businessToday, 5))
  await page.getByRole('button', { name: 'Izračunaj i provjeri', exact: true }).click()
  await page.getByRole('button', { name: 'Unesi zahtjev', exact: true }).click()
  await checkText(page, 'Zahtjev je unesen.')
  await page.getByRole('button', { name: 'Odobri', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi odobravanje', exact: true }).click()
  await checkText(page, 'Zahtjev je odobren.')
  await page.getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await page.getByLabel('Broj blagajničke potvrde').fill('B-32/2026')
  await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
  await checkText(page, 'Uplata je evidentirana. Dozvola se sada može izdati.')
  await page.getByRole('button', { name: 'Zatraži povrat', exact: true }).click()
  await checkText(page, 'Dozvola nije izdata. Dok traje povrat, dozvola se ne izdaje; po isplati se zahtjev zatvara bez izdavanja.')
  await page.getByLabel('Razlog povrata').fill('Pogrešan dan')
  await page.getByRole('button', { name: 'Zatraži povrat', exact: true }).click()
  await checkText(page, 'Za uplatu je zatražen ili izvršen povrat, pa se dozvola ne izdaje.')
  assert.ok(await page.getByRole('button', { name: 'Izdaj dozvolu', exact: true }).isDisabled(), 'A permit is not issued while its money is asked back')
  await page.getByRole('button', { name: 'Odbij povrat', exact: true }).click()
  await page.getByLabel('Razlog odbijanja').fill('Dan je ispravan')
  await page.getByRole('button', { name: 'Odbij povrat', exact: true }).click()
  await checkText(page, 'Povrat je odbijen.')
  await checkText(page, 'Povrat odbijen · 15,00 KM · Razlog: Pogrešan dan')
  assert.ok(await page.getByRole('button', { name: 'Izdaj dozvolu', exact: true }).isEnabled(), 'A rejected refund no longer holds the payment')
  await page.getByRole('button', { name: 'Zatraži povrat', exact: true }).click()
  await page.getByLabel('Razlog povrata').fill('Ribolovac je odustao')
  await page.getByRole('button', { name: 'Zatraži povrat', exact: true }).click()
  await checkText(page, 'Povrat je zatražen.')
  await page.getByRole('button', { name: 'Odobri povrat', exact: true }).click()
  await page.getByRole('button', { name: 'Odobri povrat', exact: true }).click()
  await checkText(page, 'Povrat je odobren. Isplata se evidentira kada je novac vraćen.')
  await page.getByRole('button', { name: 'Evidentiraj isplatu', exact: true }).click()
  await page.getByLabel('Način isplate').selectOption('BANK_TRANSFER')
  await page.getByLabel('Referenca transakcije s izvoda').fill('TR-55')
  await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj isplatu', exact: true }).click()
  await checkText(page, 'Isplata je evidentirana i obaveza je zatvorena. Zahtjev je zatvoren bez izdavanja.')
  await checkText(page, 'Stanje: Zatvoren bez izdavanja')
  assert.deepEqual(permitRequests.at(-1).refunds.map(item => item.status), ['REJECTED', 'EXECUTED'])
  assert.equal(permitRequests.at(-1).permit, null, 'A request closed without issue has no permit')
  assert.equal(calls.filter(call => call.resource.includes('/refunds') && call.context !== association).length, 0)
  await page.screenshot({ path: '../.cache/permit-refund.png', fullPage: true })

  await page.getByRole('button', { name: 'Organizacije', exact: true }).click()
  await page.getByRole('button', { name: 'Uredi', exact: true }).click()
  await page.getByLabel('Razlog promjene').fill('Izmjena kontakta')
  responseMode = 'conflict'
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await checkText(page, 'Podaci su promijenjeni. Osvježite pregled.')
  await page.getByRole('button', { name: 'Osvježi pregled', exact: true }).click()
  assert.equal(await page.getByLabel('Razlog promjene').count(), 0)
  await page.getByRole('button', { name: 'Uredi', exact: true }).click()
  await page.getByLabel('Razlog promjene').fill('Izmjena kontakta')
  responseMode = 'stale-login'
  const before = calls.length
  await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  await page.getByRole('link', { name: 'Obnovi prijavu' }).waitFor()
  assert.equal(calls.length, before + 1, 'Failed writes are not automatically retried')
  assert.equal(await page.getByRole('link', { name: 'Obnovi prijavu' }).getAttribute('href'), '/oauth2/authorization/keycloak')
  assert.equal(calls.at(-1).body.type, undefined)
  await page.getByRole('button', { name: 'Odustani', exact: true }).click()
  responseMode = 'ok'
  await page.getByRole('button', { name: 'Organizacije', exact: true }).click()
  await checkText(page, org.name)
  await mkdir('../.cache', { recursive: true })
  await page.screenshot({ path: '../.cache/admin-desktop.png', fullPage: true })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.getByRole('button', { name: 'Uredi', exact: true }).click()
  await page.screenshot({ path: '../.cache/admin-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Mobile page fits viewport')
  await page.goto('http://127.0.0.1:4173/#invite='+uuid(20)+'.'+'A'.repeat(43))
  await page.getByRole('button',{name:'Prihvati poziv',exact:true}).waitFor()
  await page.screenshot({path:'../.cache/invitation-acceptance.png',fullPage:true})
  assert.equal(new URL(page.url()).hash,'','Invitation secret is removed from the address')
  assert.ok(await page.evaluate(()=>sessionStorage.getItem('ribolov.pending-invitation')),'Link survives an OIDC redirect')
  assert.equal(calls.filter(c=>c.resource==='/api/v1/invitations/accept').length,0,'Opening a link does not consume it')
  await page.reload()
  await page.getByRole('button',{name:'Prihvati poziv',exact:true}).click()
  await page.locator('.organization-identity').waitFor()
  assert.equal(calls.filter(c=>c.resource==='/api/v1/invitations/accept').length,1)
  assert.equal(await page.evaluate(()=>sessionStorage.getItem('ribolov.pending-invitation')),null)
  // The invited person opens the link, sees whose records it connects and confirms with a code sent by e-mail.
  await page.goto('http://127.0.0.1:4173/#account=' + accountLink)
  await page.getByRole('button', { name: 'Pošalji kod na e-mail', exact: true }).waitFor()
  await checkText(page, 'Marko Šarić-Ilić')
  assert.equal(new URL(page.url()).hash, '', 'The account link is removed from the address')
  assert.equal(calls.filter(c => c.resource === '/api/v1/account-invitations/accept').length, 0, 'Opening a link does not connect the account')
  await page.getByRole('button', { name: 'Pošalji kod na e-mail', exact: true }).click()
  await page.getByLabel('Kod iz e-poruke').fill('000000')
  await page.screenshot({ path: '../.cache/account-link.png', fullPage: true })
  await page.getByRole('button', { name: 'Poveži moj nalog', exact: true }).click()
  await checkText(page, 'Kod nije ispravan. Preostalo pokušaja: 4.')
  await page.getByLabel('Kod iz e-poruke').fill('482913')
  await page.getByRole('button', { name: 'Poveži moj nalog', exact: true }).click()
  await page.getByRole('button', { name: 'Nastavi', exact: true }).click()
  await page.locator('.organization-identity').waitFor()
  assert.equal(calls.filter(c => c.resource === '/api/v1/account-invitations/code').length, 1)
  assert.deepEqual(calls.filter(c => c.resource === '/api/v1/account-invitations/accept').map(c => c.body.code), ['000000', '482913'])
  assert.equal(await page.evaluate(() => sessionStorage.getItem('ribolov.pending-account-link')), null)
  await chooseIdentity(page, association)
  await toWork(page)
  await page.getByRole('button', { name: 'Članstvo', exact: true }).click()
  await page.getByLabel('Godina članstva').selectOption('2026')
  await page.getByRole('row', { name: /Šarić Marko/ }).getByRole('button', { name: 'Otvori', exact: true }).click()
  await page.getByRole('button', { name: 'Podaci o osobi', exact: true }).click()
  await checkText(page, 'Korisnički nalog: povezan')
  await page.locator('.editor').getByRole('button', { name: 'Historija promjena', exact: true }).click()
  await checkText(page, 'Nalog povezan')
  await page.locator('.editor').getByRole('button', { name: 'Nazad na osobu', exact: true }).click()
  await page.getByRole('button', { name: 'Prekini vezu s nalogom', exact: true }).click()
  await page.getByLabel('Razlog prekida').fill('Pogrešan nalog')
  await page.getByRole('button', { name: 'Potvrdi prekid', exact: true }).click()
  await checkText(page, 'Korisnički nalog: nije povezan')
  // PRO-01 and PRO-02 on a phone: the warden checks in its own area, by a typed number and by the permit's QR on the camera.
  contextMode = 'warden'
  await page.setViewportSize({ width: 390, height: 844 })
  await page.reload()
  await toWork(page)
  await page.locator('.organization-identity .role-name', { hasText: 'Ribočuvar' }).waitFor()
  assert.equal((await identityChoices(page)).length, 2, 'A single role besides acting privately')
  assert.equal(await page.getByRole('button', { name: 'Izdate dozvole', exact: true }).count(), 0, 'A warden has no records of the association')
  assert.equal(await page.getByLabel('Područje kontrole').inputValue(), areaId, 'The only area is chosen at once')
  await page.getByLabel('Broj dozvole').fill(wardenPermit.number.replace('-', ''))
  await page.getByRole('button', { name: 'Provjeri broj', exact: true }).click()
  await page.locator('.warden-result.positive .check-verdict strong', { hasText: 'Važi' }).waitFor()
  assert.deepEqual(calls.at(-1), { method: 'GET', resource: 'permits/check', context: wardenRole, body: { number: wardenPermit.number, areaId } })
  await checkText(page, 'Rođen/a 27.01.1992. · identitet: potvrđen')
  await checkText(page, 'Uporedite ime i datum rođenja s ličnim dokumentom ribolovca.')
  // A number of no permit of the association is a finding; a text that is no number is not sent.
  await page.getByLabel('Broj dozvole').fill('2026-000999')
  await page.getByRole('button', { name: 'Provjeri broj', exact: true }).click()
  await page.locator('.warden-result.negative .check-verdict strong', { hasText: 'Nije pronađena' }).waitFor()
  const sent = calls.length
  await page.getByLabel('Broj dozvole').fill('Vrbas')
  await page.getByRole('button', { name: 'Provjeri broj', exact: true }).click()
  await checkText(page, 'Unesite broj dozvole u obliku GGGG-NNNNNN, na primjer 2026-000123.')
  assert.equal(calls.length, sent, 'A text that is no permit number is not sent')
  // The fake camera shows the permit's QR: the scan reads it, releases the camera and checks at once.
  await page.getByRole('button', { name: 'Skeniraj QR dozvole', exact: true }).click()
  await page.locator('.warden-result.positive .check-verdict strong', { hasText: 'Važi' }).waitFor({ timeout: 20000 })
  assert.equal(calls.length, sent + 1)
  assert.deepEqual(calls.at(-1).body, { number: wardenPermit.number, areaId })
  assert.equal(await page.getByLabel('Broj dozvole').inputValue(), wardenPermit.number)
  assert.equal(await page.locator('video').count(), 0, 'The camera is released after the scan')
  await page.screenshot({ path: '../.cache/warden-check-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'The warden check fits a phone')
  // UI-03 and SIN-02: a valid permit without an irregularity is saved with one click, and a lost answer makes no second one.
  const shownCheck = calls.length
  loseAnswer = true
  await page.getByRole('button', { name: 'Sačuvaj kontrolu', exact: true }).click()
  await checkText(page, 'Veza sa serverom nije uspjela. Provjerite mrežu i pokušajte ponovo.')
  await page.getByRole('button', { name: 'Sačuvaj kontrolu', exact: true }).click()
  await page.getByText('Pronaći ćete je među svojim kontrolama.', { exact: false }).waitFor()
  assert.equal(calls.length, shownCheck + 2)
  assert.deepEqual(calls.at(-1), calls.at(-2), 'The second attempt repeats the same inspection')
  assert.equal(inspections.length, 1)
  const { id: _id, checkedAt: checkedMoment, ...savedCheck } = calls.at(-1).body
  assert.deepEqual(savedCheck, { areaId, document: 'PERMIT', number: wardenPermit.number, numberSource: 'QR', verdict: 'VALID', finding: 'NO_IRREGULARITY',
    irregularity: null, note: null })
  assert.ok(Date.parse(checkedMoment), 'The inspection names the time of the check')
  assert.equal(await page.getByRole('button', { name: 'Sačuvaj kontrolu', exact: true }).count(), 0, 'A saved inspection is not saved again')
  // A number that was not found keeps its own record, whatever is typed afterwards.
  await page.getByLabel('Broj dozvole').fill('2026-000999')
  await page.getByRole('button', { name: 'Provjeri broj', exact: true }).click()
  await page.locator('.warden-result.negative').waitFor()
  assert.ok(await page.getByRole('button', { name: 'Sačuvaj kontrolu', exact: true }).isDisabled(), 'The warden chooses the finding')
  await page.getByLabel('Nije moguće potvrditi').check()
  await page.getByLabel('Zašto nalaz nije moguće potvrditi').fill('Broj je nečitak')
  await page.getByLabel('Broj dozvole').fill('2026-0009')
  await page.getByRole('button', { name: 'Sačuvaj kontrolu', exact: true }).click()
  await page.getByText('Pronaći ćete je među svojim kontrolama.', { exact: false }).waitFor()
  assert.equal(inspections[0].number, '2026-000999')
  assert.equal(inspections[0].numberSource, 'TYPED')
  // KON-03: without a permit the finding is recorded and no person is named.
  await page.reload()
  await toWork(page)
  await page.getByRole('button', { name: 'Kontrola bez dozvole ili sa starim dokumentom', exact: true }).click()
  await page.getByLabel('Uočena nepravilnost').check()
  await page.getByLabel('Vrsta nepravilnosti').selectOption('NO_VALID_PERMIT')
  await page.getByLabel('Opis nepravilnosti').fill('Nije imao dozvolu kod sebe')
  await checkText(page, 'Ne upisujte ime, broj ličnog dokumenta ni druge lične podatke osobe.')
  await page.screenshot({ path: '../.cache/warden-inspection-mobile.png', fullPage: true })
  await page.getByRole('button', { name: 'Sačuvaj kontrolu', exact: true }).click()
  await page.getByText('Pronaći ćete je među svojim kontrolama.', { exact: false }).waitFor()
  assert.deepEqual({ ...calls.at(-1).body, id: null }, { id: null, areaId, document: 'NOT_PRESENTED', number: null, numberSource: null, checkedAt: null,
    verdict: null, finding: 'IRREGULARITY', irregularity: 'NO_VALID_PERMIT', note: 'Nije imao dozvolu kod sebe' })
  // KON-04: the warden reads its inspections and adds to one; the finding stays.
  await page.getByRole('button', { name: 'Moje kontrole', exact: true }).click()
  await checkText(page, 'Ribolov bez važeće dozvole')
  assert.equal(await page.locator('.inspection').count(), 3)
  await page.locator('.inspection').first().getByRole('button', { name: 'Dodaj dopunu', exact: true }).click()
  await page.getByLabel('Šta ispravljate ili dopunjavate i zašto').fill('Dozvolu je naknadno pokazao')
  await page.getByRole('button', { name: 'Sačuvaj dopunu', exact: true }).click()
  await checkText(page, 'Dopuna je sačuvana uz kontrolu.')
  await checkText(page, 'Dozvolu je naknadno pokazao')
  await page.screenshot({ path: '../.cache/warden-inspections-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Inspections fit a phone')

  // The administrator of the association reads them all and adds a note; the other roles have no such record.
  contextMode = 'admin'
  await page.setViewportSize({ width: 1440, height: 1100 })
  await page.reload()
  await toWork(page)
  for (const other of [sys, operator]) {
    await chooseIdentity(page, other)
    await page.locator('.admin-tabs button').first().waitFor()
    assert.equal(await page.getByRole('button', { name: 'Kontrole', exact: true }).count(), 0, 'Only the administrator of the association reads inspections')
  }
  await chooseIdentity(page, association)
  await page.getByRole('button', { name: 'Kontrole', exact: true }).click()
  await page.locator('.inspection').nth(2).waitFor()
  await page.locator('.inspections .admin-toolbar select').selectOption('IRREGULARITY')
  await page.waitForFunction(() => document.querySelectorAll('.inspection').length === 1)
  assert.deepEqual(calls.at(-1).body, { page: '0', finding: 'IRREGULARITY' })
  await page.getByRole('button', { name: 'Dodaj napomenu', exact: true }).click()
  await page.getByLabel('Napomena administratora').fill('Upozoren pismeno')
  await page.getByRole('button', { name: 'Sačuvaj napomenu', exact: true }).click()
  await checkText(page, 'Napomena je sačuvana uz kontrolu.')
  assert.equal(calls.at(-1).resource, 'inspections/' + inspections[0].id + '/supplements')
  for (const text of ['Dopuna ribočuvara', 'Napomena administratora', 'Upozoren pismeno']) await checkText(page, text)
  await page.screenshot({ path: '../.cache/admin-inspections.png', fullPage: true })
  await page.setViewportSize({ width: 390, height: 844 })

  // DOZ-13 in the portal, on a phone: an angler whose account represents no person is told how it gets linked.
  assert.equal(await page.locator('.notification-bell').count(), 0, 'No angler inbox in the warden role')
  contextMode = 'angler'
  await page.reload()
  await toWork(page)
  await checkText(page, 'Moje dozvole')
  await page.getByText('Vaš nalog još nije povezan s evidencijom ribolovca.', { exact: false }).waitFor()
  await page.getByRole('form', { name: 'Profil ribolovca' }).waitFor()
  const bell = page.getByRole('button', { name: /^Obavještenja/ })
  const inbox = page.locator('#inbox')
  await bell.click()
  await checkText(inbox, 'Još nemate obavještenja.')
  await page.keyboard.press('Escape')
  await inbox.waitFor({ state: 'hidden' })
  assert.ok(await bell.evaluate(button => button === document.activeElement))
  assert.deepEqual(await identityChoices(page), [], 'An angler has no role of an association to choose')
  assert.equal(await page.getByRole('button', { name: 'Administracija', exact: true }).count(), 0, 'An angler has no administration')
  assert.deepEqual(await page.locator('.workspace-tabs button').allTextContents(), ['Početna', 'Moje dozvole', 'Moji zahtjevi', 'Moja članstva', 'Dnevnik ulova'])
  assert.ok(await page.locator('.workspace-tabs').evaluate(nav => nav.scrollWidth <= nav.clientWidth), 'All five tabs fit on a phone')
  await page.locator('.workspace-tabs button').first().click()
  await page.locator('.posts.home .post').first().waitFor()
  assert.ok(await page.locator('.posts.home .post-association button').count() > 0, 'An angler opens an association to ask it for a permit')
  await page.locator('.workspace-tabs button').nth(1).click()
  // Once linked, a current permit shows its QR for the warden, the bans in its coverage and the earlier permits apart.
  anglerLinked = true
  inboxFailure = true
  await page.locator('.workspace-tabs').getByText('Moji zahtjevi', { exact: true }).click()
  await page.locator('.own-requests [role="alert"]').waitFor()
  await page.locator('.own-requests').getByRole('button', { name: 'Prikaži dozvole' }).click()
  const own = page.getByRole('article', { name: 'Dozvola broj ' + wardenPermit.number })
  await own.waitFor()
  assert.equal(await readQr(page, '.angler-qr svg'), 'RIBOLOV:DOZ:1:' + wardenPermit.number, 'The QR on the phone is the one a warden scans')
  const card = await own.textContent()
  for (const text of ['Važeća', 'Godišnja dozvola', org.name, wardenPermit.number, 'Jelena Kovačević', 'Vrbas – gornji tok', 'Zabrana ribolova', 'Mrijest mladice'])
    assert.ok(card.includes(text), 'The permit card shows ' + text)
  await checkText(page, 'Jelena Kovačević · rođen/a 27.01.1992.')
  assert.equal(await page.getByText('Zamijenjena dozvolom ' + wardenPermit.number).isVisible(), false, 'Earlier permits stay folded')
  await page.getByText('Ranije dozvole (1)', { exact: true }).click()
  await checkText(page, 'Zamijenjena dozvolom ' + wardenPermit.number)
  await page.getByText('Razlog: Ispravka prezimena', { exact: false }).waitFor()
  assert.equal(await page.locator('.angler-qr').count(), 1, 'An earlier permit has no QR to show')
  await bell.click()
  await inbox.getByRole('alert').waitFor()
  assert.ok(await own.isVisible(), 'An inbox error does not take the permit away')
  inboxFailure = false
  addNotice(1900, 'PERMIT_REVOKED', uuid(711), 'Godišnja dozvola · 2026-000700')
  addNotice(1901, 'PERMIT_ISSUED', wardenPermit.id, 'Godišnja dozvola · ' + wardenPermit.number)
  await inbox.getByRole('button', { name: 'Osvježi' }).click()
  await checkText(inbox, 'Nepročitanih 2')
  assert.equal(await page.locator('.bell-count').innerText(), '2')
  await page.setViewportSize({ width: 320, height: 640 })
  assert.ok(await inbox.evaluate(el => el.getBoundingClientRect().left >= 0 && el.getBoundingClientRect().right <= innerWidth))
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.setViewportSize({ width: 390, height: 844 })
  await page.screenshot({ path: '../.cache/notifications-phone.png' })
  await inbox.getByText('Dozvola je opozvana').click()
  await page.locator('.angler-past[open] .revocation:focus').waitFor()
  assert.equal(await page.locator('.bell-count').innerText(), '1')
  await bell.click()
  await inbox.getByText('Dozvola je izdata').click()
  await page.locator('.angler-permit:focus').waitFor()
  assert.equal(await page.locator('.bell-count').count(), 0)
  notices.length = 0
  // On the home page the valid permit and the ban in its waters come before the posts, and the QR opens for the warden.
  await page.locator('.workspace-tabs button').first().click()
  await page.locator('.home-ban').getByText('Mrijest mladice').waitFor()
  assert.equal(await page.locator('.home-permit').count(), 1, 'Only the valid permit is shown')
  await page.screenshot({ path: '../.cache/home-angler-mobile.png' })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'The home page of an angler fits a phone')
  await page.getByRole('button', { name: 'Prikaži QR', exact: true }).click()
  assert.equal(await readQr(page, '.home-qr-code svg'), 'RIBOLOV:DOZ:1:' + wardenPermit.number)
  await page.screenshot({ path: '../.cache/home-angler-qr.png' })
  await page.locator('.home-qr').getByRole('button', { name: 'Zatvori', exact: true }).click()
  assert.equal(await page.locator('.home-qr').count(), 0)
  await page.setViewportSize({ width: 1440, height: 1100 })
  await page.screenshot({ path: '../.cache/home-angler-desktop.png' })
  await page.setViewportSize({ width: 390, height: 844 })
  await page.locator('.workspace-tabs button').nth(1).click()
  await own.waitFor()
  // Printing shows the permit document alone.
  await page.evaluate(() => { window.print = () => {} })
  await own.getByRole('button', { name: 'Štampaj dokument', exact: true }).click()
  await page.emulateMedia({ media: 'print' })
  assert.equal(await page.locator('#app').isVisible(), false, 'Printing shows the document alone')
  assert.ok((await page.locator('.print-sheet .permit-document').innerText()).includes(wardenPermit.number))
  await page.emulateMedia({ media: 'screen' })
  assert.ok(calls.filter(call => call.resource === 'portal/permits').every(call => call.context === anglerRole))
  const readsBeforePermit = calls.filter(call => call.resource === 'portal/permits').length
  assert.equal(await page.getByRole('button', { name: 'Preuzmi PDF' }).count(), 1, 'No download for archived permits')
  await downloadPdf(own, 'dozvola-' + wardenPermit.number + '.pdf')
  assert.ok(calls.filter(call => call.resource === 'portal/permits').length > readsBeforePermit)
  await page.screenshot({ path: '../.cache/angler-permits-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'The angler portal fits a phone')
  revokedOnDownload = true
  await own.getByRole('button', { name: 'Preuzmi PDF' }).click()
  await checkText(page, 'Dozvola više nije dostupna za preuzimanje. Pregled je osvježen.')
  assert.equal(await page.getByRole('button', { name: 'Preuzmi PDF' }).count(), 0)
  assert.equal(downloads.length, 1, 'A revoked permit is not downloaded from the earlier preview')
  revokedOnDownload = false

  // DOZ-04 on a phone: a user without any role finds an association, opens the angler profile and asks for a permit.
  contextMode = 'newcomer'
  await page.reload()
  await page.locator('.posts.home .post').first().waitFor()
  assert.deepEqual(await page.locator('.workspace-tabs button').allInnerTexts(), ['Početna', 'Profil ribolovca'])
  const openAssociation = async () => {
    await page.getByRole('navigation', { name: 'Brza navigacija' }).getByRole('button', { name: 'Pretraga' }).click()
    await page.locator('.search-view').getByLabel('Pretraga').fill(org.name)
    await page.getByRole('region', { name: 'Udruženja' }).getByRole('button').filter({ hasText: org.name }).click()
  }
  const askDayPermit = page.getByRole('button', { name: 'Zatraži dozvolu: Dnevna dozvola', exact: true })
  await openAssociation()
  await page.getByText('Za zahtjev je potreban profil ribolovca; otvarate ga pri prvom zahtjevu.', { exact: true }).waitFor()
  await askDayPermit.click()
  const profileForm = page.getByRole('form', { name: 'Profil ribolovca' })
  await profileForm.getByLabel('Ime', { exact: true }).fill('Petra')
  await profileForm.getByLabel('Prezime').fill('Novak')
  await profileForm.getByLabel('Datum rođenja').fill('1990-05-17')
  await page.screenshot({ path: '../.cache/angler-profile-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'The profile form fits a phone')
  await profileForm.getByRole('button', { name: 'Otvori profil', exact: true }).click()
  // The new profile leads back to the association the user came from.
  await askDayPermit.waitFor()
  assert.deepEqual(calls.filter(call => call.resource === 'portal/profile').map(call => call.body),
    [{ firstName: 'Petra', lastName: 'Novak', birthDate: '1990-05-17', residenceCountry: 'BA', phone: null }])
  const requestForm = page.getByRole('region', { name: 'Zahtjev za dozvolu' }), requestsBefore = permitRequests.length
  await requestForm.waitFor()
  assert.ok(await requestForm.evaluate(form => document.activeElement === form), 'The selected offer resumes after registration')
  const askFor = async day => {
    await askDayPermit.click()
    await requestForm.getByLabel('Dan ribolova').fill(day)
    await requestForm.getByRole('button', { name: 'Prikaži cijenu i period', exact: true }).click()
    await requestForm.locator('.own-quote').waitFor()
  }
  const fishingDay = shiftDay(businessToday, 5), laterDay = shiftDay(businessToday, 6)
  await askFor(laterDay)
  await requestForm.getByText('Vaš identitet još nije potvrđen.', { exact: false }).waitFor()
  assert.ok((await requestForm.locator('.own-quote').innerText()).includes('15,00 KM'), 'The price is shown before the request is sent')
  // Another day makes the shown price stale; nothing is sent until it is shown again.
  await requestForm.getByLabel('Dan ribolova').fill(fishingDay)
  await requestForm.locator('.own-quote').waitFor({ state: 'detached' })
  await requestForm.getByRole('button', { name: 'Prikaži cijenu i period', exact: true }).click()
  await requestForm.locator('.own-quote').waitFor()
  assert.equal(permitRequests.length, requestsBefore, 'The preview enters nothing')
  await page.screenshot({ path: '../.cache/angler-request-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'The request form fits a phone')
  await requestForm.getByRole('button', { name: 'Pošalji zahtjev', exact: true }).click()
  await checkText(requestForm, 'Zahtjev je poslan')
  assert.deepEqual(calls.at(-1).body, { productId: uuid(270), firstDay: fishingDay, lastDay: null, productVersionId: permitRequests.at(-1).product.versionId })
  await requestForm.getByRole('button', { name: 'Prati zahtjev', exact: true }).click()
  // An undecided request is taken back after a confirmation, and another one is sent.
  const ownRequest = page.getByRole('article', { name: 'Zahtjev: Dnevna dozvola' })
  await checkText(ownRequest, 'Čeka odluku udruženja')
  await ownRequest.getByRole('button', { name: 'Povuci zahtjev', exact: true }).click()
  await ownRequest.getByRole('button', { name: 'Da, povuci', exact: true }).click()
  await page.getByText('Raniji zahtjevi (1)', { exact: true }).click()
  await page.getByText('Razlog: Zahtjev je povukao podnosilac.', { exact: false }).waitFor()
  assert.equal(await ownRequest.count(), 0)
  for (const day of [fishingDay, laterDay]) {
    await openAssociation()
    await askFor(day)
    await requestForm.getByRole('button', { name: 'Pošalji zahtjev', exact: true }).click()
    await checkText(requestForm, 'Zahtjev je poslan')
  }
  const [paidInTime, paidTooLate] = permitRequests.slice(-2)

  // The association sees where the request came from and a possible duplicate, and checks the identity before it approves.
  const asStaff = async () => {
    contextMode = 'admin'
    await page.setViewportSize({ width: 1440, height: 1100 })
    await page.reload()
    await toWork(page)
    await chooseIdentity(page, association)
    await page.getByRole('button', { name: 'Zahtjevi za dozvole', exact: true }).click()
    await page.locator('.table-scroll tbody tr').first().waitFor()
  }
  const asAngler = async () => {
    contextMode = 'newcomer'
    await page.setViewportSize({ width: 390, height: 844 })
    await page.reload()
    await page.locator('.posts.home .post').first().waitFor()
    await page.locator('.workspace-tabs').getByText('Moji zahtjevi', { exact: true }).click()
    await page.locator('.own-requests').waitFor()
  }
  const openRequest = async item => {
    await page.locator('.table-scroll tbody tr').nth(permitRequests.length - 1 - permitRequests.indexOf(item)).getByRole('button', { name: 'Otvori', exact: true }).click()
  }
  await asStaff()
  await openRequest(paidInTime)
  await page.getByText('Moguć dupli upis.', { exact: true }).waitFor()
  await page.getByText('· preko portala', { exact: false }).waitFor()
  assert.ok(await page.getByRole('button', { name: 'Odobri', exact: true }).isDisabled(), 'The identity is confirmed first')
  await page.screenshot({ path: '../.cache/portal-request-admin.png', fullPage: true })
  await page.getByRole('button', { name: 'Podaci o osobi', exact: true }).click()
  await page.getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await page.getByLabel('Način provjere').selectOption('ID_CARD')
  await page.locator('.editor form').getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await checkText(page, 'Identitet: Potvrđen')
  await page.getByRole('button', { name: 'Nazad na zahtjev', exact: true }).click()
  for (const item of [paidInTime, paidTooLate]) {
    if (item === paidTooLate) { await page.getByRole('button', { name: 'Zatvori', exact: true }).click(); await openRequest(item) }
    await page.getByRole('button', { name: 'Odobri', exact: true }).click()
    await page.getByRole('button', { name: 'Potvrdi odobravanje', exact: true }).click()
    await checkText(page, 'Plaćanje: Čeka uplatu')
    assert.equal(item.status, 'APPROVED')
  }

  // The angler reads the amount, the term and how to pay.
  addNotice(1902, 'REQUEST_APPROVED', paidInTime.id, 'Dnevna dozvola')
  await asAngler()
  const due = ownRequest.first()
  await checkText(due, 'Odobren, čeka uplatu')
  const dueText = (await due.innerText()).toLowerCase()
  for (const text of ['15,00 KM', 'Rok uplate', 'Uputstvo za uplatu', 'Račun: 000-000-00000000-00']) assert.ok(dueText.includes(text.toLowerCase()), 'An approved request shows ' + text)
  assert.equal(await page.getByRole('button', { name: 'Povuci zahtjev', exact: true }).count(), 0, 'A decided request is not withdrawn')
  await page.screenshot({ path: '../.cache/angler-payment-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Payment instructions fit a phone')
  await page.locator('.workspace-tabs button').first().click()
  await checkText(page.locator('.home-deadline'), 'Za uplatu · 15,00 KM')
  await page.getByRole('button', { name: 'Pogledaj zahtjev i uplatu' }).click()
  const ownDialog = page.getByRole('dialog', { name: 'Detalji zahtjeva' })
  await checkText(ownDialog, 'Dnevna dozvola')
  await ownDialog.getByText('Račun: 000-000-00000000-00', { exact: false }).waitFor()
  await ownDialog.getByRole('button', { name: 'Zatvori' }).click()

  await bell.click()
  await inbox.getByText('Zahtjev za dozvolu je odobren').click()
  await ownDialog.getByText('Račun: 000-000-00000000-00', { exact: false }).waitFor()
  await ownDialog.getByRole('button', { name: 'Zatvori' }).click()
  assert.equal(notices[0].read, true)

  // DOZ-06: unpaid requests expire. Money received in time but recorded later still ends in a permit; late money does not.
  expireRequest(paidInTime); expireRequest(paidTooLate)
  await page.getByRole('button', { name: 'Osvježi', exact: true }).click()
  await page.getByText('Raniji zahtjevi (3)', { exact: true }).click()
  await page.getByText('Uplata nije evidentirana do roka', { exact: false }).first().waitFor()
  assert.equal(await ownRequest.count(), 0)
  await asStaff()
  assert.equal(await page.locator('.unissued').count(), 0, 'Nothing is paid and waiting')
  const recordPayment = async (item, day, reference) => {
    await openRequest(item)
    await page.getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
    await page.getByText('Zahtjev je istekao. Ako je uplata primljena do roka', { exact: false }).waitFor()
    await page.getByLabel('Datum naplate').fill(day)
    await page.getByLabel('Broj blagajničke potvrde').fill(reference)
    await page.locator('.editor form').getByRole('button', { name: 'Evidentiraj uplatu', exact: true }).click()
    await page.getByText('Uplata je evidentirana.', { exact: false }).first().waitFor()
  }
  await recordPayment(paidInTime, shiftDay(businessToday, -1), 'B-90/2026')
  await page.getByRole('button', { name: 'Izdaj dozvolu', exact: true }).click()
  await page.getByText(/^Dozvola \d{4}-\d{6} je izdata\.$/).first().waitFor()
  assert.equal(paidInTime.status, 'ISSUED')
  await page.getByRole('button', { name: 'Zatvori', exact: true }).click()
  await recordPayment(paidTooLate, businessToday, 'B-91/2026')
  await page.getByText('Uplata je primljena poslije roka. Dozvola se ne izdaje, nego se uplata vraća.', { exact: false }).first().waitFor()
  assert.ok(await page.getByRole('button', { name: 'Izdaj dozvolu', exact: true }).isDisabled(), 'A late payment buys no permit')
  await page.getByRole('button', { name: 'Zatvori', exact: true }).click()
  // UPL-05: the staff sees the money that waits, and opens the request from there.
  const unissued = page.getByRole('region', { name: /^Plaćeno, a dozvola nije izdata/ })
  await unissued.getByText('Novak Petra · Dnevna dozvola').waitFor()
  await unissued.getByText('čeka od danas', { exact: false }).waitFor()
  await page.screenshot({ path: '../.cache/unissued-admin.png', fullPage: true })
  await unissued.getByRole('button', { name: 'Otvori zahtjev', exact: true }).first().click()
  await page.getByRole('button', { name: 'Zatraži povrat', exact: true }).waitFor()
  await asAngler()
  await checkText(ownRequest, 'Uplata evidentirana poslije isteka zahtjeva')
  await page.getByText('Raniji zahtjevi (2)', { exact: true }).click()
  await page.getByText('Dozvola ' + paidInTime.permit.number, { exact: true }).waitFor()
  assert.ok(calls.filter(call => call.resource.startsWith('portal/permit-requests')).every(call => call.context === anglerRole))
  // CLA-01/02. Preview a season, change the year, send and withdraw the request.
  await page.locator('.workspace-tabs').getByText('Moja članstva', { exact: true }).click()
  const seasons = page.locator('.own-memberships')
  await checkText(seasons, 'Još nemate članstava ni zahtjeva.')
  await seasons.getByRole('button', { name: 'Pronađi udruženje' }).click()
  await page.locator('.search-view').getByLabel('Pretraga').fill(org.name)
  await page.getByRole('region', { name: 'Udruženja' }).getByRole('button').filter({ hasText: org.name }).click()
  await page.getByRole('button', { name: 'Članstvo i članarina', exact: true }).click()
  await page.getByRole('button', { name: 'Zatraži članstvo u kategoriji Redovni član' }).click()
  const joinForm = page.getByRole('region', { name: 'Zahtjev za članstvo' })
  const thisYear = Number(businessToday.slice(0, 4))
  await joinForm.getByRole('button', { name: 'Provjeri iznos članarine' }).click()
  await checkText(joinForm, '50,00 KM')
  await joinForm.getByLabel('Godina članstva').selectOption(String(thisYear + 1))
  await joinForm.locator('.own-quote').waitFor({ state: 'detached' })
  await joinForm.getByLabel('Napomena udruženju').fill('Prvo članstvo')
  await joinForm.getByRole('button', { name: 'Provjeri iznos članarine' }).click()
  await checkText(joinForm, '01.01.' + (thisYear + 1) + '. – 31.12.' + (thisYear + 1) + '.')
  assert.ok(await joinForm.locator('.editor-actions').evaluate(el => el.getBoundingClientRect().bottom <=
    document.querySelector('.floating-nav').getBoundingClientRect().top), 'The bottom navigation does not cover the submit button')
  await page.screenshot({ path: '../.cache/angler-join-mobile.png' })
  await joinForm.getByRole('button', { name: 'Pošalji zahtjev' }).click()
  await joinForm.getByRole('button', { name: 'Moja članstva' }).click()
  await checkText(seasons, 'Čeka odluku udruženja')
  assert.equal(await seasons.locator('.show-member-card').count(), 0, 'Pending applications have no membership card')
  await seasons.getByRole('button', { name: 'Povuci zahtjev' }).click()
  await seasons.getByRole('button', { name: 'Da, povuci zahtjev' }).click()
  await checkText(seasons, 'Zahtjev za članstvo je povučen.')
  await checkText(seasons, 'Ranija članstva i zahtjevi (1)')
  const approved = { ...portalMemberships[0], id: uuid(1811), memberNumber: '00003741', status: 'APPROVED', payment: 'UNSETTLED', dueDate: shiftDay(businessToday, -1),
    startDate: thisYear + '-01-01', endDate: (thisYear + 1) + '-01-01', contactEmail: org.contactEmail }
  portalMemberships.unshift(approved)
  await seasons.getByRole('button', { name: 'Osvježi' }).click()
  await checkText(seasons, 'Odobreno · čeka uplatu')
  await seasons.getByText('Rok za uplatu je istekao', { exact: false }).waitFor()
  assert.equal(await seasons.getByRole('button', { name: 'Povuci zahtjev' }).count(), 0)
  await page.screenshot({ path: '../.cache/angler-memberships-mobile.png', fullPage: true })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'Memberships fit a phone')
  const openCard = seasons.getByRole('button', { name: 'Članska kartica', exact: true })
  const memberDialog = page.getByRole('dialog', { name: 'Članska kartica' })
  await openCard.click()
  await checkText(memberDialog, 'Neaktivno')
  await checkText(memberDialog, 'Petra Novak')
  await checkText(memberDialog, '00003741')
  await checkText(memberDialog, 'Za ribolov je potrebna zasebna dozvola.')
  assert.equal(await memberDialog.locator('.angler-qr,.permit-qr').count(), 0)
  assert.ok(!(await memberDialog.innerText()).includes('50,00 KM'))
  await page.keyboard.press('Escape')
  await memberDialog.waitFor({ state: 'detached' })
  Object.assign(approved, { active: true, payment: 'SETTLED', paidOn: businessToday, dueDate: null })
  await seasons.getByRole('button', { name: 'Osvježi' }).click()
  await checkText(seasons, 'Aktivno članstvo')
  await checkText(seasons, 'Izmirena')
  await checkText(seasons, 'Uplaćeno')
  addNotice(1903, 'MEMBERSHIP_APPROVED', approved.id, 'Redovni član · ' + thisYear)
  addNotice(1904, 'MEMBERSHIP_PAID', approved.id, 'Redovni član · ' + thisYear)
  await bell.click()
  await checkText(inbox, 'Nepročitanih 2')
  await inbox.getByText('Uplata članarine je evidentirana').click()
  await page.locator('.own-membership:focus').waitFor()
  await checkText(seasons, 'Aktivno članstvo')
  await bell.click()
  await checkText(inbox, 'Nepročitanih 1')
  readFailure = true
  await inbox.getByText('Označi sve kao pročitano').click()
  await inbox.getByRole('alert').waitFor()
  assert.equal(await page.locator('.bell-count').innerText(), '1')
  readFailure = false
  await inbox.getByText('Označi sve kao pročitano').click()
  await checkText(inbox, 'Sve je pročitano')
  await page.keyboard.press('Escape')
  await page.reload()
  await bell.click()
  await checkText(inbox, 'Sve je pročitano')
  await page.locator('.account-toggle').click()
  await inbox.waitFor({ state: 'hidden' })
  await page.keyboard.press('Escape')
  await page.locator('.workspace-tabs').getByText('Moja članstva', { exact: true }).click()
  await checkText(seasons, 'Aktivno članstvo')
  console.log('PASS: angler notifications, unread count, read failures, persisted selection, direct access to a request, season and archived permit')
  assert.equal(await seasons.locator('.own-payment').count(), 0)
  await openCard.click()
  await checkText(memberDialog, 'Aktivno')
  assert.ok(await memberDialog.evaluate(el => el.scrollWidth <= el.clientWidth), 'Card fits a phone')
  await page.screenshot({ path: '../.cache/member-card-mobile.png' })
  const readsBeforePdf = cardReads
  await downloadPdf(memberDialog, 'clanska-kartica-00003741-' + thisYear + '.pdf')
  assert.ok(cardReads > readsBeforePdf, 'Downloading verifies the membership again')
  await page.evaluate(() => { window.print = () => { window.cardPrinted = true } })
  const readsBeforePrint = cardReads
  await memberDialog.getByRole('button', { name: 'Štampaj karticu' }).click()
  await page.waitForFunction(() => window.cardPrinted)
  assert.ok(cardReads > readsBeforePrint, 'Printing verifies the latest status with the server')
  await page.emulateMedia({ media: 'print' })
  assert.equal(await page.locator('#app').isVisible(), false)
  await checkText(page.locator('.print-sheet .member-card'), 'Aktivno')
  await checkText(page.locator('.print-sheet .member-card'), '00003741')
  assert.equal(await page.locator('.member-card:visible').count(), 1)
  await page.emulateMedia({ media: 'screen' })
  Object.assign(approved, { status: 'SUSPENDED', active: false })
  await page.evaluate(() => window.dispatchEvent(new Event('focus')))
  await checkText(memberDialog, 'Suspendovano')
  cardUnavailable = true
  await memberDialog.getByRole('button', { name: 'Preuzmi PDF' }).click()
  await checkText(memberDialog, 'Kartica trenutno nije dostupna.')
  assert.equal(downloads.length, 2, 'A failed check never downloads the cached card')
  assert.equal(await memberDialog.getByRole('button', { name: 'Preuzmi PDF' }).count(), 0)
  console.log('PASS: downloaded permit and membership PDFs, verified fresh data, blocked stale copies')
  assert.equal(await memberDialog.locator('.member-card').count(), 0)
  assert.equal(await page.locator('.print-sheet .member-card').count(), 0)
  cardUnavailable = false
  await memberDialog.getByRole('button', { name: 'Pokušaj ponovo' }).click()
  await checkText(memberDialog, 'Suspendovano')
  await memberDialog.getByRole('button', { name: 'Zatvori' }).click()
  await checkText(seasons, 'Suspendovano članstvo')
  console.log('PASS: private membership card, current status on focus and print, no cached copy after a failed check')
  await seasons.getByRole('button', { name: 'Otvori udruženje' }).click()
  await askDayPermit.waitFor()
  console.log('PASS: angler membership preview, withdrawal, unpaid and paid seasons on a phone')
  assert.deepEqual(errors, [])
  console.log('PASS: context isolation, organization creation, areas and jurisdiction, warden territories, people registry with duplicate candidates and identity checks, account linking by one-time invitation and e-mail code, membership categories with a price list, membership requests and status changes by role, membership fees with a repeated payment, reversal and exemption, permit catalog with drafts, publication within jurisdiction, new versions and retirement, fishing bans with review, jurisdiction check, lifting and withdrawal, permit requests checked before entry and approved after the identity check, with a repeated payment, issue, a free permit, cancellation and rejection, issued permits checked by number, area, moment and bans and revoked by the administrator only, a printable permit document with a QR of its number alone, a warden check on a phone by a typed number and by the camera, inspections saved once with their findings and supplements, own permits of an angler with their QR, bans and earlier permits on a phone, a permit replaced under a corrected name, refunds of an issued and of an unissued paid request with a rejection, a profile opened by the angler, their own permit request with a withdrawal, payment instructions and expiry, paid requests without a permit, scoped invitations, role revocation, explicit invitation acceptance, CSRF, conflict refresh, login renewal, mobile layout')
} finally {
  await browser?.close()
  server.kill()
}
