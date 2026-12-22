/**
 * The golden excerpts: marked texts of every shape, cut as `@atscript/db` cuts them.
 *
 *   node conformance/search.ts
 */
import { writeFileSync } from 'node:fs'
import path from 'node:path'

import { searchTermGroups, searchTermIntegerRanges } from '@atscript/db'

import { random } from './payloads.ts'
import { openTables } from './space.ts'

const next = random('search')
const pick = <T>(list: T[]): T => list[Math.floor(next() * list.length)]!
const several = (most: number, make: () => string) => Array.from({ length: Math.floor(next() * most) }, make).join('')

const [START, END] = ['\ufdd0', '\ufdd1']
const word = () => pick(['a', 'dry', 'cough,', 'night.', '…', '(x)', '!', 'é', '😀', '.', ',;'])
const gap = () => pick([' ', ' ', ' ', '  ', '\n', '\t', '\u00a0', '\ufeff', '\u0085'])
const hit = () => `${START}${pick([word(), `${word()}${gap()}${word()}`, ''])}${END}`
const texts = Array.from({ length: 1500 }, () => {
  const often = pick([0.02, 0.1, 0.5, 1])
  return pick(['', '', ' ', '. ']) + several(pick([3, 12, 60]), () => (next() < often ? hit() : word()) + (next() < 0.9 ? gap() : '')) + pick(['', '', '.', ' '])
})
// (the cutting is not exported: a search whose database answers with the texts)
let rows: unknown[] = []
const { models, space } = await openTables(path.join(import.meta.dirname, 'tables'), { all: async () => rows })
const articles = space.get(models.get('search.as')!.get('Article'))
const excerpts: unknown[] = []
for (const [i, size] of [1, 2, 3, 5, 8, 20, 64].entries()) {
  const some = texts.filter((_, at) => at % 7 === i)
  rows = some.map((text, id) => ({ id, $snippet: text }))
  const found = await articles.search('x', { controls: { $select: ['id'], $snippet: `body:${size}` } })
  excerpts.push(...some.map((text, at) => [text, size, found[at].$snippet]))
}

const token = () => pick(['a', 'dry', '"a b"', '"', '|', '|', ' ', ' ', '\t', '\ufeff', '"a|b"', '-x', '*', '""', 'c"d'])
const terms = [...new Set(Array.from({ length: 1500 }, () => several(9, token)))].map(text => [text, searchTermGroups(text)])

const bounds = [undefined, [0, Number.MAX_SAFE_INTEGER], [10000, 39999], [-100, 100], [0, 32767], [0.5, 99.5], [5, 5], [7, 3], [-9, -1], [1, 1e300]]
const numbers = ['0', '-0', '00', '1', '12', '39', '4', '99', '-5', '+1', '1.0', '1e2', ' 7 ', '\ufeff7', '10000', '39999', '9007199254740991', '9007199254740992', '-9007199254740991', '99999999999999999999', '', '1 2', '１']
const ranges = numbers.flatMap(text =>
  bounds.map(at => [text, at ?? null, searchTermIntegerRanges(text, at && { min: at[0]!, max: at[1]! }).map(({ min, max }) => [min, max])])
)
writeFileSync(path.join(import.meta.dirname, 'golden/search.json'), `${JSON.stringify({ excerpts, terms, ranges })}\n`)
process.exit(0)
