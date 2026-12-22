/**
 * The golden actions: what TypeScript controllers with actions of every kind answer over HTTP, and
 * the SQL they send for it. The database is a recorder with a few rows.
 *
 *   node conformance/actions.ts [--out <dir>]
 */
import { mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import {
  AsDbReadableController,
  DbAction,
  DbActionID,
  DbActionIDs,
  DbActionRow,
  DbActionRows,
  DbActions,
  DbActionTarget,
  InputForm,
  ReadableController,
  useDbActionInput,
  useDbActionTarget,
} from '@atscript/moost-db'
import { HttpError, MoostHttp, Post } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { bodiesOf, readsOf, SAMPLES, type TActionSpec, type TSample } from './action-requests.ts'
import { openTables } from './space.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: { out: { type: 'string', default: path.join(here, 'golden/tables') } },
})

type TRow = Record<string, unknown>
interface TStatement {
  sql: string
  params: unknown[]
}
let statements: TStatement[] = []
let sample: TSample
/** The row that no longer matches from the second statement on. */
let drifting: number | undefined

const all = async (sql: string, params: unknown[] = []) => {
  const [, names, condition] = /^SELECT (.*?) FROM \S+ WHERE (.*?)(?: ORDER BY .*?)?(?: LIMIT \$\d+)?(?: OFFSET \$\d+)?$/.exec(sql)!
  const limit = params[Number(/ LIMIT \$(\d+)/.exec(sql)?.[1]) - 1] as number | undefined
  const meets = conditionOf(condition!, params)
  const later = statements.length > 0
  statements.push({ sql, params: [...params] })
  const found = sample.rows
    .filter((row, i) => !(later && i === drifting) && meets(row) === true)
    .slice(0, limit)
  const rows = names === 'COUNT(*) as cnt'
    ? [{ cnt: found.length }]
    : names === '*'
    ? found.map(row => ({ ...row }))
    : found.map(row => Object.fromEntries(names!.slice(1, -1).split('", "').map(name => [name, row[name] ?? null])))
  return rows
}

