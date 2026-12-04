import { chromium } from 'playwright'
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { mkdir } from 'node:fs/promises'

const uuid = n => '00000000-0000-4000-8000-' + String(n).padStart(12, '0')
const sys = uuid(1), association = uuid(2), orgId = uuid(3), userId = uuid(4)
const date = '2026-11-23T10:00:00Z'
const org = { id: orgId, version: 0, name: 'Udruženje Vrbas', type: 'ASSOCIATION', status: 'ACTIVE', parent: null, contactEmail: 'vrbas@example.test', contactPhone: null }
const contexts = [{ id: sys, role: 'SYSTEM_ADMIN', organization: null, validFrom: date, validUntil: null, areas: [] },
  { id: association, role: 'ASSOCIATION_ADMIN', organization: { id: orgId, name: org.name }, validFrom: date, validUntil: null, areas: [] }]
const areaId = uuid(30), wardenRole = uuid(7)
const wardenContexts = [{ id: wardenRole, role: 'WARDEN', organization: { id: orgId, name: org.name }, validFrom: date, validUntil: null,
  areas: [{ id: areaId, name: 'Vrbas – gornji tok', validUntil: null }] }]
const wardens = [{ id: wardenRole, version: 0, user: { id: uuid(8), displayName: 'Čuvar Marko' }, organization: { id: orgId, name: org.name }, role: 'WARDEN', validFrom: date, validUntil: null, revokedAt: null }]
let areas = [], territories = [], contextMode = 'admin'
const operator = uuid(9)
contexts.push({ id: operator, role: 'OPERATOR', organization: { id: orgId, name: org.name }, validFrom: date, validUntil: null, areas: [] })
let people = [], personEvents = []
const personView = ({ checks, account, invitation, ...person }) => person
const personDetails = person => ({ person: personView(person), registeredAt: date, registeredBy: 'Test operater', verifications: person.checks,
  account: person.account, invitation: person.invitation })
const accountInvitationId = uuid(60), accountLink = accountInvitationId + '.' + 'B'.repeat(43)
const personEvent = (action, extra = {}) => personEvents.unshift({ id: uuid(80 + personEvents.length), occurredAt: date, action, actor: 'Test operater', actorRole: 'OPERATOR',
  reason: null, previousFirstName: null, previousLastName: null, previousBirthDate: null, ...extra })
