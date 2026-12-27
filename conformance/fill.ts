/** The sample tables in a real database: created anew, with rows that sort, compare and round badly. */
import { setTimeout } from 'node:timers/promises'

import { MssqlDriver } from '@atscript/db-mssql'
import { Mysql2Driver } from '@atscript/db-mysql'
import { PgDriver } from '@atscript/db-postgres'
import { syncSchema } from '@atscript/db/sync'
import type { Collection } from 'mongodb'

import { Mongo, type TDriver } from './space.ts'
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

const words = (most: number) =>
  Array.from({ length: 1 + Math.floor(next() * most) }, () => pick(['dry', 'Dry,', 'cough', 'coughing.', 'wet', 'fever', 'night', 'hoest', 'a b', '12', 'open', "it's", 'the', '"or"', 'é', 'e f', 'x-ray', 'or'])).join(pick([' ', ' ', '  ', '\n']))

const stageId = (i: number) => `bbbbbbbb-0000-4000-8000-0000000000${String(i).padStart(2, '0')}`
const bookId = (i: number) => `aaaaaaaa-0000-4000-8000-0000000000${String(i).padStart(2, '0')}`

const madeId = (of: string, i: number) => `665f${of}00000000000000000${String(i).padStart(2, '0')}`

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
    token: i % 4 === 0 ? undefined : i === 1 ? '1' : `t${i}`,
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
  Team: i => ({ id: i + 1, name: pick(TEXTS) }),
  // (no random number is drawn for these: the rows of the tables after them stay as they are)
  Tank: i => ({
    id: i + 1, code: `m${i + 1}`, group: i % 2 ? 'a' : 'b', hours: (i * 7) % 41, free: i, share: [0.1, 1, -3, undefined][i % 4], open: [5, 0.1, undefined, 9.9, undefined][i % 5],
    small: [32000, undefined, -32000, 0][i % 4], maybe: i % 3 ? i % 51 : undefined, stats: i % 6 ? { stock: i % 5, note: i % 2 ? 'n' : undefined } : undefined, tags: ['x'],
  }),
  Crew: i => ({ id: i + 1, size: i % 11 }),
  Hand: i => ({ id: i + 1, hours: i % 41, pin: i % 3 ? 9000 + i : undefined, tries: i % 4 ? i : undefined, crewId: 1 + (i % 9) }),
  Task: i => ({
    teamId: 1 + (i % 7),
    reviewTeamId: maybe(1 + (i % 5)),
    ref: `REF-${i}`,
    status: pick(['open', 'done']),
    cost: pick(['0', '12.50', '9999999.99']),
    views: maybe(i),
    plan: { start: maybe(i), effort: i, owner: maybe({ name: pick(TEXTS), mail: maybe('a@b.c') }), note: maybe('n') },
    place: maybe({ city: pick(TEXTS), floor: maybe(i), code: `code-${i}` }),
    lines: Array.from({ length: i % 4 }, (_, k) => ({ sku: `s${k}`, qty: k, text: maybe('T') })),
    steps: maybe([{ key: 'a', text: 'A', token: 'ta' }, { key: 'b', text: 'B' }, { key: 'a', text: 'A2' }].slice(0, i % 4)),
    labels: ['x', 'y', 'z'].slice(0, i % 4),
    numbers: maybe([1, 2, 2, 1.5].slice(0, i % 5)),
    meta: maybe({ a: i, 'x-one': 'X' }),
    amount: pick([undefined, null, { value: 1.5, unit: 'kg' }]),
  }),
  Author: i => ({
    name: pick(TEXTS),
    country: maybe(pick(['nl', 'NL', 'de'])),
    address: maybe({ city: pick(TEXTS), street: maybe(pick(TEXTS)) }),
    profile: maybe({ site: pick(TEXTS) }),
    pin: maybe('hidden'),
    mentorId: i === 0 ? undefined : maybe(1 + (i % Math.min(i, 7))),
  }),
  Book: i => ({
    id: bookId(i),
    title: pick(TEXTS),
    stock: pick([0, 1, 5, 2147483647]),
    price: maybe(pick(['12.50', '0', '99999999.99'])),
    released: maybe(next() < 0.5),
    authorId: 1 + (i % 9),
    editorId: maybe(1 + (i % 4)),
  }),
  Tag: i => ({ code: i < TEXTS.length && TEXTS[i] ? TEXTS[i] : `t${i}`, label: pick(['hidden', ...TEXTS]) }),
  BookTag: i => ({ bookId: bookId(i % 25), tagCode: i % 3 ? `t${20 + (i % 5)}` : TEXTS[i % 5], rank: i % 4 }),
  Shelf: i => ({ room: `${TEXTS[i % 5]}`, place: i, label: maybe(pick(TEXTS)), size: maybe(pick(NUMBERS)) }),
  Copy: i => ({
    bookId: bookId(i % 13),
    ...(i % 3 ? { room: TEXTS[(i % 8) % 5], place: i % 8 } : i % 2 ? { room: 'Ann' } : {}),
    state: { worn: next() < 0.5, note: maybe(pick(TEXTS)) },
  }),
  Writer: i => ({
    id: i + 1, name: pick([...TEXTS, 'Dry', 'a.b*c/d']) || 'x', nick: maybe(pick(['dry', '12', "it's"])), number: pick([0, 12, 123, 39, 123456]), badge: maybe(pick([0, 3, 39, 390, 32767, 12])),
    home: maybe({ city: pick(['Dry', 'Bath', 'É']) }), level: pick(['junior', 'senior']), secret: maybe('dry'),
  }),
  Badge: i => ({ id: i * i * 7, label: pick(TEXTS) }),
  Article: i => ({
    serial: pick([1, 3, 10]) * 1000 + i, title: words(3), intro: maybe(words(12)), body: pick([null, undefined, words(40), words(90), '']), refNo: pick([12, 39, 0, 123456, 7]),
    code: maybe(pick([12345, 39999, 10000, 12000])), about: { note: maybe(words(30)), summary: words(8) }, level: pick(['draft', 'final']), writerId: maybe(1 + (i % 9)),
  }),
  Place: i => ({
    name: pick(TEXTS), at: [4.9 + i / 1e5 + pick([0, 0.01, -0.02, 1, 170]), 52.4 + pick([0, 0.01, -0.5, -140, 37])], partOf: i === 0 ? undefined : maybe(1 + (i % Math.min(i, 6))),
    area: maybe({ center: maybe([5 + i / 100, 52]), size: maybe(pick(NUMBERS)) }), exit: maybe([4.9, 52.4]), gate: maybe([-179.99 + (i % 3) * 179.99, i]),
  }),
  Vault: i => ({
    name: pick(TEXTS), pin: maybe(`pin ${pick(TEXTS)}`), limit: pick(NUMBERS), sum: maybe(pick(['0', '12.50'])), count: maybe(pick(['5', '9223372036854775807'])), open: maybe(next() < 0.5), mail: maybe(' Ann@Example.com '),
    card: maybe({ number: pick(TEXTS), until: maybe('2030'), limits: [1.5, i] }), codes: TEXTS.slice(0, i % 4), contact: { phone: maybe('+31 20'), city: maybe(pick(TEXTS)) }, notes: maybe({ text: 'x' }), secret: maybe('hidden'), key: `key ${i % 3}`, since: TEXTS[i % TEXTS.length], partOf: i === 0 ? undefined : maybe(1 + (i % Math.min(i, 6))),
  }),
  Agent: i => ({ name: pick(TEXTS), city: maybe(pick(TEXTS)) }),
  Ticket: i => ({
    code: `T-${i}`, title: pick(TEXTS), agentId: maybe(1 + (i % 9)), estimate: pick(NUMBERS), ...(i % 3 ? { spent: i / 4 } : {}), detail: i % 4 ? { note: maybe(pick(TEXTS)), hours: maybe(i) } : {},
    items: Array.from({ length: i % 3 }, (_, n) => ({ sku: pick(TEXTS), qty: n })), secret: maybe('hidden'),
  }),
  Memo: i => ({
    text: words(5), meaning: [pick([0, 1, -1, 0.5]), i / 60, 1], mood: maybe([i / 10, pick([1, 2]), -0.5]), topic: maybe([1, 0, i / 7]), about: maybe([i / 9, 1, 1]), stars: maybe(i % 5), replyTo: i === 0 ? undefined : maybe(1 + (i % Math.min(i, 6))),
  }),
  Paper: i => ({
    id: i + 1, title: words(3), intro: maybe(words(12)), body: pick([null, undefined, words(40), words(90), '']), about: { note: maybe(words(30)), summary: words(8) },
    parts: maybe(Array.from({ length: i % 3 }, () => ({ name: words(2), lines: Array.from({ length: i % 4 }, () => ({ word: words(1) })) }))), tags: maybe([words(1), words(2)]),
    refNo: pick([12, 39, 0, 123456, 7]), code: maybe(pick([12345, 39999, 10000, 12000])), level: pick(['draft', 'final']), color: maybe(pick(['Red', 'RED', 'red', 'Blue'])), partOf: i === 0 ? undefined : maybe(1 + (i % Math.min(i, 6))),
  }),
  Card: i => ({ id: i + 1, title: words(3), note: maybe(words(6)), body: maybe(words(9)), color: maybe(pick(['Red', 'RED', 'red', 'Blue'])), stars: i % 5 }),
  Board: i => ({ id: i + 1, title: words(3), note: maybe(words(6)), about: maybe({ text: maybe(words(4)) }), parts: maybe([{ name: words(2) }, { name: words(1) }]), stars: pick([12, 39, 3]) }),
  Meter: i => ({ id: i + 1, name: pick(TEXTS) }),
  Reading: i => ({ at: 1767225600000 + pick([0, 0, 3600000, -1, 86400000, 40 * 86400000]), meterId: 1 + (i % 7), kind: pick(['a', 'b', 'A']), value: pick(NUMBERS), note: maybe(pick(TEXTS)) }),
  Account: i => ({ id: i + 1, name: `a${i}` }),
  Stamp: i => ({ id: i + 1, text: TEXTS[i % TEXTS.length] || 'x' }),
  Entry: i => ({ id: i + 1, accountId: 1 + (i % 7), ref: `r${i}`, amount: ['0', '12.50', '-3'][i % 3], ...(i % 2 ? { note: 'n' } : {}) }),
  AccountStamp: i => ({ accountId: 1 + i, stampId: 1 + (i % 5) }),
  Swatch: i => ({ id: i + 1, brand: pick(['acme', 'ACME', 'Acme']), color: pick(['red', 'RED', 'Red', 'blue', 'a.b']), shade: maybe(pick(['é', 'E', 'e', 'É', 'z'])), size: pick(['s', 'S', 'm']) }),
  Seal: i => ({ id: i + 1, title: words(3), secret: maybe(words(3)) }),
  Idea: i => ({
    id: i + 1, text: words(5), meaning: [pick([0, 1, -1, 0.5]), 1 + i / 60, 1], mood: maybe([i / 10, pick([1, 2]), -0.5]), topic: maybe([1, 0, i / 7]), level: pick(['draft', 'final']), stars: maybe(i % 5),
    color: maybe(pick(['Red', 'RED', 'red', 'Blue'])), open: maybe(next() < 0.5), price: maybe(pick(['0', '12.50', '9'])), replyTo: i === 0 ? undefined : maybe(1 + (i % Math.min(i, 6))),
  }),
  Sale: i => ({
    region: pick(['n', 'N', 's', 'é']), channel: maybe(pick(['web', 'shop'])), currency: pick(['EUR', 'USD']),
    // (around the ends of days, weeks, years and summer time)
    soldAt: pick([1704067199999, 1704067200000, 1711846799000, 1711846800000, 1730077200000, 1735689599000, 1735603200000, 0, 86400000, 951782400000]) + pick([0, 3600000, 1]),
    paid: maybe(next() < 0.5), amount: pick(['0', '12.50', '-0.01', '9999999.99']), quantity: pick([0, 1, -3, 2147483647]), weight: maybe(pick(NUMBERS)),
    points: pick(['5', '9223372036854775807', '-1', '9007199254740993']),
    cents: maybe(pick(['1999', '9007199254740993', '-5'])), fee: maybe(pick([0, 50, -1])), details: { kind: pick(TEXTS), parts: maybe(pick([0, 7, 32767])), note: maybe(pick(TEXTS)) }, remark: maybe(pick(TEXTS)),
  }),
  Client: i => ({ code: `C${i}`, name: pick(TEXTS) }),
  Person: i => ({ nick: `P${i}`, name: pick(TEXTS), role: maybe('boss'), contact: maybe({ mail: maybe('a@b.c'), phone: maybe('1') }) }),
  Project: i => ({
    slug: `s-${i}`, title: pick(TEXTS), leadNick: maybe(`P${i % 9}`), clientCode: `C${i % 7}`,
    parentId: i === 0 ? undefined : maybe(1 + (i % Math.min(i, 5))),
  }),
  Membership: i => ({ projectId: 1 + (i % 12), personNick: `P${Math.floor(i / 12) + (i % 3)}`, as: maybe('lead') }),
  Stage: i => ({
    id: stageId(i), place: i, label: pick(TEXTS), tasks: ['a', 'b'].slice(0, i % 3), projectId: 1 + (i % 9),
    plan: maybe({ from: maybe(i), to: maybe(i + 1) }), limits: maybe({ hours: i, code: 'c' }),
  }),
  Check: i => ({ stageId: stageId(i % 11), no: i, ofStage: stageId(i % 11), done: next() < 0.5, data: maybe({ a: i }) }),
  Remark: i => ({ text: pick(TEXTS), projectId: maybe(1 + (i % 9)) }),
  Review: i => ({ mark: i % 5 }),
  Mark: i => ({ code: maybe(`m${i}`), text: maybe(pick(TEXTS)), weight: maybe(pick(NUMBERS)) }),
  Parcel: i => ({
    title: pick(TEXTS), payload: { ref: `R${i}`, customer: { id: pick(['c1', 'c2', 'C1', 'é']), vip: next() < 0.5, tier: maybe(pick(['gold', 'basic'])) }, total: pick(NUMBERS) },
  }),
  Jot: i => ({
    _id: madeId('a', i), slug: `jot-${i}`, text: maybe(pick(TEXTS)), parts: maybe({ ref: maybe(madeId('b', i % 5)), note: pick(TEXTS) }), seen: maybe([madeId('a', i), madeId('b', 1)].slice(0, i % 3)),
    parentId: i === 0 ? undefined : maybe(madeId('a', i % Math.min(i, 6))),
  }),
  Label: i => ({ _id: madeId('b', i), name: pick(TEXTS) }),
  JotLabel: i => ({ jotId: madeId('a', i % 17), labelId: madeId('b', i % 7) }),
  Gauge: i => ({ _id: i, name: pick(TEXTS), value: maybe(pick(NUMBERS)) }),
  Trace: i => ({ id: i + 1, text: TEXTS[i % TEXTS.length] }),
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
  'library.as#Author': [
    'query?id=-1&$with=mentor($select=-id)', 'query?id=1&$with=mentor($select=-id)', 'query?id=1&$with=mentor.books($sort=author)', 'pages?id=-1&$with=books(stock=x)',
    'query?$with=books(stock{1,5}&$sort=id)&$sort=id', 'query?$with=books(stock!{1,5}&$sort=id)&$sort=id', 'query?books=$some(stock{1,99999999999})&$sort=id', 'query?books=$none(stock>=-99999999999)&$sort=id',
    'query?$with=books($sort=title,id)&$sort=id', 'query?$with=books($sort=-price:last&$limit=2)&$sort=id', 'query?$with=books($sort=id&$skip=2&$limit=2)&$sort=id',
    'query?$with=edited($sort=id),mentor,students($sort=-id)&$sort=id', 'query?$with=books($with=tags($sort=code),copies($sort=-id&$limit=1)&$sort=id)&$sort=id',
    'query?$with=mentor.mentor.mentor&$sort=-id&$limit=9', 'pages?$with=students($sort=id&$limit=1)&$size=7&$page=2', 'one/3?$with=books($sort=id),mentor',
    'query?$with=books(stock>0&$sort=id)&$select=name&$sort=id', "query?$with=mentor(country=nl)&$sort=id", 'query?$with=books(released=true&price!=null&$sort=id)&$sort=id',
    'query?books=$some(stock=0)&$sort=id', 'query?books=$none(stock=0)&$sort=id', 'query?books=$none()&$sort=id', 'query?edited=$some()&$sort=id', 'query?edited=$none()&$count',
    'query?mentor=$some(country=nl)&$sort=id', 'query?mentor=$none()&$sort=id', 'query?students=$some(books=$some(released=true))&$sort=id', 'query?!(books=$some(price>1))&$sort=id',
    'query?mentor=$some(mentor=$some(mentor=$some()))&$sort=id', 'query?books=$some(id~=/^aaaa/)&$count', "query?books=$some(title='Ann')^country=null&$sort=id",
    'query?books=$some(stock<99999999999)&$sort=id', 'query?books=$some(tags=$some(label=hidden))&$sort=id', 'pages?books=$some(stock>1)&$size=3&$with=books(stock>1&$sort=id)',
  ],
  'library.as#Book': [
    'query?$with=tags($sort=code)&$sort=id', 'query?$with=topTags($sort=code)&$sort=id', 'query?$with=tags($sort=-label,code&$limit=2)&$sort=id', 'query?$with=tags($sort=code&$skip=1)&$sort=id',
    'query?$with=tags(label!=hidden&$sort=code)&$sort=id', 'query?$with=tags($sort=code&$with=books($sort=id&$limit=2))&$sort=id&$limit=8', 'query?$with=author,editor&$sort=id',
    'query?$with=copies($sort=id&$with=shelf)&$sort=id&$select=title', 'query?topTags=$some()&$sort=id', 'query?tags=$some(code=t21)&$sort=id', 'query?tags=$none(rank=1)', 'query?tags=$none()&$sort=id',
    'query?author=$some(mentor=$some(name~=/^A/i))&$sort=id', 'query?$with=tags($sort=code&$limit=0)&$sort=id&$limit=3', 'query?tags=$some(code=t21)&topTags=$none(code=t21)&$sort=id',
  ],
  'library.as#Copy': [
    'query?$with=shelf&$sort=id', 'query?$with=shelf($select=size)&$sort=id', 'query?shelf=$some(label!=null)&$sort=id', 'query?shelf=$none()&$sort=id', 'query?$with=shelf.copies&$sort=id&$limit=1&shelf=$none()',
    'query?$with=book.author&$sort=-id&$limit=20', 'query?$with=shelf(label!=null)&$sort=id',
  ],
  'library.as#Shelf': [
    'query?$with=copies($sort=id)&$select=label', 'query?$with=copies($sort=-id&$limit=1)', 'query?copies=$some(state.worn=true)&$count', 'query?copies=$some(state.worn=true)', 'query?$with=copies($sort=id&$with=book($select=title))',
  ],
  'library.as#Tag': ['query?$with=books($sort=id)&$sort=code', 'query?$with=books($sort=id&$limit=3&$with=author)&$sort=code', 'query?$with=books(stock>1&$sort=-id)&$sort=code'],
  'orders.as#Team': ['query?$with=tasks($sort=id&$limit=2)&$sort=id', 'query?$with=tasks(status=open&$select=ref,cost&$sort=ref)&$sort=id', 'query?$with=tasks(place.city!=null&$sort=id&$select=place)&$sort=id'],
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
  'derived.as#Parcel': [
    'query?$select=total&$sort=id', 'query?$select=payload&$sort=id&$limit=3', 'query?$select=customerId,payload.total&$sort=id&$limit=5', 'query?$select=-payload&$sort=id', 'query?customerId=c1&$sort=id', 'query?vip=true&$sort=-total,id',
    'query?tier=null&$sort=id', 'query?tier!=null&$sort=tier,id', 'one?ref=R5', 'one/R6', 'query?total>1&$sort=total,id', 'query?$groupBy=customerId&$select=customerId,sum(total),count(*)&$sort=customerId', 'pages?$size=5&$sort=ref',
  ],
  'derived.as#VipParcel': ['query?$sort=id', 'query?customerId=c1&$sort=id'],
  'derived.as#ParcelTotals': ['query?$sort=customerId', 'query?parcels>5&$sort=customerId'],
  'mongo.as#Jot': [
    `one/${madeId('a', 3)}`, `one/${madeId('a', 3).toUpperCase()}`, 'one/nope', 'one/jot-4', `one/${madeId('c', 3)}`, `one?_id=${madeId('a', 3)}`, 'one?slug=jot-4',
    `query?_id=${madeId('a', 3)}`, `query?_id{${madeId('a', 3)},${madeId('a', 4)}}&$sort=_id`, `query?_id>${madeId('a', 50)}&$sort=-_id`, `query?_id!=${madeId('a', 3)}&$count`, 'query?_id=nope', "query?_id~='^665f'",
    `query?parentId=${madeId('a', 0)}&$sort=_id`, 'query?parentId=null&$count', `query?parts.ref=${madeId('b', 1)}&$sort=_id`, 'query?$select=slug&$sort=_id&$limit=3', 'query?$select=-_id&$sort=slug&$limit=3', 'query?$select=_id&$sort=_id&$limit=3',
    'query?$with=parent,replies($sort=_id)&$sort=_id', 'query?$with=labels($sort=_id)&$sort=_id&$limit=9', 'query?replies=$some(votes=0)&$sort=_id', `query?labels=$some(_id=${madeId('b', 2)})&$sort=_id`, `query?parent=$some(_id=${madeId('a', 1)})&$sort=_id`,
    'pages?$size=7&$page=2&$sort=-_id', 'query?$groupBy=parentId&$select=parentId,count(*)&$sort=parentId',
  ],
  'series.as#Meter': [
    'query?$with=readings(at>=1767225600000&$sort=at,value,kind,note&$limit=2)&$sort=id', 'query?readings=$some(at<1767225600000)&$sort=id', 'query?readings=$none(kind=a)&$sort=id', 'query?$with=readings($select=at&$sort=at)&$sort=id&$limit=9',
  ],
  'series.as#Reading': [
    'query?at=1767225600000&$sort=value,meterId', 'query?at!=1767225600000&$count', 'query?at{1767225600000,1767229200000}&$count', 'query?at>1767225600000&$sort=-at,value,meterId', 'query?meter=$some(id=2)&$sort=at,value,kind,note', 'query?$select=at&$sort=at&$limit=4',
    'query?$groupBy=d&$select=bucket(at,day):d,count(*):n&$sort=d', 'query?$groupBy=w&$select=bucket(at,week):w,max(at):hi&$sort=w', 'query?$groupBy=meterId&$select=meterId,min(at):lo,max(at):hi,countDistinct(at):n&$sort=meterId', 'query?$groupBy=kind&$select=kind,min(at):lo&$having=(lo>=1767225600000)&$sort=kind',
    'query?$groupBy=kind&$select=kind,sum(at):x', 'query?$groupBy=kind&$select=kind,avg(at):x', 'query?$groupBy=at&$select=at,sum(value):n&$sort=-at', 'query?$groupBy=kind&$select=kind,count(*):n:(at>1767225600000)&$sort=kind', 'query?$with=meter&$sort=at,value,meterId&$limit=5', 'one/1', 'one?at=1767225600000',
  ],
  'series.as#MeterSpan': ['query?$sort=kind', 'query?first<1767225600000&$sort=kind', 'query?last=1767312000000', 'query?$groupBy=first&$select=first,count(*):n&$sort=first'],
  ...Object.fromEntries(['Swatch', 'SwatchRow'].map(name => [`swatches.as#${name}`, [
    ...['color=RED', 'color!=red', 'color{Red,BLUE}', 'color!{RED,x}', 'color>=c', 'color=a.b', 'color=aXb', 'shade=e', 'shade!=E', 'shade>e'].flatMap(one =>
      ['', '&brand=acme', '&brand!=acme', '&brand{acme,Acme}', '&brand!{ACME,x}', '&brand>=a'].map(two => `query?${one}${two}&$sort=id`)),
    'query?color=RED^brand=ACME&$sort=id', 'query?!(color=red&brand=acme)&$sort=id', 'query?color=red&brand=acme&$count', 'pages?color=red&brand=Acme&$sort=id&$size=2', 'query?color=red&$sort=-color,id', 'query?$sort=color,id',
    'query?color=RED&$groupBy=brand&$select=brand,count(*):n&$sort=brand', 'query?color>=c&$groupBy=brand&$select=brand,count(*):n&$sort=brand', 'query?shade=e&$groupBy=brand&$select=brand,count(*):n&$sort=brand', 'query?$groupBy=brand&$select=brand,max(color):c&$having=(c=RED)&$sort=brand',
    'query?$groupBy=color&$select=color,count(*):n&$having=(color=red)&$sort=color', 'query?$groupBy=brand&$select=brand,count(*):n:(color=red)&$sort=brand',
  ]])),
  'mongo.as#Label': ['query?$with=jots($sort=_id&$select=slug)&$sort=_id', 'query?$select=name&$with=jots($sort=_id)&$sort=_id'],
  'mongo.as#JotLabel': [`query?jotId=${madeId('a', 2)}&$count`, `query?labelId{${madeId('b', 2)}}&$select=jotId&$sort=jotId`],
  'mongo.as#Gauge': ['one/3', 'one/x', 'query?_id>50&$sort=_id', 'one?_id=4', 'query?$sort=-_id&$limit=2&$select=name'],
  'shop.as#Coupon': [
    'one/C3', 'one/123e4567-e89b-42d3-a456-426614174001', 'one?id=123e4567-e89b-42d3-a456-426614174001',
    'one?id=123E4567E89B42D3A456426614174001', 'one?left=l3&right=3', 'one?left=l3&right=4', 'one?code=C5&id=x',
    'query?id=123e4567-e89b-42d3-a456-426614174001', "query?id='nope'", "query?id~='^123'", 'query?value.percent>50',
    'query?value.currency=EUR&$count', "query?mixed='12'", 'query?mixed=12', 'query?value=null', 'query?$sort=value.percent',
  ],
}

