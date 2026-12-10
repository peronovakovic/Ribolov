import assert from 'node:assert/strict'
import { mkdir } from 'node:fs/promises'
import { resolve } from 'node:path'

// Exercise the real inherited Keycloak forms; no mocked authentication responses.
export async function verifyLoginTheme(browser, loginUrl, screenshotDirectory) {
  if (screenshotDirectory) await mkdir(screenshotDirectory, { recursive: true })
  for (const width of [1280, 390]) {
    // An English browser must still open the login in Serbian by default.
    const context = await browser.newContext({ viewport: { width, height: 900 }, locale: 'en-US' })
    const page = await context.newPage()
    const failures = []
    page.on('pageerror', error => failures.push(error.message))
    page.on('response', response => {
      if (response.status() >= 400 && /\/resources\//.test(response.url())) failures.push(`Theme resource: ${response.status()} ${new URL(response.url()).pathname}`)
    })
    async function checkScreen(name) {
      await page.locator('body.ribolov-auth').waitFor()
      assert.equal(await page.locator('html').getAttribute('lang'), 'sr')
      assert.equal(await page.locator('.ribolov-brand strong').innerText(), 'Ribolov')
      assert.equal(await page.locator('.ribolov-back').count(), 1)
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `${name}: mobile overflow`)
      assert.deepEqual(failures, [], `${name}: no script or resource errors`)
      if (screenshotDirectory) await page.screenshot({ path: resolve(screenshotDirectory, `${name}-${width}.png`), fullPage: true })
    }
    try {
      await page.goto(loginUrl)
      await page.locator('#username').waitFor()
      await checkScreen('login')
      assert.equal(await page.locator('#kc-page-title').innerText(), 'Dobro došli nazad')
      assert.equal(await page.locator('#kc-login').evaluate(el => getComputedStyle(el).backgroundColor), 'rgb(23, 75, 60)')
      await page.getByRole('button', { name: 'Prikaži lozinku', exact: true }).click()
      assert.equal(await page.locator('#password').getAttribute('type'), 'text')
      await page.getByRole('button', { name: 'Sakrij lozinku', exact: true }).click()
      assert.equal(await page.locator('#password').getAttribute('type'), 'password')
      await page.locator('#username').fill('nonexistent-theme-check@example.test')
      await page.locator('#password').fill('invalid-theme-check-password')
      await page.locator('#kc-login').click()
      await page.locator('#input-error').waitFor()
      assert.match(await page.locator('#input-error').innerText(), /nisu ispravni/)
      await checkScreen('login-error')

      await page.goto(loginUrl)
      await page.locator('#kc-registration a').click()
      await page.locator('#email').waitFor()
      assert.equal(await page.locator('#kc-page-title').innerText(), 'Kreirajte nalog')
      await checkScreen('registration')

      await page.goto(loginUrl)
      await page.getByRole('link', { name: 'Zaboravili ste lozinku?' }).click()
      await page.locator('#kc-reset-password-form').waitFor()
      assert.equal(await page.locator('#kc-page-title').innerText(), 'Zaboravljena lozinka')
      await checkScreen('reset-password')

      await page.goto(loginUrl)
      await page.locator('#kc-current-locale-link').click()
      await page.getByRole('menuitem', { name: 'English', exact: true }).click()
      await page.getByRole('heading', { name: 'Welcome back', exact: true }).waitFor()
      assert.equal(await page.locator('html').getAttribute('lang'), 'en')
      assert.deepEqual(failures, [])
    } finally { await context.close() }
  }
  console.log('PASS: Ribolov login theme, Serbian by default in an English browser, localised errors, registration/reset screens, language switch, password visibility, desktop/mobile layout')
}
