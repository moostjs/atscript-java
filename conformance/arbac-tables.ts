/**
 * The golden access to tables: what the ARBAC controllers of TypeScript answer to users with random
 * roles, some with a credential that narrows them, and what a write changes in the database.
 *
 *   node conformance/arbac-tables.ts [--cases <n>] [--seed <text>] [--out <dir>]
 *
 * The database is that of `sqlite.ts`; each request leaves it as it was.
 */
import { copyFileSync, mkdtempSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { parseArgs } from 'node:util'

import type { TDbScope } from '@aooth/arbac'
import { TABLE_META_ACTIONS, TABLE_READ_ACTIONS, TABLE_WRITE_ACTIONS } from '@aooth/arbac'
import type { TArbacRole } from '@aooth/arbac-core'
import {
  arbacAuthorizeInterceptor,
  ArbacResource,
  ArbacUserProvider,
  ArbacUserProviderToken,
  AsArbacDbController,
  AsArbacDbReadableController,
  MoostArbac,
} from '@aooth/arbac-moost'
import { BetterSqlite3Driver } from '@atscript/db-sqlite'
import { ReadableController, TableController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { createProvideRegistry, createReplaceRegistry, Inherit, Moost } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import type { TTableLayout } from '../packages/java/src/tables.ts'
import { aggregateRequests } from './aggregate-requests.ts'
import { nestedWritesOf, type TNestedTable } from './nested-requests.ts'
import { random } from './payloads.ts'
import { geoRequests, hostRequests, relationRequests, requestsOf, searchRequests } from './requests.ts'
import { openTables } from './space.ts'
import { writesOf } from './write-requests.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    cases: { type: 'string', default: '80' },
    seed: { type: 'string', default: 'arbac' },
    out: { type: 'string', default: path.join(here, 'golden/sqlite') },
  },
})
process.stderr.write = (() => true) as never
const next = random(args.seed)
const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
const some = <T>(list: readonly T[], most: number): T[] =>
  list.length === 0 ? [] : [...new Set(Array.from({ length: 1 + Math.floor(next() * most) }, () => pick(list)))]
const chance = (of: number) => next() < of

const TABLES = [
  'library.as#Author', 'library.as#Book', 'library.as#Tag', 'library.as#BookTag', 'library.as#Shelf', 'library.as#Copy',
  'shop.as#Customer', 'shop.as#Stock', 'orders.as#Team', 'orders.as#Task', 'views.as#Agent', 'views.as#Ticket', 'views.as#TicketRow',
  'views.as#AgentLoad', 'search.as#Article', 'search.as#Writer', 'places.as#Place', 'limits.as#Tank', 'limits.as#Crew', 'limits.as#Hand',
]

// ── The server ───────────────────────────────────────────────────────────────

const file = path.join(mkdtempSync(path.join(tmpdir(), 'arbac-')), 'tables.db')
copyFileSync(path.join(here, 'golden/sqlite/tables.db'), file)
const driver = new BetterSqlite3Driver(file)
const { models, space, runtime } = await openTables(path.join(here, 'tables'), driver)
const graph = dumpGraph(models, runtime) as unknown as { tables: Record<string, TTableLayout> }
const typeOf = (name: string) => {
  const [at, type] = name.split('#') as [string, string]
  return models.get(at)!.get(type)! as any
}

type TClaims = { roles?: string[]; attrs?: Record<string, unknown>; allowUnheldRoles?: boolean }
let user: { roles: string[]; attrs: Record<string, unknown> }
let claims: TClaims | undefined
class Users extends ArbacUserProvider {
  getUserId = () => 'u'
  getRoles = () => user.roles
  getAttrs = () => user.attrs
  getAttenuation = () => claims
}
let arbac = new MoostArbac<Record<string, unknown>, TDbScope>()
/** (the roles of each case are others) */
const current = new Proxy({} as MoostArbac<object, object>, { get: (_, key) => (typeof (arbac as any)[key] === 'function' ? (arbac as any)[key].bind(arbac) : (arbac as any)[key]) })