/** Writes that meet the rows there are, for each table. */
export const liveWrites: Record<string, Array<[string, string, unknown?]>> = {
  'derived.as#Parcel': [
    ['POST', '/', { title: 'x', payload: { ref: 'N1', customer: { id: 'c9', vip: true }, total: 5 } }], ['POST', '/', { title: 'x', payload: { ref: 'R1', customer: { id: 'c9', vip: true }, total: 5 } }],
    ['POST', '/?$onConflict=ignore', [{ title: 'x', payload: { ref: 'R1', customer: { id: 'c9', vip: true }, total: 5 } }, { title: 'y', payload: { ref: 'N2', customer: { id: 'c9', vip: true }, total: 5 } }]],
    ['PATCH', '/', { id: 3, payload: { ref: 'N3', customer: { id: 'c8', vip: false, tier: 'gold' }, total: 7 } }], ['PATCH', '/', { id: 3, payload: { ref: 'R4', customer: { id: 'c8', vip: false }, total: 7 } }],
    ['PATCH', '/', { ref: 'R5', title: 'by ref' }], ['PATCH', '/', { id: 3, total: 9 }], ['PATCH', '/', { id: 3, total: { $inc: 1 } }], ['PUT', '/', { id: 4, title: 'p', payload: { ref: 'R4', customer: { id: 'c1', vip: true }, total: 1.5 }, total: 99 }],
    ['DELETE', '/R7'], ['DELETE', '/?ref=R8'],
  ],
  'limits.as#Tank': [
    ...([{ $inc: 1 }, { $inc: 20 }, { $inc: 41 }, { $dec: 7 }, { $dec: 99 }, { $mul: 0 }, { $mul: 1.5 }, { $mul: -1 }, { $mul: 2 }, { $inc: 1e300 }, { $mul: 1e-300 }] as unknown[]).flatMap(by =>
      ['hours', 'share', 'open', 'small', 'maybe', 'free'].flatMap(field => [1, 2, 6, 11].map(id => ['PATCH', '/', { id, [field]: by }] as [string, string, unknown]))),
    ...[1, 2, 3, 4].flatMap(id => [1, 2, 4, 9].map(by => ['PATCH', '/', { id, stats: { stock: { $dec: by } }, free: 1 }] as [string, string, unknown])),
    ['PATCH', '/', { code: 'm3', hours: { $inc: 26 } }], ['PATCH', '/', { code: 'm3', hours: { $inc: 27 } }], ['PATCH', '/', { code: 'none', hours: { $inc: 27 } }], ['PATCH', '/', { id: 999, hours: { $inc: 99 } }],
    ['PATCH', '/', { id: 2, hours: { $inc: 99 }, $cas: { version: 7 } }], ['PATCH', '/', { id: 2, hours: { $inc: 99 }, version: 0 }], ['PATCH', '/', { id: 2, hours: { $inc: 1 }, version: 0 }],
    ['PATCH', '/', { id: 2, hours: { $inc: 1 }, tags: { $insert: ['y'] } }], ['PATCH', '/', { id: 2, hours: { $inc: 99 }, tags: { $insert: ['y'] } }], ['PATCH', '/', { id: 2, hours: { $inc: 99 }, maybe: { $inc: 99 }, open: { $dec: 50 } }],
    ['PATCH', '/', [{ id: 1, hours: { $inc: 5 } }, { id: 2, hours: { $inc: 99 } }]], ['PATCH', '/', [{ id: 1, hours: { $inc: 5 } }, { id: 999, hours: { $inc: 5 } }, { id: 1, hours: { $dec: 5 }, free: 3 }]],
  ],
  'limits.as#Crew': [
    ['PATCH', '/', { id: 1, size: 3, hands: { $update: [{ id: 1, hours: { $inc: 99 } }] } }], ['PATCH', '/', { id: 1, size: 3, hands: { $update: [{ id: 1, hours: { $inc: 1 } }] } }],
    ['PATCH', '/', { id: 1, hands: { $update: [{ id: 1, hours: { $inc: 1 } }, { id: 10, hours: { $inc: 99 } }] } }], ['PATCH', '/', { id: 1, hands: { $update: [{ id: 1, pin: { $inc: 1 } }] } }],
    ['PATCH', '/', { id: 1, hands: { $update: [{ id: 1, tries: { $inc: 1 } }] } }], ['PATCH', '/', [{ id: 1 }, { id: 2, size: { $inc: 99 } }]],
  ],
  'limits.as#Hand': [
    ['PATCH', '/', { id: 1, hours: 9, crew: { id: 1, size: { $inc: 99 } } }], ['PATCH', '/', { id: 1, hours: 9, crew: { id: 1, size: { $inc: 1 } } }], ['PATCH', '/', { id: 1, pin: { $inc: 1 } }], ['PATCH', '/', { id: 999, pin: { $mul: 5000 } }],
    ['PATCH', '/', [{ id: 1, pin: { $dec: 1 } }, { id: 2 }]], ['PATCH', '/', { id: 1, tries: { $inc: 1 }, pin: 5 }], ['PATCH', '/', { id: 1, pin: { $mul: 0 } }], ['PATCH', '/', { id: 1, crew: { id: 1, size: { $mul: -9 } }, pin: { $inc: 'x' } }],
  ],
  'mongo.as#Jot': [
    ['POST', '/', { _id: madeId('c', 1), slug: 'n1' }], ['POST', '/', { _id: madeId('a', 1), slug: 'n1' }], ['POST', '/', { _id: 'nope', slug: 'n1' }],
    ['POST', '/', { _id: madeId('c', 1).toUpperCase(), slug: 'jot-3' }], ['POST', '/?$onConflict=ignore', { _id: madeId('a', 1), slug: 'n1' }],
    ['POST', '/?$onConflict=ignore', [{ _id: madeId('c', 1), slug: 'n1' }, { _id: madeId('c', 2), slug: 'jot-1' }, { _id: madeId('c', 1), slug: 'n3' }]],
    ['POST', '/', { _id: madeId('c', 1), slug: 'n1', parentId: madeId('a', 2) }], ['POST', '/', { _id: madeId('c', 1), slug: 'n1', parentId: madeId('c', 2) }],
    ['POST', '/', { _id: madeId('c', 1), slug: 'n1', parts: { ref: madeId('b', 1), note: 'x' }, seen: [madeId('b', 1), madeId('c', 9)] }],
    ['POST', '/', { _id: madeId('c', 1), slug: 'n1', replies: [{ _id: madeId('c', 2), slug: 'n2' }], parent: { _id: madeId('c', 3), slug: 'n3' } }],
    ['POST', '/', { _id: madeId('c', 1), slug: 'n1', labels: [{ _id: madeId('b', 1) }, { _id: madeId('c', 5), name: 'new' }] }],
    ['PATCH', '/', { _id: madeId('a', 3), text: 'new', votes: { $inc: 2 } }], ['PATCH', '/', { slug: 'jot-3', text: 'by slug' }], ['PATCH', '/', { _id: 'nope', text: 'x' }], ['PATCH', '/', { _id: null, text: 'x' }],
    ['PATCH', '/', { _id: madeId('a', 3), parentId: madeId('a', 9) }],
    ['PATCH', '/', { _id: madeId('a', 5), seen: { $insert: [madeId('b', 1), madeId('c', 9)] } }], ['PATCH', '/', { _id: madeId('a', 5), seen: { $remove: [madeId('a', 5)] } }],
    ['PATCH', '/', { _id: madeId('a', 5), seen: { $upsert: [madeId('a', 5), madeId('c', 9)] } }], ['PATCH', '/', { _id: madeId('a', 5), seen: { $remove: ['nope'] } }],
    ['POST', '/', []],
    ['PATCH', '/', { _id: madeId('a', 3), labels: { $insert: [{ _id: madeId('b', 1) }], $remove: [{ _id: madeId('b', 3) }] } }], ['PATCH', '/', { _id: madeId('a', 3), replies: { $update: [{ _id: madeId('a', 9), text: 'r' }] } }],
    ['PUT', '/', { _id: madeId('a', 3), slug: 'put' }], ['PUT', '/', { slug: 'jot-3', text: 'put' }], ['PUT', '/', { _id: null, slug: 'jot-3' }], ['PUT', '/', { slug: 'none' }],
    ['PUT', '/', [{ _id: madeId('a', 3), slug: 'p3' }, { _id: madeId('a', 4), slug: 'p4', parentId: madeId('a', 3) }]],
    ['DELETE', `/${madeId('a', 0)}`], ['DELETE', `/${madeId('a', 59)}`], ['DELETE', '/nope'], ['DELETE', `/?_id=${madeId('a', 58)}`], ['DELETE', '/?slug=jot-57'],
  ],
  'mongo.as#Label': [['DELETE', `/${madeId('b', 3)}`], ['POST', '/', { _id: madeId('c', 1), name: 'l', jots: [{ _id: madeId('a', 1) }] }]],
  'mongo.as#JotLabel': [['POST', '/', { _id: madeId('c', 1), jotId: madeId('a', 1), labelId: madeId('b', 1) }], ['POST', '/', { jotId: madeId('a', 1), labelId: madeId('c', 1) }]],
  'mongo.as#Gauge': [['POST', '/', { _id: 100, name: 'g' }], ['POST', '/', { name: 'g' }], ['POST', '/', { _id: 1, name: 'g' }], ['PATCH', '/', { _id: 1, value: { $mul: 2 } }], ['DELETE', '/2'], ['PUT', '/', { _id: 3, name: 'p' }]],
  'mongo.as#Trace': [['POST', '/', { text: 'n' }], ['POST', '/', [{ text: 'n' }, { id: 950, text: 'm' }]], ['POST', '/?$onConflict=ignore', { id: 1, text: 'n' }], ['POST', '/', [{ id: 901, text: 'a' }, { id: 902, text: 'b' }]], ['POST', '/', { id: 1, text: 'b' }]],
  'shop.as#Customer': [
    ['POST', '/', { email: 'USER3@example.com', name: 'x', level: 'gold', active: true, billing: { rate: 1 }, settings: { theme: 't', sizes: [] }, tags: [], balance: '1', points: '1' }],
    ['POST', '/?$onConflict=ignore', { email: 'USER3@example.com', name: 'x', level: 'gold', active: true, billing: { rate: 1 }, settings: { theme: 't', sizes: [] }, tags: [], balance: '1', points: '1' }],
    ['PATCH', '/', { id: 1, email: 'user2@example.com' }],
    ['PATCH', '/', { email: 'user2@example.com', name: 'By mail' }],
    ['PATCH', '/', { email: 'USER2@EXAMPLE.COM', name: 'By mail' }],
    ['PATCH', '/', { id: 99999999999, name: 'x' }], ['PATCH', '/', { id: 999, name: 'x' }],
    ['PATCH', '/', { id: 2, visits: 40000 }], ['PATCH', '/', { id: 2, visits: { $inc: 40000 } }],
    ['PATCH', '/', { id: 2, visits: { $inc: 1.5 } }], ['PATCH', '/', { id: 2, visits: { $mul: 2 }, score: { $dec: 0.1 } }],
    ['PATCH', '/', { id: 2, balance: '99999999999.99' }], ['PATCH', '/', { id: 2, balance: '1.005' }],
    ['PATCH', '/', { id: 2, name: 'a\u0000b' }], ['PATCH', '/', { id: 2, settings: { theme: '\ud800', sizes: [] } }],
    ['PATCH', '/', [{ id: 1, name: 'one' }, { id: 2, name: 'two' }, { id: 2, email: 'user1@example.com' }]],
    ['PATCH', '/', [{ id: 1, name: 'one' }, { id: 999, name: 'none' }]],
    ['PATCH', '/', { id: 3, address: { street: 's', city: 'c', spot: [4.9, 52.4] } }], ['PATCH', '/', { id: 3, address: null }],
    ['PUT', '/', { id: 3, email: 'new@example.com', name: 'x', level: 'gold', active: true, billing: { rate: 1.23456 }, settings: { theme: 't', sizes: [1e21, 0.1] }, tags: ['a'], balance: '1', points: '9223372036854775807' }],
    ['DELETE', '/3'], ['DELETE', '/user4%40example.com'], ['DELETE', '/USER4%40EXAMPLE.COM'], ['DELETE', '/?email=user5@example.com'], ['DELETE', '/999'],
  ],
  'shop.as#Stock': [
    ['PATCH', '/', { warehouse: 'w1', sku: 'nope', amount: 1, version: 0 }],
    ['PUT', '/', [{ warehouse: 'w1', sku: 'nope', amount: 1 }]],
    ['POST', '/', [{ warehouse: 'n', sku: 'a', amount: 1, extra: { a: 1 } }, { warehouse: 'n', sku: 'a', amount: 2 }]],
    ['POST', '/?$onConflict=ignore', [{ warehouse: 'n', sku: 'a', amount: 1, ratio: 0.1 }, { warehouse: 'n', sku: 'a', amount: 2 }, { warehouse: 'n', sku: 'b', amount: 2 }]],
  ],
  'shop.as#Coupon': [
    ['POST', '/', { code: 'C1', left: 'a', right: 1, value: { percent: 1 } }], ['POST', '/', { code: 'new', left: 'l1', right: 1, value: { percent: 1 } }],
    ['POST', '/', { code: 'new', left: 'a', right: 1, value: { amount: '1', currency: 'EUR' }, mixed: '5' }],
    ['POST', '/?$onConflict=ignore', [
      { code: 'C1', left: 'a', right: 1, value: { percent: 1 } }, { code: 'n1', left: 'l1', right: 1, value: { percent: 1 } },
      { id: '123E4567-E89B-42D3-A456-426614174099', code: 'n2', left: 'a', right: 2, value: { percent: 1 } },
      { id: '123e4567-e89b-42d3-a456-426614174099', code: 'n3', left: 'a', right: 3, value: { percent: 1 } },
    ]],
    ['PATCH', '/', { code: 'C2', value: { percent: 7 } }], ['PATCH', '/', { left: 'l2', right: 2, mixed: 12 }],
    ['PATCH', '/', { id: 'nope', mixed: 12 }], ['PATCH', '/', { code: 'C2', value: { amount: '1.5', currency: 'USD' } }],
    ['DELETE', '/C3'], ['DELETE', '/123e4567-e89b-42d3-a456-426614174000'], ['DELETE', '/?left=l3&right=3'], ['DELETE', '/?left=l3&right=4'],
  ],
  'orders.as#Mark': [
    ['POST', '/', {}], ['POST', '/', [{}, {}, {}]], ['POST', '/?$onConflict=ignore', [{}, {}]], ['POST', '/?$onConflict=ignore', { code: 'new' }],
    ...[0, 1, 2, 3].flatMap((i): Array<[string, string, unknown?]> => [
      ['POST', '/?$onConflict=ignore', { code: `m${i}` }], ['POST', '/?$onConflict=ignore', [{ code: `m${i}` }, { code: 'new' }, {}]], ['POST', '/', { code: `m${i}` }],
      ['PATCH', '/', { code: `m${i}`, weight: { $inc: 1 } }], ['PUT', '/', { code: `m${i}`, weight: 2 }], ['DELETE', `/?code=m${i}`],
    ]),
    ['PATCH', '/', { code: null, text: 'x' }], ['PUT', '/', { code: null, text: 'x' }],
  ],
  'writeonce.as#Entry': [
    ['POST', '/', { id: 101, accountId: 1, ref: 'new', amount: '1' }], ['POST', '/', { id: 1, accountId: 1, ref: 'new', amount: '1' }], ['POST', '/', { id: 101, accountId: 1, ref: 'r1', amount: '1' }],
    ['POST', '/?$onConflict=ignore', [{ id: 101, accountId: 1, ref: 'r1', amount: '1' }, { id: 102, accountId: 1, ref: 'new', amount: '1' }]],
    ['POST', '/', { id: 101, ref: 'new', amount: '1', account: { id: 101, name: 'x' } }],
    ['PATCH', '/', { id: 1, note: 'x' }], ['PATCH', '/', { id: 1, account: { name: 'x' } }], ['PATCH', '/', [{ id: 1, note: 'x' }]], ['PATCH', '/', { id: 999, note: 'x' }], ['PATCH', '/', { id: 'x' }],
    ['PUT', '/', { id: 1, accountId: 1, ref: 'r0', amount: '1' }], ['DELETE', '/1'], ['DELETE', '/nope'], ['DELETE', '/?id=1'], ['DELETE', '/?nope=1'], ['DELETE', '/?ref=r1'],
  ],
  'writeonce.as#AccountStamp': [
    ['POST', '/', { accountId: 1, stampId: 9 }], ['PUT', '/', { accountId: 1, stampId: 1 }], ['DELETE', '/?accountId=1&stampId=1'],
  ],
  'writeonce.as#Account': [
    ['POST', '/', { id: 101, name: 'x', entries: [{ id: 101, ref: 'new', amount: '1' }], stamps: [{ id: 1 }, { id: 101, text: 'new' }] }], ['POST', '/', { id: 101, name: 'x', entries: [{ id: 1, ref: 'new', amount: '1' }] }],
    ['PUT', '/', { id: 1, name: 'x', entries: [] }], ['PUT', '/', { id: 1, name: 'x', stamps: [] }], ['PUT', '/', { id: 1, name: 'x', stamps: [{ id: 1 }] }], ['PUT', '/', { id: 101, name: 'x', entries: [{ id: 101, ref: 'new', amount: '1' }] }],
    ['PUT', '/', { id: 1, name: 'x' }], ['PUT', '/', { id: 1, name: 'x', entries: null }],
    ...['entries', 'stamps'].flatMap((name): Array<[string, string, unknown?]> => {
      const made = name === 'entries' ? { id: 101, ref: 'new', amount: '1' } : { id: 101, text: 'new' }
      return [
        { $insert: [made] }, { $upsert: [made] }, { $upsert: [{ id: 1, note: 'x' }] }, { $upsert: [{ id: 2 }] }, { $update: [{ id: 1, note: 'x' }] }, { $update: [{ id: 1, text: 'x' }] }, { $update: [{ id: 2 }] }, { $remove: [{ id: 1 }] }, { $remove: [] },
        { $replace: [] }, { $replace: [made] }, { $insert: [made], $remove: [{ id: 1 }] }, { $insert: [] }, [], [made],
      ].map(ops => ['PATCH', '/', { id: 1, name: 'x', [name]: ops }])
    }),
    ['DELETE', '/1'], ['DELETE', '/60'],
  ],
  'orders.as#Team': [
    ['DELETE', '/1'], ['DELETE', '/60'], ['PATCH', '/', { id: 1, name: 'x' }], ['POST', '/', { id: 1, name: 'x' }],
    ['POST', '/', [{ id: 101, name: 'x' }, { id: 1, name: 'x' }]], ['POST', '/?$onConflict=ignore', [{ id: 101, name: 'x' }, { id: 1, name: 'x' }]],
  ],
  'orders.as#Task': [
    ['PATCH', '/', { id: 1, teamId: 999 }], ['PATCH', '/', { id: 1, reviewTeamId: null }], ['PATCH', '/', { id: 2, version: 0, status: 'done' }],
    ['PATCH', '/', { id: 2, version: 1, status: 'done' }], ['PATCH', '/', { id: 2, version: 0 }], ['PATCH', '/', { id: 2 }],
    ['PATCH', '/', { id: 2, views: 7 }], ['PATCH', '/', { id: 2, views: { $inc: 7 }, version: 0 }], ['PATCH', '/', { id: 2, plan: { note: 'only' } }],
    ['PATCH', '/', { id: 2, plan: { note: 'both', effort: { $inc: 1 } } }], ['PATCH', '/', { id: 2, plan: { owner: { mail: 'UP@CASE' } } }],
    ['PATCH', '/', { id: 2, plan: { owner: null } }], ['PATCH', '/', { id: 2, plan: {} }], ['PATCH', '/', { id: 2, plan: { owner: {} } }],
    ['PATCH', '/', { id: 2, ref: 'ref-other', status: 'done' }], ['PATCH', '/', { ref: ' ref-3 ', status: 'done' }],
    ['PATCH', '/', { id: 2, closedBy: 'me', draft: 'dropped' }],
    ['PATCH', '/', { id: 2, teamId: { $inc: 1 } }], ['PATCH', '/', { id: 2, teamId: { $mul: 1000 } }], ['PATCH', '/', [{ id: 2, teamId: { $dec: 0 } }]],
    ['PATCH', '/', { id: 2, reviewTeamId: { $inc: 1 } }],
    ...[2, 3, 4, 5, 6, 7, 8, 9].flatMap((id): Array<[string, string, unknown]> => [
      ['PATCH', '/', { id, place: { city: 'new' } }], ['PATCH', '/', { id, place: { city: 'new', code: 'c' } }], ['PATCH', '/', { id, place: null }],
      ['PATCH', '/', { id, lines: { $update: [{ sku: 's1', qty: 9 }], $insert: [{ sku: 's1' }, { sku: 'n', text: 'UP' }], $remove: [{ sku: 's0' }] } }],
      ['PATCH', '/', { id, lines: { $upsert: [{ sku: 's1', text: 'UP' }, { sku: 'n' }] } }], ['PATCH', '/', { id, steps: { $update: [{ key: 'a', text: 'new' }] } }],
      ['PATCH', '/', { id, steps: { $upsert: [{ key: 'a', text: 'new' }, { key: 'c', text: 'C' }], $remove: [{ key: 'b' }] } }],
      ['PATCH', '/', { id, labels: { $insert: ['x', 'new'], $remove: ['y'] } }], ['PATCH', '/', { id, numbers: { $insert: [2], $remove: [1.5], $upsert: [1, 8] } }],
      ['PATCH', '/', { id, numbers: { $remove: [] } }], ['PATCH', '/', { id, meta: { list: { $insert: [1] } } }], ['PATCH', '/', { id, amount: { value: 2, unit: 'lb' } }],
      ['PUT', '/', { id, teamId: 1, ref: 'kept', cost: '1', plan: { effort: 1 }, lines: [{ sku: 'q' }], labels: [] }],
      ['PUT', '/', { id, version: 0, teamId: 1, cost: '1', plan: { effort: 1 }, lines: [], labels: ['a'], place: { city: 'c', code: 'd' }, meta: {} }],
    ]),
    ['POST', '/', { teamId: 1, ref: 'ref-1', cost: '1', plan: { effort: 1 }, lines: [], labels: [] }],
    ['POST', '/', { teamId: 999, ref: 'new', plan: { effort: 1 }, lines: [], labels: [] }], ['POST', '/', { ref: 'new', plan: { effort: 1 }, lines: [], labels: [] }],
    ['POST', '/', { teamId: 1, ref: ' new ', plan: { effort: 1 }, lines: [{ sku: 'a' }], labels: [], meta: {}, closedBy: 'x' }],
    ['PATCH', '/', { ref: null, status: 'done' }],
  ],
}

