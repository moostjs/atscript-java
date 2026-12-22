/**
 * Table layouts: what Java needs to read and write a table, decided by `@atscript/db` and the
 * database's adapter — column names, storage, keys, column types — exactly as schema sync does.
 * The adapter only describes tables here; it never connects.
 */
import { createRequire } from 'node:module'
import { pathToFileURL } from 'node:url'

import type { TAtscriptAnnotatedType } from '@atscript/typescript/utils'

import type { TLoadedModels } from './graph.ts'

/** Always there, possibly null or missing, or declared by some members of a union only. */
type TPresence = 'required' | 'nullable' | 'partial'

export interface TColumnLayout {
  /** The field's dotted path in the model. */
  path: string
  column: string
  /** The kind of value: `string`, `number`, `boolean`, `decimal`, `long`, `json`, `union`, … */
  design: string
  /** `flat`: a field of an object kept as columns. `json`: one JSON column. Default: a plain column. */
  storage?: 'flat' | 'json'
  /** The column type schema sync creates. */
  sql: string
  /** Index of the field's node: its tags and annotations. */
  node: number
  optional?: 1
  /** Declared by some members of a union only: left out of rows that have none. */
  partial?: 1
  key?: 1
  /** A location: JSON, or a PostGIS column where the database has that. */
  point?: 1
  /** Computed by the database from other fields: null when they are. */
  derived?: 1
  indexed?: 1
  encrypted?: 1
  /** Never read back (it, or an object around it, is `@db.writeOnly`). */
  writeOnly?: 1
  /** Holds a write-only field inside its one value, so is never read back either. */
  sealed?: 1
  /** The kind of default the database or a write fills in. */
  default?: string
}

export interface TTableLayout {
  node: number
  name: string
  schema?: string
  view?: 1
  primaryKey: string[]
  preferredId: string[]
  /** What addresses one row: the primary key, then each unique index. */
  ids: Array<{ fields: string[]; source: string }>
  version?: string
  columns: TColumnLayout[]
  /** Objects kept as columns, with what an object whose columns are all null stands for. */
  objects?: Array<{ path: string; empty: TPresence }>
  /** Known paths without a column of their own: those inside JSON columns. */
  inside?: string[]
  /** Columns that order rows totally: the primary key, unique indexes without nulls. */
  unique: string[][]
  /** `target`: the node of the related table's type. */
  relations?: Array<{ name: string; direction: string; isArray: boolean; target: number }>
  /** Fields the application computes after the read. */
  host?: string[]
  /** The type as `/meta` serves it. */
  served: unknown
}

/** `@atscript/db` as installed in the project, and a space of the database's adapter. */
export interface TDbRuntime {
  db: any
  space: any
}

/**
 * The database the config names (`db: { adapter, connection }`, what `asc db sync` uses), or
 * undefined when it names none. Nothing connects: a space only describes tables until it is asked for
 * rows.
 */
export async function configRuntime(
  config: { db?: unknown },
  configFile: string
): Promise<TDbRuntime | undefined> {
  if (!config.db) {
    return undefined
  }
  const load = async (name: string) =>
    import(pathToFileURL(createRequire(configFile).resolve(name).replace(/\.cjs$/, '.mjs')).href)
  const db = await load('@atscript/db')
  if (typeof config.db === 'function') {
    return { db, space: await config.db() }
  }
  const { adapter, options } = config.db as { adapter: string; options?: object }
  const { createAdapter } = await load(adapter)
  return { db, space: createAdapter('postgresql://localhost/none', options) }
}

/** The layouts of the exported tables; `nodeOf` numbers a type's node in the graph. */
export function tableLayouts(
  models: TLoadedModels,
  runtime: TDbRuntime,
  nodeOf: (type: TAtscriptAnnotatedType) => number
): Record<string, TTableLayout> {
  const { db } = runtime
  const out: Record<string, TTableLayout> = {}
  for (const [file, types] of models) {
    for (const [name, type] of types) {
      if (db.isDbEntityType(type)) {
        out[`${file}#${name}`] = layoutOf(runtime.space.get(type), type, runtime, nodeOf)
      }
    }
  }
  return out
}

