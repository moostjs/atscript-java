/** Read requests that reach every rule of a table, and the rows its database would answer with. */
import { buildUrl } from '@uniqu/url/builder'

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

/** Rows as the driver returns them: one full, one with a null wherever there may be one, one mixed. */
export function rowsOf(layout: TTableLayout, vectors: Set<string>): Array<Record<string, unknown>> {
  const nullable = (column: TColumnLayout) =>
    column.optional || column.partial || (column.storage === 'flat' && !column.key)
  return [0, 1, 2].map(i =>
    Object.fromEntries(
      layout.columns.map((column, at) => [
        column.column,
        nullable(column) && (i === 1 || (i === 2 && at % 2 === 0)) 
          ? null
          : vectors.has(column.path)
            ? ['[1,2.5]', [1, 2], '[]'][i]
            : stored(column, i),
      ])
    )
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
