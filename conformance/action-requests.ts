/** Actions of every kind on some tables, the rows these have, and the requests that try them out. */
import { buildUrl } from '@uniqu/url/builder'

type TRow = Record<string, unknown>

/** An action both sides build from. Without a `handler` it runs elsewhere: it is only described. */
export interface TActionSpec {
  name: string
  label: string
  level: 'table' | 'row' | 'rows'
  handler?: 'none' | 'id' | 'row' | 'ids' | 'rows' | 'target'
  processor?: 'navigate' | 'custom' | 'backend'
  value?: string
  requiredFields?: string[]
  /** Refuses rows whose value at `path` is one of `in`. */
  rule?: { path: string; in: unknown[]; reason?: string }
  scope?: TRow
  onDisabledRows?: 'reject' | 'skip'
  maxIds?: number
  queryTarget?: true | { maxRows?: number; batchSize?: number }
  /** A model, or a form served elsewhere. */
  form?: string | { name: string; url: string }
  [shown: string]: unknown
}

export interface TSample {
  /** By column. */
  rows: TRow[]
  /** Ids of the rows, and of one that is not there. */
  ids: TRow[]
  /** An id of the first row by another key, if there is one. */
  other?: TRow
  /** The first row by a key no client may use. */
  sealed?: TRow
  /** Fields to select. */
  selects: string[]
  /** A condition some rows meet. */
  filter: TRow
  /** Searches as query targets. */
  searches?: string[]
  actions: TActionSpec[]
}

const actionsOf = (
  fields: string[],
  rule: NonNullable<TActionSpec['rule']>,
  mute: NonNullable<TActionSpec['rule']>,
  scope: TRow
): TActionSpec[] => [
  { name: 'refresh', label: 'Refresh', level: 'table', handler: 'none', icon: 'reload', intent: 'secondary', order: 3 },
  { name: 'note', label: 'Note', level: 'table', handler: 'none', form: 'shop.as#Address', description: 'Adds a note' },
  { name: 'touch', label: 'Touch', level: 'row', handler: 'id', shortcut: 't', default: true },
  { name: 'open', label: 'Open', level: 'row', handler: 'row', promptText: 'Open $1?' },
  { name: 'close', label: 'Close', level: 'row', handler: 'row', requiredFields: fields, rule },
  { name: 'near', label: 'Near', level: 'row', handler: 'id', scope },
  { name: 'mark', label: 'Mark', level: 'rows', handler: 'ids', maxIds: 3, queryTarget: true, default: true },
  { name: 'archive', label: 'Archive', level: 'rows', handler: 'ids', requiredFields: fields, rule, promptText: ['Archive $1?', 'Archive $N?'] },
  { name: 'mute', label: 'Mute', level: 'rows', handler: 'rows', requiredFields: [mute.path], rule: mute },
  { name: 'sweep', label: 'Sweep', level: 'rows', handler: 'rows', requiredFields: fields, rule, onDisabledRows: 'skip', queryTarget: { maxRows: 4 } },
  { name: 'around', label: 'Around', level: 'rows', handler: 'ids', scope, onDisabledRows: 'skip' },
  { name: 'run', label: 'Run', level: 'rows', handler: 'target', requiredFields: fields, rule, queryTarget: { maxRows: 5, batchSize: 2 } },
  { name: 'walk', label: 'Walk', level: 'rows', handler: 'target', scope, queryTarget: true },
  { name: 'show', label: 'Show', level: 'row', processor: 'navigate', value: '/show/$1', requiredFields: fields, rule },
  { name: 'pick', label: 'Pick', level: 'rows', processor: 'custom', intent: 'primary' },
  { name: 'ship', label: 'Ship', level: 'row', processor: 'backend', value: '/shipping/ship', form: { name: 'ShipForm', url: '/shipping/form' } },
  { name: 'send', label: 'Send', level: 'table', processor: 'backend', value: '/post/send', form: 'shop.as#Address' },
]

const customer = (id: number, level: string, city: string | null, active: boolean): TRow => ({
  id, email: `c${id}@example.com`, name: `Customer ${id}`, phone_no: null, level, active, createdAt: 1700000000000,
  address__street: city && 'High St', address__city: city, address__zip_code: null, address__geo__lat: null,
  address__geo__lon: null, address__spot: null, billing__vat_no: null, billing__rate: '1.500', token: `t${id}`,
  settings: { theme: 'dark', sizes: [1, id] }, tags: ['a'], balance: '10.50', points: '9007199254740993', visits: id, score: 1.5,
})
const stock = (warehouse: string, sku: string, amount: number, label: string | null): TRow => ({
  warehouse, sku, amount, note: null, ratio: 0.5, extra: null, label, version: amount,
})
const uuid = (n: number) => `0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4${n}`
const coupon = (n: number, right: number): TRow => ({
  id: uuid(n), code: `C${n}`, left: `l${n}`, right, value__percent: n, value__amount: null, value__currency: null, mixed: n,
})