function layoutOf(
  table: any,
  type: TAtscriptAnnotatedType,
  { db }: TDbRuntime,
  nodeOf: (type: TAtscriptAnnotatedType) => number
): TTableLayout {
  const columns: TColumnLayout[] = []
  const paths = [...table.flatMap.keys()].filter(Boolean) as string[]
  const sealed = paths.filter(at => table.flatMap.get(at).metadata.has('db.writeOnly'))
  for (const fd of table.fieldDescriptors) {
    if (fd.ignored) {
      continue
    }
    const column: TColumnLayout = {
      path: fd.path,
      column: fd.physicalName,
      design: fd.designType,
      sql: table.dbAdapter.typeMapper(fd),
      node: nodeOf({ ...fd.type, metadata: table.flatMap.get(fd.path).metadata }),
    }
    if (fd.storage !== 'column') {
      column.storage = fd.storage === 'json' ? 'json' : 'flat'
    }
    if (fd.optional) column.optional = 1
    if (presence(type, fd.path) === 'partial') column.partial = 1
    if (fd.isPrimaryKey) column.key = 1
    if (fd.isGeoPoint) column.point = 1
    if (fd.derived) column.derived = 1
    if (fd.isIndexed) column.indexed = 1
    if (fd.encrypted) column.encrypted = 1
    if (selfAndParents(fd.path).some(at => table.flatMap.get(at)?.metadata.has('db.writeOnly'))) {
      column.writeOnly = 1
    } else if (sealed.some(at => at.startsWith(`${fd.path}.`))) {
      column.sealed = 1
    }
    if (fd.defaultValue) {
      column.default = fd.defaultValue.kind === 'fn' ? fd.defaultValue.fn : 'value'
    }
    columns.push(column)
  }
  // (the objects around flattened columns, outermost first)
  const parents = new Set<string>()
  for (const { path, storage } of columns) {
    for (let dot = path.indexOf('.'); storage === 'flat' && dot > 0; dot = path.indexOf('.', dot + 1)) {
      parents.add(path.slice(0, dot))
    }
  }
  const objects = [...parents].map(path => ({ path, empty: presence(type, path) ?? 'required' }))
  const relations = [...table.relations].map(([name, r]: [string, any]) => ({
    name,
    direction: r.direction,
    isArray: r.isArray,
    target: nodeOf(r.targetType()),
  }))
  const stored = new Set(columns.map(column => column.path))
  const inside = paths.filter(at => selfAndParents(at).slice(1).some(parent => stored.has(parent)))
  return {
    node: nodeOf(type),
    name: table.tableName,
    ...(table.schema ? { schema: table.schema } : {}),
    ...(table.isView ? { view: 1 as const } : {}),
    primaryKey: [...table.primaryKeys],
    preferredId: [...table.preferredId],
    ids: table.identifications.map((id: any) => ({ fields: [...id.fields], source: id.source })),
    ...(table.versionColumn ? { version: table.versionColumn } : {}),
    columns,
    ...(objects.length > 0 ? { objects } : {}),
    ...(inside.length > 0 ? { inside } : {}),
    // (the sets the TypeScript reads use to tell whether a sort needs the primary key too)
    unique: table._totalOrderKeys().map((names: readonly string[]) => [...names]),
    ...(table.hostComputedFields.size > 0 ? { host: [...table.hostComputedFields.keys()] } : {}),
    ...(relations.length > 0 ? { relations } : {}),
    served: db.serializeMetaType(type),
  }
}

/** `a.b.c` → `a.b.c`, `a.b`, `a`. */
function selfAndParents(path: string): string[] {
  const names = path.split('.')
  return names.map((_, i) => names.slice(0, names.length - i).join('.'))
}

const WEAKNESS: TPresence[] = ['required', 'nullable', 'partial']

/**
 * Whether the value at `path` below `type` is always there; undefined inside an array. The rule of
 * `pathPresence` in `@atscript/db`, which does not export it.
 */
function presence(type: TAtscriptAnnotatedType, path: string): TPresence | undefined {
  const names = path.split('.')
  const at = (node: TAtscriptAnnotatedType, i: number): TPresence | undefined => {
    const def = node.type
    if (def.kind === 'union' || def.kind === 'intersection') {
      const answers = def.items.map(item => (isNull(item) ? 'nullable' : at(item, i)))
      if (answers.includes(undefined)) {
        return undefined
      }
      const ranks = answers.map(answer => WEAKNESS.indexOf(answer!))
      return def.kind === 'union'
        ? WEAKNESS[Math.max(0, ...ranks)]
        : WEAKNESS[Math.min(WEAKNESS.length - 1, ...ranks)]
    }
    if (def.kind === 'object') {
      if (i === names.length) {
        return 'required'
      }
      const prop = def.props.get(names[i])
      if (!prop) {
        return 'partial'
      }
      const below = at(prop, i + 1)
      return prop.optional && below === 'required' ? 'nullable' : below
    }
    if (def.kind !== '') {
      return i === names.length ? 'required' : undefined
    }
    return i < names.length ? 'partial' : isNull(node) ? 'nullable' : 'required'
  }
  return at(type, 0)
}

function isNull(node: TAtscriptAnnotatedType): boolean {
  const def = node.type
  return def.kind === '' && (def.designType === 'null' || def.designType === 'undefined')
}
