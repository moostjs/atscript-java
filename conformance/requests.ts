/** Read requests that reach every rule of a table, and the rows its database would answer with. */
import { buildUrl } from '@uniqu/url/builder'

import { sealed } from './encryption.ts'
import type { TColumnLayout, TTableLayout } from '../packages/java/src/tables.ts'

const VALUES = [1, 0, -5, 1.5, 12345678901, 'x', '12', ' 07 ', '1e3', 'true', true, null]
const COMPARE = ['$ne', '$gt', '$gte', '$lt', '$lte']

/** The requests of a table, each a path below its mount. `wide` limits them for tables with many columns. */
export function requestsOf(layout: TTableLayout, wide = 40): string[] {
  const out: string[] = []
  const query = (filter: object, controls: object = {}) =>
    out.push(`query?${buildUrl({ filter, controls } as never)}`)
  const columns = layout.columns.slice(0, wide)
  const paths = columns.map(column => column.path)
  const first = paths[0]!
  const last = paths.at(-1)!

  out.push('query', 'pages', 'pages?$page=3&$size=2', 'query?$limit=0', 'query?$count')
  for (const column of columns) {
    const { path } = column
    for (const value of VALUES) query({ [path]: value })
    COMPARE.forEach((op, i) => {
      query({ [path]: { [op]: VALUES[i * 2] } })
      query({ [path]: { [op]: sample(column, i) } })
    })
    query({ [path]: { $ne: null } })
    query({ [path]: { $in: [sample(column, 0), sample(column, 1)] } })
    query({ [path]: { $nin: [1, 'x', null] } })
    query({ [path]: { $exists: true }, [first]: { $exists: false } })
    query({ [path]: { $regex: '/^A.b/i' } })
    query({ [path]: { $gte: sample(column, 0), $lt: sample(column, 1) } })
    query({ $or: [{ [path]: sample(column, 0) }, { [path]: sample(column, 1) }, { [last]: null }] })
    query({ $not: { [path]: sample(column, 0), [last]: { $ne: null } } })
    query({}, { $sort: { [path]: 1 } })
    query({}, { $sort: { [path]: -1, [last]: 1 }, $nulls: { [path]: 'last' } })
    query({}, { $sort: { [path]: 1 }, $nulls: { [path]: 'last' }, $select: [path] })
    out.push(`query?$select=-${path}`, `pages?$select=${path}&$sort=-${path}&$size=2`)
    out.push(`query?${path}.nope=1`, `query?$select=${path}.nope`)
  }
  for (const { path } of layout.objects ?? []) {
    for (const value of [null, { $ne: null }, { $exists: false }, 1]) query({ [path]: value })
    query({}, { $sort: { [path]: 1 } })
    out.push(`query?$select=${path}`, `query?$select=-${path}`)
  }
  for (const path of (layout.inside ?? []).slice(0, 5)) {
    out.push(`query?${path}=1`, `query?$select=${path}`, `query?$sort=${path}`)
  }
  for (const { name } of layout.relations ?? []) {
    out.push(`query?${name}=1`, `query?${name}.nope=1`, `query?$sort=${name}`, `query?$select=${name}`)
  }
  for (const { fields } of layout.ids) {
    const values = fields.map(field => columns.find(column => column.path === field))
    if (values.some(column => !column)) continue
    const key = (i: number) =>
      fields.map((field, at) => `${field}=${encodeURIComponent(String(sample(values[at]!, i)))}`)
    out.push(`one?${key(0).join('&')}`, `one?${key(1).join('&')}&$select=${last}`, `one?${key(0)[0]}`)
    out.push(`one?${key(0).join('&')}&${key(0)[0]}`, `one?${fields[0]}=`)
    for (const i of [0, 1, 2]) out.push(`one/${encodeURIComponent(String(sample(values[0]!, i)))}`)
  }
  out.push(
    `query?$select=${first}&$select=-${last}`, `query?$select=-${first}&$select=-${last}`, 'query?$select=',
    `query?$select=${first},-${last}&$count`, `query?$select=${paths.map(p => `-${p}`).join(',')}&$count`,
    `pages?$select=${first},-nope`, `one/1?$select=${paths.map(p => `-${p}`).join(',')}`, 'query?__proto__=1',
    `query?$select=${columns.filter(c => c.writeOnly).map(c => c.path).join(',') || first}&$count`,
    `query?$select=${columns.filter(c => c.writeOnly).map(c => c.path).join(',') || first}`,
    'one/nope', 'one/1', 'one/40000', 'one/99999999999', 'one/1.5', 'one/-1', 'one/%207%20',
    'one/123e4567-e89b-42d3-a456-426614174000', 'one/a%2Fb', `one/1?${first}=1`, 'one/1?$nope=1',
    `one/1?$select=${last}`, 'one/1?$select=nope', 'one?nope=1', 'one', 'one?$select=nope',
    `query?$select=${paths.slice(0, 3).join(',')}`, `query?$select=${paths.map(p => `-${p}`).join(',')}`,
    `query?$select=${first},nope`, 'query?nope=1', 'query?$sort=nope', 'query?nope!=null&$sort=-nope',
    `query?$select=-${last},${last}`, `query?$select=${last},-${last}`, `query?$select=-${last},${last}&$count`,
    `query?$select=${paths.map(p => `-${p}`).join(',')}&$limit=0`,
    `query?$select=${paths.map(p => `-${p}`).join(',')}&$skip=-1`,
    `pages?$select=${paths.map(p => `-${p}`).join(',')}`,
    `query?$select=${first},-${last}`, `query?$select=-${first},${last}`,
    `query?${first}~=/a/i&${last}!=null`, `query?(${first}=1^${last}=null)&!(${first}=2)`,
    'pages?$page=0', 'pages?$page=x', 'pages?$size=0', 'pages?$size=-1', 'pages?$page=2&$size=1',
    'pages?$size=99999999999999999999', 'pages?$limit=5', 'pages?$count', 'pages?$page=&$size=',
    'query?$limit=5&$skip=10', 'query?$skip=3', 'query?$limit=&$skip=', 'query?$limit=x', 'query?$limit=-1',
    'query?$limit=1.5', 'query?$limit=99999999999999999999', 'query?$page=1', 'query?$nope=1',
    'query?$actions=true', 'query?$actions=nope', `query?$count&${first}!=null`, `query?$count&$select=${last}&$limit=3`,
    `query?$sort=${first}:middle`, `query?$sort=${first},-${first}`, `query?${first}=json-w1`,
    `query?${first}=1&&`, 'query?=1', `query?(${first}=1`, `query?${first}{1,2`, `query?${first}=%zz`,
    `query?${first}{}`, `query?${first}!{}`
  )
  return [...new Set(out)]
}

