/**
 * The Atscript UI form and table in a browser against the Java server: `pnpm --filter @atscript/java-pilot e2e`.
 * Needs the server jar (`./gradlew :pilot:bootJar`) and the filled database (`seed`). Starts and stops both servers itself.
 */
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { existsSync, globSync } from 'node:fs'
import path from 'node:path'

import { Client } from '@atscript/db-client'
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

  // ── Table ─────────────────────────────────────────────────────────────────
  await page.setViewportSize({ width: 1300, height: 900 })
  const asked = []
  page.on('response', async r => {
    const url = new URL(r.url())
    if (!url.pathname.startsWith('/api/customers')) return
    asked.push({ request: decodeURIComponent(url.pathname.slice(15) + url.search), status: r.status() })
  })
  const rows = page.locator('tbody tr')
  /** The request the table sends for an action, once its rows are there. */
  const after = async act => {
    const before = asked.length
    await act()
    await page.waitForFunction(() => !document.querySelector('[aria-busy="true"]'))
    for (let i = 0; asked.length === before && i < 50; i++) await page.waitForTimeout(50)
    await page.waitForTimeout(150)
    return asked.at(-1).request
  }
  console.log(await after(() => page.goto('http://localhost:5191/customers')))
  await rows.first().waitFor()
  assert.equal(await rows.count(), 25)
  await shot('5-table')
  if (process.env.DUMP) console.log(await page.locator('main').ariaSnapshot())
  console.log(await after(() => page.getByRole('button', { name: 'Next' }).click()))
  assert.match(await page.getByTestId('page').textContent(), /page 2 of 5000/)
  assert.match(await rows.first().textContent(), /26/)
  /** What the table shows of one column. */
  const column = async n => (await rows.locator(`td:nth-child(${n})`).allTextContents()).map(t => t.trim())

  await page.getByRole('columnheader', { name: 'Stays' }).getByRole('button').click()
  await shot('6-menu')
  console.log(await after(() => page.getByRole('menuitem', { name: /desc/i }).click()))
  assert.deepEqual(new Set(await column(8)), new Set(['40']))
  console.log(
    await after(async () => {
      await page.getByRole('textbox', { name: 'Name' }).fill('émile')
      await page.getByRole('textbox', { name: 'Name' }).press('Enter')
    })
  )
  assert((await column(2)).every(name => /émile/i.test(name)), 'the name filter')
  await shot('7-filtered')
  assert.deepEqual(asked.filter(a => a.status !== 200), [])
  assert.deepEqual(problems.filter(p => !/400/.test(p)), [])
  console.log('table served by Java')

  // ── Writes, with the client the UI uses ───────────────────────────────────
  const customers = new Client(`${process.env.SERVER_URL}/api/customers`)
  const guest = {
    name: 'Zed', email: 'Zed@Example.com', level: 'gold', newsletter: true, address: { city: 'Bath', country: 'GB' },
    stays: 1, spent: '10.50', note: 'late arrival',
  }
  const total = await customers.count()
  const { insertedId } = await customers.insert(guest)
  const stored = await customers.one(insertedId)
  assert.deepEqual(
    [stored.email, stored.spent, stored.address, 'note' in stored],
    ['zed@example.com', '10.50', { city: 'Bath', country: 'GB' }, false]
  )
  await assert.rejects(customers.insert(guest), error => {
    assert.equal(error.status, 409)
    assert.deepEqual([error.body.errors[0].path, error.body.errors[0].code], ['email', 'UNIQUE'])
    return true
  })
  // (the client checks a row before it sends it; the server does so by itself)
  await assert.rejects(customers.insert({ ...guest, email: 'no' }), { name: 'ClientValidationError' })
  const raw = await fetch(`${process.env.SERVER_URL}/api/customers`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ ...guest, email: 'no' }),
  })
  assert.deepEqual([raw.status, (await raw.json()).errors[0].path], [400, 'email'])
  assert.deepEqual(await customers.update({ id: insertedId, stays: { $inc: 2 }, address: { city: 'York', country: 'GB' } }), {
    matchedCount: 1,
    modifiedCount: 1,
  })
  const changed = await customers.one(insertedId)
  assert.deepEqual([changed.stays, changed.address.city, changed.name], [3, 'York', 'Zed'])
  await customers.replace({ ...guest, id: insertedId, name: 'Zoë' })
  assert.equal((await customers.one(insertedId)).stays, 1)
  // Several at once: all or none
  const many = [1, 2, 3].map(i => ({ ...guest, email: `zed${i}@example.com` }))
  await assert.rejects(customers.insert([...many, guest]), { status: 409 })
  assert.equal(await customers.count(), total + 1)
  const skipped = await customers.insert([...many, guest], { onConflict: 'ignore' })
  assert.deepEqual([skipped.insertedCount, skipped.conflicts], [3, [3]])
  for (const id of [insertedId, ...skipped.insertedIds]) await customers.remove(id)
  assert.equal(await customers.count(), total)
  await assert.rejects(customers.remove(insertedId), { status: 404 })
  console.log('rows written through Java')

  // ── Related rows, with the same client ────────────────────────────────────
  const visits = new Client(`${process.env.SERVER_URL}/api/visits`)
  const recent = { name: 'visits', filter: {}, controls: { $sort: { from: -1 }, $limit: 2 } }
  const page1 = await customers.pages({ filter: {}, controls: { $sort: { id: 1 }, $with: [recent] } }, 1, 20)
  assert.equal(page1.data.length, 20)
  for (const customer of page1.data) {
    assert(customer.visits.length <= 2)
    assert(customer.visits.every(visit => visit.customerId === customer.id))
    assert(customer.visits.length < 2 || customer.visits[0].from > customer.visits[1].from)
    const own = await visits.count({ filter: { customerId: customer.id } })
    assert.equal(customer.visits.length, Math.min(own, 2))
  }
  const never = await customers.count({ filter: { visits: { $none: {} } } })
  assert.equal(never, 1250)
  const quiet = { visits: { $some: { room: 'quiet', hours: { $gte: 8 } } } }
  const [some] = await customers.query({ filter: quiet, controls: { $limit: 1, $with: [{ name: 'visits', filter: quiet.visits.$some, controls: {} }] } })
  assert(some.visits.length > 0 && some.visits.every(visit => visit.room === 'quiet' && visit.hours === 8))
  const [visit] = await visits.query({
    filter: { customer: { $some: { level: 'gold' } } },
    controls: { $limit: 1, $select: ['room'], $with: [{ name: 'customer', filter: {}, controls: { $select: ['name'] } }] },
  })
  assert.deepEqual(Object.keys(visit).sort(), ['customer', 'id', 'room'])
  assert.deepEqual(Object.keys(visit.customer).sort(), ['id', 'name'])
  await assert.rejects(customers.query({ filter: {}, controls: { $with: [{ name: 'nope', filter: {}, controls: {} }] } }))
  console.log('related rows loaded and filtered by through Java')

  // ── A customer with its visits, in one request ────────────────────────────
  const stay = (room, day) => ({ room, hours: 2, from: Date.UTC(2025, 0, day) })
  const withVisits = { name: 'visits', filter: {}, controls: { $sort: { from: 1 } } }
  const all = await visits.count()
  const { insertedId: guestId } = await customers.insert({ ...guest, visits: [stay('quiet', 1), stay('quiet', 2)] })
  const roomsOf = async () => (await customers.one(guestId, { controls: { $with: [withVisits] } })).visits
  const [first, second] = await roomsOf()
  assert.deepEqual([first.customerId, first.room, second.from], [guestId, 'quiet', Date.UTC(2025, 0, 2)])
  await customers.update({
    id: guestId,
    name: 'Zed II',
    visits: { $update: [{ id: first.id, hours: 5 }], $remove: [{ id: second.id }], $insert: [stay('quiet', 3)] },
  })
  const [longer, third, ...none] = await roomsOf()
  assert.deepEqual([longer.id, longer.hours, third.from, none.length], [first.id, 5, Date.UTC(2025, 0, 3), 0])
  // (another customer's visit is not taken over, and nothing of the request is stored)
  const [{ id: strange }] = await visits.query({ filter: { customerId: { $ne: guestId } }, controls: { $limit: 1 } })
  await assert.rejects(
    customers.update({ id: guestId, name: 'No', visits: { $update: [{ id: strange, hours: 1 }] } }),
    { status: 409 }
  )
  await assert.rejects(customers.insert({ ...guest, visits: [stay('quiet', 1)] }), { status: 409 })
  assert.equal((await customers.one(guestId)).name, 'Zed II')
  assert.equal(await visits.count(), all + 2)
  await customers.update({ id: guestId, visits: { $replace: [] } })
  await customers.remove(guestId)
  assert.equal(await visits.count(), all)
  console.log('a customer written together with its visits through Java')
} finally {
  await browser?.close()
  await client.close()
  server.kill()
}
