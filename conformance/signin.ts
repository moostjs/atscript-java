/**
 * The golden sign-ins: random users, what random apps want of them, and what the workflows of
 * `@aooth/auth-moost` answer when they sign in, change how they do, have forgotten their password, sign up
 * or are invited. Also its forms and messages, for the Java library.
 *
 *   node conformance/signin.ts [--count <n>] [--seed <text>] [--out <dir>]
 */
import { copyFileSync, mkdirSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import arbacPlugin from '@aooth/arbac-moost/plugin'
import { AuthCredential, RateLimitStoreMemory } from '@aooth/auth'
import { CredentialStoreAtscriptDb } from '@aooth/auth/atscript-db'
import { AOOTH_HTTP_MESSAGES, AOOTH_MESSAGES, AuthController, authGuardInterceptor, AuthWorkflow, ConsentStore, createAuthEmailOutlet, WfTriggerProvider } from '@aooth/auth-moost'
import { generateTotpCode, hashRecoveryCode, PASSWORD_POLICY_MESSAGES, ppHasMinLength, ppHasNumber, UserService } from '@aooth/user'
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
import { b64, Device, unb64, UP } from './passkeys/device.ts'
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
  methods: ('sms' | 'email' | 'totp' | 'passkey')[]
  byPasskey: boolean
  offersPasskey: boolean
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
  link: boolean
  recovery: 'CODE' | 'LINK' | 'CHOICE'
  byFactor: boolean
  unlocks: boolean
  signsInRecovered: boolean
  signUps: boolean
  newUser: Record<string, unknown>
  /** null: the app offers none at an invitation */
  roles: string[] | null
  again: boolean
  returnsLink: boolean
  choosesName: boolean
  namesThemselves: boolean
  signsInInvited: boolean
  mayInvite: boolean
}
const settings = [
  { lockouts: 'ALIKE', attempts: 3, time: 60_000, minLength: 4, maxAge: 86_400_000, minAge: null as number | null, issuer: 'The App', sameBrowser: false, passkeys: true, recoveryCodes: true },
  { lockouts: 'HIDDEN', attempts: 2, time: 0, minLength: 0, maxAge: 0, minAge: 600_000, issuer: 'Shop & co', sameBrowser: true, recoveryCodes: true },
  { lockouts: 'TOLD', attempts: 0, time: 0, minLength: 6, maxAge: 0, minAge: null, issuer: 'App', sameBrowser: false, ownForm: true, passkeys: true },
]
const CODES = { length: 6, time: 300_000, resendAfter: 60_000, attempts: 3, wrong: 5, wrongOverall: 8, sent: 4, window: 3_600_000 }
const SECRET = 'the secret of the devices, long enough'
const SITE = { rpId: 'app.example', origins: ['https://app.example'] }
const DEVICES = Array.from({ length: 6 }, (_, i) => new Device(i % 2 ? -8 : -7))

let policy!: TPolicy
/** What the app was told, in the order it came. */
let events: unknown[] = []

const KINDS: Record<string, string> = { 'mfa-pincode': 'CODE', 'enroll-pincode': 'ADDRESS_CODE', 'new-device-notice': 'NEW_DEVICE',
  'recovery-pincode': 'RECOVERY_CODE', 'signup-pincode': 'SIGN_UP_CODE', 'invite-link': 'INVITATION', 'recovery.magicLink': 'RECOVERY_LINK', 'login.magicLink': 'LOGIN_LINK' }
const ALERTS: Record<string, string> = { 'passkey-added': 'PASSKEY_ADDED', 'recovery-code-used': 'RECOVERY_CODE_USED', 'recovery-codes-made': 'RECOVERY_CODES_MADE' }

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
  ...('passkeys' in set && { passkeys: { ...SITE, rpName: set.issuer } }),
  ...('recoveryCodes' in set && { recoveryCodes: true }),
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

