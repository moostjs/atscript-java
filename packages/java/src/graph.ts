/**
 * The resolved type graph: what Java loads.
 *
 * The TypeScript plugin decides everything hard about a model (merges, `annotate` blocks, `as`
 * copies, inherited metadata). Instead of deciding it again, the models are compiled to JavaScript,
 * loaded here, and the finished type tree is written out: every node with its effective metadata,
 * shared nodes and shared types by index. Java reads flat data.
 */
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

import { build, isBareSpecifier, resolveBareSpecifier, type AtscriptDoc, type TAtscriptPlugin } from '@atscript/core'
import { tsPlugin } from '@atscript/typescript'
import { isAnnotatedType, type TAtscriptAnnotatedType } from '@atscript/typescript/utils'

import { servedTypes, tableLayouts, type TDbRuntime, type TTableLayout } from './tables.ts'
import { userTexts, type TUserTexts } from './texts.ts'

export const GRAPH_VERSION = 1

/** With a table that has an owner. Libraries that do not know owners would serve the rows of all. */
export const GRAPH_VERSION_OWNERS = 2

/** `[prop name, node index]` */
type TGraphProp = [string, number]

export interface TGraphDef {
  /** The kind; `''` for primitives and literals. */
  k: string
  /** Primitives: design type, and the literal's value. */
  d?: string
  v?: string | number | boolean
  tags?: string[]
  props?: TGraphProp[]
  patterns?: Array<{ s: string; f: string; n: number }>
  of?: number
  items?: number[]
  /** Defs with one `cut` stand for one type to readers that stop at recursion. */
  cut?: number
}

export interface TGraphNode {
  /** Index of the node's def. */
  t: number
  /** Effective metadata; a type reference in a value is `{ "$type": nodeIndex }`. */
  m?: Record<string, unknown>
  id?: string
  opt?: 1
  /** `[target node index, field path]` */
  ref?: [number, string]
}

export interface TGraph {
  $graph: number
  /** `file.as` to its exported types: `{ "order.as": { "Order": nodeIndex } }`. Files of packages start with their name. */
  files: Record<string, Record<string, number>>
  nodes: TGraphNode[]
  defs: TGraphDef[]
  /** By `file.as#Type`; only with a database. */
  tables?: Record<string, TTableLayout>
  /** The other object types as clients get them, each as JSON; only with a database. */
  served?: Record<string, string>
  /** What of the metadata of all these is to be translated; only with a database. */
  texts?: TUserTexts
}

export interface TLoadOptions {
  rootDir: string
  entries?: string[]
  include?: string[]
  exclude?: string[]
  plugins?: TAtscriptPlugin[]
}

/** The exported types of each `.as` file, by file (relative, or from the name of its package; `/` separators), in file order. */
export type TLoadedModels = Map<string, Map<string, TAtscriptAnnotatedType>>

const UTILS = '@atscript/typescript/utils'
const PACKAGE_IMPORT = /\bfrom "([^"]+\.as)"/g