type TMeets = (row: TRow) => boolean | null
/** The conditions these requests lead to, read as the database reads them: nothing is equal to NULL. */
function conditionOf(sql: string, params: unknown[]): TMeets {
  const plain = sql
    .replace(/CAST\((\$\d+) AS \w+\)/g, '$1')
    .replace(/CAST\(CAST\(("[^"]+") AS BIGINT\) AS TEXT\)/g, '$1')
    .replaceAll('~*', 'LIKE')
    .replace(/to_tsvector\('\w+', (.*?'')\)\) @@ \w+\('\w+', (\$\d+)\)/g, (_, fields, term) => `HAS (${fields.match(/"[^"]+"/g).join(' ')} ${term})`)
  const tokens = plain.match(/"[^"]+"|\$\d+|[10]=1|[A-Z]+|[<>]?=|[(),]/g)!
  const take = (token: string) => tokens[0] === token && !!tokens.shift()
  const expect = (token: string) => {
    if (!take(token)) throw new Error(`Expected ${token} at ${tokens.join(' ')} of ${sql}`)
  }
  const joined = (word: string, part: () => TMeets, ends: boolean) => {
    const parts = [part()]
    while (take(word)) parts.push(part())
    return (row: TRow) => {
      const all = parts.map(meets => meets(row))
      return all.includes(ends) ? ends : all.includes(null) ? null : !ends
    }
  }
  const either = (): TMeets => joined('OR', both, true)
  const both = (): TMeets => joined('AND', one, false)
  const value = () => String(params[Number(tokens.shift()!.slice(1)) - 1])
  const one = (): TMeets => {
    if (take('1=1')) return () => true
    if (take('0=1')) return () => false
    if (take('HAS')) {
      expect('(')
      const names: string[] = []
      while (tokens[0]!.startsWith('"')) names.push(tokens.shift()!.slice(1, -1))
      const word = value()
      expect(')')
      return row => names.some(name => String(row[name] ?? '').includes(word))
    }
    if (take('NOT')) {
      const meets = one()
      return row => (meets(row) === null ? null : !meets(row))
    }
    if (take('(')) {
      const meets = either()
      expect(')')
      return meets
    }
    const name = tokens.shift()!.slice(1, -1)
    if (take('IS')) {
      expect('NULL')
      return row => row[name] == null
    }
    if (take('LIKE')) {
      const pattern = new RegExp(value(), 'i')
      return row => (row[name] == null ? null : pattern.test(String(row[name])))
    }
    for (const [word, least] of [['>=', true], ['<=', false], ['BETWEEN', true]] as const) {
      if (!take(word)) continue
      const [from, to] = [least ? Number(value()) : -Infinity, word === 'BETWEEN' && take('AND') || !least ? Number(value()) : Infinity]
      return row => (row[name] == null ? null : Number(row[name]) >= from && Number(row[name]) <= to)
    }
    const values: string[] = []
    if (take('=')) values.push(value())
    else {
      expect('IN')
      expect('(')
      do values.push(value())
      while (take(','))
      expect(')')
    }
    return row => (row[name] == null ? null : values.includes(String(row[name])))
  }
  const meets = either()
  if (tokens.length > 0) throw new Error(`Not read: ${tokens.join(' ')} of ${sql}`)
  return meets
}

const recorder = { all, get: async (sql: string, params?: unknown[]) => (await all(sql, params))[0] ?? null }
const { models, space } = await openTables(path.join(here, 'tables'), recorder)
const typeOf = (name: string) => {
  const [file, type] = name.split('#') as [string, string]
  return models.get(file)!.get(type)! as any
}

/** The rule of an action, as TypeScript writes it. */
const ruleOf = ({ rule }: TActionSpec) =>
  rule && ((rows: TRow[]) =>
    rows.map(row => {
      const value = rule.path.split('.').reduce<any>((at, name) => at?.[name], row)
      return rule.in.includes(value as never) && (rule.reason ?? true)
    }))

const handlers: Record<string, { params: Array<() => ParameterDecorator>; run: (...given: any[]) => unknown }> = {
  none: { params: [], run: () => ({ done: true }) },
  id: { params: [DbActionID], run: id => ({ id }) },
  row: { params: [DbActionRow], run: row => ({ row }) },
  ids: { params: [DbActionIDs], run: ids => ({ ids, summary: useDbActionTarget().summary() }) },
  rows: { params: [DbActionRows], run: rows => ({ rows, summary: useDbActionTarget().summary() }) },
  target: {
    params: [DbActionTarget],
    run: async target => {
      const input = ((await useDbActionInput().load()) ?? {}) as { fail?: number[]; abort?: number }
      const batches: unknown[] = []
      let n = 0
      for await (const batch of target.batches()) {
        batches.push(batch)
        if (input.abort === batches.length) throw new HttpError(409, { message: 'Busy', code: 'BUSY' } as never)
        for (const id of batch.ids) if (input.fail?.includes(n++)) target.fail(id, 'No luck')
      }
      return { batches, summary: target.summary() }
    },
  },
}

const mounts = new Map<string, string>()
const controllers: Function[] = []
for (const [name, { actions }] of Object.entries(SAMPLES)) {
  const Controller = class extends AsDbReadableController<any> {
    protected override actionRowScope(action: string) {
      return actions.find(spec => spec.name === action)?.scope as never
    }
  }
  const proto = Controller.prototype as any
  const elsewhere: Record<string, unknown> = {}
  for (const spec of actions) {
    const { name: action, handler, form, rule: _, scope: __, level, ...opts } = spec
    const gate = spec.rule ? { disabled: ruleOf(spec) } : {}
    if (!handler) {
      elsewhere[action] = { ...opts, ...gate, level, ...(form ? { inputForm: typeof form === 'string' ? typeOf(form) : form } : {}) }
      continue
    }
    const { params, run } = handlers[handler]!
    const method = `do_${action}`
    proto[method] = form ? (input: unknown) => ({ input }) : (...given: unknown[]) => run(...given)
    // (a method made by hand has no types to reflect)
    const descriptor = Object.getOwnPropertyDescriptor(proto, method)!
    ;(form ? [() => InputForm(typeOf(form as string))] : params).forEach((param, i) => param()(proto, method, i))
    DbAction(action, { ...opts, ...gate } as never)(proto, method, descriptor)
    Post(`actions/${action}`)(proto, method, descriptor)
  }
  DbActions(elsewhere as never)(Controller)
  Inherit()(Controller)
  ReadableController(space.get(typeOf(name)), `a${mounts.size}`)(Controller as never)
  mounts.set(name, `a${mounts.size}`)
  controllers.push(Controller)
}
const app = new Moost()
const http = new MoostHttp()
app.adapter(http)
app.registerControllers(...(controllers as never[]))
await app.init()

const tables: Record<string, unknown> = {}
let requests = 0
for (const [name, mount] of mounts) {
  sample = SAMPLES[name]!
  const answers: unknown[] = []
  const ask = async (method: string, at: string, body?: unknown, drift?: number) => {
    statements = []
    drifting = drift
    const response = (await http.request(`/${mount}/${at}`, {
      method,
      ...(body === undefined ? {} : { body: JSON.stringify(body), headers: { 'content-type': 'application/json' } }),
    }))!
    answers.push([method, at, body ?? null, drift ?? null, response.status, await response.text(), statements.map(s => [s.sql, s.params])])
    requests++
  }
  const meta = JSON.parse(await (await http.request(`/${mount}/meta`))!.text())
  for (const at of readsOf(sample)) await ask('GET', at)
  for (const [action, body, drift] of bodiesOf(sample)) await ask('POST', `actions/${action}`, body, drift)
  tables[name] = { path: `/${mount}`, rows: sample.rows, specs: sample.actions, actions: meta.actions, answers }
}
mkdirSync(args.out, { recursive: true })
writeFileSync(path.join(args.out, 'actions.json'), `${JSON.stringify(tables)}\n`)
process.stdout.write(`${mounts.size} tables, ${requests} requests\n`)
process.exit(0)