type TRow = Record<string, unknown>
const valueAt = (row: TRow, at: string) => at.split('.').reduce<any>((value, key) => value?.[key], row) ?? null
const mounts = new Map<string, string>()
const controllers: Function[] = []
for (const name of TABLES) {
  const layout = graph.tables[name]!
  const readonly = layout.view && !layout.entry
  const Base = (readonly ? AsArbacDbReadableController : AsArbacDbController) as any
  const Controller = class extends Base {
    computeHost(rows: TRow[], { fields }: { fields: ReadonlySet<string> }) {
      for (const row of rows) for (const field of fields) row[field] = structuredClone(layout.host![field]!.map(input => valueAt(row, input)))
    }
  }
  const mount = name.split('#')[1]!
  Inherit()(Controller)
  ArbacResource(mount)(Controller)
  ;(readonly ? ReadableController : TableController)(space.get(typeOf(name)), mount)(Controller as never)
  mounts.set(name, mount)
  controllers.push(Controller)
}
const app = new Moost()
app.setReplaceRegistry(createReplaceRegistry([ArbacUserProviderToken, Users as never]))
app.setProvideRegistry(createProvideRegistry([Users, () => new Users()], [MoostArbac, () => current]))
app.applyGlobalInterceptors(arbacAuthorizeInterceptor)
const http = new MoostHttp()
app.adapter(http)
app.registerControllers(...(controllers as never[]))
await app.init()

// ── Roles ────────────────────────────────────────────────────────────────────

const byNode = new Map(Object.entries(graph.tables).map(([name, layout]) => [layout.node, name]))

const VALUES: Record<string, unknown[]> = { number: [0, 1, 3, 5, 20, 1000], decimal: ['0', '5', '12.50'], long: ['5', '0'], boolean: [true, false], string: ['Ann', 'a b', 'open', 'gold', 'w1', 'nl', 'NL', 'x'] }

/** A condition on the rows of a table that some meet. */
function condition(name: string, deep = true): TRow {
  const layout = graph.tables[name]!
  const columns = layout.columns.filter(c => VALUES[c.design] && !c.encrypted && !c.writeOnly)
  const one = (): TRow => {
    const column = pick(columns)
    const value = () => pick(VALUES[column.design]!)
    return pick([
      () => ({ [column.path]: value() }),
      () => ({ [column.path]: { $ne: value() } }),
      () => ({ [column.path]: { $ne: value() } }),
      () => ({ [column.path]: { $in: [value(), value(), value()] } }),
      () => ({ [column.path]: { $exists: chance(0.7) } }),
      ...(column.design === 'number' ? [() => ({ [column.path]: { $gte: value() } }), () => ({ [column.path]: { $lt: 20 } })] : []),
    ])()
  }
  const relations = (layout.relations ?? []).filter(r => byNode.has(r.target))
  return pick([
    one,
    one,
    () => ({ $or: [one(), one()] }),
    () => ({ $and: [one(), { $not: one() }] }),
    ...(deep && relations.length > 0
      ? [() => {
          const relation = pick(relations)
          return { [relation.name]: { [pick(['$some', '$none'])]: condition(byNode.get(relation.target)!, false) } }
        }]
      : []),
  ])()
}

