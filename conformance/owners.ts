/**
 * The golden rows of owners (`@db.table.ownedBy`): what the TypeScript controllers answer to requests
 * of two owners, and of one who works for all, and what a write changes in the database. The rows of the
 * owners refer to each other at random, as those of an app that had no owners before could.
 *
 *   node conformance/owners.ts [--every <n>] [--seed <text>] [--out <dir>]
 *
 * The database is kept beside the answers; each request leaves it as it was.
 */
import { copyFileSync, mkdirSync, mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { syncSchema } from '@atscript/db/sync'
import type { BetterSqlite3Driver } from '@atscript/db-sqlite'
import { ALL_OWNERS, AsDbController, AsDbReadableController, ReadableController, TableController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import type { TTableLayout } from '../packages/java/src/tables.ts'
import { nestedWritesOf, type TNestedTable } from './nested-requests.ts'
import { random } from './payloads.ts'
import { relationRequests, requestsOf } from './requests.ts'
import { driverOf, openTables, sameEachTime } from './space.ts'
import { writesOf } from './write-requests.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    every: { type: 'string', default: '1' },
    seed: { type: 'string', default: 'owners' },
    out: { type: 'string', default: path.join(here, 'golden/owners') },
  },
})
process.stderr.write = (() => true) as never
sameEachTime()
const next = random(args.seed)
const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
const some = <T>(list: readonly T[], most: number): T[] =>
  list.length === 0 ? [] : [...new Set(Array.from({ length: most }, () => pick(list)))]
const chance = (of: number) => next() < of
type TRow = Record<string, any>

// ── The rows ─────────────────────────────────────────────────────────────────

mkdirSync(args.out, { recursive: true })
const file = path.join(mkdtempSync(path.join(tmpdir(), 'owners-')), 'tables.db')
const driver = driverOf(`sqlite:${file}`) as BetterSqlite3Driver
const { models, space, runtime, refused } = await openTables(path.join(here, 'owners'), driver)
if (refused.length > 0) throw new Error(refused.join('\n'))
const types = models.get('owned.as')!
const graph = dumpGraph(models, runtime) as unknown as { tables: Record<string, TTableLayout> }
await syncSchema(space, [...types.values()].filter((type: any) => runtime.db.isDbEntityType(type)) as never)

const OWNERS = ['a', 'b']
const STATES = ['open', 'paid', 'late']
const NAMES = ['Ann', 'Bea', 'Cy']
const all = (name: string) => {
  const table = space.get(types.get(name)!) as any
  return table.ownership ? table.ofAll() : table
}
const each = (count: number, row: (owner: string, i: number) => TRow) =>
  OWNERS.flatMap(tenantId => Array.from({ length: count }, (_, i) => ({ tenantId, ...row(tenantId, i) })))
/** The id of a row, now and then of another owner. */
const idOf = (letter: string, owner: string, count: number) =>
  `${letter}${chance(0.75) ? owner : pick(OWNERS)}${Math.floor(next() * count)}`

await all('Tenant').insertMany(OWNERS.map(id => ({ id, name: pick(NAMES) })))
await all('Customer').insertMany(
  each(3, (o, i) => ({ id: `c${o}${i}`, code: `c${i}`, name: pick(NAMES), ...(chance(0.6) ? { alias: pick(['ANN', 'ann', 'Bo']) } : {}) }))
)
await all('Tag').insertMany(each(3, (o, i) => ({ id: `t${o}${i}`, label: pick(NAMES) })))
await all('Invoice').insertMany(
  each(5, (o, i) => ({
    id: `i${o}${i}`, number: i, ...(chance(0.8) ? { customerId: idOf('c', o, 3) } : {}), state: pick(STATES),
    amount: Math.floor(next() * 6) * 40, ...(chance(0.5) ? { marks: some(NAMES, 2) } : {}),
  }))
)
await all('Line').insertMany(each(7, (o, i) => ({ id: `l${o}${i}`, invoiceId: idOf('i', o, 5), amount: Math.floor(next() * 5) })))
await all('InvoiceTag').insertMany(each(6, (o, i) => ({ id: `x${o}${i}`, invoiceId: idOf('i', o, 5), tagId: idOf('t', o, 3) })))
await all('Book').insertMany(
  each(4, (o, i) => ({ id: `k${o}${i}`, bookId: 1 + (i % 2), title: pick(NAMES), ...(chance(0.7) ? { invoiceId: idOf('i', o, 5) } : {}) }))
)
await all('Part').insertMany(each(3, (_, i) => ({ no: i, label: pick(NAMES) })))
await all('Use').insertMany(each(4, (o, i) => ({ id: `u${o}${i}`, partNo: i % 3 })))
await all('Note').insertMany(Array.from({ length: 5 }, (_, i) => ({ id: `n${i}`, text: pick(NAMES), ...(i ? { invoiceId: idOf('i', pick(OWNERS), 5) } : {}) })))
copyFileSync(file, path.join(args.out, 'tables.db'))
writeFileSync(path.join(args.out, 'graph.json'), `${JSON.stringify(graph)}\n`)

