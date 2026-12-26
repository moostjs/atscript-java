/**
 * The golden writes: what the TypeScript controller of every table answers to POST, PUT, PATCH and
 * DELETE, and what it does to the database. The database is a recorder; or, with `--database`, a
 * real one that each request leaves as it was: then the rows after the request are recorded.
 *
 *   node conformance/writes.ts [--root <dir>] [--out <dir>] [--count <n>] [--nested <n>] [--database <url> [--part <i>/<n>]]
 */
import { mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { MssqlDriver } from '@atscript/db-mssql'
import { Mysql2Driver } from '@atscript/db-mysql'
import { BetterSqlite3Driver } from '@atscript/db-sqlite'
import { AsDbController, TableController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import type { TTableLayout } from '../packages/java/src/tables.ts'
import { sealed } from './encryption.ts'
import { fill } from './fill.ts'
import { nestedWritesOf, type TNestedTable } from './nested-requests.ts'
import { rowsOf } from './requests.ts'
import { driverOf, Mongo, openTables, sameEachTime } from './space.ts'
import { traceOf } from './mongo-trace.ts'
import { validValues, writesOf } from './write-requests.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    root: { type: 'string', default: path.join(here, 'tables') },
    out: { type: 'string', default: path.join(here, 'golden/tables') },
    count: { type: 'string', default: '12' },
    nested: { type: 'string', default: '40' },
    // (conformance/live.ts gives it so: every user of the computer can read the arguments of a program)
    database: { type: 'string', default: process.env.LIVE_DATABASE },
    part: { type: 'string', default: '0/1' },
    // One of so many requests only
    every: { type: 'string', default: '1' },
  },
})

/** The time and the id of everything the server fills in. */
const NOW = 1750000000000
const UUID = '0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d'
// (the framework logs each failure of a request)
process.stderr.write = (() => true) as never

// ── The recorder ────────────────────────────────────────────────────────────

interface TStatement {
  sql: string
  params: unknown[]
  /** What the database answers. */
  rows?: Array<Record<string, unknown>>
  changed?: number
}
let statements: TStatement[] = []
type TRow = Record<string, unknown>
/** The one stored row of each table that has any, by the table's name in SQL. */
let stored = new Map<string, TRow>()
const rowOf = (sql: string) => stored.get(/(?:FROM|INTO|^UPDATE) ("\S+")/.exec(sql)?.[1] ?? '')
let made = 0

function returned(sql: string, params: unknown[]): Array<Record<string, unknown>> {
  const names = / RETURNING (.*)$/.exec(sql)?.[1]?.slice(1, -1).split('", "')
  if (!names) return []
  const none = / SELECT FROM generate_series\(1, (\d+)\)/.exec(sql)
  if (none) {
    return Array.from({ length: Number(none[1]) }, () => Object.fromEntries(names.map(name => [name, 1001 + made++])))
  }
  const [, list, values] = /^INSERT INTO .*? \((.*?)\) VALUES (.*?)(?: ON CONFLICT| RETURNING)/.exec(sql)!
  const columns = list!.slice(1, -1).split('", "')
  return values!.slice(1, -1).split('), (').map(tuple => {
    const marks = tuple.split(', ')
    const given = Object.fromEntries(
      columns.map((name, i) => [name, marks[i] === 'DEFAULT' ? undefined : params[Number(marks[i]!.slice(1)) - 1]])
    )
    // (what the database makes itself: any value will do for either side)
    return Object.fromEntries(names.map(name => [name, given[name] ?? 1001 + made++]))
  })
}

const run = async (sql: string, params: unknown[] = []) => {
  const insert = sql.startsWith('INSERT')
  if (!insert && !/^(UPDATE|DELETE)/.test(sql)) return { affectedRows: 0, rows: [] }
  const rows = insert ? returned(sql, params) : []
  const changed = insert ? rows.length : rowOf(sql) ? 1 : 0
  statements.push({ sql, params: [...params], ...(insert ? { rows } : { changed }) })
  return { affectedRows: changed, rows }
}
const all = async (sql: string) => {
  const row = /\bpg_/.test(sql) ? undefined : rowOf(sql)
  return sql.startsWith('SELECT COUNT(*)') ? [{ cnt: row ? 1 : 0 }] : row ? [{ ...row }] : []
}
const connection = {
  run,
  all,
  get: async (sql: string) => (await all(sql))[0] ?? null,
  exec: async () => {},
  release: () => {},
}
const recorder = { ...connection, getConnection: async () => connection }

