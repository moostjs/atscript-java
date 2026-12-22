/** Deep values for the types of `nesting.as`: random ones rarely nest far enough to matter. */
type TValue = unknown

function expr(depth: number, last: TValue, name: string): TValue {
  return depth === 0 ? last : { left: expr(depth - 1, last, name), [name]: '+' }
}

function chain(depth: number, k: number, deepest: string, extra: object): TValue {
  let value: TValue = 'end'
  for (let i = 0; i < depth; i++) {
    const key = i === 0 ? deepest : `k${k}`
    value = { d: value, k: key, j: key.replace('k', 'j'), ...extra }
  }
  return value
}

// (3 and up make the validator remember unions it decided; errors grow fast with the depth)
const DEPTHS = [1, 2, 4]

export const NESTED: Record<string, () => TValue[]> = {
  'nesting.as#Expr': () =>
    DEPTHS.flatMap(n => [expr(n, 'bad', 'op'), expr(n, 'bad', 'fn'), expr(n, 1, 'fn'), expr(n, null, 'no')]),
  'nesting.as#Chain': () =>
    DEPTHS.flatMap(n => [0, 3].flatMap(k => ['bad', `k${k}`].flatMap(last =>
      [{}, { z: 1 }].map(extra => chain(n, k, last, extra))))),
  'nesting.as#Doc': () =>
    DEPTHS.flatMap(n => ['a', 'b', 'c'].map(kind => ({ kind, expr: expr(n, 'bad', 'op') }))),
}