function scope(name: string, depth = 0): TDbScope {
  const layout = graph.tables[name]!
  const columns = layout.columns.map(c => c.path)
  const relations = (layout.relations ?? []).filter(r => TABLES.includes(byNode.get(r.target) ?? ''))
  const names = relations.map(r => r.name)
  const paths = [...columns, ...(layout.objects ?? []).map(o => o.path), ...(layout.inside ?? []).slice(0, 4), ...names, ...Object.keys(layout.host ?? {})]
  const out: TDbScope = {}
  if (chance(0.55)) out.filter = condition(name)
  if (chance(0.2)) out.check = chance(0.3) ? {} : condition(name)
  if (chance(0.55)) {
    const shown = chance(0.35) ? 1 : 0
    // (the fields that say which row it is are shown anyway; hidden from related rows, TypeScript refuses to load those, as it does
    // when the fields that are shown name a relation: that is rare here)
    const hidable = paths.filter(p => !layout.primaryKey.includes(p) && !layout.preferredId.includes(p))
    out.projection = Object.fromEntries((shown ? some(chance(0.2) ? paths : paths.filter(p => !names.includes(p)), 8) : some(hidable, 3)).map(p => [p, shown]))
  }
  /** The columns and relations of the rows a relation leads to. */
  const behind = (relation: string) => {
    const target = graph.tables[byNode.get(relations.find(one => one.name === relation)!.target)!]!
    return { columns: target.columns.map(c => c.path), names: (target.relations ?? []).map(r => r.name) }
  }
  if (chance(0.3)) {
    const written = some(paths, 6)
    out.allowedFields = written
    if (names.length > 0 && chance(0.15)) {
      const relation = pick(names)
      written.push(`${relation}.${pick(behind(relation).columns)}`)
    }
  }
  if (chance(0.2)) {
    const field = pick(layout.columns.filter(c => VALUES[c.design] && !c.key))
    const inside = layout.columns.filter(c => VALUES[c.design] && !c.key && c.path.includes('.'))
    const another = inside.length > 0 && chance(0.4) ? pick(inside) : undefined
    if (field) out.set = { [field.path]: pick(VALUES[field.design]!), ...(another && { [another.path]: pick(VALUES[another.design]!) }) }
  }
  if (chance(0.3)) {
    const controls: Record<string, boolean | string[]> = {}
    for (const c of some(['$groupBy', '$with', '$search', '$sort', '$select', '$limit', '$having', '$from', '$count', '$page'], 2))
      controls[c] = c === '$groupBy' && chance(0.6) ? some(columns, 5) : c === '$with' && names.length > 0 && chance(0.6) ? some(names, 2) : false
    out.controls = controls
  }
  if (names.length > 0 && chance(0.4)) {
    const nested = some(names, 2)
    out.nestedWrites = nested
    for (const name of [...nested]) nested.push(...some(behind(name).names, 1).filter(() => chance(0.6)).map(next => `${name}.${next}`))
  }
  const fields = (layout.writes?.foreignKeys ?? []).flatMap(fk => fk.fields)
  if (fields.length > 0 && chance(0.3)) out.checkRefs = chance(0.5) ? true : some(fields, 2)
  if (depth < 2 && names.length > 0 && chance(0.35)) {
    out.with = Object.fromEntries(some(names, 2).map(r => [r, scope(byNode.get(relations.find(one => one.name === r)!.target)!, depth + 1)]))
  }
  return out
}

interface TGivenRule { resource: string; action: string; effect?: 'deny'; scope?: TDbScope; group?: string }

function rulesOf(name: string): TGivenRule[] {
  const resource = mounts.get(name)!
  const given = () => (chance(0.2) ? {} : { scope: scope(name), ...(chance(0.15) ? { group: pick(['a', 'b']) } : {}) })
  const rules = (actions: readonly string[]) => {
    const one = given()
    return actions.map(action => ({ resource, action, ...one }))
  }
  return [
    ...(chance(0.92) ? rules(TABLE_READ_ACTIONS) : chance(0.5) ? rules(TABLE_META_ACTIONS) : []),
    ...(chance(0.85) ? rules(TABLE_WRITE_ACTIONS) : chance(0.5) ? rules(some(TABLE_WRITE_ACTIONS, 2)) : []),
    ...(chance(0.06) ? [{ resource, action: pick([...TABLE_READ_ACTIONS, ...TABLE_WRITE_ACTIONS]), effect: 'deny' as const }] : []),
  ]
}

// ── Requests ─────────────────────────────────────────────────────────────────

