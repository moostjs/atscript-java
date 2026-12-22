/** Write requests that reach every rule of a table. */
import type { TAtscriptAnnotatedType } from '@atscript/typescript/utils'

import type { TColumnLayout, TTableLayout } from '../packages/java/src/tables.ts'
import { liveWrites } from './fill.ts'
import { payloads, random } from './payloads.ts'

export type TWrite = [method: string, at: string, body?: unknown]
type TRow = Record<string, unknown>

const ODD: unknown[] = [null, true, 'x', '', 5, -1.5, 1e21, [], {}, [1, 'a'], { a: 1 }]
const ONLY_OPS: unknown[] = [{ $inc: 2 }, { $dec: 0.5 }, { $mul: 3 }, { $inc: 'x' }, { $inc: 1, $mul: 2 }]

export function writesOf(
  layout: TTableLayout,
  type: TAtscriptAnnotatedType,
  name: string,
  count: number,
  live: boolean
): TWrite[] {
  const next = random(`${name}/writes`)
  const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
  const valid = validRows(type, name, count)
  const rows = [...valid, ...payloads(type, `${name}/rows`, count).filter(isRow)]
  const out: TWrite[] = []
  const key = keyOf(layout, type, 0)
  const flag = (row: TRow, i: number): TRow =>
    layout.version && i % 3 > 0
      ? { ...row, ...(i % 3 === 1 ? { [layout.version]: pick([0, 1, 5]) } : { $cas: { [layout.version]: pick([0, 1, 5]) } }) }
      : row

  // Whole rows
  rows.forEach((row, i) => {
    const keyed = { ...row, ...keyOf(layout, type, i % 5) }
    out.push(['POST', '/', row], ['POST', i % 2 ? '/?$onConflict=ignore' : '/', keyed], ['PUT', '/', flag(keyed, i)])
    if (i % 4 === 0) out.push(['PUT', '/', row])
  })
  for (let i = 0; i < valid.length; i += 3) {
    const some = valid.slice(i, i + 3)
    const keyed = some.map((row, k) => ({ ...row, ...keyOf(layout, type, k) }))
    out.push(['POST', '/', some], ['POST', '/', keyed], ['PUT', '/', keyed.map(flag)], ['PATCH', '/', keyed.map(flag)])
    out.push(['POST', '/?$onConflict=ignore', [...keyed, ...keyed.slice(0, 1)]], ['PUT', '/', [...some, rows[1] ?? {}]])
  }

  // One field at a time
  const row = valid[0] ?? {}
  const full = Object.assign({}, ...valid.slice(0, 6).reverse(), key) as TRow
  for (const [top, prop] of (type.type as any).props as Map<string, TAtscriptAnnotatedType>) {
    const good = [...validValues(prop, `${name}/${top}`).slice(0, 6), ...payloads(prop, `${name}/${top}`, 6)]
    for (const value of [...good, ...ODD]) out.push(['PATCH', '/', { ...key, [top]: value }])
    for (const value of ONLY_OPS) out.push(['PATCH', '/', { ...key, [top]: value }])
    for (const value of [good[0], ...ODD.slice(0, 5)]) {
      out.push(['PUT', '/', { ...full, [top]: value }], ['POST', '/', { ...full, [top]: value }])
    }
    const { [top]: _, ...without } = full
    out.push(['PUT', '/', without], ['POST', '/', without])
    // (rows in place of a relation have requests of their own)
    for (const value of isRelation(prop) ? [] : inside(prop, good.slice(0, 3))) out.push(['PATCH', '/', { ...key, [top]: value }])
  }

  // Several fields, versions, keys
  valid.forEach((given, i) => {
    const some = Object.fromEntries(Object.entries(given).filter(() => next() < 0.5))
    out.push(['PATCH', '/', flag({ ...some, ...key }, i)], ['PATCH', '/', some])
    for (const id of layout.ids.slice(1)) {
      const by = Object.fromEntries(id.fields.map(field => [field, given[field] ?? 'x']))
      out.push(['PATCH', '/', { ...some, ...by }])
    }
  })
  // Keys that name no row: only a value does
  const [plain] = valid
  for (const { fields } of plain ? layout.ids : []) {
    const by = Object.fromEntries(fields.map(field => [field, plain![field] ?? 'x']))
    for (const field of fields) {
      for (const no of [null, { $inc: 1 }, { $mul: 2 }]) {
        for (const body of [{ ...by, [field]: no }, { ...plain, [field]: no }, { ...key, [field]: no }]) {
          out.push(['PATCH', '/', body], ['PATCH', '/', [body]], ['PUT', '/', { ...plain, ...body }], ['PUT', '/', [{ ...plain, ...body }]])
        }
      }
    }
  }
  const versions: TRow[] = [
    { version: 1 }, { version: 1.5 }, { version: '1' }, { version: null }, { $cas: {} }, { $cas: null }, { $cas: [1] },
    { $cas: { version: 1 } }, { $cas: { version: 1.5 } }, { $cas: { version: '1' } }, { $cas: { nope: 1 } },
    { $cas: { version: 1, other: 2 } }, { version: 1, $cas: { version: 2 } }, { version: 2, $cas: { version: 2 } },
  ]
  for (const version of versions) {
    out.push(['PATCH', '/', { ...key, ...version }], ['PUT', '/', { ...full, ...version }])
    out.push(['PATCH', '/', [{ ...key, ...version }]], ['PATCH', '/', [{ ...key }, { ...full, ...version }]])
  }

  // Bodies and controls that are none
  for (const method of ['POST', 'PUT', 'PATCH']) {
    for (const body of [null, 1, 'x', true, [], [1], [row, null], {}, [{}], { zzz: 1 }]) out.push([method, '/', body])
  }
  for (const at of ['/?$onConflict=error', '/?$onConflict=nope', '/?$limit=1', '/?x=1', '/?$onConflict', '/?(']) {
    out.push(['POST', at, full])
  }

  // Removals
  const ids = ['1', '2', '1001', 'x', 'Ann%20B', 'a%2Fb', '1.5', '99999999999999999999', 'true', '0', '-1',
    '123e4567-e89b-42d3-a456-426614174000']
  for (const id of ids) out.push(['DELETE', `/${id}`])
  for (const { fields } of layout.ids) {
    for (const value of ['1', 'x', 'Ann+B', '%zz']) {
      out.push(['DELETE', `/?${fields.map(field => `${field}=${value}`).join('&')}`])
    }
    out.push(['DELETE', `/?${fields[0]}=1`], ['DELETE', `/?${fields.map(f => `${f}=1`).join('&')}&more=2&more=3`])
  }
  out.push(['DELETE', '/?nope=1'], ['DELETE', '/'])
  if (live) out.push(...(liveWrites[name] ?? []))
  return out
}

