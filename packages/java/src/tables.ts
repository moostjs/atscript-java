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
  /** A number the database may give as text: an exact one, or a sum in a view. */
  text?: 1
  key?: 1
  /** A location: JSON, or a PostGIS column where the database has that. */
  point?: 1
  /** Computed by the database from other fields: null when they are. */
  derived?: 1
  /** `@db.compute`: a view computes it. */
  computed?: 1
  /** The fields it is computed from: it shows no more than they do. */
  sources?: string[]
  indexed?: 1
  encrypted?: 1
  /** Never read back (it, or an object around it, is `@db.writeOnly`). */
  writeOnly?: 1
  /** Holds a write-only field inside its one value, so is never read back either. */
  sealed?: 1
  /** Inside of a list or of JSON, on MongoDB: kept as it was written, whatever the model says. */
  within?: 1
  /** The kind of default the database or a write fills in. */
  default?: string
  /** The database fills the default in. */
  native?: 1
  /** The first number of `increment` (MongoDB). */
  start?: number
  /** Where a table declares some, only dimensions may be grouped by and only measures summed up. */
  role?: 'dimension' | 'measure'
  /** The field with the currency or unit of this one: only amounts of the same one add up. */
  quantity?: string
  /** The table and column a view shows here, unchanged. */
  from?: [table: string, column: string]
  /** The time of the rows of a `@db.mongo.timeseries` table: MongoDB keeps a date. */
  series?: 1
  /** `@db.column.collate` of the field a view shows here: a view of MongoDB does not have it by itself. */
  collate?: string
}

/** A foreign key: its fields, and the table their values name a row of. */
export interface TForeignKeyLayout {
  fields: string[]
  columns: string[]
  target: string
  /** The fields of the target. */
  refers: string[]
  /** The columns of the target, for SQLite. */
  to?: string[]
  /** What the database calls it, for SQL Server. */
  name?: string
  /** The type of the target, if the models have it. */
  table?: number
  /** The application has to look for the row (MongoDB). */
  looked?: 1
}

/** Rows of another table that refer to those of this one, and what becomes of them when it goes (MongoDB). */
export interface TReferenceLayout {
  table: number
  fields: string[]
  to: string[]
  onDelete: string
  /** The values of the fields for `setDefault`. */
  defaults?: Record<string, unknown>
}

/** What a write does beside storing what it is given. Paths are those of fields. */
export interface TWriteLayout {
  /** Filled in where an insert or a replace leaves them out, in this order. `text`: the time as ISO text. */
  defaults?: Array<{ path: string; value?: unknown; fn?: 'now' | 'uuid'; text?: 1 }>
  /** Set to the current time by every update. */
  now?: string[]
  /** Counted up by every update. */
  count?: string[]
  /** Kept as inserted: an update drops them. */
  insertOnly?: string[]
  /** `@db.writable.create` / `@db.writable.update`. */
  createOnly?: string[]
  updateOnly?: string[]
  /** Objects and arrays a patch merges into, instead of replacing them. */
  merge?: string[]
  /** Arrays that take patch operators. */
  arrays?: string[]
  /** Fields whose change does not count as a new version. */
  exempt?: string[]
  /** Declared but not stored. */
  ignored?: string[]
  /** Required write-only fields a patch may leave out only while one is stored. */
  secrets?: string[]
  /** Foreign keys the validator does not ask for, though the table does. */
  requiredOnInsert?: string[]
  requiredOnReplace?: string[]
  foreignKeys?: TForeignKeyLayout[]
  references?: TReferenceLayout[]
  /** Unique indexes, with the names the database may report. */
  uniques?: Array<{ name: string; names: string[]; fields: string[]; columns: string[]; message?: string }>
  /** How many levels of related rows a client may write. */
  depth?: number
}

/** A field that leads to rows of another table, which hold in `remote` what this row holds in `local`. */
export interface TRelationLayout {
  name: string
  direction: string
  isArray: boolean
  /** The node of the related table's type. */
  target: number
  /** Clients may filter by the related rows. */
  filterable?: 1
  local: string[]
  remote: string[]
  /** `@db.rel.filter`: only related rows that meet it belong to the relation. */
  filter?: object
  /**
   * The table between the two: its fields `local` hold those of this table, its fields `remote` those
   * of the related one.
   */
  via?: { target: number; local: string[]; remote: string[]; filter?: object }
}

