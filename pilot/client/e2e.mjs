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

import { stay as workflow } from './stay.mjs'
import { totals } from './totals.mjs'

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
  page.setDefaultTimeout(5000)
  const problems = []
  page.on('pageerror', error => problems.push(error.message))
  page.on('console', message => message.type() === 'error' && problems.push(message.text()))
  const posts = []
  page.on('request', r => r.method() === 'POST' && posts.push(r.postData()))
  const shot = name =>
    process.env.SHOTS && page.screenshot({ path: path.join(process.env.SHOTS, `${name}.png`) })

  await workflow(page, process.env.SERVER_URL, shot)
  // (a link that was used is answered with 410: the browser tells of that as well)
  assert.deepEqual(problems.filter(p => !/410/.test(p)), [])
  problems.length = posts.length = 0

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
  await page.setViewportSize({ width: 1700, height: 900 })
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
  assert.deepEqual(new Set(await column(9)), new Set(['40']))
  console.log(
    await after(async () => {
      await page.getByRole('textbox', { name: 'Name' }).fill('émile')
      await page.getByRole('textbox', { name: 'Name' }).press('Enter')
    })
  )
  assert((await column(3)).every(name => /émile/i.test(name)), 'the name filter')
  await shot('7-filtered')
  assert.deepEqual(asked.filter(a => a.status !== 200), [])
  assert.deepEqual(problems.filter(p => !/400/.test(p)), [])
  await after(() => page.reload())
  await rows.first().waitFor()
  const search = page.getByRole('searchbox', { name: 'Search' })
  console.log(await after(() => search.fill('cork émile')))
  assert.equal(await rows.count(), 25)
  assert((await rows.allTextContents()).every(row => /émile/i.test(row) && /cork/i.test(row)), 'the search')
  // (a number finds the customer with it before those with it in their names)
  const [wanted] = await column(2)
  console.log(await after(() => search.fill(wanted)))
  assert.equal((await column(2))[0], wanted)
  await shot('7-searched')
  await after(() => search.fill(''))
  assert.equal(await rows.count(), 25)
  assert.deepEqual(asked.filter(a => a.status !== 200), [])
  console.log('table served by Java')

  // ── Presets ───────────────────────────────────────────────────────────────
  const presets = new Client('/api/presets', { baseUrl: process.env.SERVER_URL })
  const mine = { filter: { app: 'pilot', tableKey: 'customers' } }
  const clear = async () => {
    for (const { id } of await presets.query(mine)) await presets.remove(id)
  }
  await clear()
  await after(() => page.reload())
  await rows.first().waitFor()
  const picker = page.locator('.as-preset-picker-trigger')
  await page.getByRole('columnheader', { name: 'Stays' }).getByRole('button').click()
  await after(() => page.getByRole('menuitem', { name: /desc/i }).click())
  await picker.click()
  await page.getByRole('menuitem', { name: /Save as/i }).click()
  await page.locator('.as-preset-picker-popover-input').fill('Most stays')
  await shot('12-preset')
  await page.locator('.as-preset-picker-popover-save').click()
  await picker.getByText('Most stays').waitFor()
  const [kept] = await presets.query(mine)
  assert.deepEqual([kept.user, kept.label, kept.data.content.sorters], ['guest', 'Most stays', [{ field: 'stays', direction: 'desc' }]])

  await after(() => page.reload())
  await rows.first().waitFor()
  assert.notDeepEqual(new Set(await column(9)), new Set(['40']))
  await picker.click()
  await after(() => page.getByRole('menuitem', { name: /Most stays/ }).click())
  assert.deepEqual(new Set(await column(9)), new Set(['40']))

  // (the one to start with)
  await picker.click()
  await page.getByRole('menuitem', { name: /Manage/i }).click()
  const manager = page.getByRole('dialog')
  await manager.locator('[class*="row"]', { hasText: 'Most stays' }).getByRole('button').first().click()
  await shot('13-presets')
  await manager.locator('.as-preset-dialog-footer button').last().click()
  await manager.waitFor({ state: 'hidden' })
  await after(() => page.reload())
  await rows.first().waitFor()
  await picker.getByText('Most stays').waitFor()
  assert.deepEqual(new Set(await column(9)), new Set(['40']))
  await assert.rejects(presets.query({ filter: { app: 'pilot' } }), { status: 400 })
  await clear()
  await after(() => page.reload())
  await rows.first().waitFor()
  console.log('presets kept by Java')

  // ── Actions, by hand ──────────────────────────────────────────────────────
  const customers = new Client('/api/customers', { baseUrl: process.env.SERVER_URL })
  const ran = []
  page.on('response', r => r.request().method() === 'POST' && ran.push([new URL(r.url()).pathname, r.status()]))
  const shownIds = async () => (await column(2)).map(Number)
  const rowOf = async id => rows.nth((await shownIds()).indexOf(id))
  const menuOf = async id => (await rowOf(id)).getByRole('button').last().click()
  const [gold, plain] = await Promise.all(
    [['gold'], ['basic', 'silver']].map(async levels =>
      (await customers.query({ filter: { id: { $in: await shownIds() }, level: { $in: levels } }, controls: { $limit: 1 } }))[0]
    )
  )
  await menuOf(gold.id)
  const refused = page.getByRole('menuitem', { name: /Make gold/ })
  await refused.waitFor()
  await shot('8-refused')
  assert.match(await refused.textContent(), /Is gold already/)
  assert.equal(await refused.getAttribute('aria-disabled'), 'true')
  await page.keyboard.press('Escape')

  await menuOf(plain.id)
  await page.getByRole('menuitem', { name: /Make gold/ }).click()
  await page.getByText(`Make customer ${plain.id} gold?`).waitFor()
  await shot('9-prompt')
  await page.getByRole('dialog').or(page.getByRole('alertdialog')).getByRole('button').last().click()
  await (await rowOf(plain.id)).getByText('gold').waitFor()
  assert.deepEqual(ran, [['/api/customers/actions/promote', 200]])

  await menuOf(plain.id)
  await page.getByRole('menuitem', { name: /Add a note/ }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByLabel('Note').fill('x')
  await dialog.getByRole('button', { name: 'Proceed' }).click()
  await dialog.getByText('Say a little more').waitFor()
  await shot('10-form')
  assert.equal(ran.length, 1)
  await dialog.getByLabel('Note').fill('Likes tea')
  await dialog.getByRole('button', { name: 'Proceed' }).click()
  await dialog.waitFor({ state: 'hidden' })
  assert.deepEqual(ran.at(-1), ['/api/customers/actions/note', 200])
  await customers.update({ id: plain.id, level: plain.level, note: '' })

  await after(() => page.reload())
  await rows.first().waitFor()
  const some3 = (await shownIds()).slice(0, 3)
  await customers.update(some3.map((id, i) => ({ id, newsletter: i > 0 })))
  await after(() => page.reload())
  await rows.first().waitFor()
  for (const i of [0, 1, 2]) await rows.nth(i).getByRole('checkbox').click()
  const toolbar = page.locator('.as-table-actions')
  await toolbar.getByRole('button', { name: 'Unsubscribe' }).click()
  await page.getByText('Stop the newsletter of 3 customers?').waitFor()
  await shot('11-several')
  await page.getByRole('dialog').or(page.getByRole('alertdialog')).getByRole('button').last().click()
  for (let i = 0; ran.length < 3 && i < 50; i++) await page.waitForTimeout(50)
  assert.deepEqual(ran.at(-1), ['/api/customers/actions/unsubscribe', 200])
  assert.equal(await customers.count({ filter: { id: { $in: some3 }, newsletter: true } }), 0)
  assert.deepEqual(problems.filter(p => !/400/.test(p)), [])

  // ── And with the client: "all rows that match" ────────────────────────────
  const target = { filter: { 'address.country': 'IE', stays: { $lt: 10 } } }
  const before = await customers.query({ filter: target.filter, controls: { $select: ['id', 'newsletter'] } })
  const { matched } = await customers.countActionTarget('unsubscribe', target)
  assert.equal(matched, before.length)
  await assert.rejects(customers.actionOnQuery('unsubscribe', { ...target, expectCount: matched + 1 }), { status: 409 })
  const summary = await customers.actionOnQuery('unsubscribe', { ...target, expectCount: matched })
  const had = before.filter(customer => customer.newsletter)
  assert(matched > 100 && had.length > 0)
  assert.deepEqual([summary.matched, summary.processed, summary.skipped.length], [matched, had.length, matched - had.length])
  assert.equal(summary.skipped[0].reason, 'Gets no newsletter')
  assert.equal(await customers.count({ filter: { ...target.filter, newsletter: true } }), 0)
  await customers.update(had.map(({ id }) => ({ id, newsletter: true })))
  assert.deepEqual((await customers.availableActions(gold.id)).disabledReasons.promote, 'Is gold already')
  await assert.rejects(customers.action('promote', { id: gold.id }), error => {
    assert.deepEqual([error.name, error.status, error.reason], ['ActionDisabledError', 409, 'Is gold already'])
    return true
  })
  await assert.rejects(customers.action('promote', { id: 1e9 }), { status: 404 })
  const found = { filter: { stays: { $lt: 3 } }, controls: { $search: 'porto' } }
  const inPorto = await customers.query({ ...found, controls: { ...found.controls, $snippet: 'address.city', $limit: 5 } })
  assert(inPorto.length > 0 && inPorto.every(({ $snippet }) => $snippet.length === 1 && $snippet[0].hit && $snippet[0].text === 'Porto'))
  assert.equal((await customers.countActionTarget('unsubscribe', { filter: found.filter, search: 'porto' })).matched, (await customers.pages(found, 1, 1)).count)

  // Totals, and totals of totals
  const levels = await customers.aggregate({
    controls: {
      $groupBy: ['level'],
      $select: ['level', { $fn: 'count', $field: '*', $as: 'people' }, { $fn: 'sum', $field: 'stays', $as: 'stays' }, { $fn: 'count', $field: '*', $as: 'readers', $where: { newsletter: true } }],
      $sort: { people: -1 },
    },
  })
  assert.deepEqual(levels.map(({ level }) => level).toSorted(), ['basic', 'gold', 'silver'])
  assert.equal(levels.reduce((sum, { people }) => sum + people, 0), await customers.count())
  assert.equal(levels.reduce((sum, { readers }) => sum + readers, 0), await customers.count({ filter: { newsletter: true } }))
  const [{ most }] = await customers.aggregate({
    controls: {
      $select: [{ $fn: 'max', $field: 'people', $as: 'most' }],
      $from: { $groupBy: ['level'], $select: [{ $fn: 'count', $field: '*', $as: 'people' }] },
    },
  })
  assert.equal(most, levels[0].people)
  console.log('actions run through Java')

  // ── Writes, with the client the UI uses ───────────────────────────────────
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
  const visits = new Client('/api/visits', { baseUrl: process.env.SERVER_URL })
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

  // ── A view: read with what it adds, written through to its table ──────────
  const [someone] = await customers.query({ filter: {}, controls: { $limit: 1, $select: ['name'] } })
  const added = await visits.insert({ customerId: someone.id, ...stay('open', 9) }, { returning: true })
  assert.deepEqual([added.row.customerName, added.row.until], [someone.name, Date.UTC(2025, 0, 9, 2)])
  await visits.update({ ...added.row, hours: 3 })
  const seen = { filter: { customerName: someone.name, id: added.insertedId }, controls: { $select: ['until'] } }
  assert.deepEqual(await visits.query(seen), [{ id: added.insertedId, until: Date.UTC(2025, 0, 9, 3) }])
  await assert.rejects(visits.query({ filter: { until: 1 } }))
  await visits.remove(added.insertedId)
  assert.equal(await visits.count(), all)
  console.log('a view read, and written through to its table')

  // ── What can be done for a customer, done on the rows of the view ─────────
  const [basic] = await customers.query({ filter: { level: 'basic', visits: { $some: {} } }, controls: { $limit: 1 } })
  const stays = await visits.query({ filter: { customerId: basic.id }, controls: { $actions: true, $select: ['room'] } })
  assert(stays.length > 0 && stays.every(stay => stay.customerId === basic.id && stay.$actions.includes('promote')))
  await visits.action('promote', stays[0])
  assert.equal((await customers.one(basic.id)).level, 'gold')
  const [again] = await visits.query({ filter: { customerId: basic.id }, controls: { $actions: true, $limit: 1 } })
  assert.equal(again.$disabledReasons.promote, 'Is gold already')
  await customers.update({ id: basic.id, level: 'basic' })
  // (each seeding goes on counting)
  const [lowest] = await customers.query({ filter: {}, controls: { $sort: { id: 1 }, $limit: 1, $select: ['id'] } })
  const early = { filter: { customerId: { $lt: lowest.id + 200 }, room: 'quiet' } }
  const theirs = await customers.query({ filter: { id: { $lt: lowest.id + 200 }, visits: { $some: { room: 'quiet' } } }, controls: { $select: ['newsletter'] } })
  const readers = theirs.filter(customer => customer.newsletter).map(({ id }) => ({ id, newsletter: true }))
  const { matched: quietStays } = await visits.countActionTarget('unsubscribe', early)
  const stopped = await visits.actionOnQuery('unsubscribe', { ...early, expectCount: quietStays })
  assert(readers.length > 0 && quietStays > theirs.length)
  assert.deepEqual([stopped.matched, stopped.processed, stopped.skipped.length], [quietStays, readers.length, theirs.length - readers.length])
  await customers.update(readers)
  console.log('actions of a table run from a view')

  await totals(page, customers, presets, shot)
  assert.deepEqual(problems.filter(p => !/400/.test(p)), [])
} finally {
  await browser?.close()
  await client.close()
  server.kill()
}
