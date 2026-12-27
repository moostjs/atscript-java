import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'

import { dumpGraph, loadModels, type TLoadOptions } from './graph.ts'
import { GENERATED_HEADER, renderJava, type TJavaOptions } from './render.ts'
import { jsonSchemas, TOOL_INPUT } from './schemas.ts'
import type { TDbRuntime } from './tables.ts'

export interface TGenerateOptions extends TLoadOptions, TJavaOptions {
  /** Where Java sources go. */
  outDir: string
  /** Where the model resource goes (default: with the sources). */
  resourcesDir?: string
  /** The database, when Java reads tables. */
  runtime?: TDbRuntime
}

/** Generates the Java classes of the models, and removes the ones of models that are gone. */
export async function generateJava(options: TGenerateOptions): Promise<string[]> {
  const models = await loadModels(options)
  const files = renderJava(dumpGraph(models, options.runtime), { ...options, schemas: jsonSchemas(models), toolSchemas: jsonSchemas(models, TOOL_INPUT) })
  const written = new Set<string>()
  for (const file of files) {
    const dir = file.resource ? (options.resourcesDir ?? options.outDir) : options.outDir
    const target = path.resolve(dir, file.path)
    written.add(target)
    if (!existsSync(target) || readFileSync(target, 'utf8') !== file.content) {
      mkdirSync(path.dirname(target), { recursive: true })
      writeFileSync(target, file.content)
    }
  }
  // (this package only: other models may be generated into the same directory)
  const own = path.join(options.outDir, ...options.package.split('.'))
  for (const entry of readdirSync(own, { recursive: true, withFileTypes: true })) {
    const target = path.resolve(entry.parentPath, entry.name)
    if (
      entry.isFile() &&
      entry.name.endsWith('.java') &&
      !written.has(target) &&
      readFileSync(target, 'utf8').startsWith(GENERATED_HEADER)
    ) {
      rmSync(target)
    }
  }
  return [...written]
}
