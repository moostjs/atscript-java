/** Requests for totals and groups that reach every rule: each function on each field, and random ones. */
import { buildUrl } from '@uniqu/url/builder'

import type { TTableLayout } from '../packages/java/src/tables.ts'
import { random } from './payloads.ts'

const FNS = ['sum', 'avg', 'min', 'max', 'count', 'countDistinct', 'first', 'last']
const UNITS = ['hour', 'day', 'week', 'month', 'quarter', 'year']
const ZONES = [undefined, 'UTC', 'Europe/Amsterdam', 'asia/kolkata', 'America/New_York', 'Nowhere/Town']
const VALUES = [0, 5, 1.5, -1, '5', 'x', '12.50', true, null, 'Ann B', '9007199254740993', 1700000000000]

export function aggregateRequests(name: string, layout: TTableLayout, many: number, wide = 40): string[] {
  const out: string[] = []
  const ask = (query: object, at = 'query') => {
    // (what cannot be written as a URL is no request)
    try {
      // (a space at the end of an address is dropped on the way)
      out.push(`${at}?${buildUrl(query as never)}`.replace(/ $/, '%20'))
    } catch {}
  }
  const columns = layout.columns.slice(0, wide)
  const paths = columns.map(column => column.path)
  const times = columns.filter(column => column.design === 'number' && /at$|time|when/i.test(column.path)).map(column => column.path)
  const [first, last] = [paths[0]!, paths.at(-1)!]
  const id = layout.primaryKey[0] ?? first
  const others = [...(layout.objects ?? []).map(({ path }) => path), ...(layout.inside ?? []).slice(0, 2), ...(layout.relations ?? []).map(({ name }) => name), 'nope']

  for (const path of [...paths, ...others]) {
    ask({ controls: { $groupBy: [path] } })
    ask({ controls: { $groupBy: [path], $count: true } })
    for (const $fn of FNS) {
      const $rowOrder = $fn === 'first' || $fn === 'last' ? { $rowOrder: { [id]: -1 } } : {}
      ask({ controls: { $select: [{ $fn, $field: path }], ...$rowOrder } })
    }
    ask({ controls: { $groupBy: ['b'], $select: [{ $bucket: 'week', $field: path, $as: 'b' }, { $fn: 'count', $field: '*' }] } })
    ask({ controls: { $select: [{ $fn: 'sum', $expr: { $op: '*', $args: [path, 2] }, $as: 's' }] } })
    ask({ controls: { $select: [{ $fn: 'max', $field: path, $as: 'm' }], $having: { m: { $gte: 5 } } } })
    ask({ controls: { $select: [{ $fn: 'count', $field: '*', $as: path }], $groupBy: [first] } })
    ask({ controls: { $select: [{ $fn: 'first', $field: id, $as: 'f' }], $rowOrder: { [path]: 1 } } })
    ask({ controls: { $select: [{ $fn: 'count', $field: '*', $as: 'n', $where: { [path]: { $ne: null } } }] } })
    ask({ controls: { $select: [{ $fn: 'max', $field: 'k' }], $from: { $groupBy: [path], $select: [{ $fn: 'min', $field: path, $as: 'k' }] } } })
    ask({ controls: { $select: [path, { $fn: 'count', $field: '*' }], $groupBy: [path], $having: { [path]: 5 }, $sort: { [path]: -1 } } })
  }
  for (const field of times) {
    for (const $bucket of UNITS) for (const $tz of ZONES) ask({ controls: { $groupBy: ['b'], $select: [{ $bucket, $field: field, $as: 'b', ...($tz ? { $tz } : {}) }, { $fn: 'count', $field: '*' }], $sort: { b: 1 } } })
    for (const $weekStart of ['sun', 'mon', 'sat', 'x']) ask({ controls: { $groupBy: ['b'], $select: [{ $bucket: 'week', $field: field, $as: 'b', $weekStart }] } })
  }
  out.push(
    'query?$select=count(*)', 'query?$select=count(*)&$count', 'query?$groupBy=', 'query?$groupBy', `query?$groupBy=${first}&$select=`, `query?$groupBy=&$select=${first}`, 'query?$groupBy=&$count',
    `pages?$groupBy=${first}`, 'pages?$select=count(*)', 'one/1?$select=count(*)', `one/1?$groupBy=${first}`, `query?$groupBy=${first}&$select=-${last}`, `query?$groupBy=${first}&$with=nope`,
    `query?$groupBy=${first}&$with=`, `query?$groupBy=${first}&$limit=-1`, `query?$groupBy=${first}&$limit=x`, `query?$groupBy=${first}&$limit=0`, `query?$groupBy=${first}&$skip=2`, `query?$groupBy=${first}&$skip=1.5`,
    `query?$groupBy=${first}&$limit=99999999999999999999`, `query?$groupBy=${first}&$actions=true`, `query?$groupBy=${first}&$nope=1`, `query?$groupBy=${first}&$page=1`, `query?$groupBy=${first}&$search=dry`, `query?$groupBy=${first}&$search=%20`,
    `query?$groupBy=${first}&$search=%20&$count`, `query?$groupBy=${first}&$search=dry&$index=nope`, `query?$groupBy=${first}&$search=dry&$count`, `query?$groupBy=${first}&$index=nope`, `query?$groupBy=${first}&$rank=false`,
    `query?$groupBy=${first}&$snippet=${last}`, `query?$groupBy=${first},${first}`, `query?$groupBy=${first}&$select=${last}`, `query?$groupBy=${first}&$select=${last},count(*)`, `query?$groupBy=${first}&$sort=${last}`, `query?$groupBy=${first}&$sort=nope`,
    `query?$groupBy=${first}&$having=nope=1`, `query?$groupBy=${first}&$having=${last}=1`, `query?$groupBy=${first}&nope=1`, `query?$groupBy=${first}&${first}!=null`, `query?$groupBy=${first}&$having=${first}!=null`,
    `query?$select=median(${last})`, `query?$select=sum(*)`, `query?$select=count(*):_id`, `query?$select=count(*):n,count(*):n`, `query?$select=count(*):__as_n`, 'query?$from=1&$select=count(*)', 'query?$from=()&$select=count(*)',
    `query?$select=first(${last})`, `query?$groupBy=${first}&$rowOrder=${last}`, `query?$select=${first},count(*)`, `query?$select=count(*)&$sort=count_star`, `query?$select=count(*)&$sort=-count_star:last&$limit=1&$skip=0`, 'query?$select=nope(*)',
    `query?$groupBy=${first}&$select=${first}&$sort=${first}:last`, `query?$groupBy=${first}&$select=${first}&$sort=-${first}:first`, `query?$groupBy=${first}&$nulls=1`
  )

  // ── Random ones, most of them right ──
  const next = random(`aggregates ${name}`)
  const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
  const some = <T>(p: number, value: () => T): T | undefined => (next() < p ? value() : undefined)
  const list = <T>(from: number, to: number, make: () => T) => Array.from({ length: from + Math.floor(next() * (to - from + 1)) }, make)
  const numbers = columns.filter(({ design }) => /number|decimal|long/.test(design)).map(({ path }) => path)
  const plain = columns.filter(({ storage, encrypted, writeOnly }) => storage !== 'json' && !encrypted && !writeOnly).map(({ path }) => path)
  const field = () => (next() < 0.97 ? pick(plain.length > 0 ? plain : paths) : pick([...paths, ...others]))
  const number = () => (numbers.length > 0 && next() < 0.95 ? pick(numbers) : field())
  const condition = (names: () => string, depth = 0): object => {
    const kind = next()
    if (depth < 2 && kind < 0.1) return { $or: list(1, 3, () => condition(names, depth + 1)) }
    if (depth < 2 && kind < 0.15) return { $not: condition(names, depth + 1) }
    const at = names()
    if (kind < 0.3) return { [at]: { $ne: null } }
    if (kind < 0.35) return { [at]: { $in: list(0, 3, () => pick(VALUES)) } }
    if (kind < 0.38) return { [at]: { $regex: '/^A/i' } }
    return { [at]: { [pick(['$eq', '$ne', '$gt', '$gte', '$lt', '$lte'])]: pick(VALUES) } }
  }
  const expr = (leaf: () => string, depth = 0): unknown =>
    depth > 2 || next() < 0.3 ? (next() < 0.7 ? leaf() : pick([1, 2.5, 0, 100]))
      : { $op: pick(['+', '-', '*', '/', 'coalesce']), $args: [expr(leaf, depth + 1), expr(leaf, depth + 1)] }
  const level = (names: { field(): string; number(): string; time(): string | undefined }, grouped: number) => {
    const $select: any[] = []
    const $groupBy: string[] = []
    const aliases: string[] = []
    const counted: string[] = []
    for (const key of new Set(list(grouped, 2, names.field))) $groupBy.push(key)
    const time = names.time()
    if (time && next() < 0.35) {
      const $as = `b${aliases.length}`
      $select.push({ $bucket: pick(UNITS), $field: time, $as, ...(next() < 0.5 ? { $tz: pick(ZONES.slice(1, 5)) } : {}), ...(next() < 0.3 ? { $weekStart: pick(['sun', 'wed']) } : {}) })
      $groupBy.push($as)
      aliases.push($as)
    }
    for (const key of $groupBy) if (!aliases.includes(key) && next() < 0.8) $select.push(key)
    let ordered = false
    for (const i of list(next() < 0.05 ? 0 : 1, 4, () => 0).keys()) {
      const kind = next()
      const $as = `a${i}`
      const $where = some(0.2, () => condition(names.field))
      const where = $where ? { $where } : {}
      if (kind < 0.15) $select.push({ $fn: 'count', $field: '*', $as, ...where })
      else if (kind < 0.25) $select.push({ $fn: 'countDistinct', $field: next() < 0.5 ? names.field() : [...new Set(list(2, 3, names.field))], $as, ...where })
      else if (kind < 0.4) { $select.push({ $fn: pick(['first', 'last']), $field: names.field(), $as }); ordered = true }
      else if (kind < 0.5) $select.push({ $fn: pick(['sum', 'avg', 'min', 'max']), $expr: expr(names.number), $as, ...where })
      else if (kind < 0.6 && counted.length > 0) $select.push({ $expr: expr(() => pick(counted)), $as })
      else $select.push({ $fn: pick(['sum', 'avg', 'min', 'max']), $field: names.number(), $as, ...where })
      aliases.push($as)
      if (kind < 0.25 || kind >= 0.4) counted.push($as)
    }
    const result = () => (next() < 0.97 ? pick([...$groupBy, ...aliases, 'nope'].slice(0, -1).concat(aliases.length + $groupBy.length ? [] : ['nope'])) : names.field())
    const orderOf = (from: () => string) => Object.fromEntries(list(1, 2, () => [from(), pick([1, -1])]))
    const $rowOrder = ordered || next() < 0.05 ? orderOf(names.field) : undefined
    const $having = some(0.35, () => condition(result))
    return { $groupBy, $select, aliases, result, orderOf, ...($rowOrder ? { $rowOrder } : {}), ...($having ? { $having } : {}) }
  }
  const table = { field, number, time: () => (times.length > 0 ? pick(times) : undefined) }
  const nulls = (order: object | undefined) => order && some(0.4, () => ({ [Object.keys(order)[0]!]: pick(['first', 'last']) }))
  for (let i = 0; i < many; i++) {
    const { aliases, result, orderOf, ...controls } = level(table, 0) as any
    const inner = i % 4 === 3 && controls.$groupBy.length > 0 ? controls : undefined
    let outer = controls
    let order = { result, orderOf }
    if (inner) {
      const keys = [...controls.$groupBy, ...aliases]
      const outside = level({ field: () => pick(keys), number: () => pick(keys), time: () => pick([...keys, undefined]) }, 0) as any
      order = outside
      const { aliases: _, result: __, orderOf: ___, ...rest } = outside
      const $nulls = nulls(inner.$rowOrder)
      outer = { ...rest, $select: JSON.parse(JSON.stringify(rest.$select).replaceAll('"$as":"', '"$as":"o')), $groupBy: rest.$groupBy.map((key: string) => (/^b\d$/.test(key) && !keys.includes(key) ? `o${key}` : key)), $from: { ...inner, ...($nulls ? { $nulls } : {}) } }
      delete outer.$having
    }
    const $sort = inner ? some(0.3, () => ({ [outer.$select[0]?.$as ?? outer.$groupBy[0] ?? 'nope']: -1 })) : some(0.4, () => order.orderOf(order.result))
    const $nulls = nulls($sort ?? outer.$rowOrder)
    ask({
      filter: some(0.3, () => condition(field)) ?? {},
      controls: {
        ...outer, ...($sort ? { $sort } : {}), ...($nulls ? { $nulls } : {}), ...(next() < 0.15 ? { $count: true } : {}), ...(next() < 0.2 ? { $limit: pick([0, 1, 5]) } : {}), ...(next() < 0.1 ? { $skip: 1 } : {}),
        ...((layout.search || layout.searchable) && next() < 0.15 ? { $search: pick(['dry', '12', ' ']) } : {}),
      },
    })
  }
  return [...new Set(out)]
}