// ── The server ──────────────────────────────────────────────────────────────

const driver = args.database ? driverOf(args.database) : recorder
const sqlite = driver instanceof BetterSqlite3Driver
const mysql = driver instanceof Mysql2Driver
const mssql = driver instanceof MssqlDriver
const trace = driver instanceof Mongo ? await traceOf(driver) : undefined
const { models, space, runtime } = await openTables(args.root, driver)
const graph = dumpGraph(models, runtime) as unknown as { tables: Record<string, TTableLayout> }
const mounts = new Map<string, string>()
const controllers: Function[] = []
for (const [name, layout] of Object.entries(graph.tables)) {
  if (layout.view && !layout.entry) continue
  const [file, type] = name.split('#') as [string, string]
  const Controller = class extends AsDbController<any> {
    computeHost() {}
  }
  Inherit()(Controller)
  TableController(space.get(models.get(file)!.get(type)!), `w${mounts.size}`)(Controller as never)
  mounts.set(name, `w${mounts.size}`)
  controllers.push(Controller)
}
const app = new Moost()
const http = new MoostHttp()
app.adapter(http)
app.registerControllers(...(controllers as never[]))
await app.init()

if (args.database) {
  sameEachTime()
  await fill(driver as never, space, models)
  await trace?.start()
}
Date.now = () => NOW
Object.defineProperty(crypto, 'randomUUID', { value: () => UUID, configurable: true })

class Undo extends Error {}

const quoted = (layout: TTableLayout) =>
  `${layout.schema ? `"${layout.schema}".` : ''}"${layout.name}"`.replaceAll('"', mysql ? '`' : '"')

/**
 * MySQL: no transaction takes a counter back, so ids to come are told by their size and compared by
 * their order. The statements that set the counters, by the table's name in SQL.
 */
const counters = new Map(
  Object.values(graph.tables)
    .filter(layout => mysql && !layout.view && layout.columns.some(c => c.default === 'increment'))
    .map((layout, i) => [quoted(layout), `ALTER TABLE ${quoted(layout)} AUTO_INCREMENT = ${(400 + i) * 1_000_000}`])
)
for (const sql of counters.values()) await (driver as Mysql2Driver).exec(sql)
/** A row with such an id moves the counter past all others, even when it is taken back. */
const LARGE_ID = /"id":\d{9,}/

/** All rows of the tables, but for what the database fills in by itself: that is never the same twice. */
function dumpOf(layouts: TTableLayout[]): string {
  const parts = layouts.map(layout => {
    const filled = (c: TTableLayout['columns'][number]) => c.default === 'now' || (c.default === 'uuid' && c.native)
    if (sqlite) {
      const kept = layout.columns.filter(c => !filled(c)).map(c => `'${c.column}', "${c.column}"`)
      return `SELECT '${layout.name} ' || json_object(${kept.join(', ')}) AS line FROM ${quoted(layout)}`
    }
    if (mysql) {
      const kept = layout.columns.filter(c => !filled(c)).map(c => `'${c.column}', \`${c.column}\``)
      // (MariaDB joins no texts of several collations)
      return `SELECT CONVERT(CONCAT('${layout.name} ', JSON_OBJECT(${kept.join(', ')})) USING utf8mb4) COLLATE utf8mb4_bin AS line FROM ${quoted(layout)}`
    }
    if (mssql) {
      // (a point is no value of JSON there)
      const kept = layout.columns.filter(c => !filled(c)).map(c => (c.sql === 'GEOGRAPHY' ? `t."${c.column}".ToString() AS "${c.column}"` : `t."${c.column}"`))
      return `SELECT CONCAT('${layout.name} ', (SELECT ${kept.join(', ')} FOR JSON PATH, INCLUDE_NULL_VALUES, WITHOUT_ARRAY_WRAPPER)) AS line FROM ${quoted(layout)} t`
    }
    const own = layout.columns.filter(filled).map(c => `'${c.column}'`)
    const less = own.length > 0 ? ` - ARRAY[${own.join(', ')}]::text[]` : ''
    return `SELECT '${layout.name} ' || (to_jsonb(t)${less})::text AS line FROM ${quoted(layout)} t`
  })
  return `${parts.join(' UNION ALL ')} ORDER BY 1`
}

const typeOf = (name: string) => {
  const [file, type] = name.split('#') as [string, string]
  return models.get(file)!.get(type)!
}
const byNode = new Map(Object.entries(graph.tables).map(([name, layout]) => [layout.node, name]))
/** The table a view writes to. */
const written = (name: string) => byNode.get(graph.tables[name]!.entry?.target ?? -1) ?? name

