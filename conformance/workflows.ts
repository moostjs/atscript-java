/**
 * The golden workflows: random ones, and what `@atscript/moost-wf` answers to random requests for them.
 * Also the texts of its forms and finish screens, for the Java library.
 *
 *   node conformance/workflows.ts [--count <n>] [--seed <text>] [--out <dir>]
 */
import { copyFileSync, mkdirSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { syncSchema } from '@atscript/db/sync'
import { abortWf, createAsHttpOutlet, finishWf, handleAsOutletRequest, useAtscriptWf, WfInput } from '@atscript/moost-wf'
import wfPlugin from '@atscript/moost-wf/plugin'
import { AsWfStateRecord, AsWfStore } from '@atscript/moost-wf/store'
import { AS_UI_MESSAGES } from '@atscript/ui/messages'
import uiPlugin from '@atscript/ui/plugin'
import { serializeAnnotatedType, VALIDATOR_MESSAGES } from '@atscript/typescript/utils'
import uiFnsPlugin from '@atscript/ui-fns/plugin'
import { HttpError, MoostHttp, Post } from '@moostjs/event-http'
import {
  createEmailOutlet, EncapsulatedStateStrategy, HandleStateStrategy, MoostWf, outlet, outletEmail, outletHttp, renewStateToken, Step, swapStrategy,
  useWfState, Workflow, WorkflowSchema,
} from '@moostjs/event-wf'
import { Controller, Moost, setTranslator } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import { random } from './payloads.ts'
import { driverOf, openTables, uniquesAsNow } from './space.ts'

const { values: args } = parseArgs({
  options: {
    count: { type: 'string', default: '2000' },
    seed: { type: 'string', default: 'workflows' },
    out: { type: 'string', default: path.join(import.meta.dirname, 'golden/workflows') },
  },
})
process.stderr.write = (() => true) as never
mkdirSync(args.out, { recursive: true })
const next = random(args.seed)
const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
const chance = (of: number) => next() < of
const json = (name: string, value: unknown) => writeFileSync(path.join(args.out, name), `${JSON.stringify(value)}\n`)

writeFileSync(
  path.join(import.meta.dirname, '../workflow/src/main/resources/dev/atscript/workflow/messages.json'),
  `${JSON.stringify(AS_UI_MESSAGES, undefined, 1)}\n`
)

const file = path.join(args.out, 'work.db')
const driver = driverOf(`sqlite:${file}`)
const { models, space, runtime, refused } = await openTables(path.join(import.meta.dirname, 'workflows'), driver, undefined, [uiPlugin(), uiFnsPlugin(), wfPlugin()] as never)
if (refused.length > 0) throw new Error(refused.join('\n'))
const types = models.get('forms.as')!

// ── The rows of workflows that wait are those of the package ─────────────────

const plain = (of: any, only?: object) => {
  const { props } = (serializeAnnotatedType(of, { ignoreAnnotations: ['ui.table.exclude'] }) as any).type
  return uniquesAsNow(JSON.stringify(Object.fromEntries(Object.entries(props).filter(([name]) => !only || name in only))))
}
const theirs = (serializeAnnotatedType(AsWfStateRecord as never) as any).type.props
if (plain(AsWfStateRecord) !== plain(types.get('StateRow'), theirs)) {
  console.log(`packages/java/models/workflow-states.as is not the model of @atscript/moost-wf\n${plain(AsWfStateRecord)}\n${plain(types.get('StateRow'), theirs)}`)
  process.exit(1)
}

await syncSchema(space, [types.get('StateRow')!, types.get('RoleRow')!] as never)
;(driver as any).exec('PRAGMA wal_checkpoint(TRUNCATE)')
copyFileSync(file, path.join(args.out, 'states.db'))
json('graph.json', dumpGraph(models, runtime))

// ── Workflows, as data ───────────────────────────────────────────────────────
// (the test of Java reads the same: WorkflowsTest)

type TCondition = [string, ...unknown[]]
type TItem = string | { id?: string; condition?: TCondition; while?: TCondition; break?: TCondition; continue?: TCondition; steps?: TItem[]; maxRounds?: number }
type TOp = [string, ...any[]]

const FORMS = ['NameForm', 'ActionForm', 'DraftForm', 'OrderForm']
const condition = (): TCondition => pick<() => TCondition>([() => ['below', 'n', 1 + Math.floor(next() * 4)], () => ['has', pick(['NameForm', 'flag', 'mailed'])], () => ['not', pick(['NameForm', 'flag', 'mailed'])], () => ['yes'], () => ['no']])()

const finish = (): TOp =>
  pick<() => TOp>([
    () => ['finish', { data: { text: 'Done', n: 1.5, list: [1, null] }, message: { level: pick(['info', 'success', 'warn', 'error']), text: 'All done' } }],
    () => ['finish', { message: { level: 'success', text: 'Saved' }, next: { trigger: 'immediate', action: { type: 'redirect', target: '/home', reason: 'done' } } }],
    () => ['finish', { next: { trigger: 'auto', timeoutMs: 3000, action: { type: 'reload' }, skipButton: { label: 'Go now', ...(chance(0.5) ? { behavior: 'cancel' } : {}) } } }],
    () => ['finish', { next: { trigger: 'manual', primary: { label: 'Home', action: { type: 'redirect', target: '/' } }, options: [{ label: 'Stay here', action: { type: 'dismiss' } }] } }],
    () => ['finish', { next: { trigger: 'manual', options: [{ label: 'Home', action: { type: 'redirect', target: '/' } }] } }],
    () => ['finish', {}],
    () => ['abort', 'gave-up', { message: { level: 'warn', text: 'Cancelled' } }],
    () => ['abort', 'too-late'],
  ])()

function ops(): TOp[] {
  const out: TOp[] = []
  if (chance(0.3)) out.push(pick<TOp>([['set', 'note', pick(['hello', 'äöü "x"', ''])], ['set', 'flag', true], ['set', 'note', 7], ['set', 'flag', false]]))
  if (chance(0.12)) out.push(['swap', pick(['sealed', 'held'])])
  if (chance(0.06)) out.push(['renew'])
  if (chance(0.75)) {
    const form = pick(FORMS)
    out.push(
      pick<() => TOp>([
        () => ['ask', form],
        () => ['ask', form],
        () => ['read', form],
        () => ['only', pick(['NameForm', 'ActionForm', 'OrderForm'])],
        () => ['action', form],
      ])()
    )
    if (chance(0.3)) out.push(['wrong', form, pick([{ name: 'Not this one' }, { 'address.city': 'Unknown city', code: 'Wrong code' }, null]), pick([null, 'Try again'])])
  } else if (chance(0.5)) out.push(pick<TOp>([['mail', 'ann@example.com', 'invite'], ['mail', null, 'again'], ['tell', { sent: 5, a: 1 }, { b: 2 }], ['tell', { a: 1 }, null], ['post', 'pager'], ['post', 'nowhere']]))
  if (chance(0.08)) out.push(['fail', pick([400, 409, 500]), 'It failed'])
  if (chance(0.25)) out.push(finish())
  out.push(['add', 'n'])
  return out
}

const steps: Record<string, TOp[]> = {}
const flows: Record<string, { prefix: string; schema: TItem[] }> = {}
const PREFIXES = ['', 'shop']
for (const prefix of PREFIXES) for (let i = 0; i < 24; i++) steps[prefix ? `${prefix}/s${i}` : `s${i}`] = ops()
const stepOf = (prefix: string) => (prefix && chance(0.2) ? `/s${Math.floor(next() * 24)}` : `s${Math.floor(next() * 24)}`)
function items(prefix: string, depth: number, looping: boolean): TItem[] {
  return Array.from({ length: 1 + Math.floor(next() * 4) }, (_, i) => {
    const kind = next()
    if (depth < 2 && kind < 0.15) return { condition: condition(), steps: items(prefix, depth + 1, looping) }
    // (a round adds to n, so that the loop ends)
    if (depth < 2 && kind < 0.3) return { while: ['below', 'n', 3 + Math.floor(next() * 5)] as TCondition, steps: [...items(prefix, depth + 1, true), 'count'], maxRounds: pick([4, 100]) }
    if (i > 0 && kind < 0.36) return { break: condition() }
    if (i > 0 && !looping && kind < 0.42) return { continue: condition() }
    return kind < 0.6 ? { id: stepOf(prefix), condition: condition() } : pick<TItem>([stepOf(prefix), { id: stepOf(prefix) }])
  })
}
steps.count = [['add', 'n']]
steps['shop/count'] = [['add', 'n']]
for (const prefix of PREFIXES) {
  for (let i = 0; i < 20; i++) flows[`${prefix ? `${prefix}/` : ''}f${i}`] = { prefix, schema: items(prefix, 0, false) }
}

// ── The same, of moost ───────────────────────────────────────────────────────

const test = (is: TCondition | undefined) => {
  if (!is) return undefined
  const [kind, name, limit] = is as [string, string, number]
  return (ctx: any) => (kind === 'below' ? (ctx[name] ?? 0) < limit : kind === 'has' ? !!ctx[name] : kind === 'not' ? !ctx[name] : kind === 'yes')
}
const schemaOf = (list: TItem[]): any[] =>
  list.map(item => {
    if (typeof item === 'string') return item
    const out: any = { ...item }
    for (const key of ['condition', 'while', 'break', 'continue'] as const) if (item[key]) out[key] = test(item[key])
    if (item.steps) out.steps = schemaOf(item.steps)
    return out
  })

const app = new Moost({ diagnostics: { paramTypes: 'off' } })
const http = new MoostHttp()
app.adapter(http)
const wf = new MoostWf()
app.adapter(wf)

for (const prefix of PREFIXES) {
  class Flows {}
  const proto = Flows.prototype as any
  const method = (name: string, body: (...given: any[]) => unknown) => {
    Object.defineProperty(proto, name, { value: body, configurable: true, writable: true })
    return Object.getOwnPropertyDescriptor(proto, name)!
  }
  for (const [id, flow] of Object.entries(flows)) {
    if (flow.prefix !== prefix) continue
    const name = id.slice(prefix ? prefix.length + 1 : 0)
    const descriptor = method(`flow_${name}`, () => {})
    WorkflowSchema(schemaOf(flow.schema))(proto, `flow_${name}`, descriptor)
    Workflow(name)(proto, `flow_${name}`, descriptor)
  }
  for (const [id, list] of Object.entries(steps)) {
    if (id.startsWith('shop/') !== (prefix === 'shop')) continue
    const name = id.slice(prefix ? prefix.length + 1 : 0)
    // (what a parameter reads, it reads before the step begins)
    const at = list.findIndex(([op]) => op === 'read' || op === 'only')
    const descriptor = method(`step_${name}`, (input: any) => {
      const ctx = useWfState().ctx<any>()
      for (const [op, a, b, c] of list) {
        const form = types.get(a) as any
        if (op === 'set') ctx[a] = b
        else if (op === 'add') ctx[a] = (ctx[a] ?? 0) + 1
        else if (op === 'swap') swapStrategy(a)
        else if (op === 'renew') renewStateToken()
        else if (op === 'ask') ctx[a] = useAtscriptWf(form).resolveInput()
        else if (op === 'read' || op === 'only') ctx[a] = input ?? null
        else if (op === 'action') ctx.action = useAtscriptWf(form).resolveAction() ?? null
        else if (op === 'wrong') {
          if (!ctx.warned) {
            ctx.warned = true
            throw useAtscriptWf(form).requireInput({ ...(b ? { errors: b } : {}), ...(c ? { formMessage: c } : {}) })
          }
        } else if (op === 'fail') {
          if (!ctx.failed || ctx.n % 2) throw new HttpError(a, b)
        } else if (op === 'finish') finishWf(a)
        else if (op === 'abort') abortWf(a, b)
        else if (!ctx.mailed) {
          ctx.mailed = true
          return op === 'mail' ? outletEmail(a, b, { n: ctx.n ?? null } as never) : op === 'tell' ? outletHttp(a, b ?? undefined) : outlet(a, { target: 'x' } as never)
        } else ctx.mailed = false
      }
      return undefined
    })
    if (at >= 0) {
      ;(Reflect as any).defineMetadata('design:paramtypes', [types.get(list[at]![1])], proto, `step_${name}`)
      WfInput({ pass: list[at]![0] === 'read' })(proto, `step_${name}`, 0)
    }
    Step(name)(proto, `step_${name}`, descriptor)
  }
  Controller(prefix)(Flows)
  app.registerControllers(Flows as never)
}

// ── Triggers ─────────────────────────────────────────────────────────────────

const SECRET = '000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f'
const mails: unknown[] = []
const sent = createEmailOutlet(async mail => void mails.push(mail))
const pager = { name: 'pager', tokenDelivery: 'caller' as const, deliver: async () => undefined as never }
const ids = Object.keys(flows)
const store = new AsWfStore({ table: space.get(types.get('StateRow')!), actor: () => 'ann' } as never)
const strategies = {
  sealed: new EncapsulatedStateStrategy({ secret: SECRET, defaultTtl: 3600_000 }),
  held: new HandleStateStrategy({ store, hashHandles: true, defaultTtl: 3600_000 }),
}
const some = (of: number) => ids.filter(() => chance(of))
const triggers: Record<string, any> = {
  plain: { allow: ids, default: 'sealed' },
  held: { allow: ids, default: 'held', restore: 2 },
  cookie: { allow: some(0.8), default: 'held', cookie: true, restore: 1 },
  lists: { allow: some(0.4), resumeOnly: some(0.3), startOnly: some(0.3), block: some(0.15), default: 'sealed' },
  open: { block: some(0.1), startOnly: some(0.1), default: 'held' },
}
class Triggers {}
for (const [name, set] of Object.entries(triggers)) {
  const lists = Object.fromEntries(['allow', 'resumeOnly', 'startOnly', 'block'].filter(key => set[key]).map(key => [key, set[key]]))
  Object.defineProperty(Triggers.prototype, name, {
    configurable: true,
    writable: true,
    value: () =>
      handleAsOutletRequest(
        {
          ...lists,
          state: { strategies, default: set.default },
          outlets: [createAsHttpOutlet(), sent, pager],
          token: { read: ['body', 'query', 'cookie'], write: set.cookie ? 'cookie' : 'body', name: 'wfs' },
          ...(set.restore ? { restoreOnError: (error: any) => error?.body?.statusCode !== 400, maxRestores: set.restore } : {}),
          initialContext: (body: any) => (body?.seed === undefined ? {} : { note: body.seed }),
        } as never,
        wf as never
      ),
  })
  Post(name)(Triggers.prototype, name, Object.getOwnPropertyDescriptor(Triggers.prototype, name)!)
}
Controller('wf')(Triggers)
app.registerControllers(Triggers as never)

const asked = new Set<string>()
setTranslator(id => void asked.add(id), { locales: ['en', 'de'] })
await app.init()
json('workflows.json', { flows, steps, triggers, secret: SECRET })

// ── Requests ─────────────────────────────────────────────────────────────────

/** Tokens by the order they were met in: those of Java are others. */
const names = new Map<string, string>()
const known: { token: string; trigger: string }[] = []
const named = (value: unknown): unknown => {
  if (typeof value === 'string') return names.get(value) ?? value
  if (Array.isArray(value)) return value.map(named)
  return value && typeof value === 'object' ? Object.fromEntries(Object.entries(value).map(([key, item]) => [key, named(item)])) : value
}
function met(token: string, trigger: string) {
  if (!names.has(token)) {
    names.set(token, `$${names.size}.${token.slice(0, token.indexOf('.'))}`)
    known.push({ token, trigger })
  }
}

const value: Record<string, () => unknown> = {
  NameForm: () => ({ name: pick(['Ann', ' Bob ', 'x', 'A name too long', 5]), ...(chance(0.8) ? { count: pick([1, 2, 1.5]) } : {}) }),
  ActionForm: () => ({ code: pick(['123', '', '9']), ...(chance(0.4) ? { email: pick(['a@b.co', 'no']) } : {}), address: { city: 'Rome', ...(chance(0.3) ? { zip: 1 } : {}), ...(chance(0.3) ? { other: 1 } : {}) } }),
  DraftForm: () => {
    const draft: Record<string, unknown[]> = {
      title: ['A book', 'A book', 'x', ''], pages: [3, 3, 0, null, ''], mail: ['a@b.co', '', 'no', null], size: ['s', '', null, 'x', false], price: ['1.5', '', null, 'x'], nick: ['Al', '', null, 'x'], terms: [true, false, null, ''],
      guests: [[{ name: 'Ann', age: 3 }], [], [{ name: '', age: null }], [{ name: 'Ann' }, {}], [{ name: 5 }], null, ''], spot: [[1, 2], [1, null], ['', 2], [1], null], contact: ['x', '', { phone: '12345' }, { phone: '' }, { phone: 'x' }, null],
    }
    return Object.fromEntries(Object.entries(draft).filter(() => chance(0.7)).map(([name, list]) => [name, chance(0.5) ? list[0] : pick(list)]))
  },
  OrderForm: () => ({ item: pick(['tea', 'coffee', 'beer']), role: pick([1, 2, 'x']) }),
}
const FITS: Record<string, () => unknown> = {
  NameForm: () => ({ name: pick(['Ann', ' Bob ']), count: 2 }),
  ActionForm: () => ({ code: '123', address: { city: 'Rome', more: true } }),
  DraftForm: () => ({ title: 'A book', pages: 3, mail: 'a@b.co', size: 's', price: '1.5', nick: null, terms: true, guests: [{ name: 'Ann', age: 3 }], spot: [1, 2], contact: { phone: '12345' } }),
  OrderForm: () => ({ item: 'tea', role: 2 }),
}
const ACTIONS: Record<string, string[]> = { NameForm: ['skip'], ActionForm: ['resend', 'skip', 'lookup', 'row'], DraftForm: ['save', 'save', 'save', 'forget', 'cancel', 'call'], OrderForm: ['x'] }

/** Which form the client of a token was asked for. */
const forms = new Map<string, string>()
function input(form: string | undefined): unknown {
  const of = form && chance(0.93) ? form : pick(FORMS)
  if (chance(0.03)) return pick([null, 'text', 5, [], {}, { formData: null }, { formData: [] }, { formData: 'x' }, { action: null }, { action: '' }, { action: 7 }])
  const data = chance(0.75) ? FITS[of]!() : value[of]!()
  if (chance(0.25)) return { action: chance(0.95) ? pick(ACTIONS[of]!) : 'unknown', ...(chance(0.4) ? { formData: data } : {}) }
  return { formData: data }
}
const formNames = new Map(FORMS.map(name => [JSON.stringify((types.get(name) as any).type.props ? [...(types.get(name) as any).type.props.keys()] : []), name]))

const answers: unknown[] = []
/** The types of forms that were sent: there are few, and they are large. */
const payloads = new Map<string, number>()
let cookie = ''
for (let i = -FORMS.length * 40; i < Number(args.count); i++) {
  if (i === 0) {
    payloads.clear()
    // (what came so far was to learn which texts there are)
    const templates: Record<string, string> = { ...VALIDATOR_MESSAGES, ...AS_UI_MESSAGES }
    const dictionary: Record<string, string> = {}
    ;[...asked].sort().forEach((id, n) => {
      if (n % 5 !== 0) dictionary[id] = n % 7 === 0 ? (templates[id] ?? id) : `«${templates[id] ?? id}»`
    })
    json('texts.json', dictionary)
    setTranslator({ en: {}, de: dictionary })
    ;(driver as any).exec('DELETE FROM states')
    ;(driver as any).exec("DELETE FROM sqlite_sequence")
    names.clear()
    known.length = 0
    cookie = ''
    mails.length = 0
  }
  const starts = known.length === 0 || chance(0.3)
  const last = known.slice(-6)
  const from = starts ? undefined : chance(0.03) ? { token: pick(['x', 'sealed.', '.x', 'held.unknown', 'sealed.AAAA', 'other.x', `sealed.${'A'.repeat(60)}`]), trigger: 'plain' } : pick(chance(0.9) ? last : known)
  const trigger = from && chance(0.93) ? from.trigger : pick(Object.keys(triggers))
  const body: Record<string, unknown> = {}
  const query: Record<string, string> = {}
  let sentCookie = trigger === 'cookie' && cookie ? cookie : undefined
  if (from) {
    if (trigger === 'cookie' && chance(0.8)) sentCookie = from.token
    else if (chance(0.15)) query.wfs = from.token
    else body.wfs = chance(0.01) ? pick([5, {}, true]) : from.token
  }
  if (starts || chance(0.1)) {
    const id = chance(0.03) ? pick(['nothing', '', 5, 'F1', 'f1/']) : `${chance(0.05) ? '/' : ''}${pick(ids)}`
    if (typeof id === 'string' && chance(0.15)) query.wfid = id
    else body.wfid = id
  }
  if (starts ? chance(0.3) : chance(0.92)) body.input = input(from && forms.get(from.token))
  if (starts && chance(0.3)) body.seed = pick(['from the client', 3])
  const language = chance(0.4) ? 'de' : ''
  const search = new URLSearchParams(query).toString()
  mails.length = 0
  const response = (await http.request(`/wf/${trigger}${search ? `?${search}` : ''}`, {
    method: 'POST',
    body: JSON.stringify(body),
    headers: { 'content-type': 'application/json', ...(language ? { 'accept-language': language } : {}), ...(sentCookie ? { cookie: `wfs=${sentCookie}` } : {}) },
  }))!
  const text = await response.text()
  const answer = text === '' ? null : JSON.parse(text)
  const set = response.headers.getSetCookie().map(one => one.replace(/^wfs=([^;]+)/, (_, token) => `wfs=${decodeURIComponent(token)}`))
  const tokens = [answer?.wfs, ...mails.map((mail: any) => mail.token), ...set.map(one => /^wfs=([^;]+)/.exec(one)?.[1])].filter(one => typeof one === 'string')
  // (named before: a request may only have tokens that were met)
  const request = [trigger, language, named(query), named(body), sentCookie ? named(sentCookie) : null]
  for (const token of tokens) {
    met(token, trigger)
    const asks = answer?.inputRequired?.payload
    const form = asks?.type?.props && formNames.get(JSON.stringify(Object.keys(asks.type.props)))
    if (form) forms.set(token, form)
  }
  if (set.length > 0) cookie = /^wfs=([^;]+)/.exec(set[0]!)?.[1] ?? ''
  if (i < 0) continue
  if (answer?.inputRequired) {
    const type = JSON.stringify(answer.inputRequired.payload)
    if (!payloads.has(type)) payloads.set(type, payloads.size)
    answer.inputRequired.payload = payloads.get(type)
  }
  answers.push([...request, response.status, named(answer), set.map(one => one.replace(/^wfs=([^;]+)/, (_, token) => `wfs=${named(token)}`)), named(mails)])
}
writeFileSync(path.join(args.out, 'requests.json'), `[\n${answers.map(one => JSON.stringify(one)).join(',\n')}\n]\n`)
writeFileSync(path.join(args.out, 'payloads.json'), `[\n${[...payloads.keys()].join(',\n')}\n]\n`)
const rows = (await space.get(types.get('StateRow')!).findMany({ filter: {}, controls: { $sort: { id: 1 } } })) as any[]
json('rows.json', rows.map(({ handle: _, expiresAt, updatedAt, createdAt, ...row }) => ({ ...row, times: [expiresAt > Date.now(), updatedAt >= createdAt] })))
json('token.json', { token: await strategies.sealed.persist({ schemaId: 'f0', context: { a: 'é' }, indexes: [1, -3], meta: { outlet: 'http' } } as never, { expiresAt: 4102444800000 }) })
const kinds = new Map<string, number>()
for (const one of answers as any[]) {
  const [trigger, , , , , status, body] = one
  const kind = `${trigger} ${status} ${body?.code ?? Object.keys(body ?? {}).filter(key => key !== 'wfs').join(',')}`
  kinds.set(kind, (kinds.get(kind) ?? 0) + 1)
}
rmSync(file, { force: true })
process.stdout.write(`0 tables, ${answers.length} requests\n`)
process.stdout.write(`0 tables, ${[...kinds].sort().map(([kind, n]) => `${kind}: ${n}`).join('\n')}\n`)
process.exit(0)