/** Searches: by the indexes of a table, or through its searchable fields. */
export function searchRequests(layout: TTableLayout): string[] {
  if (!layout.search && !layout.searchable) return ['query?$search=x', 'pages?$search=x&$index=nope', 'query?$search=x&$snippet=nope']
  const out: string[] = []
  const paths = layout.columns.map(column => column.path)
  const [first, last] = [paths[0]!, paths.at(-1)!]
  const names = [undefined, ...(layout.search ?? []).flatMap(({ name, key }) => [name, key]), 'nope', '']
  const terms = [
    'dry', 'dry cough', '"dry cough" fever', '"open', '""', 'dry|wet', 'dry | wet cough', 'a|b c|d "e f"|g h', '|', '| dry', 'dry |', 'a||b', '"a|b" c', '-dry cough', '--', '-a -b',
    'or', 'dry or wet', '12', ' 12 ', '012', '-5', '0', '-0', '1.5', '1e3', '123456', '39', '3', '32767', '9007199254740993', '12 dry', ' ', '\t\u00a0\ufeff', "it's", 'a.b*c/d\\e(f)[g]{h}^$?+', "&!:*'", '%_', 'É',
  ]
  const ask = (at: string, term: string, index?: string, more = '') =>
    out.push(`${at}?$search=${encodeURIComponent(term)}${index === undefined ? '' : `&$index=${index}`}${more}`)
  for (const index of names) {
    for (const term of terms) ask('query', term, index)
    for (const term of ['dry', '12', ' ']) {
      for (const more of ['&$count', '&$rank=false', '&$rank=1', `&$sort=-${last}`, `&${first}!=null`, `&$limit=2&$skip=1&$select=${last}`, '&$limit=0', `&$select=nope`]) ask('query', term, index, more)
      for (const more of ['', '&$size=2&$page=2', '&$rank=0', `&$sort=${last}&$size=1`]) ask('pages', term, index, more)
    }
    for (const field of [...paths, ...(layout.objects ?? []).map(({ path }) => path), 'nope']) {
      ask('query', 'dry', index, `&$snippet=${field}`)
      ask('pages', '12 dry', index, `&$snippet=${field}:5&$select=${last}&$size=2`)
    }
  }
  const index = layout.search?.find(one => one.default)
  const text = index?.text.at(-1)?.path ?? first
  for (const size of ['', ':', ':0', ':1', ':2', ':3', ':7', ':64', ':65', ':x', ':1.5', ':007', ':-1']) ask('query', 'dry', undefined, `&$snippet=${text}${size}`)
  for (const more of ['$snippet=', '$snippet=:5', '$snippet', `$snippet=${text}&$count`, `$snippet=${text}&$limit=0`, `$snippet=${text}&$select=-${text}`, `$snippet=${text}&$sort=${last}`, `$snippet=${text}&$select=${text}`, `$snippet=${text}&$rank=false`, `$snippet=${text}&$actions=true`, `$snippet=${text}&${first}=json`, `$snippet=${text}&$select=${paths.map(p => `-${p}`).join(',')}`]) {
    for (const term of ['dry', ' ']) ask('query', term, undefined, `&${more}`)
  }
  for (const { name } of (layout.search ?? []).filter(({ atlas }) => atlas)) {
    for (const term of ['dty', 'cuogh', 'fevr nihgt', 'co', 'feve', '12', '39', '1', 'coughs']) {
      for (const more of ['', '&$fuzzy=0', '&$fuzzy=1', '&$fuzzy=2', '&$fuzzy=3', '&$fuzzy=x', '&$fuzzy=', '&$fuzzy=1.5']) ask('query', term, name, more)
      ask('query', term, name, '&$count&$fuzzy=2')
      ask('pages', term, name, `&$size=3&$page=2&$fuzzy=1&${last}!=null`)
      ask('query', term, name, `&$groupBy=${last}&$select=${last},count(*):n&$sort=${last}&$fuzzy=1`)
    }
    for (const path of paths) for (const size of [1, 3, 64]) ask('pages', 'dry cough', name, `&$snippet=${path}:${size}&${first}>5&$size=4`)
  }
  for (const { name } of layout.search ?? []) {
    if (paths.includes('color')) {
      for (const condition of ['color=red', 'color!=red', 'color>blue', 'color{red,BLUE}', 'color~=/^r/', '!(color=RED)&$count', 'color=red&$sort=color', '$sort=-color']) {
        ask('query', 'dry cough', name, `&${condition}`)
        ask('pages', 'dry cough', name, `&${condition}&$size=4&$page=2`)
      }
    }
  }
  for (const { name } of layout.relations ?? []) {
    ask('query', 'dry', undefined, `&$with=${name}`)
    ask('pages', 'dry', undefined, `&$with=${name}&$snippet=${text}&$select=${text}`)
    ask('query', 'dry', undefined, `&${name}=$some(id=1)`)
  }
  out.push(
    'query?$search=', 'query?$search', 'pages?$search=&$index=nope', 'query?$search=12', 'query?$search=true', 'query?$search=null', 'query?$search=a&$search=b', `query?$snippet=${text}`, `query?$search=&$snippet=${text}`,
    `pages?$snippet=${text}`, 'query?$index=nope', 'query?$rank=false', 'query?$rank=x', 'query?$search=x&$rank=no', 'query?$search=x&$fuzzy=1', 'query?$search=x&$index=1', 'one/1?$search=x', `one/1?$snippet=${text}`,
    `query?$search=dry&$index=nope&nope=1`, `query?$search=dry&$snippet=nope&$select=nope2`, `query?$search=dry&$index=nope&$snippet=${text}&$count`, 'query?$search=x&$limit=x'
  )
  return [...new Set(out)]
}

