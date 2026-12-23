/** The JSON Schemas of the models, made here once: Java only reads them. */
import { buildJsonSchema, defineAnnotatedType, type TJsonSchema } from '@atscript/typescript/utils'

import type { TLoadedModels } from './graph.ts'

export interface TJsonSchemas {
  /** By `<file>#<name>`, with references to `#/$defs/<name>`. */
  types: Record<string, TJsonSchema>
  /** What they refer to: every named object once, under a name of its own. */
  defs: Record<string, TJsonSchema>
}

export function jsonSchemas(models: TLoadedModels): TJsonSchemas {
  // (as one schema: so a type many others hold is written once)
  const all = defineAnnotatedType('object')
  for (const [file, types] of models) {
    for (const [name, type] of types) all.prop(`${file}#${name}`, type)
  }
  const { properties, $defs } = buildJsonSchema(all.$type)
  return { types: properties ?? {}, defs: $defs ?? {} }
}
