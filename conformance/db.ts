/**
 * The golden tables: what the TypeScript controller of every table answers over HTTP to `/meta` and to
 * read requests, and the SQL it sends. The database is a recorder that answers with prepared rows.
 *
 *   node conformance/db.ts                                    the committed ones
 *   node conformance/db.ts --root <dir> --out <dir>            any other models
 *   node conformance/db.ts --out <dir> --database <url>        with a real database instead: creates
 *                                                              the tables anew and fills them
 */
import { mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import * as db from '@atscript/db'
import dbPlugin from '@atscript/db/plugin'
import { MongoPlugin } from '@atscript/db-mongo/plugin'
import { PgDriver, PostgresAdapter } from '@atscript/db-postgres'
import { PostgresPlugin } from '@atscript/db-postgres/plugin'
import { AsDbReadableController, ReadableController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { dumpGraph, loadModels } from '../packages/java/src/graph.ts'
import type { TDbRuntime, TTableLayout } from '../packages/java/src/tables.ts'
import { fill, liveRequests } from './fill.ts'
import { requestsOf, rowsOf } from './requests.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    root: { type: 'string', default: path.join(here, 'tables') },
    out: { type: 'string', default: path.join(here, 'golden/tables') },
    database: { type: 'string' },
    wide: { type: 'string', default: '40' },
  },
})

// (the framework lists every route it adds)
process.stdout.write = ((write) => (text: any, ...rest: any[]) =>
  /^\d+ tables,/.test(String(text)) ? write(text, ...rest) : true)(process.stdout.write.bind(process.stdout)) as never

const resources = path.join(here, '../db/src/main')
writeFileSync(
  path.join(resources, 'resources/dev/atscript/db/controls.json'),
  `${JSON.stringify(dumpGraph(await loadModels({ rootDir: path.join(resources, 'atscript') })))}\n`
)

const models = await loadModels({
  rootDir: args.root,
  plugins: [dbPlugin(), MongoPlugin(), PostgresPlugin()],
})
const at = (index: Map<string, number>, text: string) =>
  index.get(text) ?? (index.set(text, index.size), index.size - 1)
let statements: Array<{ sql: string; params: unknown[] }> = []
let rows: Array<Record<string, unknown>> = []
/** What a page that is not full says of the number of rows. */
let counted: number | undefined
const all = async (sql: string, params: unknown[] = []) => {
  statements.push({ sql, params: [...params] })
  if (sql.startsWith('SELECT COUNT(*)')) return [{ cnt: counted ?? 57 }]
  const [limit, offset] = [/LIMIT \$(\d+)/, /OFFSET \$(\d+)/].map(
    mark => params[Number(mark.exec(sql)?.[1]) - 1] as number | undefined
  )
  const page = rows.slice(0, limit)
  counted = page.length < limit! ? (offset ?? 0) + page.length : undefined
  const names = /^SELECT (.*?) FROM /.exec(sql)![1]!
  if (names === '*') return page.map(row => ({ ...row }))
  const wanted = names.slice(1, -1).split('", "')
  return page.map(row => Object.fromEntries(wanted.map(name => [name, row[name]])))
}
const recorder = { all, get: async (sql: string, params?: unknown[]) => (await all(sql, params))[0] ?? null }
const driver = args.database ? new PgDriver(args.database) : recorder
const space = new db.DbSpace(() => new PostgresAdapter(driver as never), {
  encryption: { defaultKeyId: 'k', keys: { k: Buffer.alloc(32).toString('base64') } },
} as never) as any
const runtime: TDbRuntime = { db, space }
// (test models may be wrong on purpose: what `@atscript/db` refuses has no answer to compare)
const refused: string[] = []
const probe = new Moost()
class Probe extends AsDbReadableController<any> {
  computeHost() {}
}
for (const [file, types] of models) {
  for (const [name, type] of types) {
    try {
      if (!db.isDbEntityType(type)) continue
      const table = space.get(type)
      table.fieldDescriptors
      new Probe(probe, table)
    } catch (error) {
      types.delete(name)
      refused.push(`${file}#${name}: ${(error as Error).message.slice(0, 110)}`)
    }
  }
}
const paths = new Map<string, string>()
const controllers: Function[] = []
for (const [file, types] of models) {
  for (const [name, type] of types) {
    if (!db.isDbEntityType(type)) continue
    const mount = `t${paths.size}`
    const Controller = class extends AsDbReadableController<any> {
      // (required by views with fields the host computes; `/meta` never calls it)
      computeHost() {}
    }
    Inherit()(Controller)
    ReadableController(space.get(type), mount)(Controller as never)
    paths.set(`${file}#${name}`, mount)
    controllers.push(Controller)
  }
}
const app = new Moost()
const http = new MoostHttp()
app.adapter(http)
app.registerControllers(...(controllers as never[]))
await app.init()

const meta: Record<string, unknown> = {}
for (const [name, mount] of paths) {
  const response = await http.request(`/${mount}/meta`)
  const text = await response!.text()
  meta[name] = { path: `/${mount}`, status: response!.status, body: text }
}
const graph = dumpGraph(models, runtime) as unknown as { tables: Record<string, TTableLayout> }
if (args.database) {
  await fill(driver as PgDriver, space, models)
}
const reads: Record<string, unknown> = {}
const bodies = new Map<string, number>()
let requests = 0
for (const [name, mount] of paths) {
  const layout = graph.tables[name]!
  // (sealed and computed values are not read in Java yet: such tables are refused)
  if (layout.host || layout.columns.some(column => column.encrypted)) continue
  const answers: unknown[] = []
  const fields = [...space.get(models.get(name.split('#')[0]!)!.get(name.split('#')[1]!)).flatMap] as any[]
  const vectors = new Set(fields.filter(([, type]) => type.metadata.has('db.search.vector')).map(([at]) => at))
  const prepared = args.database ? [] : rowsOf(layout, vectors)
  for (const request of [...requestsOf(layout, Number(args.wide)), ...(args.database ? liveRequests[name] ?? [] : [])]) {
    statements = []
    counted = undefined
    // (every third request finds nothing)
    rows = !args.database && request.length % 3 === 0 && request.startsWith('one') ? [] : prepared
    const response = await http.request(`/${mount}/${request}`)
    const text = await response!.text()
    const type = response!.headers.get('content-type')
    answers.push([request, rows.length, response!.status, type, at(bodies, text), statements.map(s => [s.sql, s.params])])
    requests++
  }
  reads[name] = { rows: prepared, answers }
}
mkdirSync(args.out, { recursive: true })
const write = (file: string, data: unknown) =>
  writeFileSync(path.join(args.out, file), `${JSON.stringify(data)}\n`)
write('graph.json', graph)
write('meta.json', meta)
write('reads.json', { bodies: [...bodies.keys()], tables: reads })
process.stdout.write(`${paths.size} tables, ${requests} requests, ${refused.length} refused\n${refused.join('\n')}\n`)
process.exit(0)