async function clear(driver: PgDriver): Promise<void> {
  await driver.exec('DROP VIEW IF EXISTS ticket_rows, agent_load, meter_days, swatch_rows, vip_parcels, parcel_totals')
  await driver.exec('DROP TABLE IF EXISTS tanks, hands, crews, tickets, agents, customers, coupons, tasks, teams, authors, tags, book_tags, shelves, copies, marks, clients, people, projects, memberships, stages, checks, remarks, reviews, articles, writers, badges, sales, places, vaults, memos, readings, meters, swatches, parcels, entries, account_stamps, stamps, accounts, __atscript_control, __atscript_counters CASCADE')
  await driver.exec('DROP SCHEMA IF EXISTS warehouse CASCADE; CREATE SCHEMA warehouse')
  await driver.exec('DROP SCHEMA IF EXISTS library CASCADE; CREATE SCHEMA library')
}

/** The database of the address, and those that stand for the schemas of the models. */
async function clearMysql(driver: Mysql2Driver): Promise<void> {
  const { name } = (await driver.get<{ name: string }>('SELECT DATABASE() AS name'))!
  // (a foreign key to a table of another one is not made: the address names `library`)
  const all = [...new Set(['warehouse', 'library', name])]
  for (const each of all) await driver.exec(`DROP DATABASE IF EXISTS \`${each}\``)
  for (const each of all) await driver.exec(`CREATE DATABASE \`${each}\``)
  await driver.exec(`USE \`${name}\``)
}