/** Compiles the models and loads them in this process. */
export async function loadModels(opts: TLoadOptions): Promise<TLoadedModels> {
  const { rootDir, entries, include = ['**/*.as'], exclude, plugins = [] } = opts
  // (every file read, the imported ones too: an entry may import a file that is none)
  const docs = new Map<string, AtscriptDoc>()
  const repo = await build({
    rootDir,
    ...(entries ? { entries } : { include, exclude }),
    // (a config made for TypeScript too may list its plugin already)
    plugins: [
      tsPlugin({ moduleExtension: '.as.mjs' }),
      ...plugins.filter(p => p.name !== tsPlugin().name),
      { name: 'atscript-java:docs', onDocument: doc => void docs.set(doc.id, doc) },
    ],
  })
  const errors = [...(await repo.diagnostics())].flatMap(([file, messages]) =>
    messages.filter(m => m.severity === 1).map(m => `${file}: ${m.message}`)
  )
  if (errors.length > 0) {
    throw new Error(`Atscript models have errors:\n${errors.join('\n')}`)
  }
  const files = [...docs.values()].map(doc => fileURLToPath(doc.id)).sort()
  const outputs = await repo.generate({ outDir: '.', format: 'js' }, [...docs.values()])
  // (imports between the files stay as they are: the modules keep their places to each other)
  const base = commonDir(files)
  const dir = mkdtempSync(path.join(tmpdir(), 'atscript-java-'))
  try {
    const moduleOf = (source: string) => path.join(dir, path.relative(base, `${source}.mjs`))
    for (const { source, content } of outputs) {
      const file = moduleOf(source)
      mkdirSync(path.dirname(file), { recursive: true })
      // (the modules live outside any node_modules: they get this process's runtime by URL, and the
      // models of packages, which are compiled with the others, by their file)
      let code = content.replaceAll(`"${UTILS}"`, `"${import.meta.resolve(UTILS)}"`)
      for (const [, name] of content.matchAll(PACKAGE_IMPORT)) {
        const model = isBareSpecifier(name!) ? await resolveBareSpecifier(name!, path.dirname(source)) : undefined
        if (model) {
          code = code.replaceAll(`"${name}"`, `"${pathToFileURL(moduleOf(model)).href}"`)
        }
      }
      writeFileSync(file, code)
    }
    const models: TLoadedModels = new Map()
    for (const file of files) {
      const url = pathToFileURL(path.join(dir, `${path.relative(base, file)}.mjs`)).href
      const types = new Map<string, TAtscriptAnnotatedType>()
      for (const [name, value] of Object.entries((await import(url)) as object)) {
        // (not the helpers modules share, nor a type exported again: that is its declaring file's)
        const id = pathToFileURL(file).href
        if (isAnnotatedType(value) && docs.get(id)?.exportedDeclaration(name)?.doc.id === id) {
          types.set(name, value)
        }
      }
      models.set(nameOf(file, rootDir), types)
    }
    return models
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
}

/** A file from the models' directory; one of another package from there: `@acme/models/src/user.as`. */
function nameOf(file: string, rootDir: string): string {
  const own = path.relative(rootDir, file).split(path.sep).join('/')
  const from = own.startsWith('../') ? packageOf(file) : undefined
  return from && from.dir !== packageOf(rootDir)?.dir
    ? `${from.name}/${path.relative(from.dir, file).split(path.sep).join('/')}`
    : own
}

function packageOf(file: string): { dir: string; name: string } | undefined {
  for (let dir = path.resolve(file); dir !== path.dirname(dir); dir = path.dirname(dir)) {
    const manifest = path.join(dir, 'package.json')
    const name = existsSync(manifest) ? JSON.parse(readFileSync(manifest, 'utf8')).name : undefined
    if (name) {
      return { dir, name }
    }
  }
  return undefined
}

/** The deepest directory holding every file. */
function commonDir(files: string[]): string {
  let dir = path.dirname(files[0] ?? '.')
  while (!files.every(file => file.startsWith(dir + path.sep)) && dir !== path.dirname(dir)) {
    dir = path.dirname(dir)
  }
  return dir
}

/** The runtime's record of defs that stand for another def (see its `cut.ts`). */
function cutOrigins(): WeakMap<object, unknown> | undefined {
  return (globalThis as Record<symbol, unknown>)[
    Symbol.for('@atscript/typescript:cut-origins:1')
  ] as WeakMap<object, unknown> | undefined
}

/** Writes the types out as one graph. */
export function dumpGraph(models: TLoadedModels, runtime?: TDbRuntime): TGraph {
  const nodes: TGraphNode[] = []
  const defs: TGraphDef[] = []
  const nodeIndex = new Map<object, number>()
  const defIndex = new Map<object, number>()
  const cuts = new Map<unknown, number>()
  const origins = cutOrigins()
  // (a work list, not recursion: models may nest deeply)
  const pending: Array<() => void> = []

  const nodeOf = (node: TAtscriptAnnotatedType): number => {
    const known = nodeIndex.get(node)
    if (known !== undefined) {
      return known
    }
    const index = nodes.length
    const out: TGraphNode = { t: -1 }
    nodeIndex.set(node, index)
    nodes.push(out)
    pending.push(() => {
      out.t = defOf(node)
      const metadata = [...node.metadata.entries()] as Array<[string, unknown]>
      if (metadata.length > 0) {
        out.m = Object.fromEntries(metadata.map(([k, v]) => [k, valueOf(v)]))
      }
      if (node.id !== undefined) {
        out.id = node.id
      }
      if (node.optional) {
        out.opt = 1
      }
      const target = node.ref?.type()
      if (node.ref && target) {
        out.ref = [nodeOf(target), node.ref.field]
      }
    })
    return index
  }

  const defOf = (node: TAtscriptAnnotatedType): number => {
    const type = node.type
    const known = defIndex.get(type)
    if (known !== undefined) {
      return known
    }
    const index = defs.length
    const out: TGraphDef = { k: type.kind }
    defIndex.set(type, index)
    defs.push(out)
    if (type.kind === '') {
      out.d = type.designType
      if (type.value !== undefined) {
        out.v = type.value
      }
    } else if (type.kind === 'object') {
      out.props = [...type.props].map(([name, prop]) => [name, nodeOf(prop)])
      if (type.propsPatterns.length > 0) {
        out.patterns = type.propsPatterns.map(({ pattern, def }) => ({
          s: pattern.source,
          f: pattern.flags,
          n: nodeOf(def),
        }))
      }
    } else if (type.kind === 'array') {
      out.of = nodeOf(type.of)
    } else {
      out.items = type.items.map(nodeOf)
    }
    if (type.tags.size > 0) {
      out.tags = [...type.tags]
    }
    const origin = origins?.get(type)
    if (origin !== undefined) {
      // (the def it stands for gets the same number, so both compare equal)
      const cut = cuts.get(origin) ?? cuts.size
      cuts.set(origin, cut)
      out.cut = cut
    }
    return index
  }

  const valueOf = (value: unknown): unknown => {
    const target = typeTarget(value)
    if (target) {
      return { $type: nodeOf(target) }
    }
    if (Array.isArray(value)) {
      return value.map(valueOf)
    }
    if (typeof value === 'object' && value !== null) {
      return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, valueOf(v)]))
    }
    if (typeof value === 'function') {
      throw new Error('An annotation value holds a function that is no type reference')
    }
    return value
  }

  const files: TGraph['files'] = {}
  for (const [file, types] of models) {
    files[file] = {}
    for (const [name, type] of types) {
      files[file][name] = nodeOf(type)
    }
  }
  const tables = runtime && tableLayouts(models, runtime, nodeOf)
  while (pending.length > 0) {
    pending.shift()!()
  }
  for (const [def, index] of defIndex) {
    const cut = cuts.get(def)
    if (cut !== undefined) {
      defs[index].cut = cut
    }
  }
  if (!tables) {
    return { $graph: GRAPH_VERSION, files, nodes, defs }
  }
  const served = servedTypes(models, runtime!)
  const texts = userTexts([
    ...Object.values(tables).map(table => table.served),
    ...Object.values(served).map(type => JSON.parse(type)),
  ])
  const owners = Object.values(tables).some(table => table.owner)
  return { $graph: owners ? GRAPH_VERSION_OWNERS : GRAPH_VERSION, files, nodes, defs, tables, served, texts }
}

/** The type an annotation value refers to: the type itself, or the getter generated for one. */
function typeTarget(value: unknown): TAtscriptAnnotatedType | undefined {
  if (isAnnotatedType(value)) {
    return value
  }
  if (typeof value === 'function' && value.length === 0 && !Object.hasOwn(value, 'prototype')) {
    const target = (value as () => unknown)()
    return isAnnotatedType(target) ? target : undefined
  }
  return undefined
}