// ── The server ───────────────────────────────────────────────────────────────

/** Whose rows the current request is about. */
let asked: unknown
const controllers: Function[] = []
const names = Object.keys(graph.tables).map(name => name.split('#')[1]!).filter(name => name !== 'OwnedPreset')
const layoutOf = (name: string) => graph.tables[`owned.as#${name}`]!
const NOBODY = names.filter(name => !layoutOf(name).owner)
for (const name of names) {
  const layout = layoutOf(name)
  const readonly = layout.view && !layout.entry
  const Base = (readonly ? AsDbReadableController : AsDbController) as any
  const serve = (Controller: any, mount: string) => {
    Inherit()(Controller)
    ;(readonly ? ReadableController : TableController)(space.get(types.get(name)!) as never, mount)(Controller as never)
    controllers.push(Controller)
  }
  // (Moost serves no class without a name)
  const Owned = class extends Base {
    rowOwner() {
      return asked === 'all' ? ALL_OWNERS : asked
    }
    async computeEmbedding() {
      return [1]
    }
  }
  serve(Owned, name)
  // (one that says nothing: only where it need not)
  const Bare = class extends Base {
    async computeEmbedding() {
      return [1]
    }
  }
  if (NOBODY.includes(name)) serve(Bare, `bare/${name}`)
}
const app = new Moost()
const http = new MoostHttp()
app.adapter(http)
app.registerControllers(...(controllers as never[]))
await app.init()

// ── Requests ─────────────────────────────────────────────────────────────────

const NOW = 1750000000000
Date.now = () => NOW
Object.defineProperty(crypto, 'randomUUID', { value: () => '0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d', configurable: true })
const byNode = new Map(names.map(name => [layoutOf(name).node, name]))
const nested = new Map<number, TNestedTable>()
for (const name of names) {
  const layout = layoutOf(name)
  if (layout.view) continue
  const $sort = Object.fromEntries(layout.primaryKey.map(at => [at, 1]))
  const rows = JSON.parse(JSON.stringify(await all(name).findMany({ filter: {}, controls: { $sort } })))
  nested.set(layout.node, { name, layout, type: types.get(name)!, rows })
}
const baseOf = (name: string) => (layoutOf(name).entry ? byNode.get(layoutOf(name).entry!.target)! : name)

const VALUES: Record<string, unknown[]> = {
  tenantId: ['a', 'b'], owner: ['a', 'b'], whose: ['a', 'b'], bookId: [1, 2], state: STATES, name: NAMES, label: NAMES, title: NAMES, text: NAMES,
  amount: [0, 1, 2, 40, 80, 120, 200], number: [0, 1, 2, 7], no: [0, 1, 2, 7], partNo: [0, 1, 2, 7], code: ['c0', 'c1', 'c9'], alias: ['ANN', 'ann'],
  customerId: ['ca0', 'cb0', 'ca1', 'cb1', 'cx'], invoiceId: ['ia0', 'ib0', 'ia1', 'ib1', 'ix'], tagId: ['ta0', 'tb0'],
}
const valueOf = (name: string, field: string) =>
  field === 'id' ? pick(['a', 'b', ...(nested.get(layoutOf(baseOf(name)).node)?.rows ?? nested.get(layoutOf('Invoice').node)!.rows).map(row => row.id)]) : pick(VALUES[field] ?? ['x'])

function condition(name: string, deep = 2): string {
  const layout = layoutOf(name)
  const relations = (layout.relations ?? []).filter(r => r.target && byNode.has(r.target))
  if (deep > 0 && relations.length > 0 && chance(0.5)) {
    const relation = pick(relations)
    return `${relation.name}=$${pick(['some', 'none'])}(${condition(byNode.get(relation.target)!, deep - 1)})`
  }
  const field = pick(layout.columns.filter(c => ['string', 'number'].includes(c.design))).path
  const value = () => encodeURIComponent(String(valueOf(name, field)))
  return pick([() => `${field}=${value()}`, () => `${field}!=${value()}`, () => `${field}{${value()},${value()}}`, () => `!(${field}=${value()})`, () => `(${field}=${value()}^${field}=${value()})`])()
}

