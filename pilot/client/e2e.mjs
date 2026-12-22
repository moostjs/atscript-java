/**
 * The Atscript UI form in a browser against the Java server: `pnpm --filter @atscript/java-pilot e2e`.
 * Needs the server jar (`./gradlew :pilot:bootJar`). Starts and stops both servers itself.
 */
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { existsSync, globSync } from 'node:fs'
import path from 'node:path'

import { chromium } from 'playwright'
import { createServer } from 'vite'

const pilot = path.join(import.meta.dirname, '..')
const PORT = 8092
process.env.SERVER_URL = `http://localhost:${PORT}`

const jar = globSync(path.join(pilot, 'build/libs/pilot-*.jar')).find(f => !/-(plain|sources)\./.test(f))
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin/java') : 'java'
const server = spawn(java, ['-jar', jar, `--server.port=${PORT}`], { stdio: 'inherit' })
const client = await createServer({ root: import.meta.dirname, logLevel: 'warn' })
let browser
try {
  await client.listen()
  for (let i = 0; ; i++) {
    const up = await fetch(`${process.env.SERVER_URL}/api/bookings`).then(r => r.ok, () => false)
    if (up) break
    assert(i < 100, 'the server did not start')
    await new Promise(done => setTimeout(done, 200))
  }
  browser = await chromium.launch({
    ...(existsSync(chromium.executablePath()) ? {} : { executablePath: process.env.CHROMIUM }),
  })
  const page = await browser.newPage({ viewport: { width: 760, height: 1300 } })
  const problems = []
  page.on('pageerror', error => problems.push(error.message))
  page.on('console', message => message.type() === 'error' && problems.push(message.text()))
  const posts = []
  page.on('request', r => r.method() === 'POST' && posts.push(r.postData()))
  const shot = name =>
    process.env.SHOTS && page.screenshot({ path: path.join(process.env.SHOTS, `${name}.png`) })

  await page.goto('http://localhost:5191/')
  await page.getByTestId('form').waitFor()
  await shot('1-form')
  if (process.env.DUMP) console.log(await page.getByTestId('form').ariaSnapshot())

  // The rules of the served type, checked by the browser before anything is sent
  const submit = page.getByRole('button', { name: /submit|save/i })
  await submit.click()
  await page.getByText('Give at least two letters').or(page.getByText('Must not be empty')).first().waitFor()
  assert.equal(posts.length, 0)
  await shot('2-client-errors')

  const fill = async email => {
    await page.getByLabel('Email').fill(email)
    await page.getByLabel('Name', { exact: true }).fill('Ann')
    await page.getByLabel('Seats').fill('2')
    await page.getByLabel('Last four digits').fill('1234')
    await page.getByLabel('I accept the house rules').check()
  }
  await fill('ann@example.com')
  await submit.click()
  const saved = JSON.parse(await page.getByTestId('saved').textContent({ timeout: 5000 }))
  assert.equal(saved.email, 'ann@example.com')
  assert.deepEqual(saved.payment, { kind: 'card', last4: '1234' })
  await shot('3-saved')

  // A check only the server can make lands on its field
  await submit.click()
  await page.getByText('There is a booking for this address already').waitFor({ timeout: 5000 })
  await shot('4-server-error')
  assert.deepEqual(problems.filter(p => !/400/.test(p)), [])
  console.log('form served, validated and saved by Java')
} finally {
  await browser?.close()
  await client.close()
  server.kill()
}