/** Everything in the database of the address, and the schemas of the models. */
async function clearMssql(driver: MssqlDriver): Promise<void> {
  const drop = async (sql: string) => {
    for (const { line } of await driver.all<{ line: string }>(sql)) await driver.exec(line)
  }
  const named = 'QUOTENAME(OBJECT_SCHEMA_NAME(object_id)) + \'.\' + QUOTENAME(name)'
  await drop(`SELECT 'ALTER TABLE ' + QUOTENAME(OBJECT_SCHEMA_NAME(parent_object_id)) + '.' + QUOTENAME(OBJECT_NAME(parent_object_id)) + ' DROP CONSTRAINT ' + QUOTENAME(name) AS line FROM sys.foreign_keys`)
  await drop(`SELECT 'DROP VIEW ' + ${named} AS line FROM sys.views WHERE is_ms_shipped = 0`)
  await drop(`SELECT 'DROP TABLE ' + ${named} AS line FROM sys.tables WHERE is_ms_shipped = 0`)
  for (const schema of ['warehouse', 'library']) await driver.exec(`DROP SCHEMA IF EXISTS ${schema}`)
  for (const schema of ['warehouse', 'library']) await driver.exec(`CREATE SCHEMA ${schema}`)
}

/**
 * Has SQL Server put together the parts of its search indexes, which it does by itself some time
 * later: the ranks of the rows change with it.
 */
