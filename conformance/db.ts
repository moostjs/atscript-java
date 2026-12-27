/**
 * The golden tables: what the TypeScript controller of every table answers over HTTP to `/meta`, to
 * read requests and to those for totals, and the SQL it sends. The database is a recorder that answers with prepared rows.
 *
 *   node conformance/db.ts                                    the committed ones
 *   node conformance/db.ts --root <dir> --out <dir>            any other models
 *   node conformance/db.ts --out <dir> --database <url>        with a real database instead: creates
 *                                                              the tables anew and fills them;
 *                                                              `sqlite:<file>` is a new file
 */
import { mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import * as db from '@atscript/db'
import { AsDbReadableController, ReadableController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { dumpGraph, loadModels } from '../packages/java/src/graph.ts'
import { jsonSchemas } from '../packages/java/src/schemas.ts'
import type { TTableLayout } from '../packages/java/src/tables.ts'
import { aggregateRequests } from './aggregate-requests.ts'
import { fill, liveRequests } from './fill.ts'
import { geoRequests, hostRequests, relationRequests, requestsOf, rowsOf, searchRequests, vectorOf, vectorRequests } from './requests.ts'
import { driverOf, openTables, sameEachTime } from './space.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    root: { type: 'string', default: path.join(here, 'tables') },
    out: { type: 'string', default: path.join(here, 'golden/tables') },
    // (conformance/live.ts gives it so: every user of the computer can read the arguments of a program)
    database: { type: 'string', default: process.env.LIVE_DATABASE },
    wide: { type: 'string', default: '40' },
    // Random requests for totals of each table
    many: { type: 'string', default: '60' },
    // One of so many requests only
    every: { type: 'string', default: '1' },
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
let counting = false
/** The prepared rows of each table, by its name in SQL, also after its file: test files share names. */
const prepared = new Map<string, Array<Record<string, unknown>>>()
let asked = ''
/** The rows a statement for totals was answered with; undefined for other requests. */
let totals: Array<Record<string, unknown>> | undefined
const all = async (sql: string, params: unknown[] = []) => {
  // (asked once: whether there is PostGIS, and which columns are of its types)
  if (sql.includes('pg_extension')) return [{ postgis: true, columns: Object.fromEntries((params[1] as string[]).map(name => [name, 'geography'])) }]
  statements.push({ sql, params: [...params] })
  if (totals) return (totals = totalsOf(sql)).map(row => ({ ...row }))
  if (sql.includes('__atscript_distance')) {
    // (this server reads rows with every count, the other one only for a page)
    if (sql.startsWith('SELECT COUNT(*)')) return [{ cnt: counting ? 57 : (counted ?? 57) }]
    const [, limit, offset] = /LIMIT \$(\d+)(?: OFFSET \$(\d+))?$/.exec(sql)!.map(at => params[Number(at) - 1] as number)
    const page = rows.slice(0, limit)
    counted = page.length < limit! ? (offset ?? 0) + page.length : undefined
    const meaning = sql.includes('::vector')
    const names = meaning
      ? /^SELECT (.*?) FROM /.exec(sql)![1]!.replace(', "_v"."__atscript_distance"', '').replaceAll('"_v".', '')
      : /^SELECT \* FROM \(SELECT (.*?), ST_Distance/.exec(sql)![1]!.replaceAll('"t".', '')
    return cells(page, names).map((row, i) => ({ ...row, __atscript_distance: (meaning ? [0, 0.1234567890123456, 1.7] : [0, 1234.5678, 1e6])[i] }))
  }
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
/** Rows for a statement with functions: a value for each column it names, as the driver gives them. */
const totalsOf = (sql: string) => {
  if (sql.startsWith('SELECT COUNT(*) as cnt')) return [{ cnt: 7 }]
  if (sql.startsWith('SELECT * FROM "')) return cells(rows, '*')
  if (sql === 'SELECT 1 AS "count"') return [{ count: 1 }]
  if (sql.endsWith('AS "_groups"')) return [{ count: 7 }]
  const names: string[] = []
  let [depth, quoted, from] = [0, false, 'SELECT '.length]
  for (let i = from; i < sql.length; i++) {
    const c = sql[i]
    if (c === '"' || c === "'") quoted = !quoted
    else if (quoted) continue
    else if (c === '(') depth++
    else if (c === ')') depth--
    else if (depth === 0 && (c === ',' || sql.startsWith(' FROM ', i))) {
      names.push(sql.slice(from, i))
      if (c !== ',') break
      from = i + 2
    }
  }
  return rows.map((row, i) =>
    Object.fromEntries(
      names.map(text => {
        const [, call, name] = /^(?:(.*) AS )?"([^"]+)"$/s.exec(text)!
        if (call?.startsWith('BOOL_') || (!call && new RegExp(`BOOL_(AND|OR)\\([^()]*\\) AS "${name}"`).test(sql))) return [name!, [true, false, null][i]]
        const column = /^(?:MIN|MAX)\("([^"]+)"\)/.exec(call ?? '')?.[1]
        if (!call || column) return [name!, row[column ?? name!] === undefined ? [5, '6.5', null][i] : row[column ?? name!]]
        if (/^(CASE|to_char)/.test(call)) return [name!, [`2024-01-0${i + 1}`, null, '2023-12-31'][i]]
        if (call.startsWith('COUNT')) return [name!, [3, 0, 12][i]]
        return [name!, [['12.50', '0.1', null], [7, '1000.50', '-0.000'], ['9007199254740993', '5', 2]][name!.length % 3]![i]]
      })
    )
  )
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
const recorder = { all, get: async (sql: string, params?: unknown[]) => (await all(sql, params))[0] ?? null, exec: async () => {} }
const driver = args.database ? driverOf(args.database) : recorder
const { models, space, runtime, refused } = await openTables(args.root, driver)
// (before any controller is there: they write their paths into the models)
const graph = dumpGraph(models, runtime) as unknown as { tables: Record<string, TTableLayout> }
type TRow = Record<string, unknown>
const valueAt = (row: TRow, path: string) => path.split('.').reduce<any>((value, key) => value?.[key], row) ?? null
const paths = new Map<string, string>()
const controllers: Function[] = []
for (const [file, types] of models) {
  for (const [name, type] of types) {
    if (!db.isDbEntityType(type)) continue
    const mount = `t${paths.size}`
    const layout = graph.tables[`${file}#${name}`]!
    const Controller = class extends AsDbReadableController<any> {
      // (gives each field the values of what it is computed from)
      computeHost(rows: TRow[], { fields }: { fields: ReadonlySet<string> }) {
        for (const row of rows) for (const field of fields) row[field] = structuredClone(layout.host![field]!.map(input => valueAt(row, input)))
      }
      override async computeEmbedding(text: string) {
        return vectorOf(text)
      }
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
  sameEachTime()
  await fill(driver as never, space, models)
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
let nth = 0
const some = () => nth++ % Number(args.every) === 0
/** What a request to a real database is answered with, in the order of the requests: several are sent at once. */
async function answersOf(mount: string, requests: string[]): Promise<Array<{ response: Response; text: string }>> {
  const out: Array<{ response: Response; text: string }> = []
  let next = 0
  const send = async () => {
    for (let i = next++; i < requests.length; i = next++) {
      const response = (await http.request(`/${mount}/${requests[i]}`))!
      out[i] = { response, text: await response.text() }
    }
  }
  await Promise.all(Array.from({ length: args.database ? 8 : 0 }, send))
  return out
}
const reads: Record<string, unknown> = {}
const bodies = new Map<string, number>()
let requests = 0
for (const [name, mount] of paths) {
  const layout = graph.tables[name]!
  const answers: unknown[] = []
  const own = args.database ? [] : rowsOf(layout, vectorsOf(name))
  asked = name.split('#')[0]!
  const all = [
    ...requestsOf(layout, Number(args.wide)),
    ...searchRequests(layout),
    ...geoRequests(layout),
    ...vectorRequests(layout),
    ...hostRequests(layout),
    ...relationRequests(layout, graph.tables, Number(args.wide)),
    ...(args.database ? liveRequests[name] ?? [] : []),
  ]
  // (a database may take any row for the first one where nothing orders them: a time series has no key)
  const loose = (layout.relations ?? []).filter(({ target }) => Object.values(graph.tables).some(one => one.node === target && one.unique.length === 0))
  const any = (request: string) => loose.some(({ name }) => new RegExp(`\\b${name}\\((?!.*\\$sort)[^)]*\\$(limit|skip)=[1-9]`).test(request))
  const asking = all.filter(request => !args.database || !any(request)).filter(some)
  const answered = await answersOf(mount, asking)
  for (const [i, request] of asking.entries()) {
    statements = []
    counted = undefined
    counting = request.includes('$count')
    // (every third request finds nothing)
    rows = !args.database && request.length % 3 === 0 && request.startsWith('one') ? [] : own
    const response = answered[i]?.response ?? (await http.request(`/${mount}/${request}`))
    const text = answered[i]?.text ?? (await response!.text())
    const type = response!.headers.get('content-type')
    const kept = response!.headers.get('atscript-offline')
    // (last: what a client may keep of the answer, when it may)
    answers.push([request, rows.length, response!.status, type, at(bodies, text), statements.map(s => [s.sql, s.params]), ...(kept ? [kept] : [])])
    requests++
  }
  reads[name] = { rows: own, answers }
}
const grouped: Record<string, unknown> = {}
const groupedBodies = new Map<string, number>()
for (const [name, mount] of paths) {
  const layout = graph.tables[name]!
  rows = args.database ? [] : rowsOf(layout, vectorsOf(name))
  const answers: unknown[] = []
  const asking = aggregateRequests(name, layout, Number(args.many), Number(args.wide)).filter(some)
  const answered = await answersOf(mount, asking)
  for (const [i, request] of asking.entries()) {
    statements = []
    totals = []
    const response = answered[i]?.response ?? (await http.request(`/${mount}/${request}`))
    const text = answered[i]?.text ?? (await response!.text())
    answers.push([request, response!.status, at(groupedBodies, text), statements.map(s => [s.sql, s.params]), totals])
    requests++
  }
  grouped[name] = answers
}
mkdirSync(args.out, { recursive: true })
const write = (file: string, data: unknown) =>
  writeFileSync(path.join(args.out, file), `${JSON.stringify(data)}\n`)
write('graph.json', graph)
if (!args.database) write('schemas.json', jsonSchemas(models))
write('meta.json', meta)
write('reads.json', { bodies: [...bodies.keys()], tables: reads })
write('totals.json', { bodies: [...groupedBodies.keys()], tables: grouped })
process.stdout.write(`${paths.size} tables, ${requests} requests, ${refused.length} refused\n${refused.join('\n')}\n`)
process.exit(0)