const article = (id: number, title: string, body: string | null, code: number | null, level: string): TRow => ({
  id, serial: id * 11, headline: title, intro: null, body, refNo: 100 + id, code, about__note: body, about__summary: title, level, writerId: null,
})
const writer = (id: number, name: string, number: number, badge: number | null, level: string): TRow => ({
  id, name, nick_name: null, number, badge, home__city: badge && 'Bath', level, secret: 'dry',
})

export const SAMPLES: Record<string, TSample> = {
  'shop.as#Customer': {
    rows: [
      customer(1, 'gold', 'Utrecht', true),
      customer(2, 'basic', 'York', true),
      customer(3, 'gold', null, false),
      customer(4, 'gold', 'Bath', true),
      customer(5, 'basic', 'Utrecht', false),
    ],
    ids: [1, 2, 3, 4, 5, 9].map(id => ({ id })),
    other: { email: 'c1@example.com' },
    sealed: { token: 't1' },
    searches: ['$search=gold', '$index=nope', '$search='],
    selects: ['name', 'level', 'address', 'address.city', 'settings', '-level', '-address', 'id,active', 'secret'],
    filter: { level: 'gold' },
    actions: actionsOf(
      ['level', 'address'],
      { path: 'address.city', in: ['York', 'Bath'], reason: 'Too far' },
      { path: 'active', in: [false] },
      { level: 'gold' }
    ),
  },
  'shop.as#Stock': {
    rows: [
      stock('a', 's1', 5, 'red'), stock('a', 's2', 0, 'red'), stock('b', 's1', 7, null),
      stock('b', 's2', 5, 'blue'), stock('c', 's3', 0, 'red'),
    ],
    ids: ['a s1', 'a s2', 'b s1', 'b s2', 'c s3', 'd s9'].map(key => ({ warehouse: key.split(' ')[0], sku: key.split(' ')[1] })),
    selects: ['amount', 'label', 'note,sku', '-amount', '-note'],
    filter: { amount: 5 },
    actions: actionsOf(['amount'], { path: 'amount', in: [0], reason: 'Sold out' }, { path: 'label', in: ['blue'] }, { label: 'red' }),
  },
  'shop.as#Coupon': {
    rows: [coupon(1, 10), coupon(2, 20), coupon(3, 10), coupon(4, 30), coupon(5, 10)],
    ids: [1, 2, 3, 4, 5, 9].map(n => ({ code: `C${n}` })),
    other: { id: uuid(1) },
    selects: ['left', 'right', 'id', '-right', '-code'],
    filter: { right: 10 },
    actions: actionsOf(['right', 'left'], { path: 'right', in: [20, 30], reason: 'Used' }, { path: 'left', in: ['l3'] }, { right: 10 }),
  },
  'search.as#Article': {
    rows: [
      article(1, 'dry cough', null, 12345, 'final'), article(2, 'wet', 'a dry night', 12399, 'draft'), article(3, 'fever', null, null, 'final'),
      article(4, 'dry', 'dry', 20001, 'final'), article(5, 'cold', '103', 12000, 'draft'),
    ],
    ids: [1, 2, 3, 4, 5, 9].map(id => ({ id })),
    selects: ['title', '-level'],
    filter: { level: 'final' },
    searches: [
      'dry', '103', '123', ' ', '', 'nothing', 'dry&$index=notes', '33&$index=numbers', 'dry&$index=numbers', 'dry&$index=nope', 'dry&level=final', 'dry&nope=1', 'dry&$rank=false',
      'dry&$search=wet', 'dry&$snippet=body', '1234',
    ].map(term => `$search=${term}`),
    actions: actionsOf(['level', 'title'], { path: 'level', in: ['draft'], reason: 'Not ready' }, { path: 'code', in: [12345] }, { level: 'final' }),
  },
  'search.as#Writer': {
    rows: [
      writer(1, 'Ann', 2946, 123, 'junior'), writer(2, 'Bo (Dry)', 12, 1200, 'senior'), writer(3, 'dry.', 7, null, 'junior'), writer(4, 'Cy', 29461277, 12, 'senior'), writer(5, 'annie', 0, 9, 'junior'),
    ],
    ids: [1, 2, 3, 4, 5, 9].map(id => ({ id })),
    selects: ['name', '-home'],
    filter: { level: 'junior' },
    searches: ['ann', '12', '2946', '(', 'y.', ' ', '', 'senior', 'ann&$index=nope', 'ann&level=junior', 'dry', '0', 'x'].map(term => `$search=${term}`),
    actions: actionsOf(['level', 'name'], { path: 'level', in: ['senior'], reason: 'Senior' }, { path: 'name', in: ['Ann'] }, { level: 'junior' }),
  },
}

const pairs = (id: TRow) => Object.entries(id).map(([field, value]) => `${field}=${encodeURIComponent(String(value))}`).join('&')