async function merged(driver: MssqlDriver): Promise<void> {
  for (const { name } of await driver.all<{ name: string }>('SELECT name FROM sys.fulltext_catalogs')) {
    await driver.exec(`ALTER FULLTEXT CATALOG [${name}] REORGANIZE`)
  }
  for (;;) {
    const [row] = await driver.all<{ parts: number }>(`SELECT
      (SELECT COUNT(*) FROM sys.fulltext_catalogs WHERE FULLTEXTCATALOGPROPERTY(name, 'MergeStatus') <> 0) +
      (SELECT COUNT(*) FROM (SELECT table_id FROM sys.fulltext_index_fragments WHERE status IN (4, 6) GROUP BY table_id HAVING COUNT(*) > 1) AS t) AS parts`)
    if (row!.parts === 0) return
    await setTimeout(200)
  }
}

/** Whether the server has Atlas Search: one without refuses the question. */
const searches = (collection: Collection): Promise<boolean> =>
  collection.listSearchIndexes().toArray().then(() => true, error => {
    if (error.code === 31082) return false
    throw error
  })

/** Waits until a collection has so many search indexes. */
async function indexes(collection: Collection, count: number, ready = (_: any) => true): Promise<any[]> {
  for (;;) {
    const all: any[] = await collection.listSearchIndexes().toArray()
    if (all.length === count && all.every(ready)) return all
    await setTimeout(200)
  }
}

