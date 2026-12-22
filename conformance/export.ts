/**
 * Writes the golden corpus: for every fixture, what the TypeScript runtime does with it. The Java
 * tests must reproduce it.
 *
 *   node conformance/export.ts                                   the committed corpus
 *   node conformance/export.ts --root <dir> --out <dir> [--each]  any other `.as` files; `--each`
 *                                                                compiles every file on its own
 */
import { existsSync, mkdirSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { AnnotationSpec, type TAtscriptPlugin } from '@atscript/core'
import {
  serializeAnnotatedType,
  Validator,
  type TAtscriptAnnotatedType,
  type TValidatorOptions,
} from '@atscript/typescript/utils'

import { dumpGraph, loadModels } from '../packages/java/src/graph.ts'
import { NESTED } from './nesting.ts'
import { payloads } from './payloads.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    root: { type: 'string', default: path.join(here, 'fixtures') },
    out: { type: 'string', default: path.join(here, 'golden') },
    each: { type: 'boolean', default: false },
    perType: { type: 'string', default: '40' },
  },
})

/** Annotations of the kinds plugins add: references, repeated ones, several arguments. */
const testAnnotations: TAtscriptPlugin = {
  name: 'conformance-annotations',
  config: () => ({
    annotations: {
      test: {
        ref: new AnnotationSpec({ argument: { name: 'target', type: 'ref' } }),
        note: new AnnotationSpec({
          multiple: true,
          mergeStrategy: 'append',
          argument: [
            { name: 'text', type: 'string' },
            { name: 'weight', type: 'number', optional: true },
          ],
        }),
      },
    },
  }),
}

const OPTIONS: Array<Partial<TValidatorOptions>> = [
  {},
  { unknownProps: 'strip' },
  { unknownProps: 'ignore', partial: true },
  { partial: 'deep', errorLimit: 3 },
]

const REF_DEPTHS = [0, 0.5, 1, 1.5, 2]

function cases(type: TAtscriptAnnotatedType, seed: string): unknown[] {
  const nested = (NESTED[seed]?.() ?? []).flatMap(value => OPTIONS.map(() => structuredClone(value)))
  return [...payloads(type, seed, Number(args.perType)), ...nested].map((value, i) => {
    const options = OPTIONS[i % OPTIONS.length]
    const before = JSON.stringify(value)
    const validator = new Validator(type, options)
    const ok = validator.validate(value, true)
    const after = JSON.stringify(value)
    return {
      ...(i % OPTIONS.length > 0 ? { options } : {}),
      value: JSON.parse(before),
      ...(ok ? {} : { errors: validator.errors }),
      ...(after === before ? {} : { after: JSON.parse(after) }),
    }
  })
}

async function exportCorpus(name: string, rootDir: string, entries?: string[]) {
  const models = await loadModels({ rootDir, entries, plugins: [testAnnotations] })
  const serialized: Record<string, Record<string, string[]>> = {}
  const validated: Record<string, Record<string, unknown[]>> = {}
  let count = 0
  for (const [file, types] of models) {
    serialized[file] = {}
    validated[file] = {}
    for (const [id, type] of types) {
      serialized[file][id] = REF_DEPTHS.map(refDepth =>
        JSON.stringify(serializeAnnotatedType(type, { refDepth }))
      )
      validated[file][id] = cases(type, `${file}#${id}`)
      count += validated[file][id].length
    }
  }
  const dir = path.join(args.out, name)
  mkdirSync(dir, { recursive: true })
  const write = (file: string, data: unknown) =>
    writeFileSync(path.join(dir, file), `${JSON.stringify(data)}\n`)
  write('graph.json', dumpGraph(models))
  write('serialize.json', { refDepths: REF_DEPTHS, types: serialized })
  write('validate.json', validated)
  return count
}

if (existsSync(args.out)) {
  rmSync(args.out, { recursive: true })
}
if (args.each) {
  let done = 0
  let count = 0
  const failed: string[] = []
  for (const file of readdirSync(args.root).filter(f => f.endsWith('.as'))) {
    try {
      count += await exportCorpus(file.replace(/\.as$/, ''), args.root, [file])
      done++
    } catch (error) {
      failed.push(`${file}: ${String((error as Error).message).split('\n').slice(0, 2).join(' ')}`)
    }
  }
  console.log(`${done} files, ${count} cases; ${failed.length} skipped`)
  failed.forEach(line => console.log(`  ${line.slice(0, 200)}`))
} else {
  console.log(`${await exportCorpus('all', args.root)} cases`)
}