function isRelation(prop: TAtscriptAnnotatedType): boolean {
  return [...prop.metadata.keys()].some(at => /^db\.rel\.(to|from|via|store)$/.test(at as string))
}

/** Rows of which every field is valid by itself. */
export function validRows(type: TAtscriptAnnotatedType, name: string, count: number): TRow[] {
  const next = random(`${name}/valid`)
  const props = [...((type.type as any).props as Map<string, TAtscriptAnnotatedType>)]
    .filter(([, prop]) => !isRelation(prop))
    .map(([at, prop]) => [at, prop.optional, validValues(prop, `${name}/${at}`)] as const)
  return Array.from({ length: count }, (_, i) => {
    const out: TRow = {}
    for (const [at, optional, values] of props) {
      if (values.length > 0 && !(optional && next() < 0.4)) out[at] = values[(i + Math.floor(next() * 3)) % values.length]
    }
    return out
  })
}

export function validValues(type: TAtscriptAnnotatedType, seed: string): unknown[] {
  return payloads(type, seed, 40).filter(value => value !== null && type.validator().validate(value, true))
}

function isRow(value: unknown): value is TRow {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

/** The `i`th primary key. */
function keyOf(layout: TTableLayout, type: TAtscriptAnnotatedType, i: number): TRow {
  return Object.fromEntries(
    layout.primaryKey
      .filter(path => !path.includes('.'))
      .map(path => [path, keyValue(layout.columns.find(column => column.path === path)!, (type.type as any).props.get(path), i)])
  )
}

/** Another key for each `i` below 1000. */
export function keyValue({ design }: TColumnLayout, type: TAtscriptAnnotatedType, i: number): unknown {
  switch (design) {
    case 'number':
      return i + 1
    case 'long':
    case 'decimal':
      return String(i + 1)
    case 'boolean':
      return i % 2 === 0
    default: {
      const uuid = `123e4567-e89b-42d3-a456-426614174${String(i).padStart(3, '0')}`
      return type.validator().validate(uuid, true) && !type.validator().validate(`k${i}`, true) ? uuid : `k${i}`
    }
  }
}

/** Patches of what is inside a value: parts of objects, operators on arrays. */
function inside(type: TAtscriptAnnotatedType, good: unknown[], depth = 0): unknown[] {
  const out: unknown[] = []
  // (types may refer to themselves)
  if (depth > 2) return out
  let kind: any = type.type
  if (kind.kind === 'union') kind = kind.items.find((item: any) => item.type.kind !== '')?.type ?? kind
  if (kind.kind === 'object') {
    for (const [name, prop] of kind.props as Map<string, TAtscriptAnnotatedType>) {
      const values = [...validValues(prop, name).slice(0, 2), ...payloads(prop, name, 3)]
      const whole = good.find(isRow) ?? {}
      const { [name]: _, ...without } = whole
      out.push(without, { [name]: null }, { [name]: { $inc: 1 } }, ...values.map(value => ({ [name]: value })))
      out.push(...inside(prop, values, depth + 1).map(value => ({ [name]: value })))
      out.push(...inside(prop, values, depth + 1).slice(0, 3).map(value => ({ ...whole, [name]: value })))
    }
  }
  if (kind.kind === 'array') {
    const lists = good.filter(Array.isArray)
    const items = lists.flat().slice(0, 3)
    const [item] = items
    for (const op of ['$insert', '$upsert', '$update', '$remove', '$replace']) {
      out.push({ [op]: items }, { [op]: [] }, { [op]: item ?? null }, { [op]: [null] }, { [op]: [{}] }, { [op]: null })
      if (isRow(item)) {
        for (const name of Object.keys(item)) {
          const { [name]: value, ...rest } = item
          out.push({ [op]: [rest] }, { [op]: [{ [name]: value }] }, { [op]: [{ ...item, [name]: null }] })
        }
        out.push({ [op]: [{ ...item, zzz: 1 }] })
      }
    }
    out.push({ $insert: items, $remove: items.slice(0, 1), $upsert: items.slice(1) }, { $insert: items, nope: 1 })
    out.push({ $replace: items, $insert: items }, { $inc: 1 })
  }
  return out
}
