/**
 * Writes what the published @uniqu/core and @uniqu/url do with many inputs. The tests of the query
 * module must reproduce it.
 *
 *   node conformance/query.ts                            the committed corpus, over its own inputs
 *   node conformance/query.ts --specs <uniqu checkout>   takes the inputs of the specs again first
 *   node conformance/query.ts --random <n> --out <dir> [--seed <n>]   a larger random corpus
 *
 * It also writes the time zone names the query module reads: Java cannot tell an alias from a
 * canonical name.
 */
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import path from 'node:path'
import { pathToFileURL } from 'node:url'
import { parseArgs } from 'node:util'

import * as core from '@uniqu/core'
import * as url from '@uniqu/url'
import ts from 'typescript'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    specs: { type: 'string' },
    random: { type: 'string', default: '1200' },
    seed: { type: 'string', default: '1' },
    out: { type: 'string', default: path.join(here, 'golden/query') },
  },
})
const committed = args.out === path.join(here, 'golden/query')

// ── Values as JSON ──────────────────────────────────────────────────────────

/** What JSON has no form for is written as `{ '~': kind, … }`. */
type Tagged = { '~': string; [key: string]: unknown }
const tag = (kind: string, rest: object = {}): Tagged => ({ '~': kind, ...rest })

/** A callback, as what it answered. */
interface Recorded {
  (arg: unknown): unknown
  table: Array<[unknown, unknown]>
}

function record(fn: (arg: unknown) => unknown): Recorded {
  const table: Recorded['table'] = []
  const seen = new Set<unknown>()
  return Object.assign(
    (arg: unknown) => {
      const result = fn(arg)
      if (!seen.has(arg)) {
        seen.add(arg)
        table.push([arg, result])
      }
      return result
    },
    { table }
  )
}

function encode(value: unknown): unknown {
  switch (typeof value) {
    case 'undefined':
      return tag('undefined')
    case 'number':
      return Number.isFinite(value) ? value + 0 : tag(String(value))
    case 'bigint':
      return tag('bigint', { value: String(value) })
    case 'function':
      return tag('function', { table: (value as Recorded).table.map(row => row.map(encode)) })
    case 'object':
      break
    default:
      return value
  }
  if (value === null) return null
  if (Array.isArray(value)) return Array.from(value, encode)
  if (value instanceof RegExp) return tag('regexp', { source: value.source, flags: value.flags })
  if (value instanceof Map) {
    return tag('map', { entries: [...value].map(([k, v]) => [k, v instanceof Set ? [...v] : encode(v)]) })
  }
  const proto = Object.getPrototypeOf(value)
  if (proto !== null && proto !== Object.prototype) return tag('object')
  return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, encode(v)]))
}

function decode(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(decode)
  if (typeof value !== 'object' || value === null) return value
  const it = value as Tagged
  switch (it['~']) {
    case undefined:
      return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, decode(v)]))
    case 'undefined':
      return undefined
    case 'bigint':
      return BigInt(it.value as string)
    case 'regexp':
      return new RegExp(it.source as string, it.flags as string)
    case 'map':
      return new Map((it.entries as Array<[string, string[]]>).map(([k, v]) => [k, new Set(v)]))
    case 'object':
      return new (class Leaf {})()
    case 'function': {
      const table = new Map((it.table as Array<[unknown, unknown]>).map(([k, v]) => [k, decode(v)]))
      return record(arg => table.get(arg))
    }
    default:
      return Number(it['~'])
  }
}

// ── The functions compared ──────────────────────────────────────────────────

type Case = [fn: string, args: unknown, result: unknown]

/** A visitor that writes down what it is called with. */
const trace: core.FilterVisitor<unknown> = {
  comparison: (field, op, value) => [field, op, value],
  and: children => ({ and: children.map(child => child ?? null) }),
  or: children => ({ or: children.map(child => child ?? null) }),
  not: child => ({ not: child ?? null }),
}
const traceRelations: core.FilterVisitor<unknown> = {
  ...trace,
  relation: (field, op, operand) => [field, op, core.isPlainObject(operand) ? operand : null],
}

const all = { ...core, ...url } as Record<string, unknown>
const names = (list: string[]) => list.map(name => [name, all[name] as Fn] as const)
type Fn = (...args: any[]) => unknown