/** Paths below the controller. */
export function readsOf({ ids, other, sealed, selects, filter }: TSample): string[] {
  const out = ['query?$actions=true', 'query?$actions', 'query?$actions=false', 'pages?$actions=true&$size=2', 'query?$actions=true&$count']
  for (const select of selects) {
    out.push(`query?$select=${select}&$actions=true`, `pages?$select=${select}&$actions=true`)
  }
  out.push(`query?${buildUrl({ filter, controls: {} } as never)}&$actions=true`)
  for (const id of [...ids, ...(other ? [other] : []), ...(sealed ? [sealed] : [])]) {
    const values = Object.values(id)
    out.push(`one?${pairs(id)}&$actions=true`, `one?${pairs(id)}&$select=${selects[0]}&$actions=true`, `meta/actions?${pairs(id)}`)
    if (values.length === 1) {
      const scalar = encodeURIComponent(String(values[0]))
      out.push(`one/${scalar}?$actions=true`, `meta/actions/${scalar}`)
    }
  }
  out.push('meta/actions/nope', 'meta/actions?nope=1', 'meta/actions', `meta/actions?${pairs(ids[0]!)}&more=1`)
  out.push('meta/form/Address', 'meta/form/ShipForm', 'meta/form/nope')
  return out
}

/** `[action, body, the row that changes meanwhile]` */
export function bodiesOf({ ids, other, sealed, rows, filter, actions, searches = [] }: TSample): Array<[string, unknown, number?]> {
  const out: Array<[string, unknown, number?]> = []
  const [first, second, third, , , absent] = ids as [TRow, TRow, TRow, TRow, TRow, TRow]
  const wrong = Object.fromEntries(Object.keys(first).map(field => [field, { $ne: null }]))
  const single = [first, second, third, absent, ...(other ? [other, { ...first, ...other }] : []), ...(sealed ? [sealed] : []), {}, wrong, { nope: 1 }, [first], 1, null, undefined,
    ...[true, 1, '1', null, 1.5].map(value => ({ ...first, [Object.keys(first).at(-1)!]: value }))]
  const several = [[], [first], [first, third], [first, second], ids, ids.slice(0, 5), [second], [second, absent], [absent], [first, first, second],
    ...(other ? [[other], [other, third], [other, first, second]] : []), ...(sealed ? [[sealed], [first, sealed]] : []), first, [first, {}], [wrong, 1], undefined]
  const q = buildUrl({ filter, controls: {} } as never)
  const queries: unknown[] = [
    { q }, { q: `?${q}` }, { q: '' }, { q, dryRun: true }, { q, dryRun: false }, { q, expectCount: 3 }, { q, expectCount: 1 }, { q, maxRows: 2 },
    { q, maxRows: 100 }, { q, exclude: [first] }, { q, exclude: [first, third], dryRun: true }, { q, exclude: [{ nope: 1 }] },
    { q, exclude: ids }, { q, exclude: 1 }, { q: `${buildUrl({ filter: { ...absent, ...filter }, controls: {} } as never)}` },
    { q: `${buildUrl({ filter: absent, controls: {} } as never)}`, dryRun: true }, { q: `${q}&$limit=1` }, { q: '$sort=nope' }, { q: 'nope=1' }, { q: '((' },
    { q: 1 }, {}, null, 'x', [], { q, more: 1 }, { q, expectCount: -1 }, { q, expectCount: '1' }, { q, maxRows: 0 }, { q, dryRun: 'yes' },
    { q, exclude: [] }, { q, exclude: other ? [other, second] : [second] },
    ...searches.flatMap(q => [{ q }, { q, exclude: [first], expectCount: 1 }]),
  ]
  for (const { name, level, handler, form, queryTarget } of actions) {
    if (!handler) continue
    if (level === 'table') {
      for (const body of [undefined, {}, { ids: first }, [], 1, 'x', { query: { q } }]) out.push([name, body])
      if (form) {
        const address = { street: 'High St', city: 'Bath' }
        for (const input of [address, { ...address, zip: 1 }, { street: 1 }, null, [], 'x', { ...address, more: 1 }]) out.push([name, { input }])
      }
    }
    if (level === 'row') for (const id of single) out.push([name, { ids: id }])
    if (level === 'rows') for (const list of several) out.push([name, { ids: list }])
    if (level !== 'table') out.push([name, first], [name, []], [name, { ids: [first], query: { q } }])
    if (level === 'rows') for (const query of queryTarget ? queries : [{ q }]) out.push([name, { query }])
    if (queryTarget) for (const i of [0, 2, 3]) out.push([name, { query: { q } }, i], [name, { query: { q: '' } }, i])
    if (handler === 'target') {
      const all = ids.slice(0, rows.length)
      for (const input of [{ fail: [0] }, { fail: [0, 2] }, { abort: 1 }, { abort: 2 }, { fail: [0], abort: 1 }, { abort: 2, fail: [1] }]) {
        for (const at of [{ ids: all }, { ids: [first, absent, first, third] }, { query: { q } }, { query: { q: '' } }]) out.push([name, { ...at, input }])
      }
    }
  }
  return out
}
