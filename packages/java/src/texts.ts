import { translateServed, userTextOf, type TUserTextFields } from '@atscript/typescript/utils'

/** What a server needs to know to translate types before it serves them. */
export interface TUserTexts {
  /** The annotations that hold text for people, and where in their value it is. */
  keys: Record<string, TUserTextFields>
  /** The texts inside of the functions clients evaluate, by their source. */
  expressions?: Record<string, string[]>
}

/** The texts in the metadata of served types. */
export function userTexts(served: Iterable<unknown>): TUserTexts {
  const keys: TUserTexts['keys'] = {}
  const expressions = new Map<string, string[]>()

  const sources = (value: unknown): string[] =>
    Array.isArray(value) ? value.flatMap(sources) : typeof value === 'string' ? [value] : []
  /** `holder` is a value of `key` with nothing but the source in it. */
  const expression = (key: string, value: unknown, holder: (source: string) => unknown) => {
    for (const source of sources(value)) {
      if (expressions.has(source)) continue
      const texts: string[] = []
      translateServed({ metadata: { [key]: holder(source) } }, text => void texts.push(text))
      expressions.set(source, texts)
    }
  }
  const read = (key: string, value: unknown) => {
    const fields = userTextOf(key)
    if (fields === undefined) return
    keys[key] = fields
    if (fields === 'expression') {
      expression(key, value, source => source)
    } else if (typeof fields === 'object') {
      for (const field of fields.filter(name => name.endsWith('()')).map(name => name.slice(0, -2))) {
        for (const item of [value].flat() as any[]) {
          expression(key, item?.[field], source => ({ [field]: source }))
        }
      }
    }
  }
  const walk = (value: unknown) => {
    if (typeof value !== 'object' || value === null) return
    for (const [name, item] of Object.entries(value)) {
      if (name === 'metadata' && typeof item === 'object' && item !== null && !Array.isArray(value)) {
        for (const [key, own] of Object.entries(item)) read(key, own)
      }
      walk(item)
    }
  }
  for (const type of served) walk(type)

  const found = [...expressions].filter(([, texts]) => texts.length > 0)
  return { keys, ...(found.length > 0 ? { expressions: Object.fromEntries(found) } : {}) }
}
