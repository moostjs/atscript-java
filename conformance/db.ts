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
import { PgDriver } from '@atscript/db-postgres'
import { AsDbReadableController, ReadableController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { dumpGraph, loadModels } from '../packages/java/src/graph.ts'
import type { TTableLayout } from '../packages/java/src/tables.ts'
import { fill, liveRequests } from './fill.ts'
import { relationRequests, requestsOf, rowsOf, searchRequests } from './requests.ts'
import { openTables } from './space.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    root: { type: 'string', default: path.join(here, 'tables') },
    out: { type: 'string', default: path.join(here, 'golden/tables') },
    database: { type: 'string' },
    wide: { type: 'string', default: '40' },
  },
})

const resources = path.join(here, '../db/src/main')
writeFileSync(
  path.join(resources, 'resources/dev/atscript/db/controls.json'),
  `${JSON.stringify(dumpGraph(await loadModels({ rootDir: path.join(resources, 'atscript') })))}\n`
)

const at = (index: Map<string, number>, text: string) =>
  index.get(text) ?? (index.set(text, index.size), index.size - 1)
let statements: Array<{ sql: string; params: unknown[] }> = []
let rows: Array<Record<string, unknown>> = []
/** What a page that is not full says of the number of rows. */
let counted: number | undefined
/** The prepared rows of each table, by its name in SQL, also after its file: test files share names. */
const prepared = new Map<string, Array<Record<string, unknown>>>()
let asked = ''
const all = async (sql: string, params: unknown[] = []) => {
  statements.push({ sql, params: [...params] })
  // (only what is asked of the table itself has a limit for all its rows)
  if (!/ LIMIT \$\d+/.test(sql) && !sql.startsWith('SELECT COUNT(*)')) return related(sql, params)
  if (sql.startsWith('SELECT COUNT(*)')) return [{ cnt: counted ?? 57 }]
  const [limit, offset] = [/LIMIT \$(\d+)/, /OFFSET \$(\d+)/].map(
    mark => params[Number(mark.exec(sql)?.[1]) - 1] as number | undefined
  )
  const page = rows.slice(0, limit)
  counted = page.length < limit! ? (offset ?? 0) + page.length : undefined
  // (an excerpt of a field comes with a page of rows, by a query around that of the page)
  const [, names, excerpt] = /^SELECT (.*?)(, ts_headline\(.*? AS "\$snippet")? FROM /.exec(sql)!
  return cells(page, names!.replaceAll('p.', ''), !!excerpt)
}
const cells = (from: typeof rows, names: string, excerpt = false) => {
  if (names === '*') return from.map(({ $snippet, ...row }) => (excerpt ? { ...row, $snippet } : row))
  const wanted = [...names.slice(1, -1).split('", "'), ...(excerpt ? ['$snippet'] : [])]
  return from.map(row => Object.fromEntries(wanted.map(name => [name, row[name]])))
}
/**
 * The rows of a table that relations lead to: every one of them twice, whatever the condition, so
 * that some belong together and some to no row. A page of those of each row is numbered as asked.
 */
const related = (sql: string, params: unknown[]) => {
  const [, names, partition, table] =
    /^(?:SELECT \* FROM \()?SELECT (.*?)(?:, ROW_NUMBER\(\) OVER \(PARTITION BY (.*?)(?: ORDER BY .*?)?\) AS "__atscript_rn")? FROM ((?:"[^"]+"\.)?"[^"]+")/.exec(sql)!
  const all = (prepared.get(asked + table) ?? prepared.get(table!))!
  const twice = [...all, ...[...all].reverse()]
  if (!partition) return cells(twice, names!)
  const by = partition.slice(1, -1).split('", "')
  const [after, until] = [/"__atscript_rn" > \$(\d+)/, /"__atscript_rn" <= \$(\d+)/].map(
    mark => params[Number(mark.exec(sql)?.[1]) - 1] as number | undefined
  )
  const seen = new Map<string, number>()
  const kept = twice.filter(row => {
    const group = JSON.stringify(by.map(name => row[name]))
    const n = (seen.get(group) ?? 0) + 1
    seen.set(group, n)
    return n > after! && n <= (until ?? Infinity)
  })
  return cells(kept, names!)
}
const recorder = { all, get: async (sql: string, params?: unknown[]) => (await all(sql, params))[0] ?? null }
const driver = args.database ? new PgDriver(args.database) : recorder
const { models, space, runtime, refused } = await openTables(args.root, driver)
// (before any controller is there: they write their paths into the models)
const graph = dumpGraph(models, runtime) as unknown as { tables: Record<string, TTableLayout> }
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
  const [file, type] = name.split('#') as [string, string]
  meta[name] = { id: (models.get(file)!.get(type) as any).id, path: `/${mount}`, status: response!.status, body: text }
}
if (args.database) {
  await fill(driver as PgDriver, space, models)
}
const vectorsOf = (name: string) => {
  const [file, type] = name.split('#') as [string, string]
  const fields = [...space.get(models.get(file)!.get(type)).flatMap] as any[]
  return new Set(fields.filter(([, field]) => field.metadata.has('db.search.vector')).map(([at]) => at))
}
for (const [name, layout] of Object.entries(graph.tables)) {
  const table = `${layout.schema ? `"${layout.schema}".` : ''}"${layout.name}"`
  const own = rowsOf(layout, vectorsOf(name))
  prepared.set(table, own).set(name.split('#')[0] + table, own)
}
const reads: Record<string, unknown> = {}
const bodies = new Map<string, number>()
let requests = 0
for (const [name, mount] of paths) {
  const layout = graph.tables[name]!
  // (sealed and computed values are not read in Java yet: such tables are refused)
  if (layout.host || layout.columns.some(column => column.encrypted)) continue
  const answers: unknown[] = []
  const own = args.database ? [] : rowsOf(layout, vectorsOf(name))
  asked = name.split('#')[0]!
  const all = [
    ...requestsOf(layout, Number(args.wide)),
    ...searchRequests(layout),
    ...relationRequests(layout, graph.tables, Number(args.wide)),
    ...(args.database ? liveRequests[name] ?? [] : []),
  ]
  for (const request of all) {
    statements = []
    counted = undefined
    // (every third request finds nothing)
    rows = !args.database && request.length % 3 === 0 && request.startsWith('one') ? [] : own
    const response = await http.request(`/${mount}/${request}`)
    const text = await response!.text()
    const type = response!.headers.get('content-type')
    answers.push([request, rows.length, response!.status, type, at(bodies, text), statements.map(s => [s.sql, s.params])])
    requests++
  }
  reads[name] = { rows: own, answers }
}
mkdirSync(args.out, { recursive: true })
const write = (file: string, data: unknown) =>
  writeFileSync(path.join(args.out, file), `${JSON.stringify(data)}\n`)
write('graph.json', graph)
write('meta.json', meta)
write('reads.json', { bodies: [...bodies.keys()], tables: reads })
process.stdout.write(`${paths.size} tables, ${requests} requests, ${refused.length} refused\n${refused.join('\n')}\n`)
process.exit(0)