const functions = new Map<string, Fn>([
  ...names(['parseUrl', 'splitUrlSegments']),
  ...names(['isPrimitive', 'isPlainObject', 'isLogicalKey', 'isRelationOp', 'isRelationPredicate']),
  ...names(['hasRelationOp', 'isNullsPlacement', 'isAggregateFn', 'isAggregateExpr', 'isBucketExpr']),
  ...names(['isAggregateOfExpr', 'isSelectArithExpr', 'resolveAlias', 'groupByFields']),
  ...names(['validateAggregateExpr', 'resolveBuckets', 'resolveNested']),
  ...names(['parseArith', 'formatArith', 'arithNames', 'arithNullable', 'validateArith']),
  ...names(['arithAdd', 'arithMul']),
  ...names(['bucketLabel', 'nextBucketLabel', 'bucketSeries', 'bucketStartInstant', 'checkTimeZone']),
  ['walkFilter', filter => core.walkFilter(filter, trace) ?? null],
  ['walkRelations', filter => core.walkFilter(filter, traceRelations) ?? null],
  // (it stores the insights of relations in the controls)
  ['computeInsights', (filter, controls) => [core.computeInsights(filter, controls), controls ?? null]],
  ['getInsights', query => core.getInsights(query)],
  // (one query through everything a server does with it)
  [
    'query',
    text => {
      const { filter, controls, insights } = url.parseUrl(text)
      return {
        ...{ filter, controls, insights },
        ...(Object.keys(filter).length > 0 ? { walked: core.walkFilter(filter, traceRelations) } : {}),
        ...(controls.$groupBy ? { fields: core.groupByFields(controls) } : {}),
        ...(controls.$select || controls.$rowOrder ? { resolved: core.resolveBuckets(controls) } : {}),
        ...('$from' in controls ? { nested: core.resolveNested(controls) } : {}),
      }
    },
  ],
])

/** Errors of the engine, not of the library: their text is not compared, nor when they happen. */
const ENGINE = /not a function|not iterable|Cannot read prop|Cannot use 'in'|Cannot convert|call stack/

function run(fn: string, input: unknown): Case | undefined {
  const values = decode(input) as unknown[]
  try {
    return [fn, input, { ok: encode(functions.get(fn)!(...values)) }]
  } catch (error) {
    const { message } = error as Error
    return ENGINE.test(message) ? undefined : [fn, input, { error: message }]
  }
}

// ── Inputs of the specs ─────────────────────────────────────────────────────

const SPECS = [
  'core/src/aggregate',
  'core/src/arith',
  'core/src/calendar',
  'core/src/insights',
  'core/src/nested',
  'core/src/walk',
  'url/src/parse-url',
  'url/src/tokens',
]
const MAX_INPUT = 1500
const MAX_CASES = 250

/**
 * Whether a date is safe to commit. The clocks of a zone are a law that changes, and the data of a
 * JDK may be older or newer than Node's: later dates only in zones that have kept theirs for long.
 */
const SETTLED = Date.UTC(2025, 0, 1)
const STEADY = ['UTC', 'Europe/Berlin', 'America/New_York', 'Asia/Kolkata', 'Australia/Sydney', 'Pacific/Chatham']
function settled(values: unknown[]): boolean {
  const at = typeof values[0] === 'number' ? values[0] : Date.parse(String(values[0]).slice(0, 10))
  const zones = values.slice(1).flatMap(v => (core.isPlainObject(v) ? [v.tz] : [v]))
  return !(at >= SETTLED) || !zones.some(z => core.checkTimeZone(z).ok && !STEADY.includes(z as string))
}