const calls = [], errors = []
let responseMode = 'ok', created = [], invitations = [], assignments = [{ id: uuid(6), version: 0, user: { id: userId, displayName: 'Novi operater' }, organization: { id: orgId, name: org.name }, role: 'OPERATOR', validFrom: date, validUntil: null, revokedAt: null }], browser
const server = spawn(process.execPath, ['node_modules/vite/bin/vite.js', '--configLoader', 'native', '--host', '127.0.0.1', '--port', '4173', '--strictPort'], { stdio: ['ignore', 'pipe', 'pipe'] })
let serverLog = ''
server.stdout.on('data', b => { serverLog += b })
server.stderr.on('data', b => { serverLog += b })
const checkText = async (page, text) => { await page.getByText(text, { exact: true }).first().waitFor() }
try {
  let ready = false
  for (let i = 0; i < 120; i++) {
    if (server.exitCode !== null) throw new Error(serverLog)
    try { ready = (await fetch('http://127.0.0.1:4173')).ok } catch {}
    if (ready) break
    await new Promise(resolve => setTimeout(resolve, 250))
  }
  assert.ok(ready, serverLog)
  browser = await chromium.launch({ headless: true, executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH })
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 }, timezoneId: 'Europe/Sarajevo' })
  page.on('pageerror', e => errors.push(e.message))
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    try {
    const req = route.request(), url = new URL(req.url()), path = url.pathname
    const respond = (data, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(data) })
    if (path === '/api/v1/session') return respond({ subject: 'admin', displayName: 'Test administrator' })
    if (path === '/api/v1/csrf') return respond({ headerName: 'X-CSRF-TOKEN', parameterName: '_csrf', token: 'test-csrf' })
    if (path === '/api/v1/access-contexts') return respond(contextMode === 'warden' ? wardenContexts : contexts)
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
    assert.ok(path.startsWith('/api/v1/admin/'), path)
    const context = req.headers()['x-access-context']
    assert.ok([sys, association].includes(context), 'Every administrative request selects an active context')
    const resource = path.replace('/api/v1/admin/', '')
    if (req.method() !== 'GET') {
      assert.equal(req.headers()['x-csrf-token'], 'test-csrf')
      const body = req.postDataJSON()
      assert.ok(body.reason)
      assert.ok(!Object.hasOwn(body, 'code'))
      calls.push({ method: req.method(), resource, context, body })
      if (responseMode === 'mfa') return respond({ detail: 'Obnovite prijavu za ovu promjenu.', reauthenticate: true }, 403)
      if (responseMode === 'conflict') return respond({ detail: 'Podaci su promijenjeni. Osvježite pregled.' }, 409)
      if (resource === 'organizations') {
        const item = { ...org, ...body, id: uuid(5), version: 0, parent: null }
        created.push(item)
        return respond(item, 201)
      }
      if (resource === 'invitations') {
        assert.equal(context,association)
        assert.equal(body.organizationId,orgId)
        const item={id:uuid(15),version:0,...body,organization:org.name,createdAt:date,expiresAt:date,status:'PENDING',sentAt:null,attempts:0,deliveryFailure:null}
        invitations.push(item)
        return respond(item,201)
      }
      if(resource.startsWith('invitations/') && resource.endsWith('/revoke')){
        invitations[0]={...invitations[0],version:1,status:'REVOKED'}
        return respond(invitations[0])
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
        assert.equal(body.assignmentId, wardenRole)
        assert.equal(body.areaId, areaId)
        const item = { id: uuid(32), version: 0, assignmentId: wardenRole, warden: wardens[0].user, organization: { id: orgId, name: org.name },
          area: { id: areaId, name: areas[0].name }, validFrom: date, validUntil: body.validUntil, revokedAt: null, status: 'ACTIVE' }
        territories.push(item)
        return respond(item, 201)
      }
      if (resource.startsWith('territories/') && resource.endsWith('/revoke')) {
        assert.equal(context, association)
        territories[0] = { ...territories[0], version: 1, revokedAt: date, status: 'REVOKED' }
        return respond(territories[0])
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
      return respond({ ...org, ...body, version: 1 })
    }
    if (/^areas\/[^/]+\/jurisdictions$/.test(resource)) return respond(areas[0].jurisdiction ? [areas[0].jurisdiction] : [])
    if (resource === 'wardens') assert.equal(context, association)
    const items = resource === 'areas' ? areas : resource === 'wardens' ? wardens : resource === 'territories' ? territories
      : resource === 'organizations' ? context === sys ? [org, ...created] : [org]
      : resource === 'users' ? [{ id: userId, version: 0, subject: 'operator-subject', displayName: 'Novi operater', active: true }]
      : resource === 'roles' ? assignments : resource === 'invitations' ? invitations : []
    return respond({ items, page: 0, hasNext: false })
    } catch (error) { errors.push(String(error)); await route.fulfill({status: 500, body: '{}'}) }
  })
  await page.goto('http://127.0.0.1:4173')
  await page.getByLabel('Aktivna uloga').selectOption(sys)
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
  await page.getByRole('button', { name: 'Ovlaštenja ribočuvara', exact: true }).click()
  await checkText(page, 'Nema ovlaštenja za ovaj pregled.')
  assert.equal(await page.getByRole('button', { name: 'Dodijeli područje', exact: true }).count(), 0, 'The system level only reads warden authorizations')

  await page.getByLabel('Aktivna uloga').selectOption(association)
  await checkText(page, org.name)
  assert.equal(await page.getByRole('button', { name: 'Nova organizacija', exact: true }).count(), 0)
  assert.equal(await page.getByText('Testno ministarstvo', { exact: true }).count(), 0)
  await page.getByRole('button', { name: 'Uloge', exact: true }).click()
  await page.getByRole('button', { name: 'Opozovi', exact: true }).click()
  await page.getByLabel('Razlog promjene').fill('Prestanak zaduženja')
  await page.getByRole('button', { name: 'Potvrdi opoziv', exact: true }).click()
  await checkText(page, 'Promjena je sačuvana.')
  assert.equal(await page.getByRole('button', { name: 'Opozovi', exact: true }).count(), 0)

  await page.getByRole('button', { name:'Pozivi', exact:true }).click()
  await page.getByRole('button', { name:'Pozovi korisnika', exact:true }).click()
  await page.getByLabel('Adresa e-pošte').fill('member@example.test')
  const roles=await page.locator('.editor').getByLabel('Uloga').locator('option').evaluateAll(options=>options.map(o=>o.value))
  assert.deepEqual(roles,['OPERATOR','WARDEN'])
  await page.getByLabel('Razlog promjene').fill('Novo zaduženje')
  await page.getByRole('button',{name:'Pošalji poziv',exact:true}).click()
  await page.getByRole('cell', {name:/member@example.test/}).waitFor()
  await mkdir('../.cache',{recursive:true})
  await page.screenshot({path:'../.cache/invitations-admin.png',fullPage:true})
  await page.getByRole('button',{name:'Opozovi poziv',exact:true}).click()
  await page.getByLabel('Razlog promjene').fill('Povlačenje')
  await page.getByRole('button',{name:'Potvrdi',exact:true}).click()
  await checkText(page,'Opozvan')

  await page.getByRole('button', { name: 'Područja', exact: true }).click()
  await checkText(page, 'Vrbas – gornji tok')
  assert.equal(await page.getByRole('button', { name: 'Novo područje', exact: true }).count(), 0)
  assert.equal(await page.getByRole('button', { name: 'Dodijeli nadležnost', exact: true }).count(), 0)
  await page.getByRole('button', { name: 'Ovlaštenja ribočuvara', exact: true }).click()
  await page.getByRole('button', { name: 'Dodijeli područje', exact: true }).click()
  await page.locator('.editor').getByLabel('Ribočuvar').selectOption(wardenRole)
  await page.locator('.editor').getByLabel('Područje').selectOption(areaId)
  await page.getByLabel('Razlog promjene').fill('Raspored za sezonu')
  await page.getByRole('button', { name: 'Dodijeli', exact: true }).click()
  await checkText(page, 'Važi')
  assert.equal(calls.at(-1).body.validFrom, null)
  await mkdir('../.cache',{recursive:true})
  await page.screenshot({path:'../.cache/territories-admin.png',fullPage:true})
  await page.getByRole('button', { name: 'Opozovi', exact: true }).click()
  await page.getByLabel('Razlog promjene').fill('Promjena rasporeda')
  await page.getByRole('button', { name: 'Potvrdi opoziv', exact: true }).click()
  await checkText(page, 'Opozvano')
  assert.equal(await page.getByRole('button', { name: 'Opozovi', exact: true }).count(), 0)

  // An operator keeps people of the association and has no administrative records.
  await page.getByLabel('Aktivna uloga').selectOption(operator)
  await checkText(page, 'Udruženje još nema evidentiranih osoba.')
  assert.equal(await page.getByRole('button', { name: 'Organizacije', exact: true }).count(), 0)
  assert.equal(calls.filter(call => call.context === operator && !call.resource.startsWith('people')).length, 0)
  const fillPerson = async () => {
    await page.getByRole('button', { name: 'Nova osoba', exact: true }).click()
    await page.getByLabel('Ime', { exact: true }).fill('Marko')
    await page.getByLabel('Prezime', { exact: true }).fill('Šarić')
    await page.getByLabel('Datum rođenja').fill('1990-05-17')
    await page.getByRole('button', { name: 'Sačuvaj', exact: true }).click()
  }
  await fillPerson()
  await checkText(page, 'Promjena je sačuvana.')
  await page.getByRole('cell', { name: /Šarić Marko/ }).waitFor()
  assert.equal(calls.at(-1).body.birthDate, '1990-05-17', 'A birth date is sent as a calendar date')
  assert.equal(calls.at(-1).body.residenceCountry, 'BA')
  assert.equal(calls.at(-1).body.email, null, 'A person needs no e-mail address')
  assert.equal(calls.at(-1).body.confirmedDistinct, false)
  await fillPerson()
  await page.getByRole('button', { name: 'Sačuvaj kao novu osobu', exact: true }).waitFor()
  assert.equal(people.length, 1, 'A possible duplicate is not saved before the operator decides')
  await page.getByRole('button', { name: 'Otvori postojeću osobu', exact: true }).click()
  await checkText(page, 'Identitet još nije provjeren lično.')
  await page.getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await page.getByLabel('Način provjere').selectOption('PASSPORT')
  await page.locator('.editor form').getByRole('button', { name: 'Potvrdi identitet', exact: true }).click()
  await checkText(page, 'Identitet: Potvrđen')
  assert.equal(calls.at(-1).body.method, 'PASSPORT')
  assert.equal(await page.locator('.editor').getByRole('button', { name: 'Historija promjena', exact: true }).count(), 0, 'Operators do not read the audit')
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
  await mkdir('../.cache', { recursive: true })
  await page.screenshot({ path: '../.cache/people-admin.png', fullPage: true })
  await page.getByLabel('Aktivna uloga').selectOption(association)
  await page.getByRole('button', { name: 'Osobe', exact: true }).click()
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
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
  responseMode = 'mfa'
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
  await page.getByLabel('Aktivna uloga').waitFor()
  assert.equal(calls.filter(c=>c.resource==='/api/v1/invitations/accept').length,1)
  assert.equal(await page.evaluate(()=>sessionStorage.getItem('ribolov.pending-invitation')),null)
  // The invited person opens the link, sees whose records it connects and confirms explicitly.
  await page.goto('http://127.0.0.1:4173/#account=' + accountLink)
  await page.getByRole('button', { name: 'Poveži moj nalog', exact: true }).waitFor()
  await checkText(page, 'Marko Šarić-Ilić')
  assert.equal(new URL(page.url()).hash, '', 'The account link is removed from the address')
  assert.equal(calls.filter(c => c.resource === '/api/v1/account-invitations/accept').length, 0, 'Opening a link does not connect the account')
  await page.screenshot({ path: '../.cache/account-link.png', fullPage: true })
  await page.getByRole('button', { name: 'Poveži moj nalog', exact: true }).click()
  await page.getByRole('button', { name: 'Nastavi', exact: true }).click()
  await page.getByLabel('Aktivna uloga').waitFor()
  assert.equal(calls.filter(c => c.resource === '/api/v1/account-invitations/accept').length, 1)
  assert.equal(await page.evaluate(() => sessionStorage.getItem('ribolov.pending-account-link')), null)
  await page.getByLabel('Aktivna uloga').selectOption(association)
  await page.getByRole('button', { name: 'Osobe', exact: true }).click()
  await page.getByRole('button', { name: 'Otvori', exact: true }).click()
  await checkText(page, 'Korisnički nalog: povezan')
  await page.locator('.editor').getByRole('button', { name: 'Historija promjena', exact: true }).click()
  await checkText(page, 'Nalog povezan')
  await page.locator('.editor').getByRole('button', { name: 'Nazad na osobu', exact: true }).click()
  await page.getByRole('button', { name: 'Prekini vezu s nalogom', exact: true }).click()
  await page.getByLabel('Razlog prekida').fill('Pogrešan nalog')
  await page.getByRole('button', { name: 'Potvrdi prekid', exact: true }).click()
  await checkText(page, 'Korisnički nalog: nije povezan')
  contextMode = 'warden'
  await page.reload()
  await checkText(page, 'Područja: Vrbas – gornji tok')
  assert.equal(await page.getByLabel('Aktivna uloga').count(), 0, 'A warden has no administrative workspace')
  assert.deepEqual(errors, [])
  console.log('PASS: context isolation, organization creation, areas and jurisdiction, warden territories, people registry with duplicate candidates and identity checks, account linking by one-time invitation, scoped invitations, role revocation, explicit invitation acceptance, CSRF, conflict refresh, MFA expiry, mobile layout')
} finally {
  await browser?.close()
  server.kill()
}
