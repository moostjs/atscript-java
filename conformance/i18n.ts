/**
 * The golden translations: what the TypeScript server answers in another language, and which one it
 * picks. Also the messages it knows by code, for the Java library.
 *
 *   node conformance/i18n.ts
 */
import { writeFileSync } from 'node:fs'
import path from 'node:path'

import { AnnotationSpec } from '@atscript/core'
import { DB_VALIDATOR_MESSAGES } from '@atscript/db'
import { AsDbReadableController, DbAction, DbActionIDs, InputForm, MOOST_DB_MESSAGES, ReadableController } from '@atscript/moost-db'
import { VALIDATOR_MESSAGES } from '@atscript/typescript/utils'
import { Body, Get, HttpError, MoostHttp, Post } from '@moostjs/event-http'
import { Controller, Inherit, Moost, setTranslator, useLocale } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import { random } from './payloads.ts'
import { openTables } from './space.ts'

const here = import.meta.dirname
const next = random('i18n')
const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!

writeFileSync(
  path.join(here, '../db/src/main/resources/dev/atscript/db/messages.json'),
  `${JSON.stringify({ ...DB_VALIDATOR_MESSAGES, ...MOOST_DB_MESSAGES }, undefined, 1)}\n`
)

// ── Annotations of a plugin: texts, functions with texts, and values with both ───────────────────

const text = { name: 'text', type: 'string', userText: true } as const
const source = { name: 'fn', type: 'string', userText: 'expression' } as const
const spec = (argument: unknown, more: object = {}) => new AnnotationSpec({ description: '', argument, ...more } as never)
const plugin = {
  name: 'ui',
  config: () => ({
    annotations: {
      ui: {
        hint: spec(text),
        plain: spec({ name: 'text', type: 'string' }),
        option: spec([{ name: 'key', type: 'string' }, text], { multiple: true }),
        rule: spec([source, { ...text, optional: true }], { multiple: true }),
        fn: { label: spec(source), hint: spec(source, { multiple: true }) },
      },
    },
  }),
}

const nothing = { query: async () => ({ rows: [], rowCount: 0 }), all: async () => [], run: async () => ({ affectedRows: 0 }), get: async () => undefined }
const { models, space, runtime, refused } = await openTables(path.join(here, 'i18n'), nothing, undefined, [plugin as never])
if (refused.length > 0) throw new Error(refused.join('\n'))
const types = models.get('orders.as')!

// ── The server ───────────────────────────────────────────────────────────────────────────────────

const app = new Moost({ diagnostics: { paramTypes: 'off' } })
const http = new MoostHttp()
app.adapter(http)
for (const name of ['TrOrder', 'TrPlain']) {
  const Table = class extends AsDbReadableController<any> {
    constructor() {
      super(app, space.get(types.get(name)!))
    }
    close() {}
    plain() {}
  }
  const actions: Record<string, unknown> =
    name === 'TrOrder'
      ? {
          close: { label: 'Close', description: 'Close it', promptText: ['Close $1?', 'Close $N orders?'] },
          plain: { label: 'Size', promptText: 'Sure?' },
        }
      : { plain: { label: 'Bare', promptText: ['Sure?', 'Name'] } }
  for (const [action, opts] of Object.entries(actions)) {
    const descriptor = Object.getOwnPropertyDescriptor(Table.prototype, action)!
    DbActionIDs()(Table.prototype, action, 0)
    InputForm(types.get(action === 'close' ? 'TrForm' : 'TrBare') as never)(Table.prototype, action, 1)
    DbAction(action, opts as never)(Table.prototype, action, descriptor)
    Post(`actions/${action}`)(Table.prototype, action, descriptor)
  }
  Inherit()(Table)
  ReadableController(space.get(types.get(name)!), name)(Table)
  app.registerControllers(new Table() as never)
}
class Probe {
  language() {
    return { language: useLocale().get() }
  }
  fail(body: any) {
    throw new HttpError(body.statusCode, body)
  }
}
Get('language')(Probe.prototype, 'language', Object.getOwnPropertyDescriptor(Probe.prototype, 'language')!)
Post('fail')(Probe.prototype, 'fail', Object.getOwnPropertyDescriptor(Probe.prototype, 'fail')!)
Body()(Probe.prototype, 'fail', 0)
Controller('probe')(Probe)
app.registerControllers(Probe)
const inLanguage = async (url: string, language: string, body?: unknown) => {
  const response = await http.request(url, {
    ...(body ? { method: 'POST', body: JSON.stringify(body) } : {}),
    headers: { ...(language ? { 'accept-language': language } : {}), ...(body ? { 'content-type': 'application/json' } : {}) },
  })
  if (!response) throw new Error(`No answer to ${url}`)
  return response.json()
}

// ── A dictionary with most of the texts it is asked for ──────────────────────────────────────────