/** Runs the specs with every library function recorded and `expect` doing nothing. */
async function specInputs(root: string): Promise<Array<[string, unknown]>> {
  const inputs = new Map<string, Map<string, unknown>>()
  const add = (fn: string, values: unknown[]) => {
    if (/^(bucketL|bucketStart|nextBucket)/.test(fn) && !settled(values)) return
    const input = encode(values)
    const text = JSON.stringify(input)
    if (text.length > MAX_INPUT) return
    if (!inputs.has(fn)) inputs.set(fn, new Map())
    inputs.get(fn)!.set(text, input)
  }
  const recorded = (fn: string, call: Fn): Fn => (...values) => {
    const wrapped = values.map(value =>
      typeof value === 'function'
        ? record(value as Fn)
        : core.isPlainObject(value) && Object.values(value).some(v => typeof v === 'function')
          ? Object.fromEntries(Object.entries(value).map(([k, v]) => [k, typeof v === 'function' ? record(v as Fn) : v]))
          : value
    )
    let before: unknown[] | undefined
    try {
      before = fn === 'computeInsights' ? (decode(encode(wrapped)) as unknown[]) : wrapped
    } catch {
      // (nested too deeply for JSON)
    }
    try {
      return call(...wrapped)
    } finally {
      try {
        if (before) add(fn, before)
      } catch {
        // (nested too deeply for JSON)
      }
    }
  }
  const mock: Record<string, unknown> = { ...all, MAX_EXPR_CHAIN: 1024, tokens: [], buildUrl: () => '' }
  for (const name of functions.keys()) if (name in all) mock[name] = recorded(name, all[name] as Fn)
  mock.walkFilter = (filter: unknown, visitor: never) => {
    for (const fn of ['walkFilter', 'walkRelations']) {
      try {
        add(fn, [filter])
      } catch {
        // (nested too deeply for JSON)
      }
    }
    return core.walkFilter(filter as never, visitor)
  }
  mock.bucketer = (unit: never, tz = 'UTC', weekStart: never = 'mon' as never) => {
    const label = core.bucketer(unit, tz, weekStart)
    return (ms: never) => {
      add('bucketLabel', [ms, unit, tz, weekStart])
      return label(ms)
    }
  }
  mock.bucketLabelUncached = mock.bucketLabel
  mock.lex = (text: string) => {
    add('parseUrl', [text])
    add('parseUrl', [encodeURIComponent(text)])
    return []
  }

  const tests: Array<() => unknown> = []
  const quiet: unknown = new Proxy(() => {}, {
    get: (_, key) => (key === 'then' || typeof key === 'symbol' ? undefined : quiet),
    apply: () => quiet,
  })
  const it = Object.assign((_: string, test: () => unknown) => tests.push(test), {
    each: (rows: unknown[]) => (_: string, test: Fn) => {
      for (const row of rows) tests.push(() => (Array.isArray(row) ? test(...row) : test(row)))
    },
  })
  const expect = Object.assign(
    (value: unknown) => {
      if (typeof value === 'function') {
        try {
          value()
        } catch {
          // (an expected error)
        }
      }
      return quiet
    },
    { objectContaining: () => quiet }
  )
  const describe = (_: string, body: () => void) => body()
  const modules: Record<string, Record<string, unknown>> = {
    'recorder:vitest': { it, expect, describe, vi: quiet },
    'recorder:uniqu': mock,
  }
  Object.assign(globalThis, { recorderModules: modules })
  const isSpec = (file?: string) => file !== undefined && /\.spec\.ts$/.test(file)
  registerHooks({
    resolve: (specifier, context, next) =>
      isSpec(context.parentURL)
        ? { url: specifier === 'vitest' ? 'recorder:vitest' : 'recorder:uniqu', shortCircuit: true }
        : next(specifier, context),
    load: (file, context, next) => {
      if (file in modules) {
        const source = Object.keys(modules[file])
          .map(name => `export const ${name} = recorderModules['${file}'].${name}`)
          .join('\n')
        return { format: 'module', source, shortCircuit: true }
      }
      if (!isSpec(file)) return next(file, context)
      const options = { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2023 }
      const source = ts.transpileModule(readFileSync(new URL(file), 'utf8'), { compilerOptions: options })
      return { format: 'module', source: source.outputText, shortCircuit: true }
    },
  })
  for (const spec of SPECS) {
    tests.length = 0
    await import(pathToFileURL(path.resolve(root, 'packages', `${spec}.spec.ts`)).href)
    let failed = 0
    for (const test of tests) {
      try {
        await test()
      } catch {
        failed++
      }
    }
    console.log(`${spec}: ${tests.length} tests${failed ? `, ${failed} stopped early` : ''}`)
  }

  const out: Array<[string, unknown]> = []
  for (const [fn, cases] of inputs) {
    const list = [...cases.values()]
    const step = Math.max(1, list.length / MAX_CASES)
    for (let i = 0; i < list.length; i += step) out.push([fn, list[Math.floor(i)]])
    console.log(`${fn}: ${list.length} inputs`)
  }
  return out
}

// ── Random inputs ───────────────────────────────────────────────────────────

let state = Number(args.seed)
function random(): number {
  state = (state + 0x6d2b79f5) | 0
  let t = Math.imul(state ^ (state >>> 15), 1 | state)
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296
}
const below = (n: number) => Math.floor(random() * n)
const pick = <T>(list: readonly T[]): T => list[below(list.length)]
const some = (max: number, make: () => string, separator: string) =>
  Array.from({ length: 1 + below(max) }, make).join(separator)

