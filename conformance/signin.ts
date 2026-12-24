/**
 * The golden sign-ins: random users, what random apps want of them, and what the workflows of
 * `@aooth/auth-moost` answer when they sign in and change how they do. Also its forms and messages, for the
 * Java library.
 *
 *   node conformance/signin.ts [--count <n>] [--seed <text>] [--out <dir>]
 */
import { copyFileSync, mkdirSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import arbacPlugin from '@aooth/arbac-moost/plugin'
import { AuthCredential, RateLimitStoreMemory } from '@aooth/auth'
import { CredentialStoreAtscriptDb } from '@aooth/auth/atscript-db'
import { AOOTH_HTTP_MESSAGES, AOOTH_MESSAGES, AuthController, authGuardInterceptor, AuthWorkflow, ConsentStore, WfTriggerProvider } from '@aooth/auth-moost'
import { generateTotpCode, PASSWORD_POLICY_MESSAGES, ppHasMinLength, ppHasNumber, UserService } from '@aooth/user'
import { UsersStoreAtscriptDb } from '@aooth/user/atscript-db'
import { syncSchema } from '@atscript/db/sync'
import wfPlugin from '@atscript/moost-wf/plugin'
import { serializeAnnotatedType } from '@atscript/typescript/utils'
import uiPlugin from '@atscript/ui/plugin'
import uiFnsPlugin from '@atscript/ui-fns/plugin'
import { MoostHttp } from '@moostjs/event-http'
import { HandleStateStrategy, MoostWf, WfStateStoreMemory } from '@moostjs/event-wf'
import { Controller, createProvideRegistry, Inherit, Moost, setTranslator } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import { random } from './payloads.ts'
import { driverOf, openTables } from './space.ts'

const { values: args } = parseArgs({
  options: {
    count: { type: 'string', default: '60' },
    seed: { type: 'string', default: 'signin' },
    out: { type: 'string', default: path.join(import.meta.dirname, 'golden/signin') },
  },
})
mkdirSync(args.out, { recursive: true })
const next = random(args.seed)
const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
const chance = (of: number) => next() < of
const json = (name: string, value: unknown) => writeFileSync(path.join(args.out, name), `${JSON.stringify(value)}\n`)
const resources = path.join(import.meta.dirname, '../auth-spring/src/main/resources/dev/atscript/auth/spring')

let now = 1_750_000_000_000
Date.now = () => now

const file = path.join(args.out, 'work.db')
const driver = driverOf(`sqlite:${file}`)
const { models, space, runtime, refused } = await openTables(path.join(import.meta.dirname, 'signin'), driver, undefined, [
  uiPlugin(), uiFnsPlugin(), wfPlugin(), arbacPlugin(),
] as never)
if (refused.length > 0) throw new Error(refused.join('\n'))
const FORMS = [...models.keys()].find(name => name.includes('auth-moost'))!
const forms = models.get(FORMS)!
writeFileSync(path.join(resources, 'forms.json'), `${JSON.stringify(dumpGraph(new Map([['forms.as', forms]]), runtime))}\n`)
writeFileSync(path.join(resources, 'messages.json'), `${JSON.stringify({ ...AOOTH_MESSAGES, ...AOOTH_HTTP_MESSAGES }, undefined, 1)}\n`)

const types = models.get('signin.as')!
const TABLES = ['AppUser', 'AppSession', 'AppState'].map(name => types.get(name)!)
await syncSchema(space, TABLES as never)
;(driver as any).exec('PRAGMA wal_checkpoint(TRUNCATE)')
copyFileSync(file, path.join(args.out, 'empty.db'))
json('graph.json', dumpGraph(new Map([['signin.as', types]]), runtime))
const userTable = space.getTable(types.get('AppUser')!)
const sessionTable = space.getTable(types.get('AppSession')!)

// ── Apps ─────────────────────────────────────────────────────────────────────
// (the test of Java has the same: RecordedSignInTest)

interface TPolicy {
  need: 'NONE' | 'OFFERED' | 'REQUIRED'
  methods: ('sms' | 'email' | 'totp')[]
  trust: 'NO' | 'ASK' | 'ALWAYS'
  needsEmail: boolean
  needsPhone: boolean
  addresses: Record<string, string>
  known: boolean
  fields: Record<string, string>
  fixed: string[]
  stepUp: string | null
  consents: { id: string; text: string; required?: string; version?: string }[]
  limit: { most: number; refuses: boolean } | null
  tellsNew: boolean
  goesTo: string | null
  disclosure: string | null
  asksFirst: boolean
  endsOthers: boolean
  recoveryUrl: string | null
  signupUrl: string | null
}
const settings = [
  { lockouts: 'ALIKE', attempts: 3, time: 60_000, minLength: 4, maxAge: 86_400_000, minAge: null as number | null, issuer: 'The App' },
  { lockouts: 'HIDDEN', attempts: 2, time: 0, minLength: 0, maxAge: 0, minAge: 600_000, issuer: 'Shop & co' },
  { lockouts: 'TOLD', attempts: 0, time: 0, minLength: 6, maxAge: 0, minAge: null, issuer: 'App' },
]
const CODES = { length: 6, time: 300_000, resendAfter: 60_000, attempts: 3, wrong: 5, wrongOverall: 8, sent: 4, window: 3_600_000 }
const SECRET = 'the secret of the devices, long enough'

let policy!: TPolicy
/** What the app was told, in the order it came. */
let events: unknown[] = []

const KINDS: Record<string, string> = { 'mfa-pincode': 'CODE', 'enroll-pincode': 'ADDRESS_CODE', 'new-device-notice': 'NEW_DEVICE' }

class Consents extends ConsentStore {
  override async getPendingConsents() {
    return policy.consents
  }
  override async save(userId: string, answers: unknown[]) {
    events.push(['consents', userId, answers])
  }
  override async recordOtpChannelConsent(userId: string, channel: string, address: string, text: string) {
    events.push(['disclosure', userId, channel, address, text])
  }
}

let current = 0
const services = settings.map(set => new UserService<any>(new UsersStoreAtscriptDb({ table: userTable, handleFields: ['email', 'phone'] } as never) as never, {
  password: {
    scryptN: 16, scryptR: 1, scryptP: 1, historyLength: 1, maxAgeMs: set.maxAge,
    policies: set.minLength > 0 ? [ppHasMinLength(set.minLength), ppHasNumber(1)] : [],
  },
  lockout: { threshold: set.attempts, duration: set.time },
  deviceTrust: { secret: SECRET },
  emailField: 'email',
} as never))
// (one app that has the settings of each by turns: moost keeps its objects for the whole process)
const users = new Proxy(services[0]!, {
  get(_, name) {
    const value = (services[current] as any)[name]
    return typeof value === 'function' ? value.bind(services[current]) : value
  },
})
const auth = new AuthCredential<any>({
  store: new CredentialStoreAtscriptDb({ table: sessionTable } as never) as never, tokens: { hashAtRest: true }, accessTtl: 900_000,
  refresh: { ttl: 86_400_000, rotation: 'sliding' },
})
const consents = new Consents()

class SignIn extends AuthWorkflow {
  constructor(set = settings[0]!) {
    super({
      loginUrl: '/login', totpIssuer: set.issuer, lockoutDisclosure: ({ ALIKE: 'uniform', HIDDEN: 'generic', TOLD: 'reveal' } as const)[set.lockouts as 'ALIKE'],
      lockoutShadowStore: new RateLimitStoreMemory({ clock: { now: () => Date.now() } } as never),
      mfa: {
        pincodeLength: CODES.length, pincodeTtlMs: CODES.time, pincodeResendTimeoutMs: CODES.resendAfter, pincodeMaxAttempts: CODES.attempts,
        pincodeMaxFailures: CODES.wrong, pincodeFailureWindowMs: CODES.window, pincodeMaxFailuresGlobal: CODES.wrongOverall, pincodeMaxSendsGlobal: CODES.sent,
      },
    }, users, auth, consents)
  }
  override async deliver(message: any) {
    events.push(['message', KINDS[message.kind] ?? message.kind, message.channel, message.recipient, message.code ?? null, message.expiresInMs ?? null])
  }
  override resolveMfaPolicy() {
    return { mode: ({ NONE: 'disabled', OFFERED: 'optional', REQUIRED: 'required' } as const)[policy.need], availableTransports: policy.methods, issuer: settings[current]!.issuer }
  }
  override resolveDeviceTrust() {
    return { enabled: policy.trust !== 'NO', optIn: policy.trust === 'ASK', skipsMfa: true }
  }
  override resolveEnrollment() {
    return { ensureEmail: policy.needsEmail, ensurePhone: policy.needsPhone }
  }
  override resolveEnrollAddress(_: unknown, method: string) {
    return policy.addresses[method] ?? 'collect'
  }
  override resolveEnrollPreConfirmed() {
    return policy.known
  }
  override resolvePromoteHandleField(_: unknown, method: string) {
    return policy.fields[method]
  }
  override resolveLockedMfaTransports() {
    return policy.fixed as never
  }
  override async resolveRiskStepUp() {
    return policy.stepUp ? { require: true, reason: policy.stepUp } : { require: false }
  }
  override resolveSessionPolicy() {
    return policy.limit ? { concurrencyLimit: { max: policy.limit.most, onLimit: policy.limit.refuses ? 'reject' : 'logout-others' } } as never : {}
  }
  override resolveFinalize() {
    return { notifyNewDevice: policy.tellsNew, redirect: policy.goesTo ? 'home' : false } as never
  }
  override resolveRedirect() {
    return policy.goesTo ?? undefined
  }
  override resolveOtpDisclosure(ctx: never, channel: 'email' | 'phone') {
    return policy.disclosure ?? super.resolveOtpDisclosure(ctx, channel)
  }
  override resolveStepUpConfirmBeforeSend() {
    return policy.asksFirst
  }
  override resolveChangePasswordPolicy() {
    return { revokeOtherSessions: policy.endsOthers, ...(settings[current]!.minAge && { rateLimit: { minIntervalMs: settings[current]!.minAge } }) } as never
  }
  override resolveAlternateCredentials() {
    return {
      forgotPassword: policy.recoveryUrl !== null, signup: policy.signupUrl !== null, magicLink: false, ssoProviders: [],
      recoveryUrl: policy.recoveryUrl ?? '', signupUrl: policy.signupUrl ?? '',
    }
  }
  override afterLogin(ctx: any) {
    events.push(['afterLogin', ctx.subject])
  }
  override afterPasswordChanged(ctx: any) {
    events.push(['afterPasswordChanged', ctx.subject])
  }
  override afterMfaChanged(ctx: any) {
    events.push(['afterFactorsChanged', ctx.subject])
  }
}
Controller()(SignIn)
Inherit()(SignIn)
const options = settings.map(set => (new SignIn(set) as any).opts)
const signIn = new SignIn()
Object.defineProperty(signIn, 'opts', { get: () => options[current] })

const app = new Moost({ diagnostics: { paramTypes: 'off' } } as never)
const http = new MoostHttp()
app.adapter(http)
const wf = new MoostWf()
app.adapter(wf)
class Trigger extends WfTriggerProvider {
  override wfStateSecret() {
    return '0123456789abcdef'.repeat(4)
  }
  override storeStrategy() {
    return new HandleStateStrategy({ store: new WfStateStoreMemory() } as never) as never
  }
}
app.setProvideRegistry(createProvideRegistry(
  [UserService, () => users], [AuthCredential, () => auth], [ConsentStore, () => consents], [SignIn, () => signIn],
  [WfTriggerProvider, () => new Trigger(wf, auth)]
))
app.applyGlobalInterceptors(authGuardInterceptor({ cookie: { secure: true } }))
app.registerControllers(['auth', AuthController], SignIn)
await app.init()

const DICTIONARY: Record<string, string> = {
  ...Object.fromEntries([...Object.entries(AOOTH_MESSAGES), ...Object.entries(PASSWORD_POLICY_MESSAGES)].map(([code, text]) => [code, `de: ${text}`])),
  'Verification code': 'Code', 'Sign in': 'Anmelden', 'You must agree': 'Bitte zustimmen',
}
setTranslator({ en: {}, de: DICTIONARY })

// ── What is random, by the order it was met in ───────────────────────────────

const names = new Map<string, string>()
const values = new Map<string, string>()
const counts: Record<string, number> = {}
const met = (value: string, kind: string) => {
  if (!names.has(value)) {
    const name = `@${kind}${(counts[kind] = (counts[kind] ?? 0) + 1)}`
    names.set(value, name)
    values.set(name, value)
  }
  return names.get(value)!
}
const SECRETS = ['GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ', 'JBSWY3DPEHPK3PXP']
const REST = /^(\$scrypt\$.*|[0-9a-f]{64}\.[0-9a-f]{64})$/
function named(value: unknown, key = ''): unknown {
  if (typeof value === 'string') {
    if (value === '') return value
    if (key === 'wfs') return met(value, 'state')
    if (key === 'secret') return met(value, 'secret')
    if (key === 'uri') return value.replace(/secret=([A-Z2-7]+)/, (_, secret) => `secret=${met(secret, 'secret')}`)
    if (names.has(value)) return names.get(value)
    return REST.test(value) ? '#' : value
  }
  if (Array.isArray(value)) return value.map(one => named(one))
  if (value && typeof value === 'object') {
    return Object.fromEntries(Object.keys(value).sort().filter(one => (value as any)[one] != null).map(one => [one, named((value as any)[one], one)]))
  }
  return value
}

// ── A client ─────────────────────────────────────────────────────────────────

// (what others extend is no form)
const formNames = new Map([...forms].filter(([name]) => name !== 'WithInlineConsentForm').map(([name, type]) => [Object.keys((serializeAnnotatedType(type as never) as any).type.props).join(), name]))
const payloads = new Map<string, number>()
const PASSWORDS = ['pass1', 'pass22', 'word 333', 'abc', 'abcdefgh', 'longer99']

/** One user, with one browser. */
interface TPerson { id: string; name: string; password: string; jar: Map<string, string>; email: string; phone: string }

const policyOf = (person: TPerson): TPolicy => {
  const methods = pick([['sms', 'email', 'totp'], ['totp'], ['email'], ['sms', 'totp'], ['email', 'totp'], ['email', 'sms']]) as TPolicy['methods']
  const consent = chance(0.25)
  const trust = pick(['NO', 'ASK', 'ASK', 'ALWAYS']) as TPolicy['trust']
  return {
    need: pick(['NONE', 'OFFERED', 'OFFERED', 'OFFERED', 'REQUIRED', 'REQUIRED', 'REQUIRED']), methods, trust,
    needsEmail: chance(0.2), needsPhone: chance(0.15), addresses: { ...(chance(0.12) && { email: ` ${person.email.toUpperCase()} ` }), ...(chance(0.08) && { sms: '+31 (6) 1234-5678' }) },
    known: chance(0.1), fields: { ...(chance(0.3) && { email: 'email' }), ...(chance(0.3) && { sms: 'phone' }) }, fixed: chance(0.15) ? [pick(methods)] : [],
    // (there a trusted browser is enough for a user who has to show a factor again; in Java it is not)
    stepUp: trust === 'NO' && chance(0.3) ? 'unusual' : null,
    consents: consent ? [{ id: 'terms', text: 'The [terms](/terms)', required: 'You must agree', version: '2' }, ...(chance(0.5) ? [{ id: 'news', text: 'News' }] : [])] : [],
    limit: chance(0.2) ? { most: pick([1, 2]), refuses: chance(0.3) } : null, tellsNew: chance(0.4), goesTo: chance(0.15) ? '/home' : null,
    disclosure: chance(0.2) ? 'We send you codes' : null, asksFirst: chance(0.6), endsOthers: chance(0.6),
    recoveryUrl: chance(0.7) ? '/recover' : null, signupUrl: chance(0.5) ? '/signup' : null,
  }
}

async function secretOf(person: TPerson): Promise<string> {
  const user = (await userTable.findOne({ filter: { id: person.id } } as never)) as any
  return user?.mfa?.methods?.find((one: any) => one.name === 'totp')?.value ?? SECRETS[0]
}

const codes: string[] = []
const code = (): string => {
  if (codes.length === 0 || chance(0.03)) return pick(['000000', '1234', 'abc'])
  const at = codes.length - 1
  return chance(0.72) ? `@code${at}` : chance(0.8) ? `@wrong${at}` : `@code${Math.max(0, at - 1)}`
}
/** What stands for a value in a request, as this server has it. */
const real = (value: unknown): unknown => {
  if (typeof value === 'string') {
    const [, kind, name, at] = /^@(code|wrong|totp)([^:]*)(?::(.*))?$/.exec(value) ?? []
    if (kind === 'code') return codes[Number(name)]
    if (kind === 'wrong') return String((Number(codes[Number(name)]) + 1) % 10 ** CODES.length).padStart(CODES.length, '0')
    if (kind === 'totp') return generateTotpCode(values.get(`@${name}`)!, { clock: () => now + Number(at) })
    return values.get(value) ?? value
  }
  if (Array.isArray(value)) return value.map(real)
  return value && typeof value === 'object' ? Object.fromEntries(Object.entries(value).map(([key, item]) => [key, real(item)])) : value
}
const totp = (secret: string) => (chance(0.8) ? `@totp${met(secret, 'secret').slice(1)}:${pick([0, 0, 0, 30_000, -30_000, 90_000])}` : pick(['000000', '1234']))

async function input(form: string, context: any, person: TPerson): Promise<Record<string, unknown>> {
  const told = context.public ?? {}
  const act = (action: string, formData?: unknown) => ({ action, ...(formData !== undefined && { formData }) })
  const send = (formData: Record<string, unknown>) => {
    if (chance(0.03)) delete formData[pick(Object.keys(formData))]
    return { formData }
  }
  const consents = { consents: chance(0.75) ? (told.consents?.pending ?? []).map((one: any) => one.id) : pick([[], ['news'], ['other']]) }
  const fresh = () => {
    const newPassword = pick(PASSWORDS)
    return { newPassword, confirmPassword: chance(0.92) ? newPassword : 'other' }
  }
  const address = (method: string) => (method === 'email' ? pick([person.email, ` new.${person.email} `, 'not one', `${person.name}@other.example`]) : pick(['+31 6 1234 5678', '+49 (30) 123-456', '123', 'x']))
  const leave = ['cancel', 'skip', 'useDifferentMethod']
  switch (form) {
    case 'LoginCredentialsForm': {
      const username = chance(0.04) ? pick(['nobody', 'Nobody ', 'someone']) : pick([person.name, person.name, person.email, ` ${person.name.toUpperCase()} `])
      if (told.altActions?.forgotPassword && chance(0.03)) return act('forgotPassword', { username: `${username} & co` })
      if (told.altActions?.signup && chance(0.03)) return act('signup')
      return send({ username, password: chance(0.88) ? person.password : pick(PASSWORDS) })
    }
    case 'SetPasswordForm':
      return send({ ...fresh(), ...consents })
    case 'ChangePasswordForm':
      return send({ currentPassword: chance(0.85) ? person.password : 'wrong', ...fresh() })
    case 'AskEmailForm':
      return send({ email: address('email'), ...consents })
    case 'AskPhoneForm':
      return send({ phone: address('sms'), ...consents })
    case 'PincodeForm':
      if (chance(0.12)) return act('resend')
      if (chance(0.08)) return act(pick(['useDifferentMethod', 'useDifferentTransport']))
      return send({ code: code(), rememberDevice: chance(0.6) })
    case 'MfaCodeForm':
      if (chance(0.08)) return act('useDifferentMethod')
      return send({ code: totp(await secretOf(person)), rememberDevice: chance(0.6) })
    case 'Select2faForm':
      return send({ methodName: chance(0.95) ? pick((told.mfa?.enrolledMethods ?? [{ methodName: 'totp' }]) as any[]).methodName : 'other', saveAsDefault: chance(0.3) })
    case 'EnrollPickMethodForm':
      if (chance(0.15)) return act(pick(leave))
      return send({ method: chance(0.95) ? pick(told.mfaEnroll?.availableTransports ?? ['totp']) : 'other' })
    case 'EnrollAddressForm':
      if (chance(0.12)) return act(pick(leave))
      return send({ address: address(told.mfaEnroll?.method ?? 'email') })
    case 'EnrollTotpQrForm':
      if (chance(0.12)) return act(pick(leave))
      return { formData: {} }
    case 'EnrollConfirmForm':
      if (chance(0.1)) return act(pick(leave))
      if (chance(0.1)) return act('resend')
      return send({ code: told.mfaEnroll?.method === 'totp' ? totp(told.mfaEnroll.secret) : code() })
    case 'TermsBumpForm':
      return send({ ...consents })
    case 'ManageMfaForm': {
      if (chance(0.06)) return act('cancel')
      const has = (told.mfa?.enrolledMethods ?? []).map((one: any) => one.kind)
      const all = [...(told.manage?.candidates ?? []).map((one: string) => `add:${one}`), ...has.flatMap((one: string) => [`replace:${one}`, `remove:${one}`])]
      return send({ operation: chance(0.92) && all.length > 0 ? pick(all) : pick(['add:totp', 'remove:sms', 'x', 'replace:', 'add']) })
    }
    case 'PasswordReauthForm':
      if (chance(0.08)) return act('cancel')
      return send({ password: chance(0.8) ? person.password : 'wrong' })
    case 'StepUpConfirmForm':
    case 'RemoveMfaConfirmForm':
      if (chance(0.12)) return act(pick(['cancel', 'useDifferentMethod']))
      return { formData: {} }
    default:
      return { formData: {} }
  }
}

const ATTRIBUTES = ['max-age', 'path', 'samesite', 'secure', 'httponly', 'domain']
/** A cookie, its value by name and its attributes in one order. */
const cookie = (line: string) => {
  const [pair, ...rest] = line.split(';').map(one => one.trim())
  const at = pair!.indexOf('=')
  const name = pair!.slice(0, at)
  const value = decodeURIComponent(pair!.slice(at + 1))
  const attributes = Object.fromEntries(rest.map(one => [one.split('=')[0]!.toLowerCase(), one.split('=')[1]?.toLowerCase() ?? true]))
  return [name, value, ATTRIBUTES.filter(one => one in attributes).map(one => `${one}=${attributes[one]}`).join('; ')] as const
}

const cases: { set: number; policy: TPolicy; user: unknown }[] = []
const steps: unknown[] = []
const AGENTS = ['Mozilla/5.0 (Windows NT 10.0) Gecko Firefox/140.0', 'Mozilla/5.0 (Macintosh; Mac OS X) Chrome/140 Safari/537', 'curl', null]

for (let i = 0; i < Number(args.count); i++) {
  const at = Math.floor(next() * settings.length)
  current = at
  // (each case has its own names: after a difference the others can still be compared)
  names.clear()
  values.clear()
  codes.length = 0
  for (const kind of Object.keys(counts)) delete counts[kind]
  for (const secret of SECRETS) met(secret, 'secret')
  now += 200_000_000
  const id = `00000000-0000-4000-8000-${String(i + 1).padStart(12, '0')}`
  const person: TPerson = { id, name: `user${i}`, password: 'pass1', jar: new Map(), email: `user${i}@example.com`, phone: '+31612345678' }
  policy = policyOf(person)
  const factors: any[] = []
  if (chance(0.35)) factors.push({ name: 'totp', confirmed: chance(0.9), value: pick(SECRETS) })
  if (chance(0.35)) factors.push({ name: 'email', confirmed: chance(0.9), value: chance(0.8) ? person.email : `other.${person.email}` })
  if (chance(0.25)) factors.push({ name: 'sms', confirmed: chance(0.9), value: person.phone })
  const confirmed = factors.filter(one => one.confirmed)
  await users.createUser(person.name, chance(0.93) ? person.password : undefined, {
    id, ...(chance(0.8) && { email: person.email }), ...(chance(0.08) && { phone: `+3160000${i}` }),
  })
  if (chance(0.93)) await users.activateAccount(id)
  await users.update(id, {
    mfa: { methods: factors, defaultMethod: confirmed.length > 0 && chance(0.6) ? pick(confirmed).name : '', autoSend: false },
    ...(chance(0.5) && { account: { lastLogin: now - 1000 } }),
    password: { lastChanged: now - (chance(0.85) ? 50_000_000 : 90_000_000), ...(chance(0.2) && { isInitial: true }) },
  } as never)
  cases.push({ set: at, policy, user: await userTable.findOne({ filter: { id } } as never) })
  const language = chance(0.25) ? 'de' : null
  let agent = pick(AGENTS)
  let state: { token: string; form: string; context: any; where: string } | undefined
  let used: { token: string; where: string } | undefined
  let flows = 0
  let failed = 0
  let seen = ''
  for (let k = 0; k < 45 && flows < 6; k++) {
    now += Math.floor(next() * 8000)
    if (chance(0.08)) now += 61_000
    if (chance(0.01)) now += 301_000
    // (there, a user who changes their factors has those they had at first; in Java those of now)
    if (chance(0.03) && state?.where !== 'add-mfa') {
      const op = pick(['lock', 'unlock', 'deactivate', 'activate', 'setPassword', 'removeFactor', 'addFactor', 'endSessions'])
      // (there, who was refused at the limit stays so, even when the other sessions have ended)
      if (op === 'endSessions' && policy.limit?.refuses) continue
      const given: unknown[] = op === 'setPassword' ? ['pass77'] : op === 'removeFactor' ? [pick(['totp', 'email', 'sms'])] : op === 'addFactor' ? ['totp', SECRETS[1]] : []
      if (op === 'lock') await users.lockAccount(id, 'because', 0)
      if (op === 'unlock') await users.unlockAccount(id)
      if (op === 'deactivate') await users.deactivateAccount(id)
      if (op === 'activate') await users.activateAccount(id)
      if (op === 'removeFactor') await users.removeMfaMethod(id, given[0] as string)
      if (op === 'addFactor') await users.addMfaMethod(id, { name: 'totp', confirmed: true, value: SECRETS[1]! })
      if (op === 'endSessions') await auth.revokeAllForUser(id)
      if (op === 'setPassword') {
        await users.setPassword(id, 'pass77').then(() => (person.password = 'pass77'), () => undefined)
      }
      steps.push([now, i, op, ...given])
    }
    let where = 'trigger'
    const body: Record<string, unknown> = {}
    if (state && chance(0.97)) {
      where = state.where
      body.wfs = names.get(state.token)
      if (chance(0.98)) body.input = await input(state.form, state.context, person)
    } else if (used && chance(0.3)) {
      where = used.where
      body.wfs = names.get(used.token)
      body.input = { formData: {} }
    } else {
      const signedIn = person.jar.has('aooth_session')
      where = signedIn ? pick(['trigger', 'change-password', 'add-mfa', 'add-mfa']) : chance(0.02) ? 'add-mfa' : 'trigger'
      body.wfid = { trigger: 'auth/login/flow', 'change-password': 'auth/change-password/flow', 'add-mfa': 'auth/add-mfa/flow' }[where]
      if (chance(0.05)) agent = pick(AGENTS)
      if (chance(0.05)) {
        person.jar.clear()
        steps.push([now, i, 'forget'])
      }
      flows++
    }
    events = []
    const response = (await http.request(`/auth/${where}`, {
      method: 'POST',
      body: JSON.stringify(real(body)),
      headers: {
        'content-type': 'application/json', ...(language && { 'accept-language': language }), ...(agent && { 'user-agent': agent }),
        ...(person.jar.size > 0 && { cookie: [...person.jar].map(([name, value]) => `${name}=${encodeURIComponent(value)}`).join('; ') }),
      },
    }))!
    const answer = JSON.parse((await response.text()) || 'null')
    for (const one of events as any[]) if (one[0] === 'message' && one[4]) one[4] = `@code${codes.push(one[4]) - 1}`
    const set2 = response.headers.getSetCookie().map(cookie)
    const cookies = set2.map(([name, value, rest]) => [name, met(value, name), rest])
    for (const [name, value] of set2) person.jar.set(name, value)
    const password = body.input as any
    // (who is locked out gives up in the end)
    failed = state?.form === 'LoginCredentialsForm' ? failed + 1 : 0
    if (failed > 5) break
    if (state) used = { token: state.token, where: state.where }
    const before = state
    state = undefined
    if (answer?.inputRequired) {
      const { payload, context } = answer.inputRequired
      const form = formNames.get(Object.keys(payload.type.props).join())!
      state = { token: answer.wfs, form, context, where }
      // (messages of the server; its forms have no use for them, but for those they name)
      const named = JSON.stringify(payload.type)
      for (const code of Object.keys(payload.$i18n ?? {})) {
        if ((code in AOOTH_MESSAGES || code in PASSWORD_POLICY_MESSAGES) && !named.includes(`\\"${code}\\"`)) delete payload.$i18n[code]
      }
      if (payload.$i18n && Object.keys(payload.$i18n).length === 0) delete payload.$i18n
      const type = JSON.stringify(payload)
      if (!payloads.has(type)) payloads.set(type, payloads.size)
      answer.inputRequired.payload = payloads.get(type)
    }
    // (a form that is asked for again has not changed the password)
    const passwords = before && password?.formData?.newPassword && ['SetPasswordForm', 'ChangePasswordForm'].includes(before.form)
    if (passwords && response.status < 400 && state?.form !== before!.form) {
      const stored = (await users.getUser(id)) as any
      if (stored.password.lastChanged === now) person.password = password.formData.newPassword
    }
    const row = named(await userTable.findOne({ filter: { id } } as never))
    const sessions = (await auth.listSessions(id)).length
    steps.push([now, i, 'request', where, language, agent, body, response.status, named(answer), cookies, named(events), sessions, ...(JSON.stringify(row) === seen ? [] : [row])])
    seen = JSON.stringify(row)
  }
}
json('cases.json', { settings, codes: CODES, secret: SECRET, secrets: SECRETS, dictionary: DICTIONARY, cases })
writeFileSync(path.join(args.out, 'steps.json'), `[\n${steps.map(one => JSON.stringify(one)).join(',\n')}\n]\n`)
writeFileSync(path.join(args.out, 'payloads.json'), `[\n${[...payloads.keys()].join(',\n')}\n]\n`)
for (const end of ['', '-wal', '-shm']) rmSync(`${file}${end}`, { force: true })
const kinds = new Map<string, number>()
for (const one of steps as any[]) {
  if (one[2] !== 'request') continue
  const answer = one[8]
  const kind = answer?.inputRequired ? `asks ${formNames.get(Object.keys(JSON.parse([...payloads.keys()][answer.inputRequired.payload]!).type.props).join())}` : `${one[7]} ${one[3]} ${answer?.code ?? answer?.message?.text ?? Object.keys(answer ?? {}).join()}`
  kinds.set(kind, (kinds.get(kind) ?? 0) + 1)
}
console.error(`${steps.length} steps\n${[...kinds].sort((a, b) => b[1] - a[1]).map(([kind, n]) => `${n} ${kind}`).join('\n')}`)
process.exit(0)