const asked = new Set<string>()
setTranslator(id => void asked.add(id), { locales: ['en', 'de'] })
await app.init()
const URLS = ['TrOrder/meta', 'TrPlain/meta', 'TrOrder/meta/form/TrForm', 'TrOrder/meta/form/TrBare', 'TrPlain/meta/form/TrBare']
for (const url of URLS) await inLanguage(`/${url}`, 'de')
const templates: Record<string, string> = { ...VALIDATOR_MESSAGES, ...DB_VALIDATOR_MESSAGES, ...MOOST_DB_MESSAGES }
const dictionary: Record<string, string> = {}
;[...asked].sort().forEach((id, i) => {
  if (i % 5 !== 0) dictionary[id] = i % 7 === 0 ? (templates[id] ?? id) : `«${templates[id] ?? id}»`
})
// (once with messages, once without: then only what is translated is marked)
const { REQUIRED: _, ...rest } = dictionary
const sparse = Object.fromEntries(Object.entries(rest).filter(([id]) => !(id in templates) && id !== 'Name'))
const dictionaries: Record<string, Record<string, string>> = { de: dictionary, fr: sparse, it: {}, es: { Bare: 'X' } }

const served: unknown[] = []
setTranslator({ en: {}, ...dictionaries })
for (const url of URLS) {
  const source = await inLanguage(`/${url}`, 'en')
  for (const language of Object.keys(dictionaries)) {
    const answer = await inLanguage(`/${url}`, language)
    served.push({ url, language, source, answer })
  }
}

// ── Errors ───────────────────────────────────────────────────────────────────────────────────────

const TEXTS = ['Name', 'Too short', 'Nobody knows it', 'Letters only', 'Give {name}']
const CODES = ['MIN_LENGTH', 'REQUIRED', 'TYPE', 'UNKNOWN_FIELD', 'NOT_FOUND', 'MINE', '']
const PARAMS = [{ min: 2, actual: 1.5 }, { field: 'a.b' }, { expected: ['x', 1, null], actual: 1e21 }, { name: true }, {}]
const maybe = <T>(value: () => T): T | undefined => (next() < 0.6 ? value() : undefined)
const entry = (depth: number): unknown =>
  next() < 0.05
    ? 'text'
    : {
        path: maybe(() => pick(['name', 'lines.0.count', ''])),
        message: next() < 0.05 ? undefined : pick(TEXTS),
        code: maybe(() => pick(CODES)),
        params: maybe(() => pick(PARAMS)),
        custom: next() < 0.3 ? true : undefined,
        details: depth < 2 ? maybe(() => Array.from({ length: Math.floor(next() * 3) }, () => entry(depth + 1))) : undefined,
      }
const errors: unknown[] = []
for (let i = 0; i < 400; i++) {
  const list = maybe(() => Array.from({ length: Math.floor(next() * 4) }, () => entry(0))) as any[] | undefined
  const first = list?.[0]
  const body = JSON.parse(
    JSON.stringify({
      statusCode: 400,
      message: first?.message && next() < 0.7 ? (first.path && next() < 0.6 ? `${first.path}: ${first.message}` : first.message) : pick(TEXTS),
      code: next() < 0.4 ? pick(CODES) : undefined,
      params: maybe(() => pick(PARAMS)),
      errors: list,
    })
  )
  setTranslator(undefined)
  const source = await inLanguage('/probe/fail', 'de', body)
  setTranslator({ en: {}, ...dictionaries })
  errors.push({ source, answer: await inLanguage('/probe/fail', 'de', body) })
}

// ── Languages ────────────────────────────────────────────────────────────────────────────────────

const OFFERED = [['en', 'de'], ['de-AT', 'en', 'pt-BR', 'pt'], ['en-US', 'en-GB', 'de'], ['zh-Hant-TW', 'zh', 'en'], ['de']]
const TAGS = ['*', 'en', 'EN-us', 'de', 'de-CH', 'de-at-1996', 'pt', 'pt-PT', 'fr', 'zh-Hant', 'zh-Hant-TW-x', 'e_n', '', 'en-']
const QUALITIES = ['', '', ';q=0', ';q=0.5', ';Q=0.5', '; q=0.8', ';q=1.0', ';q=2', ';q=0.1234', ';q=', ';level=1', ';level=1;q=0.3', ';q=0.', ';']
const languages: unknown[] = []
for (const offered of OFFERED) {
  setTranslator(Object.fromEntries(offered.map(one => [one, {}])))
  const headers = ['', ...Array.from({ length: 200 }, () => Array.from({ length: 1 + Math.floor(next() * 4) }, () => pick(TAGS) + pick(QUALITIES)).join(pick([',', ', '])))]
  for (const header of headers) {
    languages.push([offered, header, (await inLanguage('/probe/language', header)).language])
  }
}

writeFileSync(
  path.join(here, 'golden/i18n.json'),
  `${JSON.stringify({ graph: dumpGraph(models, runtime), dictionaries, served, errors, languages })}\n`
)
process.stderr.write(`${served.length} types, ${errors.length} errors, ${languages.length} languages\n`)
process.exit(0)