const FIELDS = ['a', 'b', 'age', 'status', 'client.name', 'items.0.qty', '_id', '007', 'createdAt', 'n']
const PIECES = [
  ...'&^()!{}=<>~,\'\\|:$-+*/%. \t\n0159azT_#"@é\u2028\u00A0\uFEFF',
  ...['&&', '%27', '%5C', "\\'", '%C2%A0', '%20', '%2B', '%26', '%', '%E2%82%AC', '%C0%80', '%ED%A0%80', '%2527'],
  ...['$some(', '$none(', '!(', '$with=', '$select=', '$from=(', '$having=', '$sort=', '$rowOrder=', '$groupBy='],
  ...['bucket(', 'count(', 'sum(', 'expr(', 'coalesce(', 'countDistinct(', ':first', ':last', ':x', '|', '*'],
  ...['true', 'null', '-0', '1e3', '9007199254740993', '0.30000000000000004', '1.50', '😀', '2026-01-01'],
  ...['$limit=', '$skip=0x1F', '$count', '$exists=', '$!exists=', 'week,,sun', 'Europe/Berlin', 'US/Eastern'],
]

const literal = (): string =>
  pick([
    () => String(below(200) - 50),
    () => (random() * 100).toFixed(below(20)),
    () => pick(['true', 'false', 'null', 'ACTIVE', 'in-progress', '2026-03-29', '2026-03-29T14:00', '/^Jo/i']),
    () => `'${pick(['New York', "O\\'Brien", 'a&b', '(x', '50%25', 'a,b', '1', ''])}'`,
    () => pick(['John Doe', 'John+Doe', 'John%20Doe', "O'Brien", '9007199254740992', '12345678901234567.89']),
  ])()
const term = (depth: number): string =>
  pick([
    () => `${pick(FIELDS)}${pick(['=', '!=', '>', '>=', '<', '<=', '~='])}${literal()}`,
    () => `${pick(FIELDS)}${pick(['', '!'])}{${some(3, literal, ',')}}`,
    () => `${below(10)}${pick(['<', '<='])}${pick(FIELDS)}${pick(['<', '<='])}${literal()}`,
    () => `${pick(['$exists', '$!exists'])}=${some(3, () => pick(FIELDS), ',')}`,
    () => (depth > 0 ? `${pick(['', '!'])}(${filter(depth - 1)})` : 'a=1'),
    () => (depth > 0 ? `${pick(FIELDS)}=${pick(['$some', '$none'])}(${filter(depth - 1)})` : 'b=2'),
  ])()
const filter = (depth: number): string =>
  Array.from({ length: 1 + below(3) }, () => term(depth)).reduce((l, r) => `${l}${pick(['&', '&', '^'])}${r}`)
const arith = (depth: number): string =>
  depth === 0 || random() < 0.4
    ? pick([() => pick(['price', 'qty', 'n', 'a', 'total']), () => String(below(20)), () => '1.5e-3'])()
    : pick([
        () => `${arith(depth - 1)}${pick(['%2B', '+', '-', '*', '/'])}${arith(depth - 1)}`,
        () => `(${arith(depth - 1)})`,
        () => `-${arith(depth - 1)}`,
        () => `coalesce(${arith(depth - 1)},${arith(depth - 1)})`,
      ])()
const alias = () => `:${pick(['n', 'total', 'day', 'x', 'a', 'cnt'])}`
const computed = (): string =>
  pick([
    () => `${pick(core.AGGREGATE_FNS)}(${pick(['*', ...FIELDS])})${pick(['', alias()])}`,
    () => `countDistinct(${some(3, () => pick(FIELDS), ',')})${pick(['', alias()])}`,
    () => `${pick(['count', 'sum'])}(${pick(FIELDS)}|${filter(1)})${alias()}`,
    () => `${pick(['sum', 'avg', 'expr', 'expr', 'min'])}(${arith(3)})${alias()}`,
    () =>
      `bucket(createdAt,${pick(core.BUCKET_UNITS)}${pick(['', ",'Europe/Berlin'", ',America/New_York', ',,sun', ',UTC,mon'])})${pick(['', ':day', ':week'])}`,
  ])()
const order = () => `${pick(['', '-'])}${pick([...FIELDS, '5', '12'])}${pick(['', '', ':first', ':last'])}`
const grouped = (): string =>
  [
    `$groupBy=${some(2, () => pick(['day', 'week', 'status', 'a', 'n']), ',')}`,
    `$select=${some(4, () => (random() < 0.6 ? computed() : pick(['day', 'a', 'status', 'n'])), ',')}`,
    ...(random() < 0.4 ? [`$rowOrder=${some(2, order, ',')}`] : []),
    ...(random() < 0.3 ? [`$having=${filter(1)}`] : []),
  ].join('&')