/** What an embedding model makes of a text, here and in Java. */
export const vectorOf = (text: string): number[] => [text.length, text.charCodeAt(0) / 10, -0.5]

/** Searches for the meaning of a term. */
export function vectorRequests(layout: TTableLayout): string[] {
  const names = ['', 'nope', ...(layout.vectors ?? []).map(({ name }) => name)]
  const out = names.flatMap(name => [`query?$search=dry&$vector=${name}`, `pages?$search=dry&$vector=${name}`])
  if (!layout.vectors) return out
  const paths = layout.columns.map(column => column.path)
  const [first, last] = [paths[0]!, paths.at(-1)!]
  const controls = [
    '$threshold=0.5', '$threshold=0', '$threshold=', '$threshold=x', '$threshold=-1', '$threshold=1e400', '$threshold=2', '$threshold= 0x1 ', '$rank=false', '$rank=true', '$rank=x', '$fuzzy=1', '$index=words', '$index=nope', `$snippet=text`, '$snippet=nope', `$sort=${last}`, `$sort=nope`,
    `$select=${first}`, `$select=-${last}`, '$select=nope', `$select=${paths.map(path => `-${path}`).join(',')}`, `$select=meaning,${first}`, `${first}!=null`, `${first}=x`, 'nope=1', 'nope=1&$rank=false', '$actions', '$with=first', 'first=$some(id=1)', 'first=$none(id=1^stars>3)', '$groupBy=text', '$select=count(*)', '$groupBy=text&$vector=nope',
  ]
  for (const name of names) {
    for (const more of controls) out.push(`query?$search=dry&$vector=${name}&${more}`, `pages?$search=dry&$vector=${name}&${more}`)
    for (const more of ['$limit=2', '$limit=0', '$limit=x', '$limit=2&$skip=1', '$skip=0', '$skip=3', '$count', '$count&$limit=0', '$count&$limit=2', '$count&$threshold=0.9', '$count&$threshold=x', '$count&$select=nope']) out.push(`query?$search=dry&$vector=${name}&${more}`)
    for (const more of ['$page=2&$size=1', '$size=2', '$size=3', '$page=0', '$page=x', '$size=99999999999999999999']) out.push(`pages?$search=dry&$vector=${name}&${more}`)
    if (layout.dialect === 'mongodb') for (const more of ['', '&$limit=5', '&$limit=5&$skip=3', `&$select=${first}`]) out.push(`query?$search=dry&$vector=${name}&$threshold=0&$sort=-${first}${more}`, `pages?$search=dry&$vector=${name}&$threshold=0&$sort=text&$size=4&$page=2`)
    out.push(`query?$vector=${name}`, `query?$vector=${name}&$search=`, `query?$vector=${name}&$search=%20`, `query?$vector=${name}&$search=12`, `query?$vector=${name}&$threshold=x`, `query?$vector=${name}&$search=&$snippet=text`, `one/1?$vector=${name}`)
  }
  // (MongoDB: conditions on these are part of the search)
  for (const { name, filters } of layout.vectors.filter(({ filters }) => filters)) {
    for (const path of filters!) {
      const values = { level: ['draft', 'x'], stars: ['3', '0'], color: ['red', 'Blue'], open: ['true', 'false'], price: ['9', "'12.5'"] }[path]!
      const conditions = ['=', '!=', '>', '>=', '<', '<='].map(op => `${path}${op}${values[0]}`)
      conditions.push(`${path}{${values}}`, `${path}!{${values}}`, `${path}=null`, `${path}!=null`, `${path}~=/^r/i`, `!(${path}=${values[0]})`, `${path}=${values[0]}^${path}=${values[1]}`, `${path}=${values[0]}&${last}!=null`, `${path}!=${values[0]}&${path}!=${values[1]}`)
      for (const condition of conditions) {
        for (const more of ['', '&$limit=5', '&$count', '&$threshold=0', '&$threshold=0&$limit=5']) out.push(`query?$search=dry&$vector=${name}&${condition}${more}`)
        out.push(`pages?$search=dry&$vector=${name}&${condition}&$threshold=0&$size=4&$page=2`)
      }
    }
  }
  out.push('query?$vector&$search=x', 'query?$search=x&$threshold=x', 'query?$search=x&$vector=1', 'query?$search=x&$vector=a&$vector=b', 'pages?$vector&$count')
  return [...new Set(out)]
}