/** A table and all that its rows are related to, directly or not. */
function around(name: string): string[] {
  const out = [name]
  for (const at of out) {
    for (const { target, via } of graph.tables[at]!.relations ?? []) {
      for (const node of via ? [target, via.target] : [target]) {
        const next = byNode.get(node)
        if (next && !out.includes(next)) out.push(next)
      }
    }
  }
  return out
}

/** For the recorder: one row of each table, all related to each other. */
const recorded = new Map<string, TRow>()
if (!args.database) {
  for (const [name, layout] of Object.entries(graph.tables)) {
    const [row] = rowsOf(layout, new Set())
    for (const at of layout.writes?.arrays ?? []) {
      const column = layout.columns.find(column => column.path === at)
      if (column) row![column.column] = validValues(space.get(typeOf(name)).flatMap.get(at), at).at(-1)
    }
    for (const { path: at, column, design, sql, encrypted } of layout.columns) {
      const type = space.get(typeOf(name)).flatMap.get(at)
      if (encrypted) {
        row![column] = sealed(validValues(type, at)[0])
        continue
      }
      if (design === 'number' && /^BIGINT/.test(sql)) row![column] = 1
      if (design === 'string' && !type.validator().validate(row![column], true)) row![column] = validValues(type, at)[0]
    }
    recorded.set(name, row!)
  }
  const columnOf = (name: string, field: string) => graph.tables[name]!.columns.find(column => column.path === field)?.column
  const join = (from: string, fields: string[], to: string, others: string[]) =>
    fields.forEach((field, i) => {
      const [here, there] = [columnOf(from, field), columnOf(to, others[i]!)]
      if (here && there) recorded.get(from)![here] = recorded.get(to)![there]
    })
  for (const [name, layout] of Object.entries(graph.tables)) {
    for (const { direction, target, local, remote, via } of layout.relations ?? []) {
      const [other, between] = [byNode.get(target), via && byNode.get(via.target)]
      if (!other || other === name) continue
      if (direction === 'to') join(name, local, other, remote)
      if (direction === 'from') join(other, remote, name, local)
      if (between) join(between, via!.local, name, local), join(between, via!.remote, other, remote)
    }
  }
}

/** The rows requests are made about. */
async function known(name: string): Promise<TRow[]> {
  const layout = graph.tables[name]!
  if (layout.view) return []
  const row = recorded.get(name)
  if (row) return [Object.fromEntries(layout.columns.filter(c => row[c.column] != null).map(c => [c.path, row[c.column]]))]
  const $sort = Object.fromEntries((layout.primaryKey.length > 0 ? layout.primaryKey : [layout.columns[0]!.path]).map(at => [at, 1]))
  return JSON.parse(JSON.stringify(await space.get(typeOf(name)).findMany({ filter: {}, controls: { $sort } })))
}
const nestedTables = new Map<number, TNestedTable>()
for (const [name, layout] of Object.entries(graph.tables)) {
  if (!mounts.has(name)) continue
  nestedTables.set(layout.node, { name, layout, type: typeOf(name), rows: await known(name) })
}