const control = (depth: number): string =>
  pick([
    () => `$select=${some(4, () => pick(FIELDS), ',')}`,
    () => `$select=${some(3, () => `${pick(['', '-'])}${pick(FIELDS)}`, ',')}`,
    () => `${pick(['$sort', '$order'])}=${some(3, order, ',')}`,
    () => `${pick(['$limit', '$skip', '$top'])}=${pick(['10', '', '1e2', ' 7 ', '0x10', 'abc', '-1', '.5', '5.', 'Infinity'])}`,
    () => pick(['$count', '$search=it%27s', '$custom=a=b', '$actions']),
    () => `$with=${some(2, () => pick(['posts', 'author']) + (depth > 0 ? `(${query(depth - 1)})` : ''), ',')}`,
    () => grouped(),
    () => `$from=(${grouped()})&${grouped()}`,
  ])()
const query = (depth: number): string => some(3, () => (random() < 0.5 ? filter(2) : control(depth)), '&')

function mutate(text: string, seeds: readonly string[]): string {
  const at = below(text.length + 1)
  const to = Math.min(text.length, at + 1 + below(random() < 0.2 ? 12 : 3))
  return pick([
    () => text.slice(0, at) + text.slice(to),
    () => text.slice(0, at) + pick(PIECES) + text.slice(at),
    () => text.slice(0, at) + pick(PIECES) + text.slice(to),
    () => text.slice(0, at) + text.slice(at, to).repeat(2) + text.slice(to),
    () => text.slice(0, at) + encodeURIComponent(Buffer.from(text.slice(at, to)).toString()) + text.slice(to),
    () => {
      const other = pick(seeds)
      return text.slice(0, at) + other.slice(below(other.length + 1))
    },
    () => `${text}&${pick(seeds)}`,
  ])()
}

/** Two known differences: names every JavaScript object inherits, and `-1` after a `$select` list. */
const INHERITED = Object.getOwnPropertyNames(Object.prototype)
const differs = (text: string) => {
  let decoded = text
  for (let i = 0; i < 3; i++) decoded = decoded.replace(/%2D/gi, '-').replace(/%25/g, '%')
  const selects = decoded.split(/\$select/).length > 2 || /%24select/i.test(decoded)
  return INHERITED.some(name => decoded.includes(name)) || (selects && /-(\d|length)/.test(decoded))
}

const HOSTILE = [null, 0, 1, -1, 5, '', '*', 'a', 'n', '__as_x', [], {}, true, false, ['a'], [null], { a: 1 }]
const HOSTILE_KEYS = ['$as', '$fn', '$field', '$expr', '$bucket', '$where', '$and', '$not', '$some', '$from', 'a', '7']

/** The value with one part, chosen at random, replaced, removed or added. */
function damage(value: unknown): unknown {
  if (typeof value !== 'object' || value === null || '~' in value || random() < 0.12) return pick(HOSTILE)
  const copy = (Array.isArray(value) ? [...value] : { ...value }) as Record<string, unknown>
  const keys = Object.keys(copy)
  if (!Array.isArray(value) && (keys.length === 0 || random() < 0.12)) {
    copy[pick(HOSTILE_KEYS)] = pick([...HOSTILE, { a: 1 }, ['a', 'b'], 'day', 'sum'])
    return copy
  }
  if (keys.length === 0) return pick(HOSTILE)
  const key = pick(keys)
  if (Array.isArray(value) && random() < 0.15) return [...value, value[Number(key)]]
  if (!Array.isArray(value) && random() < 0.15) delete copy[key]
  else copy[key] = damage(copy[key])
  return copy
}

const STRUCTURED = new Set([
  ...['computeInsights', 'resolveBuckets', 'resolveNested', 'groupByFields'],
  ...['validateAggregateExpr', 'validateArith', 'formatArith', 'arithNames', 'walkFilter', 'walkRelations'],
  ...['isRelationPredicate', 'hasRelationOp', 'isAggregateExpr', 'isBucketExpr', 'isAggregateOfExpr', 'isSelectArithExpr'],
])