/** Fields of a view the server computes after the read. */
export function hostRequests(layout: TTableLayout): string[] {
  const out: string[] = []
  const paths = layout.columns.map(column => column.path)
  const [first, last] = [paths[0]!, paths.at(-1)!]
  const all = Object.keys(layout.host ?? {})
  for (const [name, inputs] of Object.entries(layout.host ?? {})) {
    const selects = [
      name, `${name},${first}`, `${last},${name}`, `-${name}`, `-${name},-${last}`, `${name},-${last}`, `${name},nope`, `${name}.nope`, `${name},${name}`, all.join(','), all.map(one => `-${one}`).join(','), `-${paths.join(',-')}`,
      ...inputs.flatMap(input => [`${input},${name}`, `-${input}`, `-${input},-${name}`]),
      ...paths.filter(path => inputs.some(input => path.startsWith(`${input}.`))).flatMap(path => [`${path},${name}`, `-${path}`]),
    ]
    for (const select of selects) {
      out.push(`query?$select=${select}`, `pages?$select=${select}&$size=2`, `one/1?$select=${select}`, `query?$select=${select}&$count`)
    }
    out.push(
      `query?$select=${name}&$actions`, `query?$select=${name}&$limit=0`, `query?$select=${name}&$sort=-${last}`, `query?$sort=${name}`, `pages?$sort=-${name}`, `query?${name}=1`, `query?${name}!=null`, `query?${name}.nope=1`, `query?${first}=1^${name}=1`, `one/1?${name}=1`,
      `query?$groupBy=${name}&$select=count(*)`, `query?$groupBy=${first}&$select=${name},count(*)`, `query?$groupBy=${first}&$select=${first},max(${name})`, `query?$select=${name},count(*)`, `query?$groupBy=${first}&$select=${first},count(*):n&$having=${name}>1`, `query?$groupBy=${first}&$select=${first}&$sort=${name}`,
      `query?$select=bucket(${name},day):d&$groupBy=d`, `query?$with=${name}`, `query?$search=x&$select=${name}`, `query?$with=${layout.relations?.[0]?.name}&$select=${name}`,
    )
  }
  return [...new Set(out)]
}