/** The answers and statements, each once: they are the same for many requests. */
const texts = new Map<string, number>()
const textAt = (text: string) => texts.get(text) ?? (texts.set(text, texts.size), texts.size - 1)
const writes: Record<string, unknown> = {}
let requests = 0
let nth = 0
// (a database for each part: they do not wait for each other then)
const [part, parts] = args.part.split('/').map(Number) as [number, number]
for (const [name, mount] of [...mounts].filter((_, i) => i % parts === part)) {
  const { own } = graph.tables[name]!.entry ?? {}
  const base = written(name)
  const layout = graph.tables[base]!
  const tables = around(base)
  const answers: unknown[] = []
  const adapter = space.get(typeOf(base)).getAdapter()
  const dump = trace ? '' : dumpOf(tables.map(at => graph.tables[at]!).filter(at => !at.view))
  const all = async (sql: string) => (sqlite ? driver.all(sql) : adapter._exec().all(sql))
  const lines = async () => (await all(dump)).map((line: any) => line.line) as string[]
  const before = args.database && !trace ? await lines() : []
  const counted = tables.filter(at => graph.tables[at]!.columns.some(c => c.default === 'increment')).map(at => `'${graph.tables[at]!.name}'`)
  const recount = tables.flatMap(at => counters.get(quoted(graph.tables[at]!)) ?? [])
  const sequences = tables.flatMap(at =>
    graph.tables[at]!.columns
      .filter(c => c.default === 'increment')
      .map(c => `setval(pg_get_serial_sequence('${quoted(graph.tables[at]!)}', '${c.column}'), 1001, false)`)
  )
  // (no transaction takes a counter back there either, but it can be set in one)
  const reseeded = tables.map(at => graph.tables[at]!).filter(at => !at.view && at.columns.some(c => c.default === 'increment'))
    .map(at => `DBCC CHECKIDENT('${quoted(at)}', RESEED, 1000) WITH NO_INFOMSGS; `)
  const restart = mysql || trace || sequences.length === 0 ? undefined : mssql ? `SET NOCOUNT ON; ${reseeded.join('')}SELECT 'counted' AS line` : sqlite ? `UPDATE sqlite_sequence SET seq = 1000 WHERE name IN (${counted.join(', ')}) RETURNING name AS line` : `SELECT (${sequences.join(' + ')})::text AS line`
  const requested = [
    ...writesOf(layout, typeOf(base), base, Number(args.count), !!args.database),
    ...nestedWritesOf(nestedTables.get(layout.node)!, node => nestedTables.get(node), Number(args.nested)),
  ]
  // (rows of a view are sent back as they came)
  const seen = (item: unknown) => (item && typeof item === 'object' && !Array.isArray(item) ? { ...item, ...Object.fromEntries(own!.map((field, i) => [field, [1, 'x', null, { a: 1 }][i % 4]])) } : item)
  for (const [method, at, sent] of requested.filter(() => nth++ % Number(args.every) === 0)) {
    const body = !own || sent === undefined ? sent : Array.isArray(sent) ? sent.map(seen) : seen(sent)
    const send = () =>
      http.request(`/${mount}${at.replace(/^\/(?=\?|$)/, '')}`, {
        method,
        ...(body === undefined ? {} : { body: JSON.stringify(body), headers: { 'content-type': 'application/json' } }),
      })
    const record = async (found: unknown) => {
      const response = (await send())!
      answers.push([method, at, body ?? null, found, response.status, textAt(await response.text()), statements.map(s => ({ ...s, sql: textAt(s.sql) }))])
    }
    if (!args.database) {
      // (some requests find no row at all, some none of another table)
      const found = [1, 1, 1, 0, 1, 1, 2][answers.length % 7]!
      stored = new Map((found === 0 ? [] : found === 1 ? tables : [base]).map(at => [quoted(graph.tables[at]!), recorded.get(at)!]))
      statements = []
      await record(found)
    } else if (trace) {
      const response = (await send())!
      const text = await response.text()
      answers.push([method, at, body ?? null, 1, response.status, textAt(text), await trace.takeBack()])
    } else {
      try {
        await adapter.withTransaction(async () => {
          if (restart) await all(restart)
          const response = (await send())!
          const text = await response.text()
          // (only what changed: rows gone, rows new; a request that fails is taken back by its own transaction)
          let after: unknown = null
          if (response.status < 400) {
            const now = await lines()
            after = [before.filter(line => !now.includes(line)), now.filter(line => !before.includes(line))]
          }
          answers.push([method, at, body ?? null, 1, response.status, textAt(text), after])
          throw new Undo()
        })
      } catch (error) {
        if (!(error instanceof Undo)) throw error
      }
      if (LARGE_ID.test(JSON.stringify(body) ?? '')) {
        for (const sql of recount) await (driver as Mysql2Driver).exec(sql)
      }
    }
    requests++
  }
  const crud = JSON.parse(await (await http.request(`/${mount}/meta`))!.text()).crud
  const rows = args.database ? undefined : Object.fromEntries(tables.map(at => [quoted(graph.tables[at]!), recorded.get(at)]))
  writes[name] = { crud, table: quoted(layout), rows, restart, recount: recount.length > 0 ? recount : undefined, dump: args.database && dump, answers }
}

mkdirSync(args.out, { recursive: true })
if (args.out !== path.join(here, 'golden/tables')) {
  writeFileSync(path.join(args.out, 'graph.json'), `${JSON.stringify(graph)}\n`)
}
writeFileSync(path.join(args.out, parts > 1 ? `writes.${part}.json` : 'writes.json'), `${JSON.stringify({ now: NOW, uuid: UUID, texts: [...texts.keys()], tables: writes })}\n`)
process.stdout.write(`${Object.keys(writes).length} tables, ${requests} writes, ${Math.round(performance.now() / 1000)} s\n`)
process.exit(0)