function* randomQueries(count: number, seeds: readonly string[]): Generator<Case> {
  const seen = new Set<string>()
  while (seen.size < count) {
    let text = random() < 0.5 ? pick(seeds) : query(2)
    if (random() < 0.45) for (let i = 1 + below(2); i > 0; i--) text = mutate(text, seeds)
    if (text.length > 1500 || seen.has(text) || differs(text)) continue
    seen.add(text)
    const result = run('query', [text])
    if (result) yield result
  }
}

function* randomStructures(count: number, cases: readonly Case[]): Generator<Case> {
  const seeds = cases.filter(([fn]) => STRUCTURED.has(fn))
  for (let i = 0; i < count; i++) {
    const [fn, input] = pick(seeds)
    const values = [...(input as unknown[])]
    if (values.length === 0) continue
    // (options and callbacks stay as they are)
    const at = fn === 'computeInsights' ? below(values.length) : 0
    for (let j = 1 + below(3); j > 0; j--) values[at] = damage(values[at])
    const result = run(fn, values)
    if (result) yield result
  }
}

function* randomDates(count: number): Generator<Case> {
  const zones = ['UTC', ...Intl.supportedValuesOf('timeZone')].filter(z => core.checkTimeZone(z).ok)
  const end = committed ? SETTLED : Date.UTC(2100, 0, 1)
  for (let i = 0; i < count; i++) {
    const ms = core.BUCKET_MIN_INSTANT + below(end - core.BUCKET_MIN_INSTANT)
    const tz = pick(zones)
    const unit = pick(core.BUCKET_UNITS)
    const weekStart = pick(core.WEEK_STARTS)
    const label = core.bucketLabel(ms, unit, tz, weekStart)!
    for (const result of [
      run('bucketLabel', [ms, unit, tz, weekStart]),
      run('nextBucketLabel', [label, unit, { tz, weekStart }]),
      run('bucketStartInstant', [label, tz]),
    ]) {
      if (result) yield result
    }
  }
}

// ── Output ──────────────────────────────────────────────────────────────────

mkdirSync(args.out, { recursive: true })
function write(file: string, cases: Iterable<Case>): Case[] {
  const list = [...cases]
  writeFileSync(path.join(args.out, file), `[\n${list.map(c => JSON.stringify(c)).join(',\n')}\n]\n`)
  console.log(`${file}: ${list.length} cases`)
  return list
}

const specsFile = path.join(here, 'golden/query/specs.json')
const specs = args.specs
  ? await specInputs(args.specs)
  : (JSON.parse(readFileSync(specsFile, 'utf8')) as Case[]).map(([fn, input]): [string, unknown] => [fn, input])
const runAll = (inputs: Array<[string, unknown]>) =>
  inputs.map(([fn, input]) => run(fn, input)).filter(c => c !== undefined)
const specCases = runAll(specs)
const strings = specCases
  .filter(([fn, input]) => fn === 'parseUrl' && (input as string[])[0].length < 400)
  .map(([, input]) => (input as string[])[0])

if (committed) {
  write('specs.json', specCases)
  writeZones()
}
const count = Number(args.random)
const CHUNK = 10_000
for (let from = 0; from < count; from += CHUNK) {
  const n = Math.min(CHUNK, count - from)
  const suffix = committed ? '' : `-${from / CHUNK}`
  write(`queries${suffix}.json`, randomQueries(n, strings))
  write(`structures${suffix}.json`, randomStructures(n, specCases))
  write(`dates${suffix}.json`, randomDates(Math.ceil(n / 3)))
}

/** Every name of a zone or an alias that the runtimes know. */
function writeZones() {
  const file = path.join(here, '../query/src/main/resources/dev/atscript/query/time-zones.txt')
  const known = new Set(Intl.supportedValuesOf('timeZone'))
  try {
    for (const line of readFileSync(file, 'utf8').trim().split('\n')) known.add(line.split('=')[0])
  } catch {
    // (the first time)
  }
  for (const name of [...known]) {
    const target = /use "([^"]+)"$/.exec((core.checkTimeZone(name) as { message?: string }).message ?? '')
    if (target) known.add(target[1])
  }
  const lines = [...known].sort().flatMap(name => {
    const check = core.checkTimeZone(name)
    if (check.ok) return check.tz
    const target = /is an alias — use "([^"]+)"$/.exec(check.message)
    return target ? `${name}=${target[1]}` : []
  })
  mkdirSync(path.dirname(file), { recursive: true })
  writeFileSync(file, `${lines.join('\n')}\n`)
  write('zones.json', runAll([...known].sort().map(name => ['checkTimeZone', [name.toLowerCase()]])))
}