/** Whole numbers a search term may be the first digits of: from, to. */
type TPrefix = [min: number, max: number]

/** A full-text index: a search matches the words of its text fields, or one of its numbers. */
export interface TSearchIndexLayout {
  name: string
  /** The name older clients may call it by. */
  key?: string
  /** As `/meta` tells it. */
  description: string
  /** The text search configuration of PostgreSQL. */
  config?: string
  /** `@db.index.fulltext.language`, for SQL Server. */
  language?: string
  /** In SQL Server: the index has every word, also those of its list of common ones. */
  every?: 1
  /** How SQLite splits texts into words, where that is not its default way. */
  tokenizer?: string
  /** Whether a row must hold all words of a term or any; by default all, with no syntax in the term. */
  match?: 'all' | 'any'
  /** Serves a search that names no index. */
  default?: 1
  text: Array<{ path: string; weight?: number }>
  integers: Array<{ path: string; prefix?: TPrefix }>
  /** `@db.mongo.search.*`: an index of Atlas Search. */
  atlas?: TAtlasLayout
}

export interface TVectorLayout {
  name: string
  path: string
  description: string
  similarity?: string
  threshold?: number
  /** The name of the index in MongoDB. */
  key?: string
  /** `@db.search.filter`: MongoDB looks for the nearest among the rows that meet conditions on these. */
  filters?: string[]
}

/** What a request asks Atlas Search for. */
export interface TAtlasLayout {
  /** The name of the index in the database. */
  index: string
  /** Finds rows by all their fields: none is listed in `text`. */
  every?: 1
  /** How many letters of a word may differ. */
  fuzzy?: number
  /** A row needs one of these. */
  any: TAtlasClause[]
}

export interface TAtlasClause {
  op: 'text' | 'autocomplete'
  /** Fields as stored; `*` for all but those in lists of objects. */
  paths: string[]
  /** The lists of objects the fields are in, the outermost first. */
  in?: string[]
}

/** A `@db.mongo.timeseries` table: its rows are only ever inserted, read and removed by a filter. */
export interface TSeriesLayout {
  time: string
  key?: string
  /** How MongoDB is told to make the collection. */
  create?: object
}

export type TOwnerLayout = { fields: Array<{ name: string; path: string }> } | { problem: string }

export interface TTableLayout {
  node: number
  /** The database the table is in; PostgreSQL where nothing is said. */
  dialect?: 'sqlite' | 'mysql' | 'mssql' | 'mongodb'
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
  objects?: Array<{ path: string; empty: TPresence; /** One of several types: a patch puts a new one in its place (MongoDB). */ whole?: 1 }>
  /** Known paths without a column of their own: those inside JSON columns. */
  inside?: string[]
  /** Fields that are never read back, as annotated: those inside JSON columns too. */
  writeOnly?: string[]
  /** Columns that order rows totally: the primary key, unique indexes without nulls. */
  unique: string[][]
  relations?: TRelationLayout[]
  /** More names a computed column of a query may not have: declared, but not stored. */
  reserved?: string[]
  /** Fields the application computes after the read, each with the fields it reads for that. */
  host?: Record<string, string[]>
  /** The table a writable view writes to, and the fields the view adds to those of the table. */
  entry?: { target: number; own: string[] }
  /** Not for views. */
  writes?: TWriteLayout
  series?: TSeriesLayout
  /** `@db.table.appendOnly`: its rows are only ever inserted and read. */
  appendOnly?: 1
  /** `@db.mongo.capped`: MongoDB writes to such a collection in no transaction. */
  capped?: 1
  /** The field with `@meta.id` where the collection has a key of its own: what an insert answers with. */
  told?: string
  /** `@db.table.ownedBy`: the fields that say whose a row is, or why a view cannot tell. */
  owner?: TOwnerLayout
  search?: TSearchIndexLayout[]
  /** `@db.search.vector`: the first one serves a search that names none. */
  vectors?: TVectorLayout[]
  /** `@db.index.geo`: the first one serves a search that names none. */
  geo?: Array<{ name: string; path: string }>
  /** `@db.column.searchable`: what a search looks through where there is no index for it. */
  searchable?: Array<{ path: string; prefix?: TPrefix }>
  /** The type as `/meta` serves it. */
  served: unknown
}

