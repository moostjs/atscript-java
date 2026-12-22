/**
 * The golden writes: what the TypeScript controller of every table answers to POST, PUT, PATCH and
 * DELETE, and what it does to the database. The database is a recorder; or, with `--database`, a
 * real one that each request leaves as it was: then the rows after the request are recorded.
 *
 *   node conformance/writes.ts [--root <dir>] [--out <dir>] [--count <n>] [--database <url>]
 */
import { mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { PgDriver } from '@atscript/db-postgres'
import { AsDbController, TableController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import type { TTableLayout } from '../packages/java/src/tables.ts'
import { fill } from './fill.ts'
import { rowsOf } from './requests.ts'
import { openTables } from './space.ts'
import { validValues, writesOf } from './write-requests.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    root: { type: 'string', default: path.join(here, 'tables') },
    out: { type: 'string', default: path.join(here, 'golden/tables') },
    count: { type: 'string', default: '12' },
    database: { type: 'string' },
  },
})

/** The time and the id of everything the server fills in. */
const NOW = 1750000000000
const UUID = '0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d'
// (the framework logs each failure of a request)
process.stderr.write = (() => true) as never
Object.defineProperty(crypto, 'randomUUID', { value: () => UUID })

// ── The recorder ────────────────────────────────────────────────────────────

interface TStatement {
  sql: string
  params: unknown[]
  /** What the database answers. */
  rows?: Array<Record<string, unknown>>
  changed?: number
}
let statements: TStatement[] = []
/** The one stored row, or none. */
let row: Record<string, unknown> | undefined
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
  const changed = insert ? rows.length : row ? 1 : 0
  statements.push({ sql, params: [...params], ...(insert ? { rows } : { changed }) })
  return { affectedRows: changed, rows }
}
const all = async (sql: string) =>
  sql.startsWith('SELECT COUNT(*)') ? [{ cnt: row ? 1 : 0 }] : sql.includes('pg_') || !row ? [] : [{ ...row }]
const connection = {
  run,
  all,
  get: async (sql: string) => (await all(sql))[0] ?? null,
  exec: async () => {},
  release: () => {},
}
const recorder = { ...connection, getConnection: async () => connection }

// ── The server ──────────────────────────────────────────────────────────────

const driver = args.database ? new PgDriver(args.database) : recorder
const { models, space, runtime } = await openTables(args.root, driver)
const graph = dumpGraph(models, runtime) as unknown as { tables: Record<string, TTableLayout> }
const mounts = new Map<string, string>()
const controllers: Function[] = []
for (const [name, layout] of Object.entries(graph.tables)) {
  if (layout.view || layout.columns.some(column => column.encrypted)) continue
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
  await fill(driver as PgDriver, space, models)
}
Date.now = () => NOW

class Undo extends Error {}

/** All rows, but for what the database fills in by itself: that is never the same twice. */
function dumpOf(layout: TTableLayout): string {
  const table = `${layout.schema ? `"${layout.schema}".` : ''}"${layout.name}"`
  const own = layout.columns.filter(c => c.default === 'now' || (c.default === 'uuid' && c.native)).map(c => `'${c.column}'`)
  const less = own.length > 0 ? ` - ARRAY[${own.join(', ')}]::text[]` : ''
  return `SELECT (to_jsonb(t)${less})::text AS line FROM ${table} t ORDER BY 1`
}

/** The answers and statements, each once: they are the same for many requests. */
const texts = new Map<string, number>()
const textAt = (text: string) => texts.get(text) ?? (texts.set(text, texts.size), texts.size - 1)
const writes: Record<string, unknown> = {}
let requests = 0
for (const [name, mount] of mounts) {
  const layout = graph.tables[name]!
  const [file, type] = name.split('#') as [string, string]
  const stored = args.database ? undefined : rowsOf(layout, new Set())[0]
  for (const at of stored ? layout.writes?.arrays ?? [] : []) {
    const column = layout.columns.find(column => column.path === at)
    if (column) stored![column.column] = validValues(space.get(models.get(file)!.get(type)!).flatMap.get(at), at).at(-1)
  }
  const answers: unknown[] = []
  const lines = async () =>
    (await space.get(models.get(file)!.get(type)!).getAdapter()._exec().all(dumpOf(layout))).map((line: any) => line.line) as string[]
  const before = args.database ? await lines() : []
  const counter = layout.columns.find(column => column.default === 'increment')
  const table = `${layout.schema ? `"${layout.schema}".` : ''}"${layout.name}"`
  const restart = counter && `ALTER TABLE ${table} ALTER COLUMN "${counter.column}" RESTART WITH 1001`
  for (const [method, at, body] of writesOf(layout, models.get(file)!.get(type)!, name, Number(args.count), !!args.database)) {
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
      // (every fourth request finds no row)
      row = answers.length % 4 === 3 ? undefined : stored
      statements = []
      await record(row ? 1 : 0)
    } else {
      const adapter = space.get(models.get(file)!.get(type)!).getAdapter()
      try {
        await adapter.withTransaction(async () => {
          if (restart) await adapter._exec().exec(restart)
          const response = (await send())!
          const text = await response.text()
          let after: unknown = null
          try {
            // (only what changed: rows gone, rows new)
            const now = await lines()
            after = [before.filter(line => !now.includes(line)), now.filter(line => !before.includes(line))]
          } catch {
            // (a statement failed: nothing is stored)
          }
          answers.push([method, at, body ?? null, 1, response.status, textAt(text), after])
          throw new Undo()
        })
      } catch (error) {
        if (!(error instanceof Undo)) throw error
      }
    }
    requests++
  }
  const crud = JSON.parse(await (await http.request(`/${mount}/meta`))!.text()).crud
  writes[name] = { crud, row: stored, restart, dump: args.database && dumpOf(layout), answers }
}

mkdirSync(args.out, { recursive: true })
if (args.out !== path.join(here, 'golden/tables')) {
  writeFileSync(path.join(args.out, 'graph.json'), `${JSON.stringify(graph)}\n`)
}
writeFileSync(path.join(args.out, 'writes.json'), `${JSON.stringify({ now: NOW, uuid: UUID, texts: [...texts.keys()], tables: writes })}\n`)
process.stdout.write(`${mounts.size} tables, ${requests} writes\n`)
process.exit(0)