async function dropIndexes(collection: Collection): Promise<void> {
  for (const { name } of await collection.listSearchIndexes().toArray()) await collection.dropSearchIndex(name)
  await indexes(collection, 0)
}

/** (what is left to clean up of a dropped database may be done to the new one) */
async function clearMongo({ db }: Mongo): Promise<void> {
  if (await searches(db.collection('any'))) for (const { name } of await db.listCollections({ type: 'collection' }).toArray()) await dropIndexes(db.collection(name))
  await db.dropDatabase()
}

/** Atlas Search follows the writes by itself, some time later: an index made anew is ready when it has all rows. */
async function searchable({ db }: Mongo, space: any, types: unknown[]): Promise<void> {
  if (!await searches(db.collection('any'))) return
  for (const type of types) {
    const table = space.getTable(type)
    const wanted = new Set([...table.dbAdapter.getMongoSearchIndexes().values()].filter(({ type }) => type !== 'text')).size
    if (wanted === 0) continue
    const collection = db.collection(table.tableName)
    const all = await indexes(collection, wanted)
    await dropIndexes(collection)
    await collection.createSearchIndexes(all.map(({ name, type, latestDefinition: definition }) => ({ name, type, definition })))
    await indexes(collection, wanted, index => index.status === 'READY' && index.queryable)
  }
}

