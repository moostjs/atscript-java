/**
 * The forms of `@aooth/auth-moost` in a browser, with a Java server: `pnpm --filter @atscript/java-accounts-pilot e2e`.
 * Needs the server jar (`./gradlew :accounts-pilot:bootJar`). Starts and stops both servers itself.
 */
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { existsSync, globSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'

import { generateTotpCode } from '@aooth/user'
import { chromium } from 'playwright'
import { createServer } from 'vite'

const pilot = path.join(import.meta.dirname, '..')
const PORT = 8094
const SITE = 'http://localhost:5193'
process.env.SERVER_URL = `http://localhost:${PORT}`
const work = mkdtempSync(path.join(tmpdir(), 'accounts-'))
process.env.ACCOUNTS_DB = path.join(work, 'accounts.db')
execFileSync('npx', ['asc', 'db', 'sync', '--yes'], { cwd: pilot, stdio: ['ignore', 'ignore', 'inherit'] })

const jar = globSync(path.join(pilot, 'build/libs/accounts-pilot-*.jar')).find(f => !/-(plain|sources)\./.test(f))
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin/java') : 'java'
const server = spawn(java, ['-jar', jar, `--server.port=${PORT}`], { stdio: 'inherit' })
const client = await createServer({ root: import.meta.dirname, logLevel: 'warn' })
const mails = async () => (await fetch(`${process.env.SERVER_URL}/api/mails`)).json()
/** The next message to someone, after `seen` others. */
async function mail(seen) {
  for (let i = 0; i < 100; i++) {
    const all = await mails()
    if (all.length > seen) return all[seen]
    await new Promise(done => setTimeout(done, 50))
  }
  assert.fail(`no message ${seen}`)
}
let browser
let page
try {
  await client.listen()
  for (let i = 0; ; i++) {
    if (await fetch(`${process.env.SERVER_URL}/api/mails`).then(r => r.ok, () => false)) break
    assert(i < 150, 'the server did not start')
    await new Promise(done => setTimeout(done, 200))
  }
  browser = await chromium.launch({
    ...(existsSync(chromium.executablePath()) ? {} : { executablePath: process.env.CHROMIUM }),
  })
  const problems = []
  const open = async () => {
    const out = await (await browser.newContext({ viewport: { width: 700, height: 900 } })).newPage()
    out.setDefaultTimeout(8000)
    out.on('pageerror', error => problems.push(error.message))
    out.on('console', message => message.type() === 'error' && !/ 40[139] /.test(message.text()) && problems.push(message.text()))
    return out
  }
  let shots = 0
  const shot = name =>
    process.env.SHOTS && page.screenshot({ path: path.join(process.env.SHOTS, `a${String(++shots).padStart(2, '0')}-${name}.png`) })
  const press = name => page.getByRole('button', { name, exact: true }).click()
  const fill = (label, text) => page.getByLabel(label, { exact: true }).fill(text)
  const see = text => page.getByText(text).first().waitFor()
  const go = to => page.goto(`${SITE}${to}`)
  const answer = async () => JSON.parse(await page.getByTestId('answer').textContent())
  const user = async who => {
    await go('/')
    await page.getByTestId('user').waitFor()
    if (who !== undefined) assert.equal(await page.getByTestId('user').textContent(), who)
    return page.getByTestId('user').textContent()
  }
  const passwords = async text => {
    await fill('New password', text)
    await page.getByLabel(/^Confirm (new )?password$/).fill(text)
  }
  /** The page gets a device that knows the finger of its user. */
  const device = async () => {
    const devtools = await page.context().newCDPSession(page)
    await devtools.send('WebAuthn.enable')
    const { authenticatorId } = await devtools.send('WebAuthn.addVirtualAuthenticator', {
      options: { protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true, automaticPresenceSimulation: false },
    })
    return {
      passkeys: async () => (await devtools.send('WebAuthn.getCredentials', { authenticatorId })).credentials,
      /** The finger is on the device from before a button is pressed until the page has `then`. */
      touch: async (button, then) => {
        await devtools.send('WebAuthn.setAutomaticPresenceSimulation', { authenticatorId, enabled: true })
        if (button) await press(button)
        await then()
        await devtools.send('WebAuthn.setAutomaticPresenceSimulation', { authenticatorId, enabled: false })
      },
    }
  }
  const totp = (secret, later = 0) => generateTotpCode(secret, { clock: () => Date.now() + later })

  // The first sign-in: a wrong password, a second factor to set up, and the terms
  page = await open()
  await user('nobody')
  await go('/login')
  await see('Sign in')
  await fill('Username', 'ann')
  await fill('Password', 'wrong')
  await press('Sign in')
  await see('Invalid credentials')
  await shot('wrong-password')
  await fill('Password', 'password 1')
  await press('Sign in')
  await see('Set up two-factor authentication')
  await shot('new-factor')
  await page.getByRole('radio').first().check()
  await press('Continue')
  await see('Scan this QR code')
  await page.locator('svg, canvas, img').first().waitFor()
  await shot('qr')
  if (process.env.DUMP) console.log(await page.locator('main').ariaSnapshot())
  const secret = /[A-Z2-7]{32}/.exec(await page.locator('main').innerText())[0]
  await press('Continue')
  await fill('Code', totp(secret, -30_000))
  await press('Confirm')
  await see('Recovery codes')
  await shot('recovery-codes')
  if (process.env.DUMP) console.log(await page.locator('main').ariaSnapshot())
  const codes = (await page.locator('main').innerText()).match(/([0-9A-Z]{4}-){3}[0-9A-Z]{4}/g)
  assert.equal(codes.length, 10)
  await page.getByRole('button', { name: /saved/i }).click()
  await see('Updated terms and policies')
  await press('Submit')
  await see('Please accept the terms')
  await shot('terms')
  await page.getByRole('checkbox').first().check()
  await press('Submit')
  await see('Sign in faster next time')
  await shot('passkey-offer')
  await press('Not now')
  await page.getByTestId('answer').waitFor()
  assert.equal((await answer()).finished, true)
  const ann = await user()
  assert.match(ann, /^[0-9a-f-]{36}$/)
  assert.deepEqual((await page.context().cookies()).filter(one => one.name.startsWith('aooth_')).map(one => [one.name, one.httpOnly, one.sameSite]).sort(),
    [['aooth_passkey_offer', true, 'Lax'], ['aooth_refresh', true, 'Lax'], ['aooth_session', true, 'Lax'], ['aooth_trusted_device_seen', true, 'Lax']])

  // Another password
  await go('/password')
  await fill('Current password', 'password 1')
  await passwords('short')
  await shot('password-rules')
  await passwords('password 2')
  await press('Change password')
  await see('Your password has been changed')
  await user(ann)

  // Another factor: the one there is comes first
  await go('/factors')
  await fill('Verification code', totp(secret))
  await press('Verify')
  await see('What would you like to do?')
  await shot('factors')
  await page.getByRole('radio', { name: /add.*email/i }).check()
  await press('Continue')
  await fill('Email address', 'ann@example.com')
  await press('Send code')
  await fill('Code', (await mail(0)).code)
  await press('Confirm')
  await see('Email code added')

  // A link in place of the password, in another browser. The factor is asked for all the same
  page = await open()
  await go('/login')
  await page.getByRole('button', { name: /link/i }).click()
  await fill('Email or username', 'ann')
  await press('Submit')
  const login = await mail(1)
  assert.equal(login.kind, 'LOGIN_LINK')
  assert.equal(login.recipient, 'ann@example.com')
  await shot('link-sent')
  await page.goto(login.link)
  await see('Continue with your link')
  await page.goto('about:blank')
  await page.goto(login.link)
  await shot('link-opened')
  await press('Continue')
  await fill('Verification code', totp(secret, 30_000))
  await page.getByLabel('Remember this device').check()
  const phone = await device()
  await press('Verify')
  await see('Sign in faster next time')
  await phone.touch('Create a passkey', () => page.getByTestId('answer').waitFor())
  await user(ann)
  assert.equal((await phone.passkeys()).length, 1)
  const added = await mail(2)
  assert.deepEqual([added.kind, added.recipient], ['PASSKEY_ADDED', 'ann@example.com'])
  assert.match(added.device, /^Chrome on /)

  // The passkey in place of name, password and factor
  const signOut = () => page.context().clearCookies({ name: /^aooth_(session|refresh|trusted_device)$/ })
  await signOut()
  await user('nobody')
  await go('/login')
  await page.getByRole('button', { name: 'Sign in with a passkey' }).waitFor()
  await shot('login-with-passkey')
  await phone.touch('Sign in with a passkey', () => page.getByTestId('answer').waitFor())
  assert.equal((await answer()).finished, true)
  await user(ann)

  // It is a second factor too, and the user can have another one, and remove it
  await go('/factors')
  await press('Use a different method')
  await page.getByRole('radio', { name: 'Passkey' }).check()
  await press('Submit')
  await phone.touch('Use a passkey', () => see('What would you like to do?'))
  await shot('factors-with-passkey')
  await page.getByRole('radio', { name: /remove passkey chrome on/i }).check()
  await press('Continue')
  await see(/remove the passkey .chrome on|remove the passkey chrome on/i)
  await press('Remove')
  await see('Passkey removed')
  await signOut()
  await go('/login')
  // (the field for the name offers it without the button)
  await phone.touch(undefined, () => see('This passkey was not accepted'))
  await shot('passkey-refused')

  // The phone is lost: a recovery code in place of the second factor, typed without care
  await fill('Username', 'ann')
  await fill('Password', 'password 2')
  await press('Sign in')
  await press('Use a recovery code')
  await fill('Recovery code', codes[0].toLowerCase().replaceAll('-', ' '))
  await shot('recovery-code')
  await page.getByRole('button', { name: /verify|continue|submit/i }).first().click()
  const used = await mail(3)
  assert.deepEqual([used.kind, used.left], ['RECOVERY_CODE_USED', 9])
  await page.goto(login.link)
  await page.getByRole('button', { name: /start over|again|retry/i }).first().waitFor()
  await shot('link-used')

  // A forgotten password: from the form to sign in, with what was typed there
  page = await open()
  await go('/login')
  await fill('Username', 'ann@example.com')
  await page.getByRole('button', { name: /forgot/i }).click()
  await see('Forgot your password?')
  assert.equal(await page.getByLabel('Email', { exact: true }).inputValue(), 'ann@example.com')
  await press('Submit')
  await see('Choose how to verify')
  await shot('recovery-way')
  await page.getByRole('radio', { name: /code/i }).check()
  await press('Submit')
  await fill('Verification code', '000000')
  await press('Verify')
  await see('Invalid code')
  await fill('Verification code', (await mail(4)).code)
  await press('Verify')
  await passwords('password 3')
  await shot('reset')
  await press('Submit')
  await see('Password updated')
  await shot('reset-done')
  await page.getByRole('button', { name: 'Go now' }).click()
  await page.waitForURL(`${SITE}/login`)

  // Sign up
  await go('/signup')
  await fill('Email', 'bea@example.com')
  await press('Submit')
  const signUp = await mail(5)
  assert.equal(signUp.kind, 'SIGN_UP_CODE')
  await fill('Verification code', signUp.code)
  await press('Verify')
  await passwords('password 4')
  await page.getByRole('checkbox').first().check()
  await shot('sign-up')
  await press('Submit')
  await page.getByTestId('answer').waitFor()
  const bea = await user()
  assert.notEqual(bea, ann)

  // Bea invites Cem, who opens the link in a browser of their own
  await go('/invite')
  await fill('Email', 'cem@example.com')
  await shot('invite')
  await press('Submit')
  const invitation = await mail(6)
  assert.equal(invitation.kind, 'INVITATION')
  page = await open()
  await page.goto(invitation.link)
  await see('Welcome')
  await passwords('password 5')
  await page.getByRole('checkbox').first().check()
  await shot('invitation')
  await press('Submit')
  await see('Set up two-factor authentication')
  await page.getByRole('button', { name: /skip/i }).click()
  await see('Your account has been created')
  await shot('invited')
  const cem = await user()
  assert(![ann, bea, 'nobody'].includes(cem))

  // (a browser without a device has nothing to offer in the field for the name)
  assert.deepEqual(problems.filter(p => !/410|NotSupportedError: Resident credentials/.test(p)), [])
  console.log('users signed in, with passkeys too, recovered, signed up and were invited with the forms of aooth and Java')
} catch (error) {
  if (page && process.env.SHOTS) await page.screenshot({ path: path.join(process.env.SHOTS, 'a-failed.png') }).catch(() => {})
  if (page) console.log(await page.locator('body').ariaSnapshot().catch(() => ''))
  throw error
} finally {
  await browser?.close()
  await client.close()
  server.kill()
  rmSync(work, { recursive: true, force: true })
}
