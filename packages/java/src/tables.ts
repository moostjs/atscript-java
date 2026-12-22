/**
 * Table layouts: what Java needs to read and write a table, decided by `@atscript/db` and the
 * database's adapter — column names, storage, keys, column types — exactly as schema sync does.
 * The adapter only describes tables here; it never connects.
 */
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
  indexed?: 1
  encrypted?: 1
  /** Never read back (it, or an object around it, is `@db.writeOnly`). */
  writeOnly?: 1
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
  relations?: Array<{ name: string; direction: string; isArray: boolean }>
  /** The type as `/meta` serves it. */
  served: unknown
}

/** `@atscript/db` and an adapter, as installed in the project (one copy of each per project). */
export interface TDbRuntime {
  db: any
  /** A new adapter over a driver. */
  adapter: (driver: unknown) => any
}

const OFFLINE = new Proxy(
  {},
  {
    get: (_, key) =>
      key === 'then'
        ? undefined
        : () => {
            throw new Error('Table layouts are made without a database')
          },
  }
)

/** A space describing tables without a connection. */
export function offlineSpace({ db, adapter }: TDbRuntime): any {
  return new db.DbSpace(() => adapter(OFFLINE), {
    // (describes columns only; nothing is ever encrypted with it)
    encryption: { defaultKeyId: 'layout', keys: { layout: Buffer.alloc(32).toString('base64') } },
  })
}

/** The layouts of the exported tables; `nodeOf` numbers a type's node in the graph. */
export function tableLayouts(
  models: TLoadedModels,
  runtime: TDbRuntime,
  nodeOf: (type: TAtscriptAnnotatedType) => number
): Record<string, TTableLayout> {
  const { db } = runtime
  const space = offlineSpace(runtime)
  const out: Record<string, TTableLayout> = {}
  for (const [file, types] of models) {
    for (const [name, type] of types) {
      if (db.isDbEntityType(type)) {
        out[`${file}#${name}`] = layoutOf(space.get(type), type, runtime, nodeOf)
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
    if (fd.isIndexed) column.indexed = 1
    if (fd.encrypted) column.encrypted = 1
    if (selfAndParents(fd.path).some(at => table.flatMap.get(at)?.metadata.has('db.writeOnly'))) {
      column.writeOnly = 1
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
  }))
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
