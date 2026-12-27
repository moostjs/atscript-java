/**
 * Writes what the TypeScript runtime's `normalizeForType` does with many values. The Java tests
 * must reproduce it.
 *
 *   node conformance/normalize.ts                           the committed corpus, of `normalize.as`
 *   node conformance/normalize.ts --root <dir> --out <dir>  any other `.as` files, each on its own
 *     [--sprinkle]  puts normalizers on their types at random first: few models have any
 *     [--perType n]
 */
import { mkdirSync, readdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import type { TAtscriptPlugin } from '@atscript/core'
import {
  forAnnotatedType,
  normalizeForType,
  typeHasNormalizers,
  type TAtscriptAnnotatedType,
  type TValidatorOptions,
} from '@atscript/typescript/utils'

import { dumpGraph, loadModels, type TLoadedModels } from '../packages/java/src/graph.ts'
import { testAnnotations } from './annotations.ts'
import { payloads, random } from './payloads.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    root: { type: 'string' },
    out: { type: 'string', default: path.join(here, 'golden') },
    sprinkle: { type: 'boolean', default: false },
    perType: { type: 'string', default: '20' },
  },
})

const OPTIONS: Array<Partial<TValidatorOptions>> = [
  {},
  { partial: true },
  { unknownProps: 'strip' },
  { partial: 'deep', unknownProps: 'ignore' },
]

// (some are no white space to JavaScript, but are to Java)
const PADS = [' ', '  ', '\t', '\n', '\u00A0', '\uFEFF', '\u2003', '\u2028', '\u0085', '\u001F', '\u200B']

/** Text that changes its length or depends on its neighbours when its case changes. */
const TEXTS = [
  '\u039F\u0394\u039F\u03A3', '\u03A3', '\u03A3\u0391\u03A3 \u0391\u03A3', '\u0391\u03A3.\u0392',
  '\u0391\u03A3\u0301', 'A^\u03A3', 'A:\u03A3:', 'a \u03A3', '1\u03A3', '\u0391\u03A3\u{1F600}',
  '\u{10400}\u03A3', 'Stra\u00DFe', '\u0130I\u0131i', 'I\u0307', '\u0149', '\uFB01', '\u0390',
  '\u01C5', '\u1FB3', '\u{10428}\u{10400}', '\uD800a', '\u212A\u00B5\u00FF',
]

/** Values that random ones rarely come to, by type. */
const WRITTEN: Record<string, unknown[]> = {
  Every: [...TEXTS, ...PADS.map(pad => `${pad}a${pad}`), '', ' '],
  Lower: TEXTS,
  Upper: TEXTS,
  Trimmed: PADS.map(pad => `${pad}a${pad}b${pad}`),
  HandleOrCode: [' Ab ', 'Abcd', ' ABCD ', 'ab', '12'],
  LowerOrText: ['a', 'A'],
  Cat: [{ kind: 'dog', name: ' x ' }, { name: ' x ' }, { kind: null, name: ' x ' }],
  Pet: ['cat', 'dog', 'fish', 'constructor', '__proto__', null, 1].map(kind => ({ kind, name: ' x ' })),
  TidyPlain: [JSON.parse('{"__proto__":{"a":" x "},"name":" x "}')],
  LaxCodes: ['aB', 'aBc'].flatMap(code => [{ value: { code } }, { value: { code, more: 1 } }, { value: { code }, list: [{ code, more: { a: 1 } }] }])
    .flatMap(value => OPTIONS.map(() => structuredClone(value))),
  Tagged: ['a', 'b', 'c', null].flatMap(tag => ['Xy', 'X', 'x'].map(name => ({ tag, name }))),
  Judged: [
    { a: 'Abc' }, { a: 'Ab' }, { a: 'Ab', name: 'n' }, { a: 'Abc', name: 'n' },
    { a: 'Abc', name: 'n', info: { a: 'x', junk: 1 } }, { a: 'Ab', junk: 1 },
  ].flatMap(value => OPTIONS.map(() => structuredClone(value))),
  Choices: [
    { judged: { a: 'Abc' }, list: [{ a: 'Abc' }, { a: 'Abc', name: 'n' }, { a: 'Ab' }] },
    { contact: ' 12 ', mixed: ' On ' }, { contact: ' A ', mixed: ' OFF ' }, { many: [' aB '] },
    { many: [], pairs: [' A ', 'b'], scalar: { v: ' x ' } }, { pairs: [' A '], scalar: ' A ' },
  ].flatMap(value => OPTIONS.map(() => structuredClone(value))),
  Parts: [
    { text: 'ab' }, { text: 'aB' }, { lower: ' A ' }, { none: ' 1 ' }, { both: { a: ' x ' } },
    { both: { a: ' abc ', b: 1 } }, { both: { a: 'ab' } },
  ],
  LeftAndRight: [{ a: ' x ' }, { a: ' x ', b: 1, inner: { x: ' ' } }, { a: 'x' }],
  Back: ['ab', 'aB', 'AB'],
  Forest: [1, 4, 9].map(depth => tree(depth, depth % 2 ? 'a' : 'b')),
  TrimmedJson: [' a ', [' a ', [' b ', { x: ' c ', y: ['d', null, 1] }], 'e'], { x: { y: 'z' } }],
}

function tree(depth: number, key: string): unknown {
  const children = depth === 0 ? [] : [tree(depth - 1, key === 'a' ? 'b' : 'a'), tree(0, key)]
  return { [key]: depth % 3 ? ' X ' : 'x', children }
}