function readsOf(name: string): string[] {
  const layout = layoutOf(name)
  const columns = layout.columns.map(c => c.path)
  const plain = layout.columns.filter(c => ['string', 'number'].includes(c.design)).map(c => c.path)
  const relations = (layout.relations ?? []).map(r => r.name)
  const order = `$sort=${(layout.primaryKey.length > 0 ? layout.primaryKey : columns).join(',')}`
  const out = ['meta', `query?${order}`, 'pages?$size=3', 'query?$count', `query?$groupBy=${pick(plain)}&$select=${pick(plain)},count(*):n`, 'query?$select=count(*):n']
  for (let i = 0; i < 10; i++) out.push(`query?${condition(name)}&${order}`, `query?${condition(name)}&$count`, `pages?${condition(name)}&$size=2&$page=${1 + (i % 2)}`)
  for (const relation of relations) out.push(`query?$with=${relation}&${order}`, `pages?$with=${relation}(${relation === 'tags' ? '$limit=1' : '$sort=id'})&$size=2`)
  if (relations.length > 0) out.push(`query?$with=${relations.join(',')}&${order}`, `query?$with=${relations[0]}($with=invoices)&${order}`, `query?$with=${pick(relations)}(${condition(name, 0)})&${order}`)
  const base = nested.get(layoutOf(baseOf(name)).node)?.rows ?? nested.get(layoutOf('Invoice').node)!.rows
  for (const row of some(base, 8)) {
    if (layout.primaryKey.length === 1) out.push(`one/${row.id}`, `one/${row.id}?${relations.length > 0 ? `$with=${pick(relations)}` : ''}`, `meta/actions/${row.id}`)
    const given = layout.primaryKey.filter(key => row[key] !== undefined)
    // (with and without the owner in the key)
    if (given.length > 0) out.push(`one?${given.map(key => `${key}=${row[key]}`).join('&')}`, `one?${given.filter(key => key !== 'tenantId').map(key => `${key}=${row[key]}`).join('&')}`)
    if (row.code) out.push(`one?tenantId=${row.tenantId}&code=${row.code}`, `one?code=${row.code}`)
    if (row.number !== undefined) out.push(`one?number=${row.number}`, `one?tenantId=${row.tenantId}&number=${row.number}`)
  }
  return [...out, ...some([...requestsOf(layout), ...relationRequests(layout, graph.tables)], 25)]
}