/** Rows as a client sends them, for the requests that write. */
const known = async (name: string): Promise<TRow[]> => {
  const layout = graph.tables[name]!
  if (layout.view) return []
  const $sort = Object.fromEntries((layout.primaryKey.length > 0 ? layout.primaryKey : [layout.columns[0]!.path]).map(at => [at, 1]))
  return JSON.parse(JSON.stringify(await space.get(typeOf(name)).findMany({ filter: {}, controls: { $sort } })))
}
const NOW = 1750000000000
Date.now = () => NOW
Object.defineProperty(crypto, 'randomUUID', { value: () => '0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d', configurable: true })

const nestedTables = new Map<number, TNestedTable>()
for (const [name, layout] of Object.entries(graph.tables)) {
  if (!layout.view) nestedTables.set(layout.node, { name, layout, type: typeOf(name), rows: await known(name) })
}
const reads = new Map<string, string[]>()
const writes = new Map<string, Array<[string, string, unknown?]>>()
for (const name of TABLES) {
  const layout = graph.tables[name]!
  reads.set(name, [
    ...requestsOf(layout), ...searchRequests(layout).filter((_, i) => i % 5 === 0), ...geoRequests(layout).filter((_, i) => i % 3 === 0), ...hostRequests(layout),
    ...relationRequests(layout, graph.tables), ...aggregateRequests(name, layout, 60).filter((_, i) => i % 2 === 0),
  ])
  const base = layout.entry ? byNode.get(layout.entry.target)! : name
  if (layout.view && !layout.entry) continue
  writes.set(name, [...writesOf(graph.tables[base]!, typeOf(base), base, 12, true), ...nestedWritesOf(nestedTables.get(graph.tables[base]!.node)!, node => nestedTables.get(node), 40)] as never)
}
/** Requests that rows answer to as they are: most made for another purpose are refused. */
function plain(name: string): string[] {
  const layout = graph.tables[name]!
  const columns = layout.columns.map(c => c.path)
  const names = (layout.relations ?? []).map(r => r.name)
  const out = ['query', 'pages?$size=5', 'query?$count', `query?$select=${some(columns, 4).join(',')}`, `query?$select=-${pick(columns)}`, `pages?$sort=${pick(columns)}&$size=4`, `query?$sort=-${pick(columns)}&$limit=7`, `query?${pick(columns)}!=null`]
  if (names.length > 0) out.push(`query?$with=${pick(names)}`, `query?$with=${names.join(',')}&$limit=3`, `query?${pick(names)}=$some(id!=null)`, `query?${pick(names)}=$none(id=1)`)
  out.push(`query?$groupBy=${pick(columns)}&$select=${pick(columns)},count(*):n`, 'query?$select=count(*):n')
  for (const i of [1, 2, 3, 5, 8]) out.push(`one/${i}`)
  for (const row of some(nestedTables.get(layout.node)?.rows ?? [], 4)) out.push(`one?${layout.primaryKey.map(key => `${key}=${encodeURIComponent(String(row[key]))}`).join('&')}`)
  return out
}
/** Writes to rows there are. */
function own(name: string): Array<[string, string, unknown?]> {
  const layout = graph.tables[name]!
  const base = layout.entry ? byNode.get(layout.entry.target)! : name
  const { primaryKey, columns } = graph.tables[base]!
  const rows = nestedTables.get(graph.tables[base]!.node)!.rows
  const key = (row: TRow) => Object.fromEntries(primaryKey.map(at => [at, row[at]]))
  const changeable = columns.filter(c => !c.path.includes('.') && !primaryKey.includes(c.path) && VALUES[c.design])
  const out: Array<[string, string, unknown?]> = []
  for (let i = 0; i < 3; i++) {
    const column = pick(changeable)
    if (!column) break
    const patch = { [column.path]: pick(VALUES[column.design]!) }
    out.push(['PATCH', '/', { ...key(pick(rows)), ...patch }], ['PATCH', '/', some(rows, 4).map(row => ({ ...key(row), ...patch }))])
    out.push(['PUT', '/', { ...pick(rows), ...patch }])
  }
  // (on a field with a limit they need the right to read it)
  const limited = columns.filter(c => c.design === 'number' && !primaryKey.includes(c.path) && !c.path.includes('.'))
  for (let i = 0; i < 3 && limited.length > 0; i++) out.push(['PATCH', '/', { ...key(pick(rows)), [pick(limited).path]: pick([{ $inc: 1 }, { $dec: 1 }, { $inc: 1000 }, { $mul: -5 }]) }])
  const row = pick(rows)
  const { [primaryKey[0]!]: _, ...fresh } = row
  out.push(['POST', '/', fresh], ['POST', '/', row], ['POST', '/?$onConflict=ignore', [row, { ...pick(rows) }]])
  out.push(['DELETE', primaryKey.length === 1 ? `/${encodeURIComponent(String(row[primaryKey[0]!]))}` : `/?${primaryKey.map(at => `${at}=${encodeURIComponent(String(row[at]))}`).join('&')}`])
  return out
}

