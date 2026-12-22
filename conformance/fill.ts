/** The sample tables in a real database: created anew, with rows that sort, compare and round badly. */
import type { PgDriver } from '@atscript/db-postgres'
import { syncSchema } from '@atscript/db/sync'

import type { TLoadedModels } from '../packages/java/src/graph.ts'
import { random } from './payloads.ts'

const ROWS = 60

const next = random('rows')
const pick = <T>(list: T[]): T => list[Math.floor(next() * list.length)]!
/** Every third one or so is left out. */
const maybe = <T>(value: T): T | undefined => (next() < 0.35 ? undefined : value)

const TEXTS = [
  'Ann', 'ann', "O'Neil", 'Émile', 'Zoë', 'a b', '', ' lead', '100%', 'a_b', 'back\\slash', '"q"', '😀 ok', 'null',
  'Ünal', 'a/b', 'x&y=z', '12', 'true', 'long '.repeat(20),
]
const NUMBERS = [0, -1, 1.5, 0.1, 1e21, 1e-7, 123456789.125, -2.5e-10, 40000, 3]

const MAKE: Record<string, (i: number) => Record<string, unknown>> = {
  Customer: i => ({
    email: ` User${i}@Example.com`.trim(),
    name: pick(TEXTS) || 'x',
    phone: pick([undefined, null, `+31 20 ${1000000 + i}`]),
    level: pick(['basic', 'gold']),
    active: next() < 0.5,
    createdAt: 1700000000000 + Math.floor(next() * 5) * 86400000,
    address: maybe({
      street: pick(TEXTS),
      city: pick(TEXTS),
      zip: maybe(pick(TEXTS)),
      geo: maybe({ lat: pick(NUMBERS), lon: pick(NUMBERS) }),
      spot: maybe([pick([4.9, -0.1, 180]), pick([52.37, 0, -90])]),
    }),
    billing: { vat: maybe(pick(TEXTS)), rate: pick([0, 1.5, 0.125, 99999.999, -3]) },
    settings: { theme: pick(TEXTS), sizes: [1, 2.5, 1e21].slice(0, i % 4) },
    tags: TEXTS.slice(i % 5, (i % 5) + (i % 3)),
    balance: pick(['0', '12.50', '-0.01', '9999999999.99', '5']),
    points: pick(['0', '5', '-9223372036854775808', '9223372036854775807', '9007199254740993']),
    visits: maybe(pick([0, 1, 7, -32768, 32767])),
    score: maybe(pick(NUMBERS)),
    secret: maybe('hidden'),
  }),
  Stock: i => ({
    warehouse: `w${i % 3}`,
    sku: `${pick(TEXTS)}-${i}`,
    amount: pick([0, 5, -7, 2147483647, 1]),
    note: maybe(pick(TEXTS)),
    ratio: maybe(pick([0.1, 1.5, 3, -2.25])),
    extra: maybe({ a: i, b: pick(TEXTS) }),
    label: maybe(pick(['Red', 'RED', 'red', 'Blue'])),
  }),
  Coupon: i => ({
    id: `123e4567-e89b-42d3-a456-4266141740${String(i).padStart(2, '0')}`,
    code: i === 7 ? '123e4567-e89b-42d3-a456-426614174001' : `C${i}`,
    left: `l${i % 7}`,
    right: i,
    value: i % 2 ? { percent: i } : { amount: '1.50', currency: 'EUR' },
    mixed: pick([undefined, 'text', '12', 5, 0.5]),
  }),
}