export async function fill(driver: TDriver, space: any, models: TLoadedModels): Promise<void> {
  const all = new Map([...models.values()].flatMap(types => [...types]))
  // (MongoDB cannot hold them all)
  const types = Object.keys(MAKE).filter(name => all.has(name)).map(name => [name, all.get(name)!] as const)
  const postgres = driver instanceof PgDriver
  if (postgres) await clear(driver)
  if (driver instanceof Mysql2Driver) await clearMysql(driver)
  if (driver instanceof MssqlDriver) await clearMssql(driver)
  if (driver instanceof Mongo) await clearMongo(driver)
  await syncSchema(space, [...types.map(([, type]) => type), ...['TicketRow', 'AgentLoad', 'MeterSpan', 'SwatchRow', 'VipParcel', 'ParcelTotals'].flatMap(name => all.get(name) ?? [])])
  for (const [name, type] of types) {
    const rows = Array.from({ length: ROWS }, (_, i) => MAKE[name]!(i))
    if (!(driver instanceof Mysql2Driver || driver instanceof MssqlDriver || driver instanceof Mongo)) {
      await space.getTable(type).insertMany(rows)
      continue
    }
    // (`Ann` and `ann` are one key to MySQL and SQL Server: the second is left out, and what refers to it;
    // MongoDB takes no reference to a row of the same insert)
    let left = 0
    for (const row of rows) {
      await space.getTable(type).insertOne(row).catch((error: any) => {
        if (!['CONFLICT', 'FK_VIOLATION'].includes(error.code)) throw error
        left++
      })
    }
    if (left > 0) process.stdout.write(`${name}: ${left} rows left out\n`)
  }
  // (they find the nearest rows only nearly, and not the same ones each time)
  if (postgres) await driver.exec(`DO $$ DECLARE name text; BEGIN FOR name IN SELECT indexname FROM pg_indexes WHERE indexdef LIKE '%USING hnsw%' AND schemaname = 'public' LOOP EXECUTE format('DROP INDEX %I', name); END LOOP; END $$`)
  if (driver instanceof Mongo) await searchable(driver, space, types.map(([, type]) => type))
  // (update-only: an insert leaves it out)
  if (all.has('Review') && driver instanceof Mongo) {
    await driver.db.collection('reviews').updateMany({ $expr: { $gt: [{ $mod: ['$id', 3] }, 0] } }, [{ $set: { projectId: { $add: [1, { $mod: ['$id', 9] }] } } }])
  } else if (all.has('Review') && !(driver instanceof Mongo)) {
    const field = driver instanceof Mysql2Driver ? '`projectId`' : '"projectId"'
    await driver.exec(`UPDATE reviews SET ${field} = 1 + id % 9 WHERE id % 3 > 0`)
  }
  if (driver instanceof MssqlDriver) {
    for (const [, type] of types) await space.getTable(type).dbAdapter.waitForSearchIndex({ timeoutMs: 300_000 })
    await merged(driver)
  }
}