function writesTo(name: string): Array<[string, string, unknown?]> {
  const base = baseOf(name)
  const { primaryKey, columns } = layoutOf(base)
  const table = nested.get(layoutOf(base).node)!
  const changeable = columns.filter(c => !primaryKey.includes(c.path) && ['string', 'number'].includes(c.design) && c.path !== 'version').map(c => c.path)
  const without = (row: TRow, ...fields: string[]) => Object.fromEntries(Object.entries(row).filter(([at]) => !fields.includes(at)))
  const key = (row: TRow) => Object.fromEntries(primaryKey.filter(at => at !== 'tenantId' || chance(0.5)).map(at => [at, row[at]]))
  const patch = () => { const at = pick(changeable); return { [at]: valueOf(base, at) } }
  const fresh = (row: TRow) => ({ ...without(row, 'version', ...(chance(0.6) ? ['tenantId'] : [])), ...(row.id ? { id: `${row.id}n` } : {}), ...(row.no === undefined ? {} : { no: 9 }), ...(row.number === undefined ? {} : { number: 9 }), ...(row.code ? { code: 'c9' } : {}) })
  const out: Array<[string, string, unknown?]> = []
  for (const row of some(table.rows, 7)) {
    out.push(['PATCH', '/', { ...key(row), ...patch() }], ['PATCH', '/', { ...key(row), ...patch(), ...patch() }])
    out.push(['PUT', '/', { ...without(row, 'tenantId'), ...patch(), ...(primaryKey.includes('tenantId') && chance(0.5) ? { tenantId: row.tenantId } : {}) }], ['PUT', '/', { ...row, ...patch() }])
    out.push(['POST', '/', fresh(row)], ['POST', '/', { ...fresh(row), ...patch() }], ['POST', '/', [fresh(row), { ...fresh(pick(table.rows)), ...patch() }]])
    out.push(['POST', '/?$onConflict=ignore', [without(row, 'tenantId'), fresh(row)]], ['PATCH', '/', some(table.rows, 3).map(one => ({ ...key(one), ...patch() }))])
    out.push(primaryKey.length === 1 ? ['DELETE', `/${row.id}`] : ['DELETE', `/?${primaryKey.map(at => `${at}=${row[at]}`).join('&')}`])
    if (primaryKey.length > 1) out.push(['DELETE', `/?no=${row.no}`])
    if (row.version !== undefined) out.push(['PATCH', '/', { ...key(row), state: 'paid', version: row.version }], ['PATCH', '/', { ...key(row), state: 'paid', version: 99 }])
    if (row.code) out.push(['PATCH', '/', { code: row.code, name: 'New' }], ['DELETE', `/?code=${row.code}`])
  }
  for (const value of ['', ' a', 'A', null, 5, 'c', {}, ['a']]) out.push(['POST', '/', { ...fresh(table.rows[0]!), tenantId: value }], ['PATCH', '/', { ...table.rows[0]!, version: undefined, tenantId: value }])
  if (base === 'Invoice') {
    const invoice = (more: TRow) => ({ id: 'in', number: 9, state: 'open', amount: 1, ...more })
    for (const o of OWNERS) {
      out.push(['POST', '/', invoice({ customer: { id: 'cn', code: 'c9', name: 'N' } })], ['POST', '/', invoice({ customer: { id: 'cn', code: 'c9', name: 'N', tenantId: o } })])
      out.push(['POST', '/', invoice({ customer: { id: 'cn', code: 'c9', name: 'N', tenant: { id: o, name: 'N' } } })], ['POST', '/', invoice({ lines: [{ id: 'ln', amount: 1 }, { id: 'lm', amount: 2, tenantId: o }] })])
      out.push(['POST', '/', invoice({ tags: [{ id: `t${o}0` }, { label: 'New' }] })], ['POST', '/', invoice({ customerId: `c${o}1`, lines: [{ id: `l${o}0`, amount: 1 }] })])
      out.push(['PATCH', '/', { id: `i${o}0`, lines: { $insert: [{ id: 'ln', amount: 1 }] } }], ['PATCH', '/', { id: 'ia0', lines: { $update: [{ id: `l${o}1`, amount: 9 }] } }])
      out.push(['PATCH', '/', { id: 'ia1', lines: { $upsert: [{ id: `l${o}2`, amount: 9 }] } }], ['PATCH', '/', { id: 'ia0', lines: { $remove: [{ id: `l${o}0` }] } }], ['PATCH', '/', { id: 'ia1', lines: { $replace: [{ id: `l${o}3`, amount: 9 }] } }])
      out.push(['PATCH', '/', { id: 'ia0', tags: { $insert: [{ id: `t${o}1` }] } }], ['PATCH', '/', { id: 'ia1', tags: { $replace: [{ id: `t${o}2`, label: 'New' }] } }], ['PATCH', '/', { id: 'ia0', tags: { $remove: [{ id: `t${o}0` }] } }])
      out.push(['PATCH', '/', { id: 'ia0', customer: { name: 'New' } }], ['PATCH', '/', { id: 'ia2', customer: { name: 'New', tenantId: o } }], ['PUT', '/', invoice({ id: `i${o}1`, lines: [{ id: 'ln', amount: 1 }], tags: [] })])
    }
  }
  if (base === 'Customer') {
    for (const o of OWNERS) {
      out.push(['POST', '/', { id: 'cn', code: 'c9', name: 'N', tenant: { id: o, name: 'N' } }], ['POST', '/', { id: 'cn', code: 'c9', name: 'N', tenant: { id: 'z', name: 'N' } }], ['POST', '/', { id: 'cn', code: 'c9', name: 'N', tenantId: o, tenant: { name: 'N' } }])
      out.push(['PUT', '/', { id: 'ca1', code: 'c9', name: 'N', tenant: { id: o, name: 'N' } }], ['PATCH', '/', { id: 'ca1', tenant: { name: 'N' } }], ['PATCH', '/', { id: 'ca1', tenant: { id: o, name: 'N' } }])
      out.push(['POST', '/', { id: 'cn', code: 'c9', name: 'N', invoices: [{ id: 'in', number: 9, state: 'open', amount: 1, lines: [{ id: 'ln', amount: 1 }] }] }], ['PATCH', '/', { id: 'ca0', invoices: { $update: [{ id: `i${o}0`, amount: 9 }] } }])
    }
  }
  if (base === 'Use') {
    for (const o of OWNERS) out.push(['POST', '/', { id: 'un', part: { no: 9, label: 'N' } }], ['POST', '/', { id: 'un', part: { tenantId: o, no: 9, label: 'N' } }], ['POST', '/', { id: 'un', partNo: 7 }], ['PATCH', '/', { id: 'ua0', partNo: 2 }], ['PATCH', '/', { id: 'ua0', partNo: 7 }], ['PATCH', '/', { id: `u${o}0`, part: { label: 'N' } }])
  }
  if (base === 'Tenant') for (const o of OWNERS) out.push(['POST', '/', { id: 'n', name: 'N', invoices: [{ id: 'in', number: 9, state: 'open', amount: 1 }] }], ['PATCH', '/', { id: o, customers: { $insert: [{ id: 'cn', code: 'c9', name: 'N' }] } }], ['PATCH', '/', { id: o, invoices: { $remove: [{ id: 'ia0' }] } }])
  return [...out, ...some(writesOf(layoutOf(base), types.get(base)!, base, 12, true) as never, 15), ...some(nestedWritesOf(table, node => nested.get(node), 60) as never, 25)] as never
}