/** Requests that find some of the rows, for each table. */
export const liveRequests: Record<string, string[]> = {
  'shop.as#Customer': [
    'one/1', 'one/2', 'one/61', 'one/99999999999', "one?email='User3@example.com'", 'one?email=USER3%40example.com',
    'one/user4%40example.com', 'query?email=USER3@EXAMPLE.COM', "query?email{'USER3@EXAMPLE.COM','user4@example.com'}",
    'query?name~=/^a/', 'query?name~=/^A/i', "query?name~='O.N'", "query?name~='('", 'query?id~=/^1/', 'query?name=12',
    'query?name=true', "query?name=''", "query?name='null'", 'query?phone=null', 'query?phone!=null&$select=phone',
    'query?balance=12.5', 'query?balance>=5&$sort=balance', "query?balance='12.500'", 'query?balance>9999999999.98',
    'query?points=9223372036854775807', 'query?points>9007199254740992&$sort=-points', 'query?points<0',
    'query?visits>=99999999999', 'query?visits<99999999999', 'query?visits<=32767&$sort=-visits', 'query?visits>0.5',
    'query?score=0.1', 'query?score>1e20', 'query?score<0&$sort=score', 'query?$sort=score', 'query?$sort=-score',
    'query?$sort=score:first', 'query?$sort=-score:last', 'query?$sort=name', 'query?$sort=-level,name',
    'query?$sort=address.city&$select=address.city', 'query?address=null', 'query?address!=null&$count',
    'query?address.geo=null&$select=address', 'query?billing.rate=0.125', 'query?billing.rate>1&$count',
    'query?active=1&$count', 'query?active=false&$count', 'query?settings!=null', 'query?$exists=tags&$count',
    'query?!$exists=address.zip', 'query?createdAt=1700000000000', 'query?createdAt>1700000000000&$sort=createdAt',
    'query?level=gold^level=basic', "query?level=gold^name='Ann'^level='x'", 'query?!(level=gold)&active=true',
    'pages?$size=7', 'pages?$size=7&$page=9', 'pages?$size=7&$page=10', 'pages?$size=60', 'pages?$size=61',
    'pages?$size=30&$page=2', 'pages?level=gold&$size=5&$page=2&$sort=name', 'pages?id=1', 'pages?id=-1',
    'pages?$page=99999999&$size=99999999', 'pages?$sort=-createdAt&$size=13&$page=3', 'query?$skip=55', 'query?$skip=100',
    'query?$limit=3&$skip=2&$sort=-id', "query?name='a%00b'", 'query?1<=id<=5', 'query?id{1,2,3}', 'query?id!{1,2,3}&$limit=2',
  ],
  'shop.as#Stock': [
    'query?amount>2147483646', 'query?amount>99999999999', 'query?amount<99999999999&$count', 'query?ratio=0.1',
    'query?ratio>0', 'query?label=red', 'query?label=RED&$count', 'query?label~=/^r/', 'query?$sort=note',
    'query?$sort=-note', 'query?$sort=note:first', 'query?$sort=-amount',
    'one?warehouse=w1&sku=nope', 'one/w1', 'pages?$sort=amount&$size=9&$page=3', 'pages?$size=50&$page=2',
  ],
  'shop.as#Coupon': [
    'one/C3', 'one/123e4567-e89b-42d3-a456-426614174001', 'one?id=123e4567-e89b-42d3-a456-426614174001',
    'one?id=123E4567E89B42D3A456426614174001', 'one?left=l3&right=3', 'one?left=l3&right=4', 'one?code=C5&id=x',
    'query?id=123e4567-e89b-42d3-a456-426614174001', "query?id='nope'", "query?id~='^123'", 'query?value.percent>50',
    'query?value.currency=EUR&$count', "query?mixed='12'", 'query?mixed=12', 'query?value=null', 'query?$sort=value.percent',
  ],
}

export async function fill(driver: PgDriver, space: any, models: TLoadedModels): Promise<void> {
  const types = [...models.get('shop.as')!].filter(([name]) => MAKE[name])
  await driver.exec('DROP TABLE IF EXISTS customers, coupons, __atscript_control, __atscript_counters CASCADE')
  await driver.exec('DROP SCHEMA IF EXISTS warehouse CASCADE; CREATE SCHEMA warehouse')
  await syncSchema(space, types.map(([, type]) => type))
  for (const [name, type] of types) {
    await space.getTable(type).insertMany(Array.from({ length: ROWS }, (_, i) => MAKE[name]!(i)))
  }
}
