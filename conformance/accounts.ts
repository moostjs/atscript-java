/**
 * The golden accounts: random things done with users and sessions, and what `@aooth/user` and
 * `@aooth/auth` make of them. Also their messages, for the Java library.
 *
 *   node conformance/accounts.ts [--count <n>] [--seed <text>] [--out <dir>]
 */
import { createHash } from 'node:crypto'
import { copyFileSync, mkdirSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import arbacPlugin from '@aooth/arbac-moost/plugin'
import { AuthCredential, AuthError } from '@aooth/auth'
import { CredentialStoreAtscriptDb } from '@aooth/auth/atscript-db'
import {
  generateTotpCode, generateTotpUri, maskEmail, maskPhone, PASSWORD_POLICY_MESSAGES, PasswordHasher, ppHasLowerCase, ppHasMinLength, ppHasNumber,
  ppHasSpecialChar, ppHasUpperCase, ppMaxRepeatedChars, USER_AUTH_ERROR_MESSAGES, UserAuthError, UserService,
} from '@aooth/user'
import { UsersStoreAtscriptDb } from '@aooth/user/atscript-db'
import { syncSchema } from '@atscript/db/sync'

import { dumpGraph } from '../packages/java/src/graph.ts'
import { random } from './payloads.ts'
import { driverOf, openTables } from './space.ts'

const { values: args } = parseArgs({
  options: {
    count: { type: 'string', default: '2000' },
    seed: { type: 'string', default: 'accounts' },
    out: { type: 'string', default: path.join(import.meta.dirname, 'golden/accounts') },
  },
})
mkdirSync(args.out, { recursive: true })
const next = random(args.seed)
const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
const chance = (of: number) => next() < of
const json = (name: string, value: unknown) => writeFileSync(path.join(args.out, name), `${JSON.stringify(value)}\n`)

writeFileSync(
  path.join(import.meta.dirname, '../auth/src/main/resources/dev/atscript/auth/messages.json'),
  `${JSON.stringify({ ...USER_AUTH_ERROR_MESSAGES, ...PASSWORD_POLICY_MESSAGES }, undefined, 1)}\n`
)

let now = 1_750_000_000_000
Date.now = () => now

const file = path.join(args.out, 'work.db')
const driver = driverOf(`sqlite:${file}`)
const { models, space, runtime, refused } = await openTables(path.join(import.meta.dirname, 'accounts'), driver, undefined, [arbacPlugin()] as never)
if (refused.length > 0) throw new Error(refused.join('\n'))
const types = models.get('accounts.as')!
await syncSchema(space, [...types.values()] as never)
const copy = (name: string) => {
  ;(driver as any).exec('PRAGMA wal_checkpoint(TRUNCATE)')
  copyFileSync(file, path.join(args.out, name))
}
copy('empty.db')
json('graph.json', dumpGraph(models, runtime))

// ── Random values by the order they were met in ──────────────────────────────

const RANDOM = /^(\$scrypt\$.*|[0-9a-f]{64}\.[0-9a-f]{64}|[\w-]{43}|[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}|enc1\..*|[0-9a-f]{64})$/
const names = new Map<string, string>()
const sha = (text: string) => createHash('sha256').update(text).digest('hex')
/** Names what is met, in the order of sorted keys; the hash of a token goes by its name. */
function named(value: unknown): unknown {
  if (typeof value === 'string') {
    if (!RANDOM.test(value) || value.startsWith('00000')) return value
    if (value.startsWith('enc1.')) return '#sealed'
    let name = names.get(value)
    if (!name) {
      names.set(value, (name = `#${names.size}`))
      if (value.length === 43) names.set(sha(value), `${name}h`)
    }
    return name
  }
  if (Array.isArray(value)) return value.map(named)
  if (value && typeof value === 'object') {
    return Object.fromEntries(
      Object.keys(value).sort().filter(key => (value as any)[key] != null).map(key => [key, named((value as any)[key])])
    )
  }
  return value
}

type TStep = [name: string, args: unknown[], outcome: unknown, row?: unknown]
async function outcome(run: () => unknown): Promise<unknown> {
  try {
    return { ok: named(await run()) ?? null }
  } catch (error) {
    if (!(error instanceof UserAuthError || error instanceof AuthError)) throw error
    // (the text of a token error is for nobody to see)
    return { error: error.type, ...(error instanceof UserAuthError && { message: error.message }), details: named(error.details ?? {}) }
  }
}

// ── Users ────────────────────────────────────────────────────────────────────

const rules = {
  minLength: ppHasMinLength, upperCase: ppHasUpperCase, lowerCase: ppHasLowerCase, digits: ppHasNumber, specialCharacters: ppHasSpecialChar,
  maxRepeated: ppMaxRepeatedChars,
}
type TRule = [keyof typeof rules, number]
const SECRET = 'the secret of the devices, long enough'
const settings: { rules: TRule[]; history: number; maxAge: number; attempts: number; time: number }[] = [
  { rules: [['minLength', 4], ['digits', 1]], history: 2, maxAge: 300_000, attempts: 3, time: 60_000 },
  { rules: [], history: 0, maxAge: 0, attempts: 0, time: 0 },
  { rules: [['minLength', 6], ['upperCase', 1], ['lowerCase', 2], ['digits', 1], ['specialCharacters', 1], ['maxRepeated', 2]], history: 1, maxAge: 0, attempts: 2, time: 0 },
]
const store = new UsersStoreAtscriptDb({ table: space.getTable(types.get('AppUser')!), handleFields: ['email', 'phone'] } as never)
const services = settings.map(
  set =>
    new UserService<any>(store as never, {
      password: { scryptN: 16, scryptR: 1, scryptP: 1, historyLength: set.history, maxAgeMs: set.maxAge, policies: set.rules.map(([name, n]) => rules[name](n)) },
      lockout: { threshold: set.attempts, duration: set.time },
      deviceTrust: { secret: SECRET },
      emailField: 'email',
    })
)
const weaker = new PasswordHasher({ scryptN: 2, scryptR: 1, scryptP: 1 })
const WEAK = new Map(await Promise.all(['pass1', 'Word9!'].map(async one => [one, await weaker.hash(one)] as const)))

const PASSWORDS = ['pass1', 'pass2', 'Word9!', 'aaa', 'aaaa1', 'Zz9$Zz9$', 'é\ud800x1', '\u{1F600}\u{1F600}\u{1F600}Aab1', 'Ab1!\n\n\n', 'Öл9!äé', 'ßÖ9 ǅaa', 'e\u0301E9一二']
const PEOPLE = ['ann', 'bob', 'cat', 'dan', 'eve']
const SECRETS = ['GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ', 'JBSWY3DPEHPK3PXP', 'abc de1 f=']
const idOf = (name: string) => `00000000-0000-4000-8000-0000000000${PEOPLE.indexOf(name) + 10}`
const email = (name: string) => `${name}@example.com`
/** What each user is about to type: right more often than not. */
const known = new Map<string, string>()
const devices: [id: string, kind: string, token: string, ip?: string][] = []
const nonces = ['n1', 'n2', 'n3', 'n4']

const steps: TStep[] = []
/** The row of each user as it was seen last. */
const seen = new Map<string, string>()
for (let i = 0; i < Number(args.count); i++) {
  now += Math.floor(next() * 4000)
  if (chance(0.03)) now += 100_000
  const at = Math.floor(next() * settings.length)
  const users = services[at]!
  const name = pick(PEOPLE)
  const id = chance(0.03) ? '00000000-0000-4000-8000-000000000099' : idOf(name)
  const password = chance(0.7) ? (known.get(id) ?? 'pass1') : pick(PASSWORDS)
  const other = pick(PASSWORDS)
  const nonce = pick(nonces)
  const minutes = 60_000 * (1 + Math.floor(next() * 5))
  const factor = pick(['totp', 'email', 'sms'])
  const row: any = await store.findById(id)
  const code = () => {
    const secret = row?.mfa.methods.find((m: any) => m.name === 'totp')?.value ?? SECRETS[0]
    return chance(0.8) ? generateTotpCode(secret, { clock: () => now + pick([0, 0, -30_000, 30_000, 60_000]) }) : pick(['000000', '12345', '１２３４５６'])
  }
  const device = (kind: string) => pick([...devices.filter(one => one[1] === kind), [id, kind, `${'0'.repeat(64)}.${'0'.repeat(64)}`]] as typeof devices)
  const cards: [number, string, () => unknown[], (...a: any[]) => unknown][] = [
    [6, 'create', () => {
      const extras: any = { id: idOf(name), ...(chance(0.7) && { email: chance(0.9) ? email(name) : email(pick(PEOPLE)) }), ...(chance(0.3) && { phone: '+31201234567' }), ...(chance(0.3) && { tenant: 't1' }) }
      if (chance(0.4)) extras.account = { active: false, locked: false, lockReason: '', lockEnds: 0, failedLoginAttempts: 0, lastLogin: 0, pendingInvitation: true, invitedBy: 'x', inviteContext: '{}', ...(chance(0.8) && { inviteNonce: nonce }) }
      return [name, chance(0.7) ? other : null, extras]
    }, async (n, p, e) => (await users.createUser(n, p ?? undefined, e)).id],
    [3, 'findByHandle', () => [pick([name, email(name), '+31201234567', 'nobody', ''])], async h => (await users.findByHandle(h))?.id],
    [3, 'findByHandle', () => [pick([name.toUpperCase(), email(name).toUpperCase(), ` ${name} `])], async h => (await users.findByHandle(h))?.id],
    [12, 'login', () => [pick([name, name, email(name), name.toUpperCase()]), password], async (h, p) => {
      const out = await users.login(h, p)
      return { id: out.user.id, factorDue: out.mfaRequired, first: out.firstLogin }
    }],
    [5, 'check', () => [name, password, 2, 60_000], async (h, p, threshold, duration) => {
      const out = await users.login(h, p, { threshold, duration }, { recordLogin: false })
      return { id: out.user.id, factorDue: out.mfaRequired, first: out.firstLogin }
    }],
    [3, 'checkCanSignIn', () => [id], async a => (await users.assertCanSignIn(a)).id],
    [2, 'recordLogin', () => [id, chance(0.5)], async (a, keepFailedCount) => void (await users.recordLogin(a, { keepFailedCount }))],
    [4, 'reauthenticate', () => [id, password], async (a, p) => (await users.reauthenticate(a, p)).id],
    [5, 'changePassword', () => [id, password, other], (a, p, n) => users.changePassword(a, p, n)],
    [4, 'setPassword', () => [id, other], (a, p) => users.setPassword(a, p)],
    [2, 'weaken', () => [id, password], (a, p) => users.update(a, { password: { hash: WEAK.get(p) ?? WEAK.get('pass1') } } as never).then(() => undefined)],
    [2, 'update', () => [id, chance(0.7) ? { tenant: pick(['t1', 't2']) } : { email: email(pick(PEOPLE)) }], (a, p) => users.update(a, p).then(() => undefined)],
    [4, 'acceptInvitation', () => [id, nonce], (a, n) => users.acceptInvitation(a, n)],
    [4, 'claimInvitation', () => [id, nonce, pick(nonces), other], (a, n, m, p) => users.claimInvitation(a, n, m, p)],
    [2, 'updateInvited', () => [id, nonce, { tenant: 't3' }], (a, n, p) => users.updateInvitee(a, n, () => p)],
    [3, 'refreshInvitation', () => [id, { account: { inviteNonce: nonce } }], (a, p) => users.refreshInvitation(a, p)],
    [1, 'revokeInvitation', () => [id], a => users.revokeInvitation(a)],
    [6, 'activate', () => [id, chance(0.3) ? `${name}@proven.example` : null], (a, verifiedEmail) => users.activateAccount(a, verifiedEmail ? { verifiedEmail } : undefined)],
    [1, 'deactivate', () => [id], a => users.deactivateAccount(a)],
    [2, 'lock', () => [id, 'because', chance(0.5) ? minutes : 0], (a, r, t) => users.lockAccount(a, r, t)],
    [4, 'unlock', () => [id], a => users.unlockAccount(a)],
    [5, 'addFactor', () => [id, factor, chance(0.4), factor === 'totp' ? pick(SECRETS) : factor === 'sms' ? '+31201234567' : email(name)], (a, n, confirmed, value) => users.addMfaMethod(a, { name: n, confirmed, value })],
    [4, 'confirmFactor', () => [id, factor], (a, n) => users.confirmMfaMethod(a, n)],
    [2, 'removeFactor', () => [id, factor], (a, n) => users.removeMfaMethod(a, n)],
    [2, 'setDefaultFactor', () => [id, chance(0.8) ? factor : null], (a, n) => users.setDefaultMfaMethod(a, n ?? '')],
    [1, 'setSendsAtOnce', () => [id, chance(0.5)], (a, v) => users.setMfaAutoSend(a, v)],
    [2, 'factors', () => [id], async a => users.getAvailableMfaMethods((await users.getUser(a)).mfa)],
    [8, 'verifyTotp', () => [id, code()], (a, c) => users.verifyMfa(a, c)],
    [4, 'verifyNewTotp', () => [id, code()], (a, c) => users.verifyTotpSetupCode(a, c)],
    [4, 'trustDevice', () => [id, chance(0.5) ? '10.0.0.1' : null, minutes, chance(0.5) ? 'Firefox' : null], async (a, ip, ttlMs, n) => {
      const record = users.issueTrustedDevice(a, { ttlMs, ...(ip && { ip }), ...(n && { name: n }) })
      await users.addTrustedDevice(a, record)
      devices.push([a, 'trusted', record.token, ip ?? undefined])
      return record.token
    }],
    [5, 'isTrusted', () => {
      const [a, , token, ip] = device('trusted')
      return [chance(0.8) ? a : id, token, ip ? pick([ip, ip, '10.0.0.2', null]) : null]
    }, (a, t, ip) => users.verifyTrustedDevice(a, t, ip ?? undefined)],
    [1, 'distrustDevice', () => [id, device('trusted')[2]], (a, t) => users.revokeTrustedDevice(a, t)],
    [4, 'seeDevice', () => [id, minutes, 2], async (a, ttlMs, cap) => {
      const record = users.issueSeenDevice(a, { ttlMs })
      await users.addSeenDevice(a, record, { cap })
      devices.push([a, 'seen', record.token])
      return record.token
    }],
    [4, 'isSeen', () => {
      const [a, , token] = device('seen')
      return [chance(0.8) ? a : id, token, minutes]
    }, (a, t, slideTtlMs) => users.verifySeenDevice(a, t, { slideTtlMs })],
    [1, 'forgetDevices', () => [id], a => users.revokeSeenDevices(a)],
    [2, 'emailOf', () => [id], async a => users.getCorrespondenceEmail(await users.getUser(a))],
    [2, 'passwordExpired', () => [id], async a => users.isPasswordExpired(await users.getUser(a))],
    [2, 'storedHandle', () => [id, pick([` ${name.toUpperCase()} `, email(name).toUpperCase(), 'x', ' '])], async (a, t) => users.storedHandle(await users.getUser(a), t)],
    [1, 'remove', () => [id], a => users.deleteUser(a)],
  ]
  let turn = next() * cards.reduce((sum, one) => sum + one[0], 0)
  const [, op, make, run] = cards.find(one => (turn -= one[0]) < 0)!
  const given = make()
  const result: any = await outcome(() => run(...given))
  if (result.ok !== undefined) {
    if (op === 'create') known.set(idOf(name), (given[1] as string) ?? 'pass1')
    if (op === 'changePassword') known.set(id, given[2] as string)
    if (op === 'setPassword') known.set(id, given[1] as string)
    if (op === 'claimInvitation' && result.ok) known.set(id, given[3] as string)
    if (op === 'weaken') known.set(id, WEAK.has(given[1] as string) ? (given[1] as string) : 'pass1')
  }
  const touched = ['login', 'check', 'create', 'findByHandle'].includes(op) ? idOf(name) : String(given[0])
  if (op === 'weaken') given.push(WEAK.get(given[1] as string) ?? WEAK.get('pass1'))
  const stored = named(await store.findById(touched)) ?? null
  const same = JSON.stringify(stored) === seen.get(touched)
  seen.set(touched, JSON.stringify(stored))
  // (no fourth item: the row is as it was)
  steps.push([op, [now, at, ...given.map(one => (op === 'weaken' ? one : named(one)))], result, ...(same ? [] : [stored])] as TStep)
}
json('users.json', { settings, secret: SECRET, steps })
copy('users.db')

// ── Sessions ─────────────────────────────────────────────────────────────────

names.clear()
const table = space.getTable(types.get('AppSession')!)
const credentials = new CredentialStoreAtscriptDb({ table } as never)
const kinds: any[] = [
  { accessTtl: 60_000, refresh: { ttl: 600_000, rotation: 'sliding', rotationGraceMs: 5000 } },
  { accessTtl: 60_000, refresh: { ttl: 300_000, rotation: 'always', rotationGraceMs: 5000 }, trackLastSeen: 'refresh' },
  { accessTtl: 60_000, refresh: { ttl: 300_000, rotation: 'none' } },
  { accessTtl: 60_000 },
  { accessTtl: 60_000, refresh: { ttl: 300_000, rotation: 'sliding', rotationGraceMs: 0, reuseResponse: 'user' }, trackLastSeen: 'validate' },
  { accessTtl: 60_000, refresh: { ttl: 300_000, rotation: 'sliding', rotationGraceMs: 5000 }, maxConcurrent: 3, onLimit: 'evict-oldest' },
  { accessTtl: 60_000, refresh: { ttl: 300_000, rotation: 'always', rotationGraceMs: 5000 }, maxConcurrent: 2, onLimit: 'reject' },
  { accessTtl: 60_000, refresh: { ttl: 300_000, rotation: 'always', rotationGraceMs: 5000 }, trackLastSeen: { every: 10_000 } },
  { accessTtl: 60_000, trackLastSeen: { every: 0 } },
]
const auths = kinds.map(one => new AuthCredential<any>({ store: credentials as never, tokens: { hashAtRest: true }, ...one }))
const held: { user: string; access?: string; refresh?: string; kind: number }[] = []
const acts: TStep[] = []
const tokens = (out: any) => ({ access: out.accessToken, accessExpiresAt: out.accessExpiresAt, refresh: out.refreshToken, refreshExpiresAt: out.refreshExpiresAt })
for (let i = 0; i < Number(args.count) / 2; i++) {
  now += 1 + Math.floor(next() * 3000)
  if (chance(0.04)) now += 100_000
  const recent = held.slice(-12)
  const one = recent.length > 0 && chance(0.95) ? pick(recent) : { user: 'nobody', access: 'no token', refresh: 'no token', kind: 0 }
  // (mostly as it began; a changed setting has to do as well)
  const at = chance(0.9) ? one.kind : Math.floor(next() * kinds.length)
  const auth = auths[at]!
  const sessions = async () => (await auth.listSessions(one.user, { kind: '*' } as never)).map(s => s.sessionId)
  const cards: [number, string, () => Promise<unknown[]>, (...a: any[]) => unknown, number?][] = [
    [6, 'start', async () => [pick(['u1', 'u2', 'u3']), {
      ...(chance(0.3) && { metadata: { ip: '10.0.0.1', userAgent: 'curl' } }), ...(chance(0.3) && { tenant: 't1' }), ...(chance(0.15) && { kind: 'pat' }),
      ...(chance(0.15) && { ttl: 30_000 }), ...(chance(0.2) && { refresh: chance(0.5) ? false : { ttl: 200_000 } }),
    }], async (user, options) => {
      const out = await auth.issue(user, options)
      held.push({ user, access: out.accessToken, refresh: out.refreshToken, kind: at })
      return { ...tokens(out), sessionId: (await credentials.retrieve(sha(out.accessToken)))!.sessionId }
    }],
    [10, 'look', async () => [(chance(0.9) ? one.access : one.refresh) ?? 'none'], async token => {
      const out = await auth.validate(token)
      if (!out) return null
      const { userId, sessionId, credentialId, kind, expiresAt, method: _, ...data } = out as any
      return { userId, sessionId, tokenId: credentialId, kind, expiresAt, data }
    }],
    [12, 'refresh', async () => [(chance(0.95) ? one.refresh : one.access) ?? 'none'], async token => {
      const out = await auth.refresh(token)
      held.push({ user: one.user, access: out.accessToken, refresh: out.refreshToken, kind: at })
      return tokens(out)
    }],
    [1, 'revoke', async () => [(chance(0.5) ? one.access : one.refresh) ?? 'none'], token => auth.revoke(token)],
    [0.3, 'revokeAll', async () => [one.user], user => auth.revokeAllForUser(user).then(() => undefined)],
    [1, 'endSession', async () => [one.user, pick([...(await sessions()), 'none'])], (user, id) => auth.revokeSession(user, id)],
    [0.5, 'endOthers', async () => [one.user, pick([...(await sessions()), 'none'])], (user, id) => auth.revokeOtherSessions(user, id)],
    [3, 'of', async () => [one.user, chance(0.5) ? '*' : 'session'], async (user, kind) =>
      (await auth.listSessions(user, { kind } as never)).map(({ sessionId, createdAt, expiresAt, lastSeenAt, metadata, kind: k }: any) => ({
        sessionId, createdAt, expiresAt, lastSeenAt: lastSeenAt ?? 0, metadata: metadata ?? {}, kind: k ?? 'session',
      }))],
  ]
  let turn = next() * cards.reduce((sum, card) => sum + card[0], 0)
  const [, op, make, run] = cards.find(card => (turn -= card[0]) < 0)!
  const given = await make()
  const sent = given.map(named)
  const result = await outcome(() => run(...given))
  acts.push([op, [now, at, ...sent], result])
}
const kept = (await table.findMany({ filter: {}, controls: { $sort: { issuedAt: 1, kind: 1 } } })).filter((row: any) => row.expiresAt > now)
json('sessions.json', { kinds, steps: acts, rows: kept.map(named) })

// ── What Java reads of a table this library wrote ────────────────────────────

const [first] = auths
const good = await first!.issue('u9', { tenant: 't9', metadata: { ip: '10.0.0.9' } })
const used = await first!.issue('u9')
const following = await first!.refresh(used.refreshToken!)
copy('sessions.db')
json('tokens.json', { now, access: good.accessToken, used: used.refreshToken, following: tokens(following) })

const hasher = new PasswordHasher({ scryptN: 1024, scryptR: 8, scryptP: 2, pepper: 'salt & ' })
const texts = ['', 'pass', 'é\ud800x', '\u{1F600}', 'x'.repeat(200)]
json('formats.json', {
  hashes: await Promise.all(texts.map(async text => [text, await hasher.hash(text), hasher.isWeaker(await hasher.hash(text))])),
  rules: settings.flatMap(set => set.rules).map(([name, n]) => [name, n, rules[name](n).serialized, rules[name](n).description, rules[name](n).errorMessage, rules[name](n).code]),
  checks: PASSWORDS.concat(['aa', 'aaa', 'abab', 'aAbBcC', '1a2', 'Å1']).flatMap(text => settings.flatMap(set => set.rules).map(([name, n]) => [text, name, n, rules[name](n).rule(text, undefined as never)])),
  codes: SECRETS.flatMap(secret => [0, 59_000, 1_111_111_109_000, 20_000_000_000_000].map(at => [secret, at, generateTotpCode(secret, { clock: () => at })])),
  uris: [['The App & co', "ann+x@example.com"], ["it's (ok)!~*", 'é ü']].map(([issuer, account]) => [issuer, account, generateTotpUri('ABC', issuer!, account!)]),
  masks: ['', 'a@b.c', 'ann@example.com', 'annabelle.long@example.com', 'none'].map(text => ['email', text, maskEmail(text)]).concat(['', '12', '+31201234567'].map(text => ['sms', text, maskPhone(text)])),
})
rmSync(file, { force: true })
for (const end of ['-wal', '-shm']) rmSync(`${file}${end}`, { force: true })
const count = (list: TStep[]) => {
  const out: Record<string, number> = {}
  for (const [op, , result] of list) out[`${op} ${(result as any).error ?? 'ok'}`] = (out[`${op} ${(result as any).error ?? 'ok'}`] ?? 0) + 1
  return Object.entries(out).sort().map(([k, n]) => `${k}: ${n}`).join('\n')
}
console.error(`${count(steps)}\n${count(acts)}`)
process.exit(0)
