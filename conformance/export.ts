/**
 * Writes the golden corpus: for every fixture, what the TypeScript runtime does with it. The Java
 * tests must reproduce it.
 *
 *   node conformance/export.ts                                   the committed corpus
 *   node conformance/export.ts --root <dir> --out <dir> [--each]  any other `.as` files; `--each`
 *                                                                compiles every file on its own
 */
import { mkdirSync, readdirSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import {
  buildJsonSchema,
  CheckOnlyValidator,
  serializeAnnotatedType,
  Validator,
  type TAtscriptAnnotatedType,
  type TValidatorOptions,
} from '@atscript/typescript/utils'

import { dumpGraph, loadModels } from '../packages/java/src/graph.ts'
import { jsonSchemas, TOOL_INPUT } from '../packages/java/src/schemas.ts'
import { testAnnotations } from './annotations.ts'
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
    const only = new CheckOnlyValidator(type, options)
    const checked = only.validate(value, true) ? [] : only.errors
    if (JSON.stringify(value) !== before) throw new Error(`${seed}: a check changed the value`)
    const validator = new Validator(type, options)
    const ok = validator.validate(value, true)
    const after = JSON.stringify(value)
    return {
      ...(i % OPTIONS.length > 0 ? { options } : {}),
      value: JSON.parse(before),
      ...(ok ? {} : { errors: validator.errors }),
      ...(after === before ? {} : { after: JSON.parse(after) }),
      // (what a validator says that only checks, where it is something else)
      ...(JSON.stringify(checked) === JSON.stringify(ok ? [] : validator.errors) ? {} : { checked }),
    }
  })
}

async function exportCorpus(name: string, rootDir: string, entries?: string[]) {
  const models = await loadModels({ rootDir, entries, plugins: [testAnnotations] })
  const serialized: Record<string, Record<string, string[]>> = {}
  const validated: Record<string, Record<string, unknown[]>> = {}
  const schemas: Record<string, Record<string, unknown>> = {}
  const toolSchemas: Record<string, Record<string, unknown>> = {}
  let count = 0
  for (const [file, types] of models) {
    serialized[file] = {}
    validated[file] = {}
    schemas[file] = {}
    toolSchemas[file] = {}
    for (const [id, type] of types) {
      serialized[file][id] = REF_DEPTHS.map(refDepth =>
        JSON.stringify(serializeAnnotatedType(type, { refDepth }))
      )
      schemas[file][id] = buildJsonSchema(type)
      toolSchemas[file][id] = buildJsonSchema(type, TOOL_INPUT)
      validated[file][id] = cases(type, `${file}#${id}`)
      count += validated[file][id].length
    }
  }
  const dir = path.join(args.out, name)
  mkdirSync(dir, { recursive: true })
  const write = (file: string, data: unknown) =>
    writeFileSync(path.join(dir, file), `${JSON.stringify(data)}\n`)
  write('graph.json', dumpGraph(models))
  write('schemas.json', jsonSchemas(models))
  write('tool-schemas.json', jsonSchemas(models, TOOL_INPUT))
  write('json-schema.json', schemas)
  write('tool-schema.json', toolSchemas)
  write('serialize.json', { refDepths: REF_DEPTHS, types: serialized })
  write('validate.json', validated)
  return count
}

if (args.each) {
  rmSync(args.out, { recursive: true, force: true })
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