// ── Answers ──────────────────────────────────────────────────────────────────

/** All rows of the tables. */
const dump = `${names.map(layoutOf).filter(layout => !layout.view)
  .map(layout => `SELECT '${layout.name} ' || json_object(${layout.columns.map(c => `'${c.column}', "${c.column}"`).join(', ')}) AS line FROM "${layout.name}"`)
  .join(' UNION ALL ')} ORDER BY 1`
const lines = async () => ((await driver.all(dump)) as Array<{ line: string }>).map(({ line }) => line)
const before = await lines()
class Undo extends Error {}
const adapter = all('Tenant').getAdapter()
const texts = new Map<string, number>()
const textAt = (text: string) => texts.get(text) ?? (texts.set(text, texts.size), texts.size - 1)
const tally: Record<number, number> = {}
const answers: unknown[] = []
let nth = 0

async function ask(name: string, owner: unknown, method: string, at: string, body?: unknown): Promise<void> {
  if (nth++ % Number(args.every) !== 0) return
  const mount = owner === undefined ? `bare/${name}` : name
  asked = owner
  const send = async () => {
    const response = (await http.request(`/${mount}${at}`, {
      method,
      ...(body === undefined ? {} : { body: JSON.stringify(body), headers: { 'content-type': 'application/json' } }),
    }))!
    tally[response.status] = (tally[response.status] ?? 0) + 1
    return [name, owner === undefined ? 'nobody' : owner === 'all' ? 'all' : { owner }, method, at, body ?? null, response.status, textAt(await response.text())]
  }
  if (method === 'GET') {
    answers.push(await send())
    return
  }
  try {
    await adapter.withTransaction(async () => {
      const answer = await send()
      if ((answer[5] as number) < 400) {
        const now = await lines()
        answer.push([before.filter(line => !now.includes(line)), now.filter(line => !before.includes(line))])
      }
      answers.push(answer)
      throw new Undo()
    })
  } catch (error) {
    if (!(error instanceof Undo)) throw error
  }
}

for (const name of names) {
  const layout = layoutOf(name)
  const fields = layout.owner && 'fields' in layout.owner ? layout.owner.fields.length : 0
  const ownerOf = (id: string) => (fields === 1 ? id : fields > 1 ? { tenantId: id, bookId: 1 } : { tenantId: id })
  const reads = readsOf(name)
  const writes = layout.view && !layout.entry ? [] : writesTo(name)
  for (const owner of [ownerOf('a'), 'all', ownerOf('b'), ...(fields === 0 && NOBODY.includes(name) ? [undefined] : [])]) {
    const share = owner === 'all' || owner === undefined ? 0.6 : 1
    for (const at of reads) if (chance(share)) await ask(name, owner, 'GET', `/${at}`)
    for (const [method, at, body] of writes) if (chance(share)) await ask(name, owner, method, at.replace(/^\/(?=\?|$)/, ''), body)
  }
  // (what is no owner, or one of nobody)
  for (const owner of ['', ' a', 'a ', '\ud800', null, true, 5, {}, [], ['a'], { tenantId: '' }, { tenantId: 'a', bookId: null }, { tenantId: 'a', other: 1 }, { bookId: 1 }, { tenantId: 'a', bookId: 1.5 }, 'zzz']) {
    for (const at of ['query?$count', 'meta', ...(layout.primaryKey.length === 1 ? ['one/ia0'] : [])]) await ask(name, owner, 'GET', `/${at}`)
  }
}
writeFileSync(
  path.join(args.out, 'owners.json'),
  `{"now":${NOW},"dump":${JSON.stringify(dump)},\n"texts":[\n${[...texts.keys()].map(text => JSON.stringify(text)).join(',\n')}\n],"answers":[\n${answers.map(one => JSON.stringify(one)).join(',\n')}\n]}\n`
)
process.stdout.write(`${names.length} tables, ${answers.length} requests: ${JSON.stringify(tally)}\n`)
process.exit(0)