/** Tables with objects whose fields are columns of their own, and with a value the server puts into one. */
const PARTLY = TABLES.filter(name => !graph.tables[name]!.view && graph.tables[name]!.columns.some(c => c.path.includes('.') && !c.key))
function partlyWritten(name: string): TDbScope {
  const columns = graph.tables[name]!.columns.filter(c => !c.key)
  const inside = columns.filter(c => c.path.includes('.'))
  const top = pick(inside).path.split('.')[0]!
  const below = inside.filter(c => c.path.startsWith(`${top}.`))
  const settable = below.filter(c => VALUES[c.design])
  const pinned = settable.length > 0 && chance(0.7) ? pick(settable) : undefined
  return {
    allowedFields: [...new Set([...some(columns.map(c => c.path), 4), pick(below).path, ...(chance(0.4) ? [pick(below).path.split('.').slice(0, -1).join('.')] : [])])],
    ...(pinned && { set: { [pinned.path]: pick(VALUES[pinned.design]!) } }),
  }
}
/** Rows whose objects are left out, null, empty, sent in part or whole, alone and together. */
function partlySent(name: string): Array<[string, string, unknown?]> {
  const layout = graph.tables[name]!
  const rows = nestedTables.get(layout.node)!.rows
  const objects = [...new Set(layout.columns.filter(c => c.path.includes('.')).map(c => c.path.split('.')[0]!))]
  const sent = () => {
    const other = structuredClone(pick(rows))
    const row: TRow = { ...other, ...Object.fromEntries(layout.primaryKey.map(at => [at, pick(rows)[at]])) }
    for (const at of objects) {
      const value = row[at] as TRow | null | undefined
      const how = next()
      if (how < 0.25) delete row[at]
      else if (how < 0.35) row[at] = null
      else if (how < 0.45) row[at] = {}
      else if (how < 0.8 && value) for (const key of some(Object.keys(value), 2)) delete value[key]
    }
    return row
  }
  return Array.from({ length: 24 }, (_, i) => (i % 6 === 5 ? ['PATCH', '/', sent()] : ['PUT', '/', i % 2 ? sent() : [sent(), sent()]]))
}

const quoted = (layout: TTableLayout) => `${layout.schema ? `"${layout.schema}".` : ''}"${layout.name}"`
/** All rows of the tables, but for what the database fills in by itself. */
const dump = `${TABLES.map(name => graph.tables[name]!)
  .filter(layout => !layout.view)
  .map(layout => {
    const kept = layout.columns.filter(c => c.default !== 'now' && !(c.default === 'uuid' && c.native)).map(c => `'${c.column}', "${c.column}"`)
    return `SELECT '${layout.name} ' || json_object(${kept.join(', ')}) AS line FROM ${quoted(layout)}`
  })
  .join(' UNION ALL ')} ORDER BY 1`
const lines = async () => ((await driver.all(dump)) as Array<{ line: string }>).map(({ line }) => line)
const before = await lines()
class Undo extends Error {}
const adapter = space.get(typeOf(TABLES[0]!)).getAdapter()