/** Searches around a point. */
export function geoRequests(layout: TTableLayout): string[] {
  const out = ['geo', 'geo?$center=4.9,52.4']
  if (!layout.geo) return out
  const paths = layout.columns.map(column => column.path)
  const [first, last] = [paths[0]!, paths.at(-1)!]
  for (const center of ['', '4.9', '4.9,52.4,1', 'a,b', '4.9,', ',', '181,0', '0,-91', '-180,90', ' 4.9 , 52.4 ', '0x10,1e1', '4.9;52', '+1.5,-.5', '1.,2', 'Infinity,0', '1_0,2', '12px,1', '0b11,0o17', '-0x1,2', 'true,1', '1e400,2']) {
    out.push(`geo?$center=${encodeURIComponent(center)}`)
  }
  const controls = [
    '$maxDistance=1000', '$maxDistance=0', '$maxDistance=-1', '$maxDistance=x', '$maxDistance=', '$maxDistance=1e3', '$maxDistance=1.5&$minDistance=0.5', '$minDistance=10', '$minDistance=-0.1', '$minDistance=0x', '$maxDistance=Infinity',
    ...layout.geo.map(({ name }) => `$index=${name}`), '$index=nope', '$index=', '$index=1', `$index=${layout.geo[0]!.path}`, '$limit=2', '$limit=0', '$limit=0&$index=nope', '$limit=-1', '$limit=x', '$limit=2&$skip=1', '$skip=1', '$skip=0', '$limit=',
    '$page=1', '$page=2&$size=1', '$size=2', '$page=0', '$page=x', '$size=0', '$size=2&$limit=1&$skip=5', '$size=99999999999999999999', '$page=3&$size=3', '$page=', '$sort=name', '$count', '$search=x', '$rank=false', '$nope=1', '$groupBy=name', '$select=count(*)',
    `$select=${first}`, `$select=-${last}`, `$select=${last},${first}`, '$select=nope', `$select=${paths.map(path => `-${path}`).join(',')}`, `${first}!=null`, `${first}=x`, 'nope=1', 'nope=1&$index=nope', `!(${first}=1^${first}{2,3})`, '$actions', '$rowOrder=id', '$having=n=1', '$with=nope',
    ...(layout.relations ?? []).flatMap(({ name }) => [`$with=${name}`, `$with=${name}&$select=${last}&$size=2`, `${name}=$some(${first}=1)`, `${name}=$none(${first}=1^${name}=$some(${first}=2))&$page=1`]),
  ]
  for (const more of controls) out.push(`geo?$center=4.9,52.4&${more}`)
  out.push('geo?$center=200,0&$index=nope', 'geo?$center=200,0&nope=1', 'geo?$center=1,2&$center=3,4', 'geo?$maxDistance=x', `geo?$center=200,0&${first}=x`, 'geo?$center=1,2&$maxDistance=100000&$minDistance=5&$size=2&$page=2', 'query?$center=1,2', 'pages?$center=1,2')
  return out
}

