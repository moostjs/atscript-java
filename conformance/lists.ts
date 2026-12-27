/**
 * The golden lists: what the TypeScript controller of a fixed list answers over HTTP.
 *
 *   node conformance/lists.ts
 */
import { writeFileSync } from 'node:fs'
import path from 'node:path'

import { AnnotationSpec } from '@atscript/core'
import * as db from '@atscript/db'
import dbPlugin from '@atscript/db/plugin'
import { AsJsonValueHelpController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { Controller, Inherit, Moost } from 'moost'

import { dumpGraph, loadModels } from '../packages/java/src/graph.ts'
import { servedTypes } from '../packages/java/src/tables.ts'
import { random } from './payloads.ts'

process.stdout.write = (() => true) as never
const next = random('lists')
const pick = <T>(list: T[]): T => list[Math.floor(next() * list.length)]!
const maybe = <T>(value: T): T | undefined => (next() < 0.3 ? undefined : value)

const TEXTS = ['Ann', 'ann', 'Émile', 'Zoë', 'a b', '', '12', '100%', 'Open', 'closed', '😀 ok', "O'Neil"]
const DECIMALS = ['1', '1.0', '01.50', '-3', '100000.5', '99.5', '9', '10', '0.10', '-0']
const LONGS = ['9007199254740993', '10', '9', '-1', '0', '9007199254740992']
const ROWS: Record<string, Record<string, unknown>[]> = {
  Status: Array.from({ length: 24 }, (_, i) =>
    JSON.parse(
      JSON.stringify({
        id: `s${(i * 7) % 24}`,
        label: pick(TEXTS),
        note: maybe(pick(TEXTS)),
        rank: maybe(pick([0, -1, 1.5, 3, 10, 9])),
        active: next() < 0.5,
        tags: maybe(Array.from({ length: Math.floor(next() * 3) }, () => pick(TEXTS))),
        rate: maybe(pick(DECIMALS)),
        size: maybe(pick(LONGS)),
        look: maybe({ icon: pick(TEXTS) }),
      })
    )
  ),
  Level: [3, 1, 2, 10].map(id => ({ id, name: pick(TEXTS), group: pick(['x', 'Y', 'ann']) })),
  Loose: [{ name: 'b' }, { name: 'a' }],
}

const quoted = (text: string) => encodeURIComponent(`'${text.replaceAll("'", "\\'")}'`)
const PATTERNS = ['/^a/i', '/o/', '/(a+)+$/', '/[a-z]+ [a-z]/', '/n$/', '/^(ann|open)$/i', '/./u', '/^\\d+$/']
const VALUES: Record<string, () => string> = {
  id: () => pick(['s3', "'s1'", 's99', '1', '3', "'1'"]),
  label: () => quoted(pick(TEXTS)),
  note: () => pick([quoted(pick(TEXTS)), 'null']),
  rank: () => pick(['0', '3', '1.5', "'3'", 'null']),
  active: () => pick(['true', 'false', '1', "'true'"]),
  tags: () => pick([quoted(pick(TEXTS)), 'null']),
  rate: () => pick([...DECIMALS.map(quoted), '1', '9', '1.5', 'null', 'abc']),
  size: () => pick([...LONGS.map(quoted), '9', 'null']),
  name: () => quoted(pick(TEXTS)),
  group: () => pick(['x', 'Y', 'y']),
}
const comparison = (fields: string[]) => {
  const field = pick(fields)
  // (JavaScript would compare the text "[object Object]")
  if (field === 'look') return pick(['look=null', 'look!=null', '$exists=look', '$!exists=look'])
  const value = VALUES[field]!
  return pick([
    () => `${field}=${value()}`,
    () => `${field}!=${value()}`,
    () => `${field}${pick(['>', '>=', '<', '<='])}${value()}`,
    () => `${field}{${value()},${value()}}`,
    () => `${field}!{${value()},${value()}}`,
    () => `$exists=${field}`,
    () => `$!exists=${field}`,
    () => `${field}~=${encodeURIComponent(pick(PATTERNS))}`,
  ])()
}
const filter = (fields: string[]): string => {
  const one = () => comparison(fields)
  return pick([one, one, () => `${one()}&${one()}`, () => `${one()}^${one()}`, () => `!(${one()}^${one()})`])()
}
const requestsOf = (fields: string[]): string[] => {
  const some = () => fields.filter(() => next() < 0.4).join(',') || fields[0]!
  const sort = () =>
    `$sort=${pick(['', '-'])}${pick(fields)}${pick(['', '', ':first', ':last'])}${pick(['', `,${pick(['', '-'])}${pick(fields)}`])}`
  const controls = [
    sort,
    sort,
    () => `$select=${some()}`,
    () => `$select=${some().split(',').map(name => `-${name}`).join(',')}`,
    () => `$search=${encodeURIComponent(pick(['a', 'ANN', 'é', 'É', '1', 'zzz', '', '😀', ' ']))}`,
  ]
  const more = () => Array.from({ length: Math.floor(next() * 3) }, () => pick(controls)()).join('&')
  const query = () => [next() < 0.7 ? filter(fields) : '', more()].filter(Boolean).join('&')
  return [
    'meta',
    'query',
    'pages',
    'one',
    ...['query', 'pages'].flatMap(at =>
      [
        'nope=1', '$sort=nope', '$select=nope', '$select=id,-label', 'look.icon=a', '$groupBy=label', '$select=count(*):n', '$foo=1',
        '$snippet=label', '$with=x', '$count=true', '$count', '$limit=-1', '$limit=x', '$limit=', '$page=0', '$page=x', '$page=2&$size=5',
        '$size=0', '$size=3&$page=99', '$skip=2&$limit=2', '$skip=100', '$actions=true', '$rank=false', '$search=a&$index=x', '$vector=x&$search=a',
        '(', 'label~=(', 'label~=/(a+)+/', 'label~=/(ab|a){6}/', 'label~=/(ab|a){5}/', 'label~=/(a{2}-)*/', 'label~=/([a-z]\\)*)*/',
      ].map(part => `${at}?${part}`)
    ),
    ...['s1', 's99', '1', '3', '', 'a%20b'].flatMap(id => [`one/${id}`, `one?id=${id}`, `one/${id}?$select=id`, `one?id=${id}&$select=id`]),
    'one?label=x',
    'one/s1?x=1',
    ...Array.from({ length: 900 }, () => `query?${query()}`),
    ...Array.from({ length: 300 }, () => `pages?${[query(), pick(['', '$size=3', '$size=4&$page=2'])].filter(Boolean).join('&')}`),
  ]
}

// (those of `@atscript/ui`, which nothing else here needs)
const mark = () => new AnnotationSpec({ nodeType: ['prop', 'interface'], description: '' })
const dict = { searchable: mark(), sortable: mark(), filterable: mark() }
const plugin = { name: 'ui', config: () => ({ annotations: { ui: { dict } } }) }
const models = await loadModels({ rootDir: path.join(import.meta.dirname, 'lists'), plugins: [dbPlugin(), plugin] })
const types = models.get('values.as')!
// (the lists are made here, with nothing injected)
const app = new Moost({ diagnostics: { paramTypes: 'off' } })
const http = new MoostHttp()
app.adapter(http)
for (const [name, type] of types) {
  const List = class extends AsJsonValueHelpController<any> {
    constructor() {
      super(type, ROWS[name] as never, app, name)
    }
  }
  Inherit()(List)
  Controller(name)(List)
  app.registerControllers(new List() as never)
}
await app.init()
const answers: Record<string, unknown> = {}
for (const [name, type] of types) {
  const list: unknown[] = []
  for (const request of new Set(requestsOf([...(type.type as any).props.keys()]))) {
    const response = await http.request(`/${name}/${request}`)
    // (no route: a path without its id)
    if (response) list.push([request, response.status, await response.text()])
  }
  answers[name] = { rows: ROWS[name], answers: list }
}
const graph = { ...dumpGraph(models), served: servedTypes(models, { db } as never) }
writeFileSync(path.join(import.meta.dirname, 'golden/lists.json'), `${JSON.stringify({ graph, lists: answers })}\n`)
process.exit(0)