/** Gives most of the text in a value another case or white space around it. */
function roughen(value: unknown, next: () => number): unknown {
  const pick = (list: string[]) => list[Math.floor(next() * list.length)]
  if (typeof value === 'string') {
    let out = value
    if (next() < 0.4) out = next() < 0.5 ? out.toUpperCase() : out.toLowerCase()
    if (next() < 0.1) out = pick(TEXTS)
    if (next() < 0.35) out = pick(PADS) + out
    if (next() < 0.35) out += pick(PADS)
    return out
  }
  if (Array.isArray(value)) return value.map(item => roughen(item, next))
  if (typeof value === 'object' && value !== null) {
    return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, roughen(v, next)]))
  }
  return value
}

/** How many of the input's own objects and arrays the output holds: copies are no change. */
function sharing(out: unknown, input: unknown): number {
  const own = new Set<unknown>()
  const collect = (v: unknown) => {
    if (typeof v === 'object' && v !== null) {
      own.add(v)
      Object.values(v).forEach(collect)
    }
  }
  collect(input)
  const count = (v: unknown): number => {
    if (typeof v !== 'object' || v === null) return 0
    return own.has(v) ? 1 : Object.values(v).reduce((n: number, item) => n + count(item), 0)
  }
  return count(out)
}

function cases(type: TAtscriptAnnotatedType, seed: string, written: unknown[]): unknown[] {
  const next = random(`rough ${seed}`)
  const some = payloads(type, seed, Number(args.perType)).map((value, i) =>
    // (the first ones as they are: nothing may change in valid, tidy values either)
    i < 2 ? value : roughen(value, next)
  )
  return [...written, ...some].map((raw, i) => {
    // (the input as Java reads it)
    const value: unknown = JSON.parse(JSON.stringify(raw))
    const before = JSON.stringify(value)
    const options = OPTIONS[i % OPTIONS.length]
    const out = normalizeForType(type, value, options)
    if (JSON.stringify(value) !== before) {
      throw new Error(`${seed}: the input changed`)
    }
    return {
      ...(i % OPTIONS.length > 0 ? { options } : {}),
      value,
      // (no `out`: the same object)
      ...(out === value ? {} : { out, shared: sharing(out, value) }),
    }
  })
}

/** Puts normalizers on some nodes of the types, scalars and unions more often than others. */
function sprinkle(models: TLoadedModels) {
  const seen = new Set<TAtscriptAnnotatedType>()
  const next = random('sprinkle')
  const visit = (node: TAtscriptAnnotatedType) => {
    if (seen.has(node)) return
    seen.add(node)
    for (const name of ['trim', 'lowercase', 'uppercase'] as const) {
      if (next() < 0.15) node.metadata.set(`normalize.${name}`, true)
    }
    forAnnotatedType(node, {
      final: () => {},
      object: ({ type }) => {
        type.props.forEach(visit)
        type.propsPatterns.forEach(p => visit(p.def))
      },
      array: ({ type }) => visit(type.of),
      union: ({ type }) => type.items.forEach(visit),
      intersection: ({ type }) => type.items.forEach(visit),
      tuple: ({ type }) => type.items.forEach(visit),
    })
  }
  models.forEach(types => types.forEach(visit))
}

/** Lets other models use annotations of plugins that are not here: they do not normalize. */
const lenient: TAtscriptPlugin = {
  name: 'conformance-lenient',
  config: () => ({ unknownAnnotation: 'allow' }),
}

async function exportCorpus(name: string, rootDir: string, file: string) {
  const plugins = args.root === undefined ? [testAnnotations] : [testAnnotations, lenient]
  const models = await loadModels({ rootDir, entries: [file], plugins })
  if (args.sprinkle) {
    sprinkle(models)
  }
  let count = 0
  let changed = 0
  const normalized = Object.fromEntries(
    [...models].map(([source, types]) => [
      source,
      Object.fromEntries(
        [...types].map(([id, type]) => {
          const written = args.root === undefined ? (WRITTEN[id] ?? []) : []
          const list = cases(type, `${source}#${id}`, written)
          count += list.length
          changed += list.filter(item => 'out' in (item as object)).length
          return [id, { normalizers: typeHasNormalizers(type), cases: list }]
        })
      ),
    ])
  )
  const dir = path.join(args.out, name)
  mkdirSync(dir, { recursive: true })
  writeFileSync(path.join(dir, 'graph.json'), `${JSON.stringify(dumpGraph(models))}\n`)
  writeFileSync(path.join(dir, 'normalize.json'), `${JSON.stringify(normalized)}\n`)
  return { count, changed }
}

if (args.root === undefined) {
  const { count, changed } = await exportCorpus('normalize', path.join(here, 'normalize'), 'normalize.as')
  console.log(`${count} cases, ${changed} changed`)
} else {
  let done = 0
  let count = 0
  let changed = 0
  const failed: string[] = []
  for (const file of readdirSync(args.root).filter(f => f.endsWith('.as'))) {
    try {
      const one = await exportCorpus(file.replace(/\.as$/, ''), args.root, file)
      count += one.count
      changed += one.changed
      done++
    } catch (error) {
      failed.push(`${file}: ${String((error as Error).message).split('\n').slice(0, 2).join(' ')}`)
    }
  }
  console.log(`${done} files, ${count} cases, ${changed} changed; ${failed.length} skipped`)
  failed.forEach(line => console.log(`  ${line.slice(0, 200)}`))
}