/** Requests that reach the related rows of a table: to load them, and to filter by them. */
export function relationRequests(
  layout: TTableLayout,
  tables: Record<string, TTableLayout>,
  wide = 40
): string[] {
  const out: string[] = []
  const tableAt = (node: number) => Object.values(tables).find(table => table.node === node)
  const url = (query: object) => out.push(`query?${buildUrl(query as never)}`)
  const load = (name: string, filter: object, controls: object = {}) =>
    url({ filter: {}, controls: { $with: [{ name, filter, controls }] } })
  const own = layout.columns.map(column => column.path)
  for (const { name, target, local, remote, filterable, isArray } of layout.relations ?? []) {
    const related = tableAt(target)
    if (!related) continue
    const columns = related.columns.slice(0, wide)
    const [first, last] = [columns[0]!.path, columns.at(-1)!.path]
    const both = (filter: object) => {
      load(name, filter)
      url({ filter: { [name]: { $some: filter } } })
    }
    for (const body of [
      '', '()', `($select=${last})`, `($select=-${last})`, `($select=-${remote[0]})`, `($select=${last},-${first})`,
      `($select=nope)`, `($select=-nope)`, `($select=)`, `($select=${columns.map(c => `-${c.path}`).join(',')})`,
      '($limit=1)', '($skip=1)', `($skip=1&$limit=1&$sort=-${last})`, '($limit=0)', '($limit=x)', '($limit=-1)', '($skip=)',
      '($limit=99999999999999999999)', '($count)', '($page=1)', '($nope=1)', `($groupBy=${first})`, '($select=count(*):n)',
      '($actions=true)', '($sort=nope)', `($sort=${last}:first)`, `($sort=${first},-${last}:last&$select=${first})`,
      '(nope=1)', `(${first}.nope=1)`, '($with=nope)', '(__proto__=1)', `(${first}=1^${first}=2)`, '($search=x)', '(=1)', '(',
    ]) {
      out.push(`query?$with=${name}${body}`)
    }
    out.push(
      `query?$with=${name}.nope`, `query?$with=${name},nope`, `query?$with=${name},${name}($limit=1)`, `query?$count&$with=${name}`,
      `pages?$with=${name}&$size=2`, `pages?$with=${name}($limit=1)&$select=${first}`, `one/1?$with=${name}`, `one/1?$with=nope`,
      `query?$with=${name}&$select=${own.at(-1)}`, `query?$with=${name}&$select=${own[0]}&$limit=1`, `query?$with=${name}($select=nope)&$limit=0`,
      `query?$with=${name}&$select=-${local[0]}`, `query?$with=${name}&$select=${own.map(path => `-${path}`).join(',')}`,
      `query?$with=${name}(${last}=1)&nope=1`, `query?$with=${name}&$select=${local.join(',')}`, `query?$with=${name}(nope=1),nope`
    )
    for (const column of columns) {
      const { path } = column
      both({ [path]: sample(column, 0) })
      both({ [path]: 'x' })
      both({ [path]: null })
      both({ [path]: { $gt: sample(column, 1) } })
      both({ [path]: { $in: [sample(column, 0), sample(column, 1)] } })
      both({ [path]: { $nin: [sample(column, 0)] } })
      both({ [path]: { $exists: true } })
      both({ [path]: { $regex: '/^A.b/i' } })
      both({ $or: [{ [path]: sample(column, 0) }, { $not: { [last]: null } }] })
      load(name, {}, { $sort: { [path]: -1 }, $select: [path] })
      load(name, {}, { $sort: { [path]: 1 }, $nulls: { [path]: 'first' }, $limit: 2 })
      out.push(`query?$with=${name}($select=${path}.nope)`)
    }
    for (const { path } of related.objects ?? []) {
      for (const value of [null, { $ne: null }, 1]) both({ [path]: value })
      out.push(`query?$with=${name}($select=${path})`, `query?$with=${name}($select=-${path})`, `query?$with=${name}($sort=${path})`)
    }
    for (const path of (related.inside ?? []).slice(0, 3)) {
      both({ [path]: 1 })
      out.push(`query?$with=${name}($select=${path})`, `query?$with=${name}($select=-${path})`, `query?$with=${name}($sort=${path})`)
    }
    const some = (operand: object, op = '$some') => ({ [name]: { [op]: operand } })
    url({ filter: some({}) })
    url({ filter: some({}, '$none') })
    url({ filter: some({ [first]: null }, '$none'), controls: { $count: true } })
    url({ filter: { $or: [some({ [first]: 1 }), { $not: some({ [last]: null }) }] } })
    url({ filter: { ...some({ [first]: 1 }), [own[0]!]: { $ne: null } }, controls: { $with: [{ name, filter: {}, controls: {} }] } })
    url({ filter: { $and: Array.from({ length: 9 }, (_, i) => some({ [first]: i })) } })
    out.push(
      `query?${name}=$some(nope=1)`, `query?${name}.${first}=1`, `query?$sort=${name}.${first}`, `query?$select=${name}.${first}`,
      `query?${name}.${first}=$some(a=1)`, `query?${own[0]}=$some(a=1)`, `query?nope=$some(a=1)`, `query?${name}=null`, `query?${name}!=null`,
      `pages?${name}=$some(${first}!=null)&$size=2`, `query?${name}=$some(`, `query?${name}=$some`
    )
    for (const next of related.relations ?? []) {
      const deeper = tableAt(next.target)
      if (!deeper) continue
      const path = `${name}.${next.name}`
      const [at, end] = [deeper.columns[0]!.path, deeper.columns.at(-1)!.path]
      const back = deeper.relations?.[0]?.name ?? 'nope'
      out.push(
        `query?$with=${path}`, `query?$with=${name}($with=${next.name})`, `query?$with=${name}($select=${last}),${path}($select=${end})`,
        `query?$with=${path}(${at}=1)&$select=${own[0]}`, `query?$with=${name}($limit=1&$with=${next.name}($limit=1))`,
        `query?$with=${name}($with=${next.name}(nope=1))`, `query?$with=${path}.nope`, `query?$with=${path}($sort=nope)`,
        `query?$with=${name}($with=${next.name}($select=-${next.remote[0]}))`, `query?$with=${path}.${back}`,
        `query?$with=${name}($select=-${next.local[0]}&$with=${next.name})`, `query?$with=${name}($sort=-${first}&$with=${next.name})`,
        `query?$with=${path}.${back}.nope.x`, `query?$with=${name}(${next.name}=1)`, `query?$with=${name}(${next.name}.${at}=1)`,
        `query?$with=${name}($select=${next.name})`, `query?$with=${name}($sort=${next.name})`, `query?${name}.${next.name}=$some(${at}=1)`
      )
      url({ filter: some({ [next.name]: { $some: { [at]: 1 } }, [first]: { $ne: null } }) })
      url({ filter: some({ [next.name]: { $none: { [back]: { $some: {} } } } }) })
      url({ filter: some({ [next.name]: { $some: { [back]: { $some: { nope: { $some: {} } } } } } }) })
      url({ filter: some({ [next.name]: 1 }) })
      load(name, { [next.name]: { $some: { [at]: 1 } } })
      load(name, { [next.name]: { $none: { nope: 1 } } }, { $limit: 1 })
    }
    if (filterable && isArray) out.push(`query?${name}=$some(${last}=1)&${name}=$none(${last}=2)`)
  }
  return [...new Set(out)]
}

