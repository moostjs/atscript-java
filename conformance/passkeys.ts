/**
 * The golden passkeys: answers of browsers, right, changed and broken, the examples of the W3C among them,
 * and what `@aooth/user` makes of each. Uses the empty database of `accounts.ts`.
 *
 *   node conformance/passkeys.ts [--count <n>] [--seed <text>]
 */
import { rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import arbacPlugin from '@aooth/arbac-moost/plugin'
import { UserAuthError, UserService } from '@aooth/user'
import { UsersStoreAtscriptDb } from '@aooth/user/atscript-db'
import { syncSchema } from '@atscript/db/sync'

import { AT, b64, BE, BS, cbor, Device, ED, SITE, type TTweaks, unb64, UP, UV } from './passkeys/device.ts'
import { W3C_VECTORS } from './passkeys/w3c.ts'
import { random } from './payloads.ts'
import { driverOf, openTables } from './space.ts'

const { values: args } = parseArgs({ options: { count: { type: 'string', default: '700' }, seed: { type: 'string', default: 'passkeys' } } })
const next = random(args.seed)
const below = (n: number) => Math.floor(next() * n)
const pick = <T>(list: readonly T[]): T => list[below(list.length)]!
const chance = (of: number) => next() < of

let now = 1_750_000_000_000
Date.now = () => now
console.warn = () => {}

const out = path.join(import.meta.dirname, 'golden/accounts')
const file = path.join(out, 'work.db')
const driver = driverOf(`sqlite:${file}`)
const { models, space } = await openTables(path.join(import.meta.dirname, 'accounts'), driver, undefined, [arbacPlugin()] as never)
const types = models.get('accounts.as')!
await syncSchema(space, [...types.values()] as never)
const store = new UsersStoreAtscriptDb({ table: space.getTable(types.get('AppUser')!), handleFields: ['email', 'phone'] } as never)
const W3C = { rpId: 'example.org', rpName: 'Example', origins: ['https://example.org'] }
const sites = [SITE, W3C]
const services = sites.map(passkeys => new UserService<any>(store as never, { password: { scryptN: 16, scryptR: 1, scryptP: 1 }, deviceTrust: { secret: 'x'.repeat(32) }, passkeys } as never))
const used = new Map<string, number>()
const uses = { hit: async (key: string) => (used.set(key, (used.get(key) ?? 0) + 1), used.get(key)!) }

const steps: unknown[] = []
const counts: Record<string, number> = {}
let last = ''
/** Does one thing at one site, and notes what came of it and how the user is then. */
async function step(site: number, op: string, id: string, given: Record<string, unknown>, run: (users: UserService<any>) => unknown): Promise<any> {
  // (what is given may be changed for the next step)
  const noted = structuredClone(given)
  let result: any
  try {
    result = { ok: (await run(services[site]!)) ?? null }
  } catch (error) {
    if (!(error instanceof UserAuthError)) throw error
    result = { error: error.type, details: error.details ?? {} }
  }
  const row: any = await store.findById(id)
  const { passkeys = null, trustedDevices = null, account, mfa } = row ?? {}
  const kept = row && { passkeys, devices: trustedDevices?.length ?? 0, account, mfa }
  const text = id + JSON.stringify(kept)
  steps.push([op, site, now, id, noted, result, ...(text === last ? [] : [kept])])
  last = text
  const what = `${op} ${result.error ?? 'ok'} ${result.details?.reason ?? ''}`.trim()
  counts[what] = (counts[what] ?? 0) + 1
  return result
}

const nobody = '00000000-0000-4000-8000-000000000099'
const idOf = (n: number) => `00000000-0000-4000-8000-0000000000${n}`
const create = (n: number, account?: object) => {
  const password = chance(0.5) ? 'pass1' : undefined
  return step(0, 'create', idOf(n), { name: `user${n}`, password, account }, async users =>
    (await users.createUser(`user${n}`, password, { id: idOf(n), ...(account && { account }) })).id)
}
const told = (out: any) => ({ id: out.user.id, first: out.firstLogin, passkey: out.passkey, counterWentBack: out.signCountWentBack })
const add = (id: string, response: unknown, challenge: any, name: unknown = 'Phone', site = 0) =>
  step(site, 'add', id, { response, challenge, name }, users => users.addPasskey(id, { response, challenge, name: name as string, uses }))
const enter = (id: string, response: unknown, challenge: any, record = true, site = 0) =>
  step(site, record ? 'signIn' : 'check', id, { response, challenge }, async users => told(await users.loginWithPasskey({ response, challenge, uses }, { recordLogin: record })))

/** A challenge as the service makes them, with a value that fits. */
const challenge = (purpose: 'add' | 'login', userId?: string, more: object = {}) => ({
  value: b64(Buffer.from(Array.from({ length: 32 }, () => below(256)))), purpose, ...(userId !== undefined && { userId }), expiresAt: now + 600_000, ...more,
})

// ── One answer changed at a time ─────────────────────────────────────────────

const one = idOf(10)
await create(10)
await step(0, 'activate', one, {}, users => users.activateAccount(one))
const devices = ([-7, -8, -257] as const).map(alg => new Device(alg))
for (const device of devices) {
  const asked = challenge('add', one)
  await add(one, device.create(asked.value, one), asked, `Device ${device.alg}`)
  device.signCount = 5
  const asks = challenge('login')
  const right = device.get(asks.value)
  await enter(one, right, asks)
  await enter(one, right, asks)
}
const phone = devices[0]!
/** The same change to a new passkey and to a sign-in. */
async function both(tweaks: TTweaks) {
  const [asked, asks] = [challenge('add', one), challenge('login')]
  const flags = tweaks.flags === undefined ? {} : { flags: tweaks.flags | AT }
  await add(one, new Device().create(asked.value, one, { ...tweaks, ...flags }), asked)
  await enter(one, phone.get(asks.value, { signCount: 0, ...tweaks }), asks)
  await clean()
}
/** Back to the three first ones. */
async function clean() {
  const { passkeys } = (await store.findById(one)) as any
  for (const { id } of passkeys.slice(3)) await step(0, 'remove', one, { passkey: id }, users => users.removePasskey(one, id))
}
for (const tweaks of [
  {}, { client: { challenge: b64(Buffer.alloc(32, 8)) } }, { client: { challenge: undefined } }, { client: { challenge: ['x'] } }, { client: { type: 'payment.get' } },
  { origin: 'https://shop.example.evil.example' }, { origin: 'https://login.shop.example' }, { origin: 'http://shop.example' }, { origin: 'https://shop.example:444' },
  { origin: 'https://shop.example/' }, { origin: 'https://SHOP.example' }, { origin: 'android:apk-key-hash:7d1043' }, { origin: 'android:apk-key-hash:7d10430' },
  { client: { origin: undefined } }, { client: { origin: ['https://shop.example'] } }, { client: { crossOrigin: true } }, { client: { crossOrigin: 'false' } }, { client: { crossOrigin: null } },
  { client: { crossOrigin: undefined } }, { client: { topOrigin: 'https://shop.example' } }, { client: { topOrigin: null } }, { client: { more: { a: [1] } } }, { rpId: 'example' },
  { flags: UV }, { flags: UP }, { flags: 0 }, { flags: UP | UV | BS }, { flags: UP | UV | BE }, { flags: UP | UV }, { flags: UP | UV | ED }, { signCount: 4_294_967_295 },
  { flags: UP | UV | ED, extra: cbor(new Map([['x', 1]])) }, { flags: UP | UV | ED, extra: cbor([]) }, { flags: UP | UV | ED, extra: Buffer.from('a000', 'hex') }, { extra: Buffer.from([0]) },
] as TTweaks[]) await both(tweaks)

for (const [alg, key] of [
  [-7, k => k.set(3, -35)], [-7, k => k.delete(3)], [-7, k => k.set(3, 'x')], [-7, k => k.set(1, 3)], [-7, k => k.set(-1, 2)], [-7, k => k.set(-3, true)], [-7, k => k.set(-2, k.get(-2).subarray(1))],
  [-7, k => k.set(-2, Buffer.alloc(32, 1))], [-7, k => k.set(-2, Buffer.alloc(32, 255))], [-7, k => (k.set(-2, Buffer.alloc(32)), k.set(-3, Buffer.alloc(32)))], [-7, k => k.set(4, 1)],
  [-7, k => k.set(-4, Buffer.alloc(32, 1))], [-7, k => k.set(3, -257)], [-7, k => k.set('x', 1)], [-8, k => k.set(-2, Buffer.alloc(31))], [-8, k => k.set(-1, 7)], [-8, k => k.set(1, 2)], [-8, k => k.set(-2, Buffer.alloc(32, 255))],
  [-257, k => k.set(-1, k.get(-1).subarray(0, 128))], [-257, k => k.set(-1, Buffer.concat([Buffer.alloc(1), k.get(-1)]))], [-257, k => k.set(-1, Buffer.alloc(1025, 1))], [-257, k => k.set(-2, Buffer.from([1]))],
  [-257, k => k.set(-2, Buffer.from([0, 1, 0, 1]))], [-257, k => k.set(-2, Buffer.from([1, 0, 3]))], [-8, () => {}], [-257, () => {}],
] as [-7 | -8 | -257, (key: Map<any, any>) => void][]) {
  const asked = challenge('add', one)
  await add(one, new Device(alg).create(asked.value, one, { key }), asked)
  await clean()
}
for (const object of [
  m => m.set('fmt', 'packed').set('attStmt', new Map<any, any>([['x5c', [Buffer.from('x')]], ['alg', -7]])), m => m.delete('fmt'), m => m.delete('attStmt'), m => m.delete('authData'), m => m.set('authData', 'text'), m => m.set('more', 1),
] as ((map: Map<string, any>) => void)[]) {
  const asked = challenge('add', one)
  await add(one, new Device().create(asked.value, one, { object }), asked)
  await clean()
}
for (const length of [0, 1, 1023, 1024]) {
  const asked = challenge('add', one)
  await add(one, new Device(-8, Buffer.alloc(length, 1)).create(asked.value, one), asked)
  await clean()
}
{
  const asked = challenge('add', one)
  await add(one, new Device().create(asked.value, one, { flags: UP | UV, object: m => m.set('authData', m.get('authData').subarray(0, 37)) }), asked)
  await add(one, { ...new Device().create(asked.value, one), id: new Device().id }, asked)
}
for (const transports of [['usb', 5, 'smart-card', '<b>', 'x'.repeat(33), 'x'.repeat(32), 'USB', ''], Array.from({ length: 12 }, (_, i) => `a-${'b'.repeat(i)}`), 'usb', [], null, [1]]) {
  const asked = challenge('add', one)
  const answer = new Device(-8).create(asked.value, one)
  answer.response.transports = transports
  await add(one, answer, asked)
  await step(0, 'proof', one, {}, async users => (await users.passkeyLoginOptions(one)).options.allowCredentials)
  await clean()
}
for (const change of [
  r => delete r.response, r => (r.response = []), r => (r.type = 'password'), r => delete r.type, r => delete r.id, r => (r.id = ''), r => (r.id += '='), r => (r.id = { $ne: '' }), r => (r.id = 'AA'),
  r => delete r.response.clientDataJSON, r => (r.response.clientDataJSON = b64('{')), r => (r.response.clientDataJSON = b64('null')), r => (r.response.clientDataJSON = b64('[]')), r => (r.response.clientDataJSON = '_w'),
  r => (r.response.clientDataJSON = b64('\ufeff{}')), r => (r.response.signature += '*'), r => (r.response.signature += ' '), r => (r.response.signature = 'AB'), r => delete r.response.signature, r => (r.response.authenticatorData = b64('short')),
  r => (r.response.signature = 'A'.repeat(32_768)), r => (r.response.signature = 'A'.repeat(32_772)), r => (r.response.userHandle = 5), r => (r.response.userHandle = ''), r => (r.response.userHandle = null), r => delete r.response.userHandle,
  r => (r.response.userHandle = '_w'), r => (r.response.userHandle = b64('a\0')), r => (r.response.userHandle = b64('x'.repeat(65))), r => (r.response.userHandle = b64('x'.repeat(64))), r => (r.response.userHandle = b64(one.toUpperCase())),
  r => (r.response.userHandle = b64(nobody)), r => (r.response.signature = b64(unb64(r.response.signature).subarray(1))), r => (r.response.signature = b64(Buffer.concat([unb64(r.response.signature), Buffer.alloc(1)]))),
  r => (r.response.signature = b64(Buffer.from('3006020100020100', 'hex'))), r => (r.response.signature = b64(Buffer.from('3006020101020101', 'hex'))), r => (r.response.signature = b64(Buffer.alloc(64))), r => (r.rawId = 5),
] as ((response: any) => void)[]) {
  const asks = challenge('login')
  const answer = phone.get(asks.value)
  change(answer)
  await enter(one, answer, asks)
}
for (const answer of [null, 5, '', '{', 'null', '[]', [], {}, '"x"']) {
  await add(one, answer, challenge('add', one))
  await enter(one, answer, challenge('login'))
}
{
  const asks = challenge('login')
  await enter(one, JSON.stringify(phone.get(asks.value)), asks)
}

// ── Challenges ───────────────────────────────────────────────────────────────

await enter(one, phone.get('x'), undefined)
await add(one, phone.get('x'), undefined)
for (const [made, purpose] of [
  [challenge('add', one), 'login'], [challenge('login', one), 'add'], [challenge('login', nobody), 'login'], [challenge('add', nobody), 'add'], [challenge('login', one, { expiresAt: now }), 'login'],
  [challenge('login', one, { expiresAt: now + 1 }), 'login'], [challenge('add', one, { inviteNonce: '' }), 'add'],
] as const) {
  if (purpose === 'login') await enter(one, phone.get(made.value), made)
  else await add(one, new Device().create(made.value, one), made)
  await clean()
}
{
  // (some devices do not say whose the passkey is when they are asked for certain ones)
  const [asks, unknown] = [challenge('login', one), challenge('login')]
  await enter(one, phone.get(asks.value, { userHandle: null }), asks, false)
  await enter(one, phone.get(unknown.value, { userHandle: null }), unknown)
}
for (const name of ['', '  ', '\u00a0\ufeffx\u2003', 'a\u0000b\n', '\ud83d', '\u{1F600}'.repeat(120), 'x'.repeat(150), ` ${'y'.repeat(99)} z`, 5, null]) {
  const asked = challenge('add', one)
  await add(one, new Device(-8).create(asked.value, one), asked, name)
  await clean()
}

// ── The examples of the W3C ──────────────────────────────────────────────────

const hex = (text: string) => b64(Buffer.from(text, 'hex'))
await create(11)
await step(0, 'activate', idOf(11), {}, users => users.activateAccount(idOf(11)))
for (const { create: made, get } of W3C_VECTORS) {
  const id = hex(made.credentialId)
  const object = Buffer.from(made.attestationObject, 'hex')
  const added = { id, type: 'public-key', response: { clientDataJSON: hex(made.clientDataJSON), attestationObject: b64(object) } }
  const asked = challenge('add', idOf(11), { value: hex(made.challenge) })
  const first = await add(idOf(11), added, asked, 'W3C', 1)
  if (first.details?.reason === 'user-verified') {
    // Nothing signs this answer: with the bit set, the key is known for the other half of the example.
    object[object.indexOf(Buffer.from(made.credentialId, 'hex')) - 55 + 32]! |= UV
    added.response.attestationObject = b64(object)
    await add(idOf(11), added, asked, 'W3C', 1)
  }
  const asks = challenge('login', idOf(11), { value: hex(get.challenge) })
  const answer = { id, type: 'public-key', response: { clientDataJSON: hex(get.clientDataJSON), authenticatorData: hex(get.authenticatorData), signature: hex(get.signature) } }
  const wrong = structuredClone(answer)
  const data = unb64(wrong.response.authenticatorData)
  data[36]! ^= 1
  wrong.response.authenticatorData = b64(data)
  await enter(idOf(11), wrong, asks, true, 1)
  await enter(idOf(11), answer, asks, true, 1)
  await step(1, 'remove', idOf(11), { passkey: id, other: true }, users => users.removePasskey(idOf(11), id, { hasOtherSignIn: true }))
}

// ── Broken answers ───────────────────────────────────────────────────────────

for (let i = 0; i < Number(args.count); i++) {
  const made = i % 2 ? challenge('login') : challenge('add', one)
  const answer = i % 2 ? pick(devices.slice(0, 2)).get(made.value) : new Device(-7).create(made.value, one)
  const field = pick(Object.keys(answer.response).filter(name => name !== 'transports' && name !== 'userHandle'))
  let bytes = unb64(answer.response[field])
  const at = below(bytes.length)
  if (chance(0.1)) bytes = bytes.subarray(0, at)
  else bytes[at]! ^= 1 + below(255)
  answer.response[field] = b64(bytes)
  if (i % 2) await enter(one, answer, made)
  else {
    await add(one, answer, made)
    await clean()
  }
}

// ── What becomes of users ────────────────────────────────────────────────────

const PEOPLE = [12, 13, 14]
const invited = { active: false, locked: false, lockReason: '', lockEnds: 0, failedLoginAttempts: 0, lastLogin: 0, pendingInvitation: true, inviteNonce: 'n1' }
const owned = new Map<string, Device[]>()
for (const n of PEOPLE) await create(n, n === 13 ? invited : undefined)
for (let i = 0; i < Number(args.count); i++) {
  now += below(3000)
  if (chance(0.02)) now += 700_000
  const id = idOf(pick(PEOPLE))
  const row: any = await store.findById(id)
  const mine = owned.get(id) ?? []
  owned.set(id, mine)
  const passkey = chance(0.9) && row?.passkeys?.length ? pick(row.passkeys as any[]).id : 'none'
  const open = row?.account.pendingInvitation ? { inviteNonce: chance(0.8) ? row.account.inviteNonce : 'n9' } : {}
  const cards: [number, () => Promise<unknown>][] = [
    [6, () => step(0, 'activate', id, {}, users => users.activateAccount(id))],
    [8, async () => {
      const device = mine.length && chance(0.1) ? pick(mine) : new Device(pick([-7, -8]))
      const made = challenge('add', id, open)
      const answer = device.create(made.value, id)
      if ((await add(id, answer, made, pick(['Phone', 'Key']))).ok) mine.push(device)
    }],
    [14, async () => {
      const there = mine.filter(one => row?.passkeys?.some((kept: any) => kept.id === one.id))
      const device = there.length && chance(0.95) ? pick(there) : mine.length ? pick(mine) : new Device()
      device.userHandle ??= b64(id)
      if (chance(0.5)) device.signCount += below(3)
      const made = challenge('login', chance(0.5) ? id : undefined)
      await enter(id, device.get(made.value, { flags: pick([UP | UV, UP | UV | BE, UP | UV | BE | BS]) }), made, chance(0.7))
    }],
    [3, () => step(0, 'rename', id, { passkey, name: ' New ' }, users => users.renamePasskey(id, passkey, ' New '))],
    [5, () => step(0, 'remove', id, { passkey }, users => users.removePasskey(id, passkey))],
    [1, () => step(0, 'remove', id, { passkey, other: true }, users => users.removePasskey(id, passkey, { hasOtherSignIn: true }))],
    [1, () => step(0, 'remove', id, { passkey, mayNot: true }, users => users.removePasskey(id, passkey, { unless: () => true }))],
    [3, () => step(0, 'list', id, {}, users => users.listPasskeys(id))],
    [2, () => step(0, 'proof', id, {}, async users => (await users.passkeyLoginOptions(id)).options.allowCredentials)],
    [2, () => step(0, 'first', id, { name: 'passkey' }, users => users.setDefaultMfaMethod(id, 'passkey'))],
    [2, () => step(0, 'lock', id, { time: 9000 }, users => users.lockAccount(id, 'because', 9000))],
    [1, () => step(0, 'unlock', id, {}, users => users.unlockAccount(id))],
    [1, () => step(0, 'deactivate', id, {}, users => users.deactivateAccount(id))],
    [2, () => step(0, 'refreshInvitation', id, { nonce: `n${i}` }, users => users.refreshInvitation(id, { account: { inviteNonce: `n${i}` } } as never))],
    [2, () => step(0, 'invite', id, {}, users => users.update(id, { account: invited } as never).then(() => undefined))],
    [2, () => step(0, 'factor', id, {}, users => users.addMfaMethod(id, { name: 'email', confirmed: true, value: 'a@example.com' }))],
    [2, () => step(0, 'noFactor', id, {}, users => users.removeMfaMethod(id, 'email'))],
    [3, () => step(0, 'trust', id, {}, users => users.addTrustedDevice(id, users.issueTrustedDevice(id, { ttlMs: 1e9 })))],
  ]
  let turn = next() * cards.reduce((sum, card) => sum + card[0], 0)
  await cards.find(card => (turn -= card[0]) < 0)![1]()
}
{
  const id = idOf(15)
  await create(15)
  for (let i = 0; i < 21; i++) {
    const made = challenge('add', id)
    await add(id, new Device(-8).create(made.value, id), made)
  }
  await step(0, 'addOptions', id, {}, async users => void (await users.passkeyAddOptions(id)))
}
const { options, challenge: made } = await services[0]!.passkeyAddOptions(one)
const proof = await services[0]!.passkeyLoginOptions(one)
const form = await services[0]!.passkeyLoginOptions()
const { value: _, ...kept } = made
const shape = { options: { ...options, challenge: '' }, kept, proof: { ...proof.options, challenge: '' }, form: { ...form.options, challenge: '' }, now, id: one }
writeFileSync(path.join(out, 'passkeys.json'), `${JSON.stringify({ sites, steps, shape })}\n`)
rmSync(file, { force: true })
for (const end of ['-wal', '-shm']) rmSync(`${file}${end}`, { force: true })
console.error(Object.entries(counts).sort().map(([k, n]) => `${k}: ${n}`).join('\n'))
process.exit(0)
