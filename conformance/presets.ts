/**
 * The golden presets: what the controller of `@atscript/moost-ui-presets` answers to several users,
 * one request after the other, on a database that is empty at first.
 *
 *   node conformance/presets.ts [--count <n>] [--seed <text>] [--out <dir>]
 */
import { copyFileSync, mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { syncSchema } from '@atscript/db/sync'
import { TableController } from '@atscript/moost-db'
import { AsPresetEntry, AsPresetsController } from '@atscript/moost-ui-presets'
import { serializeAnnotatedType } from '@atscript/typescript/utils'
import { MoostHttp } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import { random } from './payloads.ts'
import { driverOf, openTables, sameEachTime, uniquesAsNow } from './space.ts'

const { values: args } = parseArgs({
  options: {
    count: { type: 'string', default: '1500' },
    seed: { type: 'string', default: 'presets' },
    out: { type: 'string', default: path.join(import.meta.dirname, 'golden/presets') },
  },
})
process.stderr.write = (() => true) as never
mkdirSync(args.out, { recursive: true })
const next = random(args.seed)
const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
const chance = (of: number) => next() < of

const file = path.join(args.out, 'requests.db')
const driver = driverOf(`sqlite:${file}`)
const { models, space, runtime } = await openTables(path.join(import.meta.dirname, 'presets'), driver)
const type = models.get('presets.as')!.get('TablePreset')! as any

// ── The model is the one of the package ──────────────────────────────────────

const plain = (of: any) => uniquesAsNow(JSON.stringify({ ...serializeAnnotatedType(of), id: undefined }))
if (plain(type) !== plain(AsPresetEntry)) {
  writeFileSync(path.join(args.out, 'theirs.json'), plain(AsPresetEntry))
  writeFileSync(path.join(args.out, 'ours.json'), plain(type))
  console.log('packages/java/models/presets.as is not the model of @atscript/moost-ui-presets')
  process.exit(1)
}

// ── The server ───────────────────────────────────────────────────────────────

sameEachTime()
await syncSchema(space, [type])
;(driver as any).exec('PRAGMA wal_checkpoint(TRUNCATE)')
copyFileSync(file, path.join(args.out, 'presets.db'))
writeFileSync(path.join(args.out, 'graph.json'), `${JSON.stringify(dumpGraph(models, runtime))}\n`)

let user = ''
class Presets extends (AsPresetsController as any) {
  maxPresetsPerUser = 3
  getCurrentUser = async () => user
  canPublishPresets = async (app: string, _: string, who: string) => app !== 'crm' || who !== 'cy'
  getMaxPresetsPerUser = async (_: string, tableKey: string) => (tableKey === 'orders' ? 3 : 5)
  getUserLabel = async (who: string) => (who === 'bob' ? undefined : who.toUpperCase())
}
Inherit()(Presets)
TableController(space.get(type), 'presets')(Presets as never)
const app = new Moost()
const http = new MoostHttp()
app.adapter(http)
app.registerControllers(Presets as never)
await app.init()

// ── Requests ─────────────────────────────────────────────────────────────────

const USERS = ['ann', 'bob', 'cy']
const APPS = ['crm', 'shop']
const TABLES = ['orders', 'users']
const LABELS = ['Mine', 'mine', 'All open', 'Émile', 'x']
const ids: string[] = ['sys:standard', 'nothing', 'uc:ann:crm:orders', 'uc:bob:shop:users', 'ac:ann:crm']
let made = 0
/** Who made the rows there are. */
const owners = new Map<string, string>()

const content = () => ({
  ...(chance(0.8) ? { itemsPerPage: pick([10, 50]) } : {}),
  ...(chance(0.6) ? { columns: { columnNames: ['id', pick(['name', 'address.city'])], ...(chance(0.3) ? { columnWidths: [{ field: 'id', width: '80px' }] } : {}) } } : {}),
  ...(chance(0.3) ? { sorters: [{ field: 'name', direction: pick(['asc', 'desc']) }] } : {}),
  ...(chance(0.3) ? { filters: ['name'] } : {}),
  ...(chance(0.3) ? { filterOps: [{ field: 'age', conditions: [{ type: 'bw', value: [1, 2.5] }] }] } : {}),
  ...(chance(0.3) ? { grouping: { by: [{ field: 'day', period: pick(['month', 'year', 'minute']) }], ...(chance(0.5) ? { totals: [{ fn: pick(['sum', 'count']), field: '*' }], sort: { total: { fn: 'count', field: '*' }, direction: 'desc' } } : {}) } } : {}),
  ...(chance(0.3) ? { charts: [{ name: 'main', by: pick(['day:month', 'name', 'x'.repeat(272)]) }, ...(chance(0.4) ? [{ name: 'second', total: 'sum(age)' }] : []), ...(chance(0.1) ? [pick([{ by: 'name' }, { name: '' }, { name: 'third', by: 'x'.repeat(273) }, { name: 'third', type: 'pie' }])] : [])] } : {}),
  ...(chance(0.04) ? { unknown: 1 } : {}),
})
const userConf = () => ({ ...(chance(0.7) ? { defaultPresetId: pick([...ids, ...ids, '', 'x']) } : {}), ...(chance(0.5) ? { favPresetIds: [pick(ids)] } : {}) })
const appConf = () => ({ appearance: pick(['dark', 'light', 'pink']), ...(chance(0.5) ? { language: pick(['en', 'nl', 'n']) } : {}), ...(chance(0.3) ? { firstDayOfWeek: 1 } : {}) })
const preset = () => ({ ...(chance(0.95) ? { label: pick(chance(0.05) ? [...LABELS, '', 5, 'l'.repeat(129)] : LABELS) } : {}), ...(chance(0.7) ? { content: content() } : {}) })

function insert(): unknown {
  const kind = pick(['preset', 'preset', 'preset', 'preset', 'userConf', 'userConf', 'appConf'])
  const id = chance(0.06) ? pick(ids) : `p-${++made}`
  if (kind === 'preset') ids.push(id)
  const row: Record<string, unknown> = {
    ...(kind === 'preset' || chance(0.5) ? { id } : {}),
    type: chance(0.03) ? pick(['other', null, 5]) : kind,
    app: pick(APPS),
    tableKey: pick(TABLES),
    data: kind === 'preset' ? preset() : kind === 'userConf' ? userConf() : appConf(),
  }
  if (chance(0.4)) row.public = pick([true, true, false])
  if (chance(0.05)) delete row[pick(['app', 'tableKey', 'type', 'data'])]
  if (chance(0.05)) Object.assign(row, pick<object>([{ user: 'bob' }, { userLabel: 'Boss' }, { aspects: ['filters'] }, { publicLabel: 'x' }, { label: 'other' }, { other: 1 }, { app: '' }, { tableKey: 't'.repeat(65) }, { data: null }, { data: 'x' }, { updatedAt: 5 }]))
  return chance(0.03) ? [row] : row
}

/** The id of a row, and mostly its owner asks. */
function stored(): string {
  if (owners.size === 0 || chance(0.1)) return pick(ids)
  const [id, owner] = pick([...owners])
  if (chance(0.8)) user = owner
  return id
}

function update(): unknown {
  // (`aspects` only with a content: alone, TypeScript stores what is sent, and Java leaves it out)
  const row: Record<string, unknown> = { id: stored() }
  if (chance(0.5)) row.data = pick([preset, preset, preset, userConf, appConf])()
  if (chance(0.4)) row.public = pick([true, false])
  if (chance(0.08)) Object.assign(row, pick<object>([{ type: 'preset' }, { type: 'userConf' }, { user: 'ann' }, { app: 'crm' }, { tableKey: 'users' }, { userLabel: 'Boss' }, { publicLabel: 'x' }, { label: 'other' }, { aspects: ['filters'], data: { label: pick(LABELS), content: content() } }, { other: 1 }, { id: undefined }, { data: null }]))
  return chance(0.03) ? [row] : row
}

const FIELDS = '$select=id,type,user,userLabel,public,label,publicLabel,aspects,data'
function read(): string {
  const at = `app=${pick(APPS)}`
  const table = `tableKey=${pick(TABLES)}`
  return pick([
    () => `query?${at}&${table}&type{preset,userConf}&$sort=id`,
    () => `query?${at}&${table}&type{preset,userConf}&$sort=id&${FIELDS}`,
    () => `pages?${at}&${table}&$sort=-id&$size=3`,
    () => `query?${at}&type=appConf&$sort=id`,
    () => `query?${at}&${table}&$count`,
    () => `query?${at}&${table}&$select=user,count(*):n&$groupBy=user&$sort=user`,
    () => `query?$sort=id&${pick(['type=preset', at, table, 'type=appConf', `${at}^${table}`, `!(${at})&${table}`, `app!=crm&${table}`, `app{crm,shop}&${table}`, `${at}&type=preset`, `${at}&${table}&label=Mine`, `${at}&${table}&nothing=1`, `(${at}&${table})&user=${pick(USERS)}`])}`,
    () => `one/${pick(ids)}`,
    () => `one?id=${pick(ids)}&${FIELDS}`,
    () => `capabilities?${pick([`${at}&${table}`, `${at}&${table}`, at, table, ''])}`,
    () => `capabilities?app=${'a'.repeat(129)}&${table}`,
    () => 'meta',
  ])()
}

const answers: unknown[] = []
for (let i = 0; i < Number(args.count); i++) {
  user = pick(USERS)
  const [method, at, body] = pick<() => [string, string, unknown?]>([
    () => ['GET', read()],
    () => ['GET', read()],
    () => ['POST', '', insert()],
    () => ['POST', '', insert()],
    () => ['PATCH', '', update()],
    () => ['PATCH', '', update()],
    () => [pick(['DELETE', 'DELETE', 'PUT']), '', undefined],
  ])()
  const path = method === 'DELETE' ? (chance(0.9) ? encodeURIComponent(stored()) : `?id=${pick(ids)}`) : at
  const sent = method === 'PUT' ? { ...(insert() as object) } : body
  const url = `/presets${path && !path.startsWith('?') ? '/' : ''}${path}`
  const response = (await http.request(url, {
    method,
    ...(sent === undefined ? {} : { body: JSON.stringify(sent), headers: { 'content-type': 'application/json' } }),
  }))!
  const text = await response.text()
  if (method === 'POST' && response.status === 201) owners.set(JSON.parse(text).insertedId, user)
  if (method === 'DELETE' && response.status === 200) owners.delete(decodeURIComponent(path))
  answers.push([user, method, url, sent ?? null, response.status, text === '' ? null : JSON.parse(text)])
}
writeFileSync(path.join(args.out, 'requests.json'), `[\n${answers.map(one => JSON.stringify(one)).join(',\n')}\n]\n`)
const kinds = new Map<string, number>()
for (const [, method, , , status, body] of answers as any[]) {
  const kind = `${method} ${status} ${body?.code ?? ''}`
  kinds.set(kind, (kinds.get(kind) ?? 0) + 1)
}
await import('node:fs').then(fs => fs.rmSync(file, { force: true }))
process.stdout.write(`0 tables, ${answers.length} requests\n`)
process.stdout.write(`0 tables, ${[...kinds].sort().map(([kind, n]) => `${kind}: ${n}`).join('\n')}\n`)
process.exit(0)