/** A value of the column's kind; another one for each `i`. */
function sample({ design, sql }: TColumnLayout, i: number): unknown {
  switch (design) {
    case 'number': {
      return [1, 40000, 7][i % 3]
    }
    case 'decimal': {
      return ['12.50', '0.1', '3'][i % 3]
    }
    case 'long': {
      return ['9007199254740993', '5', '-1'][i % 3]
    }
    case 'boolean': {
      return i % 2 === 0
    }
    default: {
      return sql === 'UUID'
        ? `123e4567-e89b-42d3-a456-42661417400${i}`
        : ['Ann B', "it's", 'a/b&c=d'][i % 3]
    }
  }
}

/** What the database makes of a text for `$snippet`: all of it, with marks around the words found. */
const EXCERPTS = [
  `${'Lorem ipsum, dolor. '.repeat(12)}a \ufdd0dry\ufdd1, \ufdd0cough\ufdd1. Then nothing; ${'more words! '.repeat(9)}\ufdd0Dry\ufdd1 again: (\ufdd0dry\ufdd1) end.\n`,
  null,
  ' \ufdd0Dry\ufdd1\u00a0\ufdd0cough\ufdd1  at night. ',
]

/** Rows as the driver returns them: one full, one with a null wherever there may be one, one mixed. */
export function rowsOf(layout: TTableLayout, vectors: Set<string>): Array<Record<string, unknown>> {
  const nullable = (column: TColumnLayout) =>
    column.optional || column.partial || (column.storage === 'flat' && !column.key)
  return [0, 1, 2].map(i =>
    Object.fromEntries([
      ...(layout.search ? [['$snippet', EXCERPTS[i]]] : []),
      ...layout.columns.map((column, at) => [
        column.column,
        nullable(column) && (i === 1 || (i === 2 && at % 2 === 0)) 
          ? null
          : vectors.has(column.path)
            ? ['[1,2.5]', [1, 2], '[]'][i]
            : column.encrypted
              ? sealed(['number', 'decimal', 'long', 'boolean', 'string'].includes(column.design) ? sample(column, i) : [{ a: [1, null, { b: 'c' }] }, ['x', 1.5], {}][i])
              : stored(column, i),
      ]),
    ])
  )
}

function stored(column: TColumnLayout, i: number): unknown {
  if (column.point) {
    // (as PostGIS writes [1, 2], in both byte orders, and as JSON)
    return [
      '0101000020E6100000000000000000F03F0000000000000040',
      '0020000001000010E63FF00000000000004000000000000000',
      [1.5, 2],
    ][i]
  }
  if (column.storage === 'json') {
    const value = [{ a: [1, null, { b: 'c' }] }, 'text', [1.5, 'x', false]][i]
    return /^jsonb?$/i.test(column.sql) ? value : JSON.stringify(value)
  }
  if (/^(numeric|decimal)/i.test(column.sql)) {
    return ['12.50', '0.000', '-3.1'][i]
  }
  if (/^bigint/i.test(column.sql)) {
    return ['9007199254740993', 0, -17][i]
  }
  return sample(column, i)
}