// @ts-expect-error (it replaces a method that is private: `recoveryLeftAccountLocked`)
class SignIn extends AuthWorkflow {
  constructor(set = settings[0]!) {
    super({
      ...('ownForm' in set && { forms: { signup: types.get('OwnSignUpForm') as never } }),
      loginUrl: '/login', totpIssuer: set.issuer, lockoutDisclosure: ({ ALIKE: 'uniform', HIDDEN: 'generic', TOLD: 'reveal' } as const)[set.lockouts as 'ALIKE'],
      lockoutShadowStore: new RateLimitStoreMemory({ clock: { now: () => Date.now() } } as never),
      mfa: {
        pincodeLength: CODES.length, pincodeTtlMs: CODES.time, pincodeResendTimeoutMs: CODES.resendAfter, pincodeMaxAttempts: CODES.attempts,
        pincodeMaxFailures: CODES.wrong, pincodeFailureWindowMs: CODES.window, pincodeMaxFailuresGlobal: CODES.wrongOverall, pincodeMaxSendsGlobal: CODES.sent,
      },
    }, users, auth, consents)
  }
  override async deliver(message: any) {
    events.push(['message', KINDS[message.kind] ?? ALERTS[message.reason] ?? message.kind, message.channel, message.recipient, message.code ?? null, message.expiresInMs ?? null, message.url ?? null, message.deviceLabel ?? message.context?.name ?? null, message.context?.left ?? null])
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
  override resolvePasskeyOffer() {
    return policy.offersPasskey
  }
  override async resolveRiskStepUp() {
    return policy.stepUp ? { require: true, reason: policy.stepUp } : { require: false }
  }
  override resolveSessionPolicy() {
    return policy.limit ? { concurrencyLimit: { max: policy.limit.most, onLimit: policy.limit.refuses ? 'reject' : 'kickPrompt' } } as never : {}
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
      forgotPassword: policy.recoveryUrl !== null, signup: policy.signupUrl !== null, magicLink: policy.link, passkey: policy.byPasskey, magicLinkSameBrowser: settings[current]!.sameBrowser, ssoProviders: [],
      recoveryUrl: policy.recoveryUrl ?? '', signupUrl: policy.signupUrl ?? '',
    }
  }
  override resolveRecoveryDeliveryMode() {
    return ({ CODE: 'otp', LINK: 'magicLink', CHOICE: 'choice' } as const)[policy.recovery]
  }
  override resolveRecoveryDeliverySource() {
    return policy.byFactor ? 'registered' as const : 'typed' as const
  }
  override resolveLockout(ctx: any) {
    return { mode: !ctx.recoveryDelivery ? 'temporary' : policy.unlocks ? 'self-service' : 'admin-only' } as const
  }
  override resolveSignupPolicy() {
    return { allowSignup: policy.signUps, collectUsername: policy.namesThemselves } as never
  }
  override prepareUser() {
    return policy.newUser
  }
  override async resolveInvitePermission() {
    return policy.mayInvite
  }
  override duplicateInviteCheck(input: any) {
    return input.existingUser?.account?.pendingInvitation && !input.resend && !policy.again ? 'reject' as const : super.duplicateInviteCheck(input)
  }
  override resolveAccept() {
    return { loginUrl: '/login', showConfirmation: true } as never
  }
  // (a lock with an end is over by itself: nobody has to be asked)
  async recoveryLeftAccountLocked(ctx: any) {
    const { account } = (await users.getUser(ctx.subject)) as any
    return account.locked && !account.lockEnds
  }
  override afterPasswordReset(ctx: any) {
    events.push(['afterRecovery', ctx.subject])
  }
  override afterSignup(ctx: any) {
    events.push(['afterSignUp', ctx.subject])
  }
  override afterInvitationAccepted(ctx: any) {
    events.push(['afterInvitation', ctx.subject])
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
Object.defineProperty(signIn, 'opts', { get: () => ({
  ...options[current], autoLoginOnInvite: policy.signsInInvited, autoLoginOnRecover: policy.signsInRecovered, inviteDelivery: policy.returnsLink ? 'return-link' : 'deliver',
  inviteUsername: policy.choosesName ? 'choose' : 'email', inviteLinkUrl: (token: string) => `https://app.example/INVITATION?wfs=${token}`,
}) })

// (an app that offers no roles does not have the method)
Object.defineProperty(signIn, 'getAvailableRoles', { get: () => policy.roles ? () => policy.roles : (AuthWorkflow.prototype as any).getAvailableRoles })

const app = new Moost({ diagnostics: { paramTypes: 'off' } } as never)
const http = new MoostHttp()
app.adapter(http)
const wf = new MoostWf()
app.adapter(wf)
class Trigger extends WfTriggerProvider {
  constructor(...all: ConstructorParameters<typeof WfTriggerProvider>) {
    super(...all)
    this.outlets.push(createAuthEmailOutlet({
      buildMagicLinkUrl: (kind: string, token: string) => `https://app.example/${KINDS[kind]}?wfs=${token}`,
      magicLinkTtlMs: () => 0,
      emailSender: { send: async (mail: any) => void events.push(['message', KINDS[mail.kind], 'email', mail.recipient, null, mail.expiresAt - now, mail.url, mail.deviceLabel ?? null, null]) },
    } as never))
  }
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
let people: string[] = []
const SECRETS = ['GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ', 'JBSWY3DPEHPK3PXP']
const REST = /^(\$scrypt\$.*|[0-9a-f]{64}\.[0-9a-f]{64})$/
const ID = /^(?!00000000)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/
// (the codes of the first list, and those of a list an administrator gives)
const RECOVERY = Array.from({ length: 8 }, (_, i) => `0000-000${i}-ABCD-EFGH`)
/** The code a stored hash is of. */
const recoveryName = (hash: string) => {
  for (const [name, value] of values) if (name.startsWith('@recovery')) for (const id of people) if (id && hashRecoveryCode(id, value) === hash) return name
  return '#'
}
function named(value: unknown, key = ''): unknown {
  if (Array.isArray(value) && key === 'list') return value.map(one => met(one as string, 'recovery'))
  if (Array.isArray(value) && key === 'recoveryCodes') return value.map(one => recoveryName(one as string))
  if (typeof value === 'string') {
    if (value === '') return value
    if (key === 'wfs') return met(value, 'state')
    if (key === 'secret') return met(value, 'secret')
    if (key === 'challenge') return met(value, 'challenge')
    if (key === 'id' && value.length === 48 && /^[0-9a-f-]{36}$/.test(unb64(value).toString())) return `@handle:${named(unb64(value).toString())}`
    if (key === 'uri') return value.replace(/secret=([A-Z2-7]+)/, (_, secret) => `secret=${met(secret, 'secret')}`)
    if (key === 'inviteNonce') return met(value, 'nonce')
    if (/^https:.*\?wfs=/.test(value)) return value.replace(/wfs=(.+)$/, (_, token) => `wfs=${met(token, 'state')}`)
    if (names.has(value)) return names.get(value)
    // (an address in capitals is another user's, for this database)
    if (ID.test(value)) return met(value, 'user')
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
formNames.set(Object.keys((serializeAnnotatedType(types.get('OwnSignUpForm') as never) as any).type.props).join(), 'OwnSignUpForm')
const payloads = new Map<string, number>()
const PASSWORDS = ['pass1', 'pass22', 'word 333', 'abc', 'abcdefgh', 'longer99']

/** A user; the second one of a case is not there at first. */
interface TPerson { id: string; name: string; password: string; email: string; phone: string }

const policyOf = (person: TPerson): TPolicy => {
  const methods = [...pick([['sms', 'email', 'totp'], ['totp'], ['email'], ['sms', 'totp'], ['email', 'totp'], ['email', 'sms']])] as TPolicy['methods']
  const passkeys = 'passkeys' in settings[current]!
  if (passkeys && chance(0.75)) methods.push('passkey')
  if (passkeys && chance(0.1)) methods.splice(0, methods.length, 'passkey')
  const consent = chance(0.25)
  const trust = pick(['NO', 'ASK', 'ASK', 'ALWAYS']) as TPolicy['trust']
  return {
    need: pick(['NONE', 'OFFERED', 'OFFERED', 'OFFERED', 'REQUIRED', 'REQUIRED', 'REQUIRED']), methods, trust,
    byPasskey: chance(0.8), offersPasskey: chance(0.5), needsEmail: chance(0.2), needsPhone: chance(0.15), addresses: { ...(chance(0.12) && { email: ` ${person.email.toUpperCase()} ` }), ...(chance(0.08) && { sms: '+31 (6) 1234-5678' }) },
    known: chance(0.1), fields: { ...(chance(0.3) && { email: 'email' }), ...(chance(0.3) && { sms: 'phone' }) }, fixed: chance(0.15) ? [pick(methods)] : [],
    stepUp: chance(0.25) ? 'unusual' : null,
    consents: consent ? [{ id: 'terms', text: 'The [terms](/terms)', required: 'You must agree', version: '2' }, ...(chance(0.5) ? [{ id: 'news', text: 'News' }] : [])] : [],
    limit: chance(0.2) ? { most: pick([1, 2]), refuses: chance(0.3) } : null, tellsNew: chance(0.4), goesTo: chance(0.15) ? '/home' : null,
    disclosure: chance(0.2) ? 'We send you codes' : null, asksFirst: chance(0.6), endsOthers: chance(0.6),
    recoveryUrl: chance(0.7) ? '/recover' : null, signupUrl: chance(0.5) ? '/signup' : null,
    link: chance(0.5), recovery: pick(['CODE', 'CODE', 'LINK', 'CHOICE']), byFactor: chance(0.25), unlocks: chance(0.4), signsInRecovered: chance(0.5), signUps: chance(0.9),
    newUser: { ...(chance(0.3) && { phone: person.phone.replace('+31', '+32') }), ...(chance(0.3) && { roles: ['viewer'] }) }, roles: pick([null, [], ['editor'], ['admin', 'editor'], ['viewer', 'editor']]), again: chance(0.7), returnsLink: chance(0.25),
    choosesName: chance(0.35), namesThemselves: chance(0.5), signsInInvited: chance(0.7), mayInvite: chance(0.95),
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
/** What a device answers: a new passkey or a sign-in, right or not. */
const played = (kind: 'add' | 'get', device: number, how: string, challenge: string, userId: string): string => {
  const tweaks = { rpId: SITE.rpId, origin: how === 'origin' ? 'https://other.example' : SITE.origins[0]!, ...(how === 'unverified' && { flags: UP | (kind === 'add' ? 64 : 0) }) }
  const one = DEVICES[device]!
  return JSON.stringify(kind === 'add' ? one.create(challenge, userId, tweaks) : one.get(challenge, { ...tweaks, userHandle: how === 'silent' ? null : b64(userId) }))
}
/** What stands for a value in a request, as this server has it. */
const real = (value: unknown): unknown => {
  if (typeof value === 'string') {
    const passkey = /^@passkey:(add|get):(\d):(\w+):(@challenge\d+|none):(\d)$/.exec(value)
    if (passkey) return played(passkey[1] as 'add', Number(passkey[2]), passkey[3]!, values.get(passkey[4]!) ?? 'none', people[Number(passkey[5])]!)
    // (capitals, dashes and letters that look like digits do not matter)
    if (value.startsWith('@loose')) return values.get(`@recovery${value.slice(6)}`)!.toLowerCase().replaceAll('-', ' ').replaceAll('0', 'o')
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

/** A passkey as the form gets it: mostly one the user has, or has not when it is a new one. */
async function passkey(kind: 'add' | 'get', told: any, person: TPerson, silent: boolean): Promise<Record<string, unknown>> {
  const row = ((await userTable.findOne({ filter: { id: person.id } } as never)) as any)?.passkeys ?? []
  const all = DEVICES.map((_, i) => i)
  const fits = all.filter(i => row.some((one: any) => one.id === DEVICES[i]!.id) === (kind === 'get'))
  const device = fits.length > 0 && chance(0.93) ? pick(fits) : pick(all)
  const how = pick(['right', 'right', 'right', 'right', 'right', 'right', 'right', 'origin', 'unverified', ...(silent ? ['silent', 'silent', 'silent'] : [])])
  const asked = told.passkey?.options?.challenge
  const challenge = asked && chance(0.95) ? names.get(asked)! : pick(['none', names.get(asked) ?? 'none'])
  if (chance(0.03)) return { action: 'passkey', ...(chance(0.5) && { formData: {} }) }
  return { ...(chance(0.95) && { action: 'passkey' }), formData: { passkey: `@passkey:${kind}:${device}:${how}:${challenge}:${person.id === people[0] ? 0 : 1}`, ...(silent && chance(0.95) && { rememberDevice: chance(0.6) }), ...(kind === 'add' && chance(0.6) && { name: pick(['My phone', '  key ', '', 'x'.repeat(65)]) }) } }
}

/** A recovery code: mostly one that is good. */
async function recovery(person: TPerson): Promise<string> {
  const row = ((await userTable.findOne({ filter: { id: person.id } } as never)) as any)?.recoveryCodes ?? []
  const all = [...values].filter(([name]) => name.startsWith('@recovery'))
  const good = all.filter(([, value]) => row.includes(hashRecoveryCode(person.id, value))).map(([name]) => name)
  const name = good.length > 0 && chance(0.8) ? pick(good) : pick([...all.map(([name]) => name), '0000-0000', ' '])
  return name.startsWith('@') && chance(0.2) ? name.replace('@recovery', '@loose') : name
}

async function input(form: string, context: any, person: TPerson, other: TPerson): Promise<Record<string, unknown>> {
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
  // (what was sent for another form is no click)
  const clicked = () => ({ formData: chance(0.9) ? { confirmed: 'yes' } : pick([{}, { confirmed: 'no' }, { code: '000000' }]) })
  const leave = ['cancel', 'skip', 'useDifferentMethod']
  if (['PincodeForm', 'MfaCodeForm', 'PasskeyCheckForm', 'Select2faForm', 'StepUpConfirmForm'].includes(form) && chance(told.recoveryCodes?.available ? 0.3 : 0.01)) return act('useRecoveryCode')
  switch (form) {
    case 'MagicLinkRequestForm':
      return send({ identifier: pick([person.name, person.email, ` ${person.email.toUpperCase()} `, other.email, 'nobody']) })
    case 'MagicLinkConfirmForm':
      return clicked()
    case 'EmailIdentifierForm':
      if (chance(0.04)) return act('backToLogin')
      return send({ email: chance(0.8) ? pick([person.email, person.email.toUpperCase()]) : pick(['nobody@example.com', person.name, other.email]) })
    case 'RecoveryModeSelectForm':
      return send({ mode: pick(['magicLink', 'magicLink', 'otp', 'otp', 'other']) })
    case 'SignupForm':
    case 'SignupUsernameForm':
    case 'OwnSignUpForm': {
      if (chance(0.04)) return act('backToLogin')
      const email = chance(0.8) ? other.email : pick([person.email, 'not one', other.email.toUpperCase()])
      if (form === 'SignupForm') return send({ email })
      const username = chance(0.65) ? `chosen.${person.name}`
        : pick([person.name, person.name.toUpperCase(), 'a b', 'x@y.example', email, email.toUpperCase(), '  ', '+31612345678', person.phone.slice(1), `\uFF21na.${person.name} `])
      return send({ email, username })
    }
    case 'InviteForm': {
      const formData = {
        email: chance(0.85) ? other.email : pick([person.email, 'not one', other.email.toUpperCase()]),
        roles: chance(0.9) && policy.roles?.length ? pick([[], policy.roles, [policy.roles[0]]]) : pick([[], [], ['other']]),
      }
      return chance(0.2) ? act('resend', formData) : send(formData)
    }
    case 'InviteChooseUsernameForm':
      return send({ username: chance(0.7) ? `chosen.${person.name.split('@')[0]}` : pick([person.name, 'a b', 'x@y.example', other.email, '  ', `\uFF21na.${person.name} `]) })
    case 'LoginCredentialsForm': {
      if ((told.passkey || chance(0.02)) && chance(0.35)) return passkey('get', told, person, false)
      if (told.altActions?.magicLink && chance(0.25)) return act('magicLink')
      const username = chance(0.04) ? pick(['nobody', 'Nobody ', 'someone']) : pick([person.name, person.name, person.email, ` ${person.name.toUpperCase()} `])
      if (told.altActions?.forgotPassword && chance(0.03)) return act('forgotPassword', { username: `${username} & co`, ...(chance(0.7) && { password: '' }) })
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
    case 'PasskeyCheckForm':
      if (chance(0.1)) return act(pick(['useDifferentMethod', 'cancel']))
      return passkey('get', told, person, true)
    case 'RecoveryCodeForm':
      if (chance(0.08)) return act(pick(['useDifferentMethod', 'cancel']))
      return send({ code: await recovery(person) })
    case 'SaveRecoveryCodesForm':
      if (chance(0.1)) return act('cancel')
      return clicked()
    case 'EnrollPasskeyForm':
      if (chance(0.15)) return act(pick(leave))
      return passkey('add', told, person, false)
    case 'OfferPasskeyForm':
      if (chance(0.3)) return act('skip')
      return passkey('add', told, person, false)
    case 'Select2faForm':
      return send({ methodName: chance(0.95) ? pick((told.mfa?.enrolledMethods ?? [{ methodName: 'totp' }]) as any[]).methodName : 'other', saveAsDefault: false })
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
      const all = [...(told.manage?.candidates ?? []).map((one: string) => `add:${one}`), ...has.flatMap((one: string) => [`replace:${one}`, `remove:${one}`]), ...(told.manage?.passkeys ?? []).flatMap((one: any) => [`remove:passkey:${one.id}`, `remove:passkey:${one.id}`]), ...(told.manage?.recoveryCodes !== undefined ? ['recovery-codes'] : [])]
      return send({ operation: chance(0.92) && all.length > 0 ? pick(all) : pick(['add:totp', 'remove:sms', 'x', 'replace:', 'add', 'remove:passkey:none', 'recovery-codes']) })
    }
    case 'PasswordReauthForm':
      if (chance(0.08)) return act('cancel')
      return send({ password: chance(0.8) ? person.password : 'wrong' })
    case 'StepUpConfirmForm':
    case 'RemoveMfaConfirmForm':
      if (chance(0.12)) return act(pick(['cancel', 'useDifferentMethod']))
      return clicked()
    default:
      return clicked()
  }
}

/** The second user of a case has an id of its own once there. */
async function meet(person: TPerson, other: TPerson) {
  const row = ((other.id && (await userTable.findOne({ filter: { id: other.id } } as never))) || (await userTable.findOne({ filter: { id: { $ne: person.id }, $or: [{ username: { $in: [other.name, other.name.toUpperCase()] } }, { email: { $in: [other.name, other.name.toUpperCase()] } }] } } as never))) as any
  other.id = row?.id ?? ''
  if (row) met(row.id, 'user')
}

async function signedInAs(jar: Map<string, string>): Promise<string | undefined> {
  return ((await auth.validate(jar.get('aooth_session') ?? 'none')) as any)?.userId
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
const AGENTS = [
  'Mozilla/5.0 (Windows NT 10.0) Gecko Firefox/140.0', 'Mozilla/5.0 (Macintosh; Mac OS X) Chrome/140 Safari/537', 'curl', null,
  'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) CriOS/124.0 Mobile/15E148 Safari/604.1',
  'Mozilla/5.0 (iPad; CPU OS 17_4 like Mac OS X) FxiOS/125.0 Mobile/15E148 Safari/605.1.15',
  'Mozilla/5.0 (Linux; Android 10; K) SamsungBrowser/25.0 Chrome/121.0.0.0 Mobile Safari/537.36',
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0.0.0 Safari/537.36 OPR/110.0.0.0',
  'Mozilla/5.0 (Linux; Android 10; K) Chrome/124.0.0.0 Mobile Safari/537.36 EdgA/124.0.0.0',
]

for (let i = 0; i < Number(args.count); i++) {
  const at = Math.floor(next() * settings.length)
  current = at
  // (each case has its own names: after a difference the others can still be compared)
  names.clear()
  values.clear()
  codes.length = 0
  for (const kind of Object.keys(counts)) delete counts[kind]
  for (const secret of SECRETS) met(secret, 'secret')
  for (const one of RECOVERY) met(one, 'recovery')
  now += 200_000_000
  const id = `00000000-0000-4000-8000-${String(i + 1).padStart(12, '0')}`
  const person: TPerson = { id, name: `user${i}`, password: 'pass1', email: `user${i}@example.com`, phone: '+31612345678' }
  const other: TPerson = { id: '', name: `new${i}@example.com`, password: 'pass1', email: `new${i}@example.com`, phone: '+31687654321' }
  people = [id]
  const jars = [new Map<string, string>(), new Map<string, string>()]
  policy = policyOf(person)
  const factors: any[] = []
  if (chance(0.35)) factors.push({ name: 'totp', confirmed: chance(0.9), value: pick(SECRETS) })
  if (chance(0.35)) factors.push({ name: 'email', confirmed: chance(0.9), value: chance(0.8) ? person.email : `other.${person.email}` })
  if (chance(0.25)) factors.push({ name: 'sms', confirmed: chance(0.9), value: person.phone })
  const confirmed = factors.filter(one => one.confirmed)
  const passkeys = 'passkeys' in settings[at]! && chance(0.35) ? DEVICES.slice(0, pick([1, 1, 2])).map((one, n) => one.stored(now - 1000, `Key ${n}`)) : []
  if (passkeys.length > 0 && chance(0.3)) confirmed.push({ name: 'passkey' })
  await users.createUser(person.name, chance(0.93) ? person.password : undefined, {
    id, ...(chance(0.8) && { email: person.email }), ...(chance(0.08) && { phone: chance(0.5) ? `+3160000${i}` : person.phone.slice(1) }),
  })
  // (or they signed up, and did not come to the end)
  if (chance(0.9)) await users.activateAccount(id)
  else if (chance(0.7)) await users.update(id, { account: { pendingSignup: true } } as never)
  await users.update(id, {
    mfa: { methods: factors, defaultMethod: confirmed.length > 0 && chance(0.6) ? pick(confirmed).name : '', autoSend: false },
    ...(chance(0.5) && { account: { lastLogin: now - 1000 } }),
    ...(passkeys.length > 0 && { passkeys }),
    ...('recoveryCodes' in settings[at]! && (factors.some(one => one.confirmed) || passkeys.length > 0) && chance(0.7) && { recoveryCodes: RECOVERY.slice(0, pick([1, 3, 4, 4])).map(one => hashRecoveryCode(id, one)) }),
    password: { lastChanged: now - (chance(0.85) ? 50_000_000 : 90_000_000), ...(chance(0.2) && { isInitial: true }) },
  } as never)
  cases.push({ set: at, policy, user: await userTable.findOne({ filter: { id } } as never) })
  const language = chance(0.25) ? 'de' : null
  let agent = pick(AGENTS)
  let state: { token: string; form: string | null; context: any; where: string; browser: number; who: TPerson } | undefined
  let used: { token: string; where: string; browser: number } | undefined
  const links: { token: string; kind: string; to: string; at: number }[] = []
  // (what most of the workflows are)
  const focus = pick(['login', 'login', 'login', 'recovery', 'recovery', 'signup', 'signup', 'signup', 'invite', 'invite', 'invite'])
  // (there, the app has to keep the address)
  if (policy.choosesName || policy.namesThemselves) policy.newUser = { ...policy.newUser, email: other.email }
  if (focus === 'invite') {
    await users.activateAccount(id)
    jars[0]!.set('aooth_session', ((await auth.issue(id, {} as never)) as any).accessToken)
    steps.push([now, i, 'activate', 0], [now, i, 'signIn', 0])
  }
  let flows = 0
  let revoked = false
  let failed = 0
  let flow = ''
  let seen = ''
  for (let k = 0; k < 45 && flows < 6; k++) {
    now += Math.floor(next() * 8000)
    if (chance(0.08)) now += 61_000
    if (chance(0.01)) now += 301_000
    if (chance(0.03)) {
      const who = other.id && chance(0.5) ? 1 : 0
      const target = who === 1 ? other : person
      const op = pick(['lock', 'unlock', 'deactivate', 'activate', 'setPassword', 'removeFactor', 'addFactor', 'endSessions', 'revokeInvitation', ...('passkeys' in settings[at]! ? ['removePasskey'] : []), ...('recoveryCodes' in settings[at]! ? ['saveCodes'] : [])])
      const given: unknown[] = op === 'setPassword' ? ['pass77'] : op === 'removeFactor' ? [pick(['totp', 'email', 'sms'])] : op === 'addFactor' ? ['totp', SECRETS[1]] : op === 'removePasskey' ? [DEVICES[0]!.id] : []
      if (op === 'lock') await users.lockAccount(target.id, 'because', 0)
      if (op === 'unlock') await users.unlockAccount(target.id)
      if (op === 'deactivate') await users.deactivateAccount(target.id)
      if (op === 'activate') await users.activateAccount(target.id)
      if (op === 'removeFactor') await users.removeMfaMethod(target.id, given[0] as string)
      if (op === 'addFactor') await users.addMfaMethod(target.id, { name: 'totp', confirmed: true, value: SECRETS[1]! })
      if (op === 'removePasskey') await users.removePasskey(target.id, given[0] as string, { hasOtherSignIn: true })
      // (refused without a second factor)
      if (op === 'saveCodes') await users.createRecoveryCodes(target.id, { codes: RECOVERY.slice(4) }).catch(() => undefined)
      if (op === 'endSessions') await auth.revokeAllForUser(target.id)
      if (op === 'revokeInvitation') revoked = (await users.revokeInvitation(target.id), true)
      if (op === 'setPassword') {
        await users.setPassword(target.id, 'pass77').then(() => (target.password = 'pass77'), () => undefined)
      }
      steps.push([now, i, op, who, ...given])
      await meet(person, other)
    }
    // (someone else has the name before the code is typed)
    if (state?.form === 'PincodeForm' && flow.includes('signup') && policy.namesThemselves && !person.name.startsWith('chosen.') && chance(0.2)) {
      const name = `chosen.${person.name}`
      if (!(await userTable.findOne({ filter: { username: name } } as never))) {
        await users.update(id, { username: name } as never)
        steps.push([now, i, 'rename', 0, name])
        person.name = name
      }
    }
    if (focus === 'invite' && chance(0.9) && !(await signedInAs(jars[0]!))) {
      jars[0]!.set('aooth_session', ((await auth.issue(id, {} as never)) as any).accessToken)
      steps.push([now, i, 'signIn', 0])
    }
    let where = 'trigger'
    let browser = state?.browser ?? (chance(0.9) ? 0 : 1)
    let who = state?.who ?? person
    const body: Record<string, unknown> = {}
    const link = !state && links.length > 0 && chance(0.7) ? (chance(0.8) ? links.at(-1)! : pick(links)) : undefined
    // (a link does not live as long as time here)
    if (link && (link.kind === 'INVITATION' || now - link.at <= 800_000)) {
      who = link.kind === 'INVITATION' ? other : link.to === person.email || link.to.includes(person.name) ? person : other
      browser = chance(link.kind === 'INVITATION' ? 0.1 : 0.8) ? 0 : 1
      body.wfs = met(link.token, 'state')
      if (chance(0.03)) body.input = { formData: {} }
    } else if (state && chance(0.97)) {
      where = state.where
      body.wfs = names.get(state.token)
      if (state.form && chance(0.98)) {
        if (state.form === 'LoginCredentialsForm') who = other.id && chance(0.4) ? other : person
        body.input = await input(state.form, state.context, who, who === person ? other : person)
      }
    } else if (used && chance(0.3)) {
      ;({ where, browser } = used)
      body.wfs = names.get(used.token)
      body.input = { formData: {} }
    } else {
      const signedIn = jars[browser]!.has('aooth_session')
      const wanted = signedIn
        ? focus === 'invite' && browser === 0 && chance(0.75) ? 'invite' : pick(['login', 'change-password', 'add-mfa', 'add-mfa'])
        : chance(0.02) ? 'add-mfa' : chance(0.6) && focus !== 'invite' ? focus : 'login'
      where = wanted === 'change-password' || wanted === 'add-mfa' ? wanted : 'trigger'
      if (wanted === 'recovery' && chance(0.2)) where += `?username=${pick(['', encodeURIComponent(`${person.name} & co`)])}`
      body.wfid = flow = wanted === 'invite' ? 'auth/invite/start' : `auth/${wanted}/flow`
      // (the menu left out, and what cannot be done)
      if (wanted === 'add-mfa' && chance(0.5)) {
        const kind = () => pick(['totp', 'email', 'sms', 'passkey'])
        body.input = { formData: { operation: pick<unknown>([`add:${kind()}`, `add:${kind()}`, `replace:${kind()}`, `remove:${kind()}`, `remove:passkey:${DEVICES[pick([0, 1])]!.id}`, 'recovery-codes', pick<unknown>(['x', '', 'add', 'remove:passkey:none', 7, ['add:totp']])]) } }
      }
      if (chance(0.05)) agent = pick(AGENTS)
      if (chance(0.05) && focus !== 'invite') {
        jars[browser]!.clear()
        steps.push([now, i, 'forget', browser])
      }
      flows++
      who = person
    }
    events = []
    const jar = jars[browser]!
    const response = (await http.request(`/auth/${where}`, {
      method: 'POST',
      body: JSON.stringify(real(body)),
      headers: {
        'content-type': 'application/json', ...(language && { 'accept-language': language }), ...(agent && { 'user-agent': agent }),
        ...(jar.size > 0 && { cookie: [...jar].map(([name, value]) => `${name}=${encodeURIComponent(value)}`).join('; ') }),
      },
    }))!
    if (response.status === 500) throw new Error(await response.text())
    // (in Java the token is still good then)
    if (response.status === 429) {
      used = undefined
      for (let n = links.length - 1; n >= 0; n--) if (link === links[n] || links[n]!.token === (real(body) as any).wfs) links.splice(n, 1)
    }
    const answer = JSON.parse((await response.text()) || 'null')
    await meet(person, other)
    people = [person.id, other.id]
    // (there, who was invited and is not any more learns it one step later)
    if (revoked && !other.id && answer?.inputRequired?.payload.type.props.confirmPassword === undefined && answer?.inputRequired?.context?.public?.mfaEnroll?.secret) break
    for (const one of events as any[]) {
      if (one[0] !== 'message') continue
      if (one[4]) one[4] = `@code${codes.push(one[4]) - 1}`
      if (one[6]) links.push({ token: one[6].split('wfs=')[1], kind: one[1], to: one[3], at: now })
    }
    if (answer?.data?.inviteLink) links.push({ token: answer.data.inviteLink.split('wfs=')[1], kind: 'INVITATION', to: other.email, at: now })
    const told = named(events)
    const set2 = response.headers.getSetCookie().map(cookie)
    const cookies = set2.map(([name, value, rest]) => [name, met(value, name), rest])
    for (const [name, value] of set2) jar.set(name, value)
    const sent = body.input as any
    // (who is locked out gives up in the end)
    failed = state?.form === 'LoginCredentialsForm' ? failed + 1 : 0
    if (failed > 5) break
    if (state && response.status !== 429) used = { token: state.token, where: state.where, browser: state.browser }
    const before = state
    state = undefined
    if (answer?.inputRequired) {
      const { payload, context } = answer.inputRequired
      const known = formNames.get(Object.keys(payload.type.props).join())!
      // (these have the same field)
      const form = known === 'OfferPasskeyForm' || known === 'PasskeyCheckForm' ? (context.public.passkey.kind === 'add' ? 'OfferPasskeyForm' : 'PasskeyCheckForm') : known === 'SignupForm' || known === 'EmailIdentifierForm' ? (flow.includes('signup') ? 'SignupForm' : 'EmailIdentifierForm') : known
      state = { token: answer.wfs, form, context, where: where.split('?')[0]!, browser, who }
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
    if (before && sent?.formData?.newPassword && ['SetPasswordForm', 'ChangePasswordForm'].includes(before.form!) && response.status < 400 && (state as any)?.form !== before.form) {
      for (const one of [person, other]) {
        const stored = one.id && ((await userTable.findOne({ filter: { id: one.id } } as never)) as any)
        if (stored && stored.password.lastChanged === now) one.password = sent.formData.newPassword
      }
    }
    const answered = named(answer)
    const rows = []
    for (const one of [person, other]) {
      const row = one.id ? (named(await userTable.findOne({ filter: { id: one.id } } as never)) as any) : null
      // (a new user takes two writes there)
      if (row) delete row.version
      rows.push(row)
    }
    const sessions = [(await auth.listSessions(id)).length, other.id ? (await auth.listSessions(other.id)).length : 0]
    const now2 = JSON.stringify(rows)
    steps.push([now, i, 'request', where, language, agent, body, response.status, answered, cookies, told, sessions, browser, ...(now2 === seen ? [] : [rows])])
    seen = now2
  }
  // (what a user has is in the way of others, and not all that was done here is recorded)
  for (const [who, one] of [person, other].entries()) {
    if (!one.id || !(await userTable.findOne({ filter: { id: one.id } } as never))) continue
    await userTable.deleteMany({ id: one.id } as never)
    steps.push([now, i, 'remove', who])
  }
}
json('cases.json', { settings, codes: CODES, secret: SECRET, secrets: SECRETS, recovery: RECOVERY, dictionary: DICTIONARY, devices: DEVICES.map(one => ({ ...one.stored(0, ''), privateKey: one.privateKey })), cases })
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
