/** Test values for a type: valid ones, and each with one thing wrong. Seeded, so repeatable. */
import type { TAtscriptAnnotatedType } from '@atscript/typescript/utils'

/** mulberry32 over a hash of `seed`. */
export function random(seed: string): () => number {
  let h = 2166136261
  for (let i = 0; i < seed.length; i++) {
    h = Math.imul(h ^ seed.charCodeAt(i), 16777619)
  }
  return () => {
    h = (h + 0x6d2b79f5) | 0
    let t = Math.imul(h ^ (h >>> 15), 1 | h)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

const FORMATS: Record<string, string[]> = {
  email: ['ann@example.com', 'ann@example', 'a b@example.com', 'ann@example.com\n'],
  uuid: ['123e4567-e89b-12d3-a456-426614174000', '123E4567-E89B-12D3-A456-426614174000', '123'],
  date: ['2024-02-29', '29.02.2024', '2024-13-01'],
  day: ['2024-02-29', '2000-02-29', '1900-02-29', '2023-02-29', '2024-04-31', '2024-12-31\n', '0000-01-01', '2024-2-9'],
  isoDate: ['2024-02-29T10:00:00Z', '2024-02-29T10:00:00.123+02:00', '2024-02-29 10:00'],
  url: ['https://example.com/a?b=c', 'example', 'ftp://example.com'],
  ipv4: ['127.0.0.1', '256.0.0.1'],
  ipv6: ['::1', '2001:db8::ff00:42:8329', '::ffff:1.2.3.4', ':::'],
  ip: ['127.0.0.1', '::1', 'localhost'],
  phone: ['+31 20 123 4567', 'phone'],
  char: ['a', 'ab', '\u{1F600}', ''],
}

const STRINGS = [
  '', ' ', '\u00A0\uFEFF', 'abc', 'ABC', 'a', 'abc\n', 'x'.repeat(130), '\u{1F600}', '\u00E9t\u00E9',
  'a-b_c', '007', '-5', '0', '1.50', '+1.', '9223372036854775807', '9223372036854775808',
  '\u2028', 'K', '\u212A', '"quoted" \\ /', '\uD800', 'constructor',
]
const NUMBERS = [
  0, 1, -1, 2, 3, 5, 10, 42, 100, 1.5, 0.1, -0.5, 1e21, 1e-7, 123456789012345680000, 2 ** 53, 255,
  256, -128, 65536, 5e-324, 1.7976931348623157e308, 0.000001, 4.35,
]

/** Something of every kind. */
const ANYTHING: unknown[] = [
  null, true, false, 'abc', '', 0, 1.5, [], {}, [1, 'a', null], { a: 1 }, [[]], { 2: 'b', 1: 'a', z: 0 },
]

/** The same value, the keys of its objects the other way round. */
function turned(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(turned)
  if (typeof value !== 'object' || value === null) return value
  return Object.fromEntries(Object.entries(value).reverse().map(([key, item]) => [key, turned(item)]))
}

export function payloads(type: TAtscriptAnnotatedType, seed: string, count: number): unknown[] {
  const next = random(seed)
  const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]
  const chance = (p: number) => next() < p

  /** How many more values the payload may hold. */
  let budget = 0

  const text = (node: TAtscriptAnnotatedType, tags: Iterable<string>): string => {
    for (const tag of tags) {
      if (FORMATS[tag] && chance(0.95)) {
        return chance(0.75) ? FORMATS[tag][0] : pick(FORMATS[tag])
      }
    }
    const min = node.metadata.get('expect.minLength') as { length: number } | undefined
    if (min && chance(0.6)) {
      return 'abcdefghij'.repeat(Math.ceil((min.length + 1) / 10)).slice(0, min.length + (chance(0.2) ? -1 : 0))
    }
    return chance(0.4) ? 'abc' : pick(STRINGS)
  }

  const value = (node: TAtscriptAnnotatedType, depth: number, noise: number): unknown => {
    // (a type that must hold itself has no finite value)
    if (budget-- <= 0) {
      return null
    }
    if (chance(noise)) {
      return structuredClone(pick(ANYTHING))
    }
    const def = node.type
    switch (def.kind) {
      case '': {
        if (def.value !== undefined && def.designType !== 'phantom') {
          return def.value
        }
        switch (def.designType) {
          case 'string':
            return text(node, def.tags)
          case 'number': {
            const max = node.metadata.get('expect.max') as { maxValue: number } | undefined
            const min = node.metadata.get('expect.min') as { minValue: number } | undefined
            const bound = max?.maxValue ?? min?.minValue
            if (bound !== undefined && chance(0.5)) {
              return bound + pick([0, 0, 1, -1])
            }
            return chance(0.5) ? pick([1, 2, 3, 5, 10]) : pick(NUMBERS)
          }
          case 'boolean':
            return chance(0.7)
          case 'decimal':
            return chance(0.8) ? pick(['0', '12.50', '-1.5', '+5']) : pick(STRINGS)
          case 'long':
            return chance(0.8) ? pick(['0', '-1', '9223372036854775807']) : pick(STRINGS)
          case 'null':
            return null
          case 'any':
            return structuredClone(pick(ANYTHING))
          default:
            return undefined
        }
      }
      case 'object': {
        const out: Record<string, unknown> = {}
        for (const [name, prop] of def.props) {
          const skip = prop.optional ? (depth > 4 ? 1 : 0.5) : noise
          if (!chance(skip)) {
            const item = value(prop, depth + 1, noise)
            if (item !== undefined) {
              out[name] = item
            }
          }
        }
        for (const { pattern, def: prop } of def.propsPatterns) {
          for (const key of ['x-one', 'abc', 'a1', 'ABC', '12', '_', 'on_save', 'data-x']) {
            if (pattern.test(key) && chance(0.6)) {
              const item = value(prop, depth + 1, noise)
              if (item !== undefined) {
                out[key] = item
              }
            }
          }
        }
        if (chance(noise * 2)) {
          out[pick(['extra', 'zzz', '7', '10', '2', 'toString', 'x'.repeat(120)])] = pick(ANYTHING)
        }
        return out
      }
      case 'array': {
        // (a vector has as many numbers as its field says)
        const vector = node.metadata.get('db.search.vector') as { dimensions: number } | undefined
        const size = vector && chance(0.9) ? vector.dimensions : depth > 5 ? 0 : pick([0, 1, 1, 2, 2, 3, 4])
        const items = Array.from({ length: size }, () => value(def.of, depth + 1, noise) ?? null)
        if (items.length > 0 && chance(0.15)) {
          // (the order of keys makes no other item)
          items.push(turned(pick(items)) ?? null)
        }
        return items
      }
      case 'tuple': {
        const items = def.items.map(item => value(item, depth + 1, noise) ?? null)
        return chance(0.1) ? items.slice(1) : items
      }
      case 'union': {
        const flat = def.items.filter(item => item.type.kind === '')
        return value(depth > 4 && flat.length > 0 ? pick(flat) : pick(def.items), depth, noise)
      }
      default:
        return value(pick(def.items), depth, noise)
    }
  }

  const out: unknown[] = []
  for (let i = 0; i < count; i++) {
    budget = 150
    // (undefined is no JSON value: null stands in at the root)
    const item = value(type, 0, i % 3 === 0 ? 0 : i % 3 === 1 ? 0.04 : 0.2) ?? null
    // (as JSON carries it: a lone surrogate, -0)
    out.push(JSON.parse(JSON.stringify(item)))
  }
  return out
}