const texts = new Map<string, number>()
const textAt = (text: string) => texts.get(text) ?? (texts.set(text, texts.size), texts.size - 1)
let requests = 0
const tally: Record<number, number> = {}
const cases = []
for (let n = 0; n < Number(args.cases) * 1.25; n++) {
  const partly = n >= Number(args.cases) ? pick(PARTLY) : undefined
  const asked = partly ? [partly] : some(TABLES, 3)
  // (what the tables around them allow matters as well)
  const near = [...new Set(asked.flatMap(name => [name, ...(graph.tables[name]!.relations ?? []).map(r => byNode.get(r.target)!)]))].filter(name => TABLES.includes(name))
  const roles = Array.from({ length: 1 + Math.floor(next() * 3) }, (_, i) => ({ id: `r${i}`, rules: near.flatMap(name => (i === 0 || chance(0.5) ? rulesOf(name) : [])) }))
  if (partly) roles.splice(0, 9, { id: 'r0', rules: [...TABLE_WRITE_ACTIONS].map(action => ({ resource: mounts.get(partly)!, action, scope: undefined as TDbScope | undefined })) })
  if (partly) {
    const one = partlyWritten(partly)
    for (const rule of roles[0]!.rules) rule.scope = one
  }
  user = { roles: partly || chance(0.8) ? roles.map(r => r.id) : some(roles, 2).map(r => r.id), attrs: { group: pick(['a', 'b']) } }
  claims = !partly && chance(0.25)
    ? { ...(chance(0.7) ? { roles: some(roles, 2).map(r => r.id) } : {}), ...(chance(0.5) ? { attrs: { group: pick(['a', 'b']) } } : {}), ...(chance(0.3) ? { allowUnheldRoles: true } : {}) }
    : undefined
  arbac = new MoostArbac()
  for (const role of roles) {
    arbac.registerRole({
      id: role.id,
      rules: role.rules.map(({ scope: s, group, ...rule }) =>
        rule.effect ? rule : { ...rule, ...(s || group ? { scope: (attrs: Record<string, unknown>) => (group && group !== attrs.group ? null : structuredClone(s ?? {})) } : {}) }),
    } as TArbacRole<Record<string, unknown>, TDbScope>)
  }
  const answers: unknown[] = []
  const ask = async (name: string, method: string, at: string, body?: unknown) => {
    const response = (await http.request(`/${mounts.get(name)}${at}`, {
      method,
      ...(body === undefined ? {} : { body: JSON.stringify(body), headers: { 'content-type': 'application/json' } }),
    }))!
    requests++
    tally[response.status] = (tally[response.status] ?? 0) + 1
    return [name, method, at, body ?? null, response.status, textAt(await response.text())]
  }
  for (const name of asked) {
    answers.push(await ask(name, 'GET', '/meta'))
    for (const at of [...plain(name), ...some(reads.get(name)!, 25)]) answers.push(await ask(name, 'GET', `/${at}`))
    if (!writes.has(name)) continue
    for (const [method, at, body] of partly ? partlySent(name) : [...own(name), ...some(writes.get(name)!, 20)]) {
      try {
        await adapter.withTransaction(async () => {
          await driver.all('UPDATE sqlite_sequence SET seq = 1000 RETURNING name')
          const answer = await ask(name, method, at.replace(/^\/(?=\?|$)/, ''), body)
          if ((answer[4] as number) < 400) {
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
  }
  cases.push({ roles, user, claims, answers })
}
writeFileSync(
  path.join(args.out, 'arbac.json'),
  `{"now":${NOW},"dump":${JSON.stringify(dump)},"mounts":${JSON.stringify(Object.fromEntries(mounts))},\n"texts":[\n${[...texts.keys()].map(text => JSON.stringify(text)).join(',\n')}\n],"cases":[\n${cases.map(one => JSON.stringify(one)).join(',\n')}\n]}\n`
)
process.stdout.write(`${mounts.size} tables, ${requests} requests of ${cases.length} cases: ${JSON.stringify(tally)}\n`)
process.exit(0)
