/** Write requests with related rows in them. */
import type { TAtscriptAnnotatedType } from '@atscript/typescript/utils'

import type { TRelationLayout, TTableLayout } from '../packages/java/src/tables.ts'
import { random } from './payloads.ts'
import { keyValue, validRows, type TWrite } from './write-requests.ts'

type TRow = Record<string, unknown>
type TMode = 'insert' | 'replace' | 'patch'

/** A table as the requests need it; `rows` are those stored, by field. */
export interface TNestedTable {
  name: string
  layout: TTableLayout
  type: TAtscriptAnnotatedType
  rows: TRow[]
}

const OPS = ['$insert', '$replace', '$update', '$upsert', '$remove'] as const
const ODD: unknown[] = [null, 'x', 5, [], {}, [null], [1], [[]], { a: 1 }, [{ zzz: 1 }]]
const ODD_OPS: unknown[] = [null, {}, 'x', [null], [{}], [{ zzz: 1 }]]

export function nestedWritesOf(
  table: TNestedTable,
  tableAt: (node: number) => TNestedTable | undefined,
  count: number
): TWrite[] {
  const relations = (of: TNestedTable) => (of.layout.relations ?? []).filter(r => tableAt(r.target))
  if (relations(table).length === 0) return []
  const next = random(`${table.name}/nested`)
  const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
  const chance = (p: number) => next() < p
  const valid = new Map<string, TRow[]>()
  let made = 0
  const plain = (of: TNestedTable): TRow => {
    if (!valid.has(of.name)) valid.set(of.name, validRows(of.type, `${of.name}/nested`, 24))
    const row = structuredClone(pick(valid.get(of.name)!))
    if (chance(0.05)) return row
    // (one the database takes: keys to rows there are, no other row's unique values, no huge numbers)
    if (of.layout.version && !chance(0.1)) delete row[of.layout.version]
    for (const [field, value] of Object.entries(row)) {
      if (typeof value === 'number' && !(Math.abs(value) < 30000)) row[field] = 7
    }
    for (const field of of.layout.ids.filter(id => id.source !== 'primaryKey').flatMap(id => id.fields)) {
      if (typeof row[field] === 'string') row[field] = `${(row[field] as string).trim().slice(0, 4)}-${made++}`
      if (typeof row[field] === 'number') row[field] = 1000 + made++
    }
    for (const r of of.layout.relations ?? []) {
      const rows = r.direction === 'to' ? tableAt(r.target)?.rows ?? [] : []
      if (rows.length === 0 || r.local.every(field => row[field] === undefined)) continue
      const to = pick(rows)
      r.local.forEach((field, i) => (row[field] = to[r.remote[i]!]))
    }
    return row
  }
  const only = (row: TRow, fields: readonly string[]): TRow =>
    Object.fromEntries(fields.filter(field => row[field] !== undefined).map(field => [field, row[field]]))
  const less = (row: TRow, fields: readonly string[]): TRow =>
    Object.fromEntries(Object.entries(row).filter(([field]) => !fields.includes(field)))
  const keyOf = (of: TNestedTable, row: TRow) => only(row, of.layout.primaryKey)
  const newKey = (of: TNestedTable): TRow =>
    Object.fromEntries(
      of.layout.primaryKey.map(path => {
        const column = of.layout.columns.find(column => column.path === path)!
        return [path, keyValue(column, (of.type.type as any).props.get(path), 900 + (made++ % 90))]
      })
    )
  const same = (a: TRow, fields: string[], b: TRow, others: string[]) =>
    fields.every((field, i) => a[field] != null && String(a[field]) === String(b[others[i]!]))

  /** The rows a stored one is related to. */
  const relatedTo = (self: TRow | undefined, r: TRelationLayout): TRow[] => {
    const target = tableAt(r.target)!
    if (!self) return []
    if (!r.via) return target.rows.filter(row => same(self, r.local, row, r.remote))
    const links = (tableAt(r.via.target)?.rows ?? []).filter(link => same(self, r.local, link, r.via!.local))
    return target.rows.filter(row => links.some(link => same(link, r.via!.remote, row, r.remote)))
  }

  const fault = (row: TRow, rate: number): TRow => {
    const names = Object.keys(row)
    if (names.length === 0 || !chance(rate)) return row
    const name = pick(names)
    if (chance(0.3)) return { ...row, zzz: 1 }
    return chance(0.5) ? less(row, [name]) : { ...row, [name]: pick(ODD) }
  }

  /** A row to be written, with rows related to it. */
  const tree = (of: TNestedTable, mode: TMode, self: TRow | undefined, depth: number, rate: number): TRow => {
    let row = plain(of)
    if (mode === 'insert') {
      row = less(row, of.layout.primaryKey)
      if (of.layout.columns.some(c => c.key && !c.default) || chance(0.3)) Object.assign(row, newKey(of))
    } else if (mode === 'replace') {
      row = { ...row, ...(self ? keyOf(of, self) : newKey(of)) }
      // (keys to other rows as they are, mostly)
      if (self && chance(0.7)) Object.assign(row, only(self, keysTo(of)))
    } else {
      row = Object.fromEntries(Object.entries(less(row, [...of.layout.primaryKey, ...keysTo(of)])).filter(() => chance(0.3)))
      Object.assign(row, self ? keyOf(of, self) : chance(0.5) ? newKey(of) : {})
    }
    if (depth > 0) {
      for (const r of relations(of)) {
        if (chance(depth > 1 ? 0.35 : 0.25)) row[r.name] = related(r, mode, self, depth - 1, rate)
      }
    }
    return fault(row, rate)
  }
  const keysTo = (of: TNestedTable) => (of.layout.writes?.foreignKeys ?? []).flatMap(key => key.fields)

  const related = (r: TRelationLayout, mode: TMode, self: TRow | undefined, depth: number, rate: number): unknown => {
    const target = tableAt(r.target)!
    const known = relatedTo(self, r)
    const some = () => (known.length > 0 && chance(0.75) ? pick(known) : target.rows.length > 0 && chance(0.5) ? pick(target.rows) : undefined)
    if (r.direction === 'to') {
      const row = tree(target, mode, some(), depth, rate)
      return mode === 'patch' && chance(0.6) ? less(row, [...r.remote, ...target.layout.primaryKey]) : row
    }
    const entry = (as: TMode | 'link') => {
      const stored = some()
      if (as === 'link') return stored ? keyOf(target, stored) : newKey(target)
      const row = tree(target, stored && as === 'insert' && r.via && chance(0.4) ? 'replace' : as, stored, depth, rate)
      return r.via || chance(0.5) ? row : less(row, r.remote)
    }
    const list = (as: Array<TMode | 'link'>) => Array.from({ length: Math.floor(next() * 3.4) }, () => entry(pick(as)))
    if (mode === 'insert') return list(r.via ? ['insert', 'insert', 'link'] : ['insert'])
    if (mode === 'replace') return list(r.via ? ['insert', 'replace', 'link'] : ['insert', 'replace', 'replace'])
    const out: TRow = {}
    for (const op of OPS) {
      if (!chance(0.35)) continue
      out[op] =
        op === '$remove' ? list(['link', 'link', 'link', 'patch'])
        : op === '$update' ? list(['patch'])
        : op === '$upsert' ? list(['patch', 'insert', 'replace'])
        : list(op === '$replace' ? ['insert', 'replace', ...(r.via ? ['link' as const] : [])] : ['insert', ...(r.via ? ['link' as const] : [])])
    }
    return Object.keys(out).length > 0 ? out : { $insert: list(['insert']) }
  }

  const out: TWrite[] = []
  const stored = () => (table.rows.length > 0 ? pick(table.rows.slice(0, 12)) : undefined)
  const unique = table.layout.ids.filter(id => id.source !== 'primaryKey')

  // Each relation with every kind of value
  for (const r of relations(table)) {
    const target = tableAt(r.target)!
    const self = table.rows.find(row => relatedTo(row, r).length > 0) ?? table.rows[0]
    const other = target.rows.find(row => !relatedTo(self, r).includes(row))
    const mine = relatedTo(self, r)[0]
    const make = (mode: TMode, of?: TRow) => tree(target, mode, of, 0, 0)
    const rows: TRow[] = [
      make('insert'), { ...make('insert'), ...newKey(target) },
      ...(mine ? [keyOf(target, mine), make('replace', mine), make('patch', mine), only(mine, r.remote)] : []),
      ...(other ? [keyOf(target, other), make('replace', other), make('patch', other)] : []),
      newKey(target), {}, { ...make('insert'), zzz: 1 },
    ]
    const values: unknown[] =
      r.direction === 'to'
        ? [...rows, ...rows.map(row => less(row, target.layout.primaryKey)), ...ODD, [rows[0]]]
        : [...rows.map(row => [row]), rows.slice(0, 2), [rows[2] ?? {}, rows[0], rows[1]], [rows[0], rows[0]], rows[0], ...ODD]
    const root = plain(table)
    const key = self ? keyOf(table, self) : newKey(table)
    const kept = self ? only(self, keysTo(table)) : {}
    for (const value of values) {
      out.push(['POST', '/', { ...less(root, table.layout.primaryKey), ...newKey(table), [r.name]: value }])
      out.push(['PUT', '/', { ...root, ...kept, ...key, [r.name]: value }], ['PATCH', '/', { ...key, [r.name]: value }])
      if (r.direction === 'to') {
        out.push(['POST', '/?$onConflict=ignore', { ...less(root, r.local), ...newKey(table), [r.name]: value }])
        out.push(['PATCH', '/', { ...key, ...only(root, r.local), [r.name]: value }], ['PATCH', '/', { ...key, ...kept, [r.name]: value }])
        continue
      }
      for (const op of OPS) out.push(['PATCH', '/', { ...key, [r.name]: { [op]: value } }])
    }
    if (r.direction !== 'to') {
      for (const op of OPS) for (const value of ODD_OPS) out.push(['PATCH', '/', { ...key, [r.name]: { [op]: value } }])
      out.push(['PATCH', '/', { ...key, [r.name]: { $insert: [rows[0]], nope: 1 } }], ['PATCH', '/', { ...key, [r.name]: { $insert: [], $remove: [] } }])
      // (the row by another key: its own is read then)
      for (const id of self ? unique : []) out.push(['PATCH', '/', { ...only(self!, id.fields), [r.name]: { $insert: [rows[0]] } }])
      out.push(['PATCH', '/', [{ ...key, [r.name]: { $insert: [rows[0]] } }, { ...key, [r.name]: { $replace: [rows[1]] } }]])
    }
    if (self && table.layout.version) {
      const v = Number(self[table.layout.version] ?? 0)
      for (const version of [v, v + 1]) {
        const value = r.direction === 'to' ? rows[2] ?? rows[0] : [rows[0]]
        out.push(['PUT', '/', { ...root, ...kept, ...key, [table.layout.version]: version, [r.name]: value }])
        out.push(['PATCH', '/', { ...key, $cas: { [table.layout.version]: version }, [r.name]: r.direction === 'to' ? less(rows[0]!, target.layout.primaryKey) : { $insert: [rows[0]] } }])
      }
    }
  }

  // Anything goes
  for (let i = 0; i < count; i++) {
    const depth = 1 + (i % 4)
    const rate = i % 3 === 0 ? 0.08 : 0
    const many = i % 5 === 4 ? 2 + (i % 2) : 0
    for (const [method, mode] of [['POST', 'insert'], ['PUT', 'replace'], ['PATCH', 'patch']] as const) {
      const one = () => tree(table, mode, mode === 'insert' ? undefined : chance(0.92) ? stored() : undefined, depth, rate)
      const body = many ? Array.from({ length: many }, one) : one()
      out.push([method, method === 'POST' && i % 4 === 1 ? '/?$onConflict=ignore' : '/', body])
    }
  }
  return out
}