/** `@atscript/db` as installed in the project, and a space of the database's adapter. */
export interface TDbRuntime {
  db: any
  /** `@atscript/db/rel` */
  rel: any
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
  const [db, rel] = [await load('@atscript/db'), await load('@atscript/db/rel')]
  if (typeof config.db === 'function') {
    return { db, rel, space: await config.db() }
  }
  const { adapter, options } = config.db as { adapter: string; options?: object }
  const { createAdapter } = await load(adapter)
  // (nothing is asked of the database: one that needs an address gets any)
  const address =
    {
      'db-sqlite': ':memory:',
      'db-mysql': 'mysql://localhost/none',
      'db-mongo': 'mongodb://localhost/none',
      'db-mssql': 'mssql://localhost/none',
    }[adapter.split('/').pop()!] ?? 'postgresql://localhost/none'
  return { db, rel, space: createAdapter(address, options) }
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

/** Types that are no tables, as clients get them to build a form from. */
export function servedTypes(models: TLoadedModels, { db }: TDbRuntime): Record<string, string> {
  const out: Record<string, string> = {}
  for (const [file, types] of models) {
    for (const [name, type] of types) {
      if (type.type.kind === 'object' && !db.isDbEntityType(type)) {
        out[`${file}#${name}`] = JSON.stringify(db.serializeMetaType(type))
      }
    }
  }
  return out
}

function layoutOf(
  table: any,
  type: TAtscriptAnnotatedType,
  { db, rel, space }: TDbRuntime,
  nodeOf: (type: TAtscriptAnnotatedType) => number
): TTableLayout {
  const columns: TColumnLayout[] = []
  const paths = [...table.flatMap.keys()].filter(Boolean) as string[]
  const sealed = paths.filter(at => table.flatMap.get(at).metadata.has('db.writeOnly'))
  const shown = new Map<string, any>(
    table.isView && !table.isExternal ? table.getViewColumnMappings().map((from: any) => [from.viewPath, from]) : []
  )
  const documents = dialectOf(table) === 'mongodb'
  for (const fd of table.fieldDescriptors) {
    // (MongoDB names an object beside its fields; elsewhere it is only them)
    if (fd.ignored || (documents && fd.designType === 'object')) {
      continue
    }
    const column: TColumnLayout = {
      path: fd.path,
      // (there a derived field is another name of its source)
      column: documents && fd.derived ? table._meta.documentPath(fd.path) : fd.physicalName,
      design: fd.designType,
      // (MongoDB has no columns)
      sql: storeOf(table).typeMapper?.(fd) ?? '',
      node: nodeOf({ ...fd.type, metadata: table.flatMap.get(fd.path).metadata }),
    }
    if (fd.storage !== 'column') {
      column.storage = fd.storage === 'json' ? 'json' : 'flat'
    }
    if (fd.optional) column.optional = 1
    if (presence(type, fd.path) === 'partial') column.partial = 1
    if (fd.designType === 'number' && column.storage !== 'json' && !fd.encrypted && storeOf(table).formatValue(fd)) column.text = 1
    if (fd.isPrimaryKey) column.key = 1
    if (fd.isGeoPoint) column.point = 1
    if (documents && db.jsonValueAncestor(fd.path, table.getMetadata().jsonValueParents) !== undefined) column.within = 1
    if (fd.derived) column.derived = 1
    if (fd.computed) column.computed = 1
    const sources = [fd.derived?.sourcePath, ...(fd.computed?.operands ?? []), ...(fd.computed?.via ?? [])].filter(Boolean)
    if (sources.length > 0) column.sources = [...new Set<string>(sources)]
    if (fd.isIndexed) column.indexed = 1
    if (fd.encrypted) column.encrypted = 1
    if (selfAndParents(fd.path).some(at => table.flatMap.get(at)?.metadata.has('db.writeOnly'))) {
      column.writeOnly = 1
    } else if (sealed.some(at => at.startsWith(`${fd.path}.`))) {
      column.sealed = 1
    }
    if (fd.defaultValue) {
      const { kind, fn } = fd.defaultValue
      column.default = kind === 'fn' ? fn : 'value'
      if (storeOf(table).nativeDefaultFns().has(fn)) column.native = 1
      // (the application counts there)
      if (documents && fd.defaultValue.start !== undefined) column.start = fd.defaultValue.start
    }
    if (table._meta.dimensions.includes(fd.path)) column.role = 'dimension'
    else if (table._meta.measures.includes(fd.path)) column.role = 'measure'
    const quantity = table._meta.quantityRefByField.get(fd.path)
    if (quantity) column.quantity = quantity
    const from = shown.get(fd.path)
    if (from?.sourceColumn && !from.aggFn && !from.json) column.from = [from.sourceTable, from.sourceColumn]
    if ((fd.viewSourceField ?? fd).timeSeriesTime) column.series = 1
    const collate = documents && table.isView ? table.fieldCollate(fd.path) : undefined
    if (collate) column.collate = collate
    columns.push(column)
  }
  // (the objects around flattened columns, outermost first)
  const parents = new Set<string>()
  for (const { path, storage } of columns) {
    for (let dot = path.indexOf('.'); (storage !== undefined || documents) && dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (!columns.some(column => column.path === path.slice(0, dot))) parents.add(path.slice(0, dot))
    }
  }
  const objects = [...parents].map(path => ({
    path,
    empty: presence(type, path) ?? 'required',
    ...(documents && !db.storedObjectType(table.flatMap.get(path)) ? { whole: 1 as const } : {}),
  }))
  const relations = [...table.relations].map(([name, relation]: [string, any]) =>
    relationOf(table, name, relation, { db, rel, space }, nodeOf)
  )
  const stored = new Set(columns.map(column => column.path))
  const search = searchIndexes(table, columns, db)
  const searchable = searchableFields(table, columns, db)
  const vectors = storeOf(table)
    .getSearchIndexes()
    .filter((info: any) => info.type === 'vector')
    .map(({ name, description, fields: [path] }: any) => {
      const { metadata } = table.flatMap.get(path)
      const { similarity } = metadata.get('db.search.vector')
      const threshold = metadata.get('db.search.vector.threshold')
      return {
        name, path, description, ...(similarity ? { similarity } : {}), ...(threshold === undefined ? {} : { threshold }),
        ...(documents ? atlasVectors(storeOf(table).getMongoSearchIndex(name), columns) : {}),
      }
    })
  const geo = [...table.indexes.values()]
    .filter(index => index.type === 'geo')
    .map(index => ({ name: index.name, path: columns.find(({ column }) => column === index.fields[0].name)!.path }))
  const inside = paths.filter(at => selfAndParents(at).slice(1).some(parent => stored.has(parent)))
  const known = new Set([
    ...columns.flatMap(({ path, column }) => [path, column]), ...objects.map(({ path }) => path), ...inside, ...table.relations.keys(),
  ])
  const reserved = [...paths, ...table.fieldDescriptors.map((fd: any) => fd.physicalName as string)].filter(
    name => !known.has(name) && ![...table.relations.keys()].some(relation => name.startsWith(`${relation}.`))
  )
  const dialect = dialectOf(table)
  return {
    node: nodeOf(type),
    ...(dialect ? { dialect } : {}),
    name: table.tableName,
    // (SQLite has none: the TypeScript adapter leaves it out)
    ...(table.schema && dialect !== 'sqlite' ? { schema: table.schema } : {}),
    ...(table.isView ? { view: 1 as const } : {}),
    primaryKey: [...table.primaryKeys],
    preferredId: [...table.preferredId],
    ids: table.identifications.map((id: any) => ({ fields: [...id.fields], source: id.source })),
    ...(table.versionColumn ? { version: table.versionColumn } : {}),
    columns,
    ...(objects.length > 0 ? { objects } : {}),
    ...(inside.length > 0 ? { inside } : {}),
    ...(sealed.length > 0 ? { writeOnly: sealed } : {}),
    ...(reserved.length > 0 ? { reserved: [...new Set(reserved)] } : {}),
    // (the sets the TypeScript reads use to tell whether a sort needs the primary key too)
    unique: table._totalOrderKeys().map((names: readonly string[]) => [...names]),
    ...(table.hostComputedFields.size > 0 ? { host: Object.fromEntries([...table.hostComputedFields].map(([name, inputs]) => [name, [...inputs]])) } : {}),
    ...(relations.length > 0 ? { relations } : {}),
    ...(table.isWritable ? { entry: { target: nodeOf(table.entryTable.type), own: [...db.writableViewReadOnlyFields(type)] } } : {}),
    ...(table.isView ? {} : { writes: writesOf(table, db, space, nodeOf) }),
    ...(table.timeSeries ? { series: seriesOf(table, documents) } : {}),
    ...(table.appendOnly ? { appendOnly: 1 as const } : {}),
    ...(documents && type.metadata.has('db.mongo.capped') ? { capped: 1 as const } : {}),
    ...toldOf(table),
    ...(table.ownership ? { owner: ownerOf(table.ownership) } : {}),
    ...(search.length > 0 ? { search } : {}),
    ...(searchable.length > 0 ? { searchable } : {}),
    ...(geo.length > 0 ? { geo } : {}),
    ...(vectors.length > 0 ? { vectors } : {}),
    served: db.serializeMetaType(type),
  }
}

function ownerOf({ fields, problem }: any): TOwnerLayout {
  return fields ? { fields: fields.map(({ name, path }: any) => ({ name, path })) } : { problem }
}

function toldOf(table: any): { told?: string } {
  const own: string[] = table.isView ? [] : table.getMetadata().originalMetaIdFields
  return own.length === 1 && !table.primaryKeys.includes(own[0]) ? { told: own[0] } : {}
}

function seriesOf(table: any, documents: boolean): TSeriesLayout {
  const { time, key } = table.timeSeries
  const { comment: _, ...create } = documents ? storeOf(table).collectionCreateOptions() : {}
  return { time, ...(key === undefined ? {} : { key }), ...(documents ? { create } : {}) }
}

/** The adapter itself: that of a table whose rows have an owner says no more than one may ask of it. */
const storeOf = (table: any): any => table._store

/** Databases the Java library knows, by the TypeScript adapter. */
function dialectOf(table: any): TTableLayout['dialect'] {
  for (let at = Object.getPrototypeOf(storeOf(table)); at; at = Object.getPrototypeOf(at)) {
    if (at.constructor.name === 'PostgresAdapter') return undefined
    if (at.constructor.name === 'SqliteAdapter') return 'sqlite'
    if (at.constructor.name === 'MysqlAdapter') return 'mysql'
    if (at.constructor.name === 'MssqlAdapter') return 'mssql'
    if (at.constructor.name === 'MongoAdapter') return 'mongodb'
  }
  throw new Error(`"${table.tableName}" is in a database Java cannot read: ${storeOf(table).constructor.name}`)
}

function searchIndexes(table: any, columns: TColumnLayout[], db: any): TSearchIndexLayout[] {
  const adapter = storeOf(table)
  const dialect = dialectOf(table)
  const sqlite = dialect === 'sqlite'
  const named = sqlite || dialect === 'mongodb'
  const known = new Map<string, any>([...table.indexes.values()].map(index => [named ? index.name : index.key, index]))
  const prefix = ({ min, max }: { min: number; max: number }): TPrefix => [min, max]
  // (all groups of fields are in one index there, with one list)
  const everyWord = [...table.indexes.values()].some(({ type, language }) => type === 'fulltext' && language === 'none')
  return adapter
    .getSearchIndexes()
    .filter((info: any) => info.type !== 'vector')
    .map((info: any) => {
      const atlas = dialect === 'mongodb' ? adapter.getMongoSearchIndex(info.name) : undefined
      if (atlas && atlas.type !== 'text') return atlasIndex(adapter, info, atlas, columns)
      const index = known.get(named ? info.name : info.aliases[0])
      const fields = index.fields.map((field: any, i: number) => ({ ...field, path: info.fields[i] }))
      const { text, integer } = db.splitFulltextFields({ fields })
      return {
        name: info.name,
        ...(!sqlite && info.aliases?.length ? { key: info.aliases[0] } : {}),
        description: info.description,
        ...(sqlite ? tokenizer(adapter, index) : dialect ? {} : { config: adapter._textSearchConfig(index) }),
        ...(dialect === 'mssql' ? { ...(index.language ? { language: index.language } : {}), ...(everyWord ? { every: 1 as const } : {}) } : {}),
        ...(index.match ? { match: index.match } : {}),
        ...(info.isDefault ? { default: 1 } : {}),
        text: text.map((f: any) => ({ path: f.path, ...(f.weight === undefined ? {} : { weight: f.weight }) })),
        integers: integer.map((f: any) => ({ path: f.path, ...(f.prefix ? { prefix: prefix(f.prefix) } : {}) })),
      }
    })
}

/** An index of Atlas Search. It finds rows by each whole number of `@db.index.fulltext` too. */
function atlasIndex(adapter: any, info: any, index: any, columns: TColumnLayout[]): TSearchIndexLayout {
  const integers = adapter.getIntegerSearchMembers(index).map(({ name, prefix }: any) => ({
    path: pathOf(columns, name), ...(prefix ? { prefix: [prefix.min, prefix.max] as TPrefix } : {}),
  }))
  const numbers = new Set(integers.map(({ path }: any) => path))
  const edits = index.fuzzy?.maxEdits
  return {
    name: info.name,
    ...(info.aliases?.length ? { key: info.aliases[0] } : {}),
    description: info.description,
    ...(info.isDefault ? { default: 1 } : {}),
    text: (info.fields ?? []).filter((path: string) => !numbers.has(path)).map((path: string) => ({ path })),
    integers,
    atlas: {
      index: index.key,
      ...(info.fields ? {} : { every: 1 as const }),
      ...(edits === 1 || edits === 2 ? { fuzzy: edits } : {}),
      any: atlasClauses(index),
    },
  }
}

const pathOf = (columns: TColumnLayout[], name: string) => columns.find(({ column }) => column === name)!.path

/** (as `buildSearchStage` of the MongoDB adapter: `*` leads into objects, but into no list of them) */
function atlasClauses(index: any): TAtlasClause[] {
  const whole: string[] = []
  const lists = new Map<string, { in: string[]; words: string[]; starts: string[] }>()
  const walk = (fields: Record<string, any> = {}, before: string, inside: string[]) => {
    for (const [name, mapping] of Object.entries(fields)) {
      const path = before + name
      const all = [mapping].flat()
      const list = all.find(({ type }) => type === 'embeddedDocuments')
      const object = all.find(({ type }) => type === 'document')
      if (list?.fields) walk(list.fields, `${path}.`, [...inside, path])
      else if (object?.fields) walk(object.fields, `${path}.`, inside)
      else {
        const starts = all.some(({ type }) => type === 'autocomplete')
        if (inside.length === 0) {
          if (starts) whole.push(path)
          continue
        }
        const key = inside.join('>')
        const of = lists.get(key) ?? { in: inside, words: [], starts: [] }
        lists.set(key, of)
        if (all.some(({ type }) => type === 'string')) of.words.push(path)
        if (starts) of.starts.push(path)
      }
    }
  }
  walk(index.definition.mappings?.fields, '', [])
  const out: TAtlasClause[] = []
  if (index.strategy !== 'autocomplete') {
    out.push({ op: 'text', paths: ['*'] })
    for (const { in: at, words } of lists.values()) if (words.length > 0) out.push({ op: 'text', paths: words, in: at })
  }
  if (index.strategy !== 'text') {
    for (const path of whole) out.push({ op: 'autocomplete', paths: [path] })
    for (const { in: at, starts } of lists.values()) for (const path of starts) out.push({ op: 'autocomplete', paths: [path], in: at })
  }
  return out
}

function atlasVectors({ key, definition }: any, columns: TColumnLayout[]): Pick<TVectorLayout, 'key' | 'filters'> {
  const filters = definition.fields.filter(({ type }: any) => type === 'filter').map(({ path }: any) => pathOf(columns, path))
  return { key, ...(filters.length > 0 ? { filters } : {}) }
}

/** (made by schema sync: only what a search has to know of it) */
function tokenizer(adapter: any, index: any): { tokenizer?: string } {
  const own = adapter._configuredFtsTokenizer(index)
  return own ? { tokenizer: own } : {}
}

/** (as the controller picks them: only fields the database can compare, whatever clients may filter by) */
function searchableFields(table: any, columns: TColumnLayout[], db: any): TTableLayout['searchable'] & object {
  const out: Array<{ path: string; prefix?: TPrefix }> = []
  for (const fd of table.fieldDescriptors) {
    const column = columns.find(({ path }) => path === fd.path)
    if (
      !column || column.encrypted || column.writeOnly || !fd.type.metadata.has('db.column.searchable') ||
      typeof db.searchMemberKind(fd.type) === 'object' || !table.canFilterField(fd)
    ) {
      continue
    }
    const prefix = db.searchPrefixBounds(table.flatMap.get(fd.path))
    const ops: string[] | undefined = table.filterOps(fd)
    if (!ops || (prefix ? ['$gte', '$lte'] : ['$regex']).every(op => ops.includes(op))) {
      out.push({ path: fd.path, ...(prefix ? { prefix: [prefix.min, prefix.max] as TPrefix } : {}) })
    }
  }
  return out
}

/** A relation with the keys `@atscript/db` joins its rows by. */
function relationOf(
  table: any,
  name: string,
  relation: any,
  { db, rel, space }: TDbRuntime,
  nodeOf: (type: TAtscriptAnnotatedType) => number
): TRelationLayout {
  const target = relation.targetType()
  // (`@db.rel.filter`, by the table each condition is about)
  const only = db.relationStaticFilter(relation, name)
  const out = {
    name,
    direction: relation.direction,
    isArray: relation.isArray,
    target: nodeOf(target),
    ...(relation.filterable ? { filterable: 1 as const } : {}),
    ...(only.target ? { filter: only.target } : {}),
  }
  const missing = () => new Error(`Relation "${name}" of "${table.tableName}" has no foreign key`)
  if (relation.direction === 'to') {
    const key = rel.findFKForRelation(relation, table.foreignKeys)
    if (!key) throw missing()
    return { ...out, local: [...key.localFields], remote: [...key.targetFields] }
  }
  const keyOf = (other: any, to: string, alias?: string) => {
    const key = rel.findRemoteFK(other, to, alias)
    if (!key) throw missing()
    return key
  }
  if (relation.direction === 'from') {
    const key = keyOf(space.get(target), table.relationTableName, relation.alias)
    return { ...out, local: [...key.targetFields], remote: [...key.fields] }
  }
  const between = relation.viaType()
  const here = keyOf(space.get(between), table.relationTableName)
  const there = keyOf(space.get(between), rel.resolveRelationTargetTable(relation))
  return {
    ...out,
    local: [...here.targetFields],
    remote: [...there.targetFields],
    via: {
      target: nodeOf(between),
      local: [...here.fields],
      remote: [...there.fields],
      ...(only.junction ? { filter: only.junction } : {}),
    },
  }
}

function targetOf(fk: any, tables: any[], nodeOf: (type: TAtscriptAnnotatedType) => number): Partial<TForeignKeyLayout> {
  const target = tables.find(table => table.tableName === fk.targetTable)
  return target ? { table: nodeOf(target.type), ...(dialectOf(target) === 'mongodb' ? { looked: 1 } : {}) } : {}
}

/** The rules of the table's own write methods, some of which it keeps to itself. */
function writesOf(table: any, db: any, space: any, nodeOf: (type: TAtscriptAnnotatedType) => number): TWriteLayout {
  const meta = table.getMetadata()
  const defaults: TWriteLayout['defaults'] = []
  const fillable = (path: string) => !path.includes('.') || table._nestedDefaultFillable(path)
  for (const [path, def] of meta.defaults) {
    const make = table._sdkDefaultMaker(path, def, storeOf(table).nativeDefaultFns(), 0)
    if (make && fillable(path)) {
      const text = def.fn === 'now' && typeof make() === 'string'
      defaults.push(def.kind === 'fn' ? { path, fn: def.fn, ...(text ? { text: 1 } : {}) } : { path, value: make() })
    }
  }
  const uniques = [...meta.indexes.values()]
    .filter((index: any) => index.type === 'unique')
    .map((index: any) => {
      const columns = index.fields.map((field: any) => field.name)
      return {
        name: index.name,
        names: [...new Set([index.key, index.name, db.tableIndexName(table.tableName, index.key)])],
        fields: columns.map((column: string) => meta.physicalToPath.get(column) ?? column),
        columns,
        ...(index.message ? { message: index.message } : {}),
      }
    })
  const documents = dialectOf(table) === 'mongodb'
  const everything: any[] = [...space._allTables]
  const nameOf = (fk: any): string =>
    [...storeOf(table)._fkByName()].find(([, columns]: any) => String(columns) === String(fk.physicalFields ?? fk.fields))[0]
  const foreignKeys = [...meta.foreignKeys.values()].map((fk: any) => ({
    fields: [...fk.fields],
    columns: [...(fk.physicalFields ?? fk.fields)],
    target: fk.targetTable,
    // (it does not tell which key leads nowhere: it is asked for the row of each)
    ...(dialectOf(table) === 'sqlite' ? { to: [...(fk.physicalTargetFields ?? fk.targetFields)] } : {}),
    ...(dialectOf(table) === 'mssql' ? { name: nameOf(fk) } : {}),
    refers: [...fk.targetFields],
    ...targetOf(fk, everything, nodeOf),
  }))
  const runs = (fk: any): boolean => ['cascade', 'setNull', 'setDefault'].includes(fk.onDelete)
  let referring = everything.flatMap(other =>
    [...other.foreignKeys.values()].filter((fk: any) => fk.targetTable === table.tableName).map((fk: any) => ({ other, fk }))
  )
  if (documents) {
    referring = referring.filter(({ fk }) => fk.onDelete && fk.onDelete !== 'noAction')
  } else if (dialectOf(table) === 'mssql' && referring.some(({ fk }) => runs(fk))) {
    // (SQL Server refuses to leave a row that refers to a deleted one, and does no more about it: what
    // it will refuse is to be known before the others go. The table itself comes last: the other rows
    // that refer to its rows are to be gone by then.)
    const own = ({ other }: any): boolean => other.tableName === table.tableName
    referring = [...referring.filter(one => !own(one)), ...referring.filter(own)]
  } else {
    referring = []
  }
  const references = referring.map(({ other, fk }) => ({
    table: nodeOf(other.type),
    fields: [...fk.fields],
    to: [...fk.targetFields],
    onDelete: documents || runs(fk) ? fk.onDelete : 'restrict',
    ...(fk.onDelete === 'setDefault' ? { defaults: other._literalDefaults(fk.fields) } : {}),
  }))
  const all: Record<string, unknown[]> = {
    defaults,
    now: [...meta.onUpdateNow].filter(fillable),
    count: [...meta.onUpdateInc],
    insertOnly: [...meta.insertOnly],
    createOnly: [...meta.createOnly],
    updateOnly: [...meta.updateOnly],
    merge: [...meta.mergePaths],
    arrays: [...table.flatMap]
      .filter(([, type]: any) => type.metadata.has('db.__topLevelArray') && !type.metadata.has('db.json'))
      .map(([path]: any) => path),
    exempt: [...meta.versionExemptPaths],
    ignored: [...meta.ignoredFields].filter(path => !meta.navFields.has(path)),
    secrets: table._nullableSecrets().map((secret: any) => secret.path),
    requiredOnInsert: table._requiredFks('insert').map((fk: any) => fk.field),
    requiredOnReplace: table._requiredFks('replace').map((fk: any) => fk.field),
    foreignKeys,
    references,
    uniques,
  }
  const depth = table.type.metadata.get('db.depth.limit')
  return {
    ...Object.fromEntries(Object.entries(all).filter(([, list]) => list.length > 0)),
    ...(depth ? { depth } : {}),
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
