/**
 * The golden roles: what @aooth/arbac makes of rules and scopes.
 *
 *   node conformance/arbac.ts
 */
import { writeFileSync } from 'node:fs'
import path from 'node:path'

import { conjoinScopes, defineTableAccess, effectiveScope, isFieldAllowed, needsInheritedConjunction, TABLE_OP_ACTIONS, type TDbScope } from '@aooth/arbac'
import { Arbac, type TArbacRole } from '@aooth/arbac-core'

import { random } from './payloads.ts'

const next = random('arbac')
const pick = <T>(list: readonly T[]): T => list[Math.floor(next() * list.length)]!
const some = <T>(list: readonly T[], most: number): T[] => [...new Set(Array.from({ length: Math.floor(next() * (most + 1)) }, () => pick(list)))]
const chance = (of: number) => next() < of

/** A model to look objects up in: `a` has fields, one of them an object. */
const CHILDREN: Record<string, string[]> = { a: ['a.b', 'a.c'], 'a.c': ['a.c.d', 'a.c.e'], g: ['g.h'] }
const PATHS = ['a', 'a.b', 'a.c', 'a.c.d', 'a.c.e', 'g', 'g.h', 'i', 'j', 'ab', 'a.bc']
const RELATIONS = ['one', 'two']

const condition = (): Record<string, unknown> =>
  pick([
    () => ({}),
    () => ({ i: pick([1, 2, 'x', null, true]) }),
    () => ({ j: pick([1, 2]) }),
    () => ({ i: { $gt: 1 } }),
    () => ({ i: 1, j: 2 }),
    () => ({ $or: [{ i: 1 }, { j: 2 }] }),
  ])()

function scope(depth = 0): TDbScope {
  const out: TDbScope = {}
  if (chance(0.7)) out.filter = condition()
  if (chance(0.3)) out.check = condition()
  if (chance(0.6)) {
    const paths = some(PATHS, 3)
    const shown = pick([0, 1] as const)
    if (paths.length > 0) out.projection = Object.fromEntries(paths.map(p => [p, shown]))
  }
  if (chance(0.4)) out.allowedFields = some(PATHS, 4)
  if (chance(0.3)) out.set = Object.fromEntries(some(['i', 'j', 'a.b'], 2).map(p => [p, pick([1, 'x', false])]))
  if (chance(0.5)) {
    const controls: Record<string, boolean | string[]> = {}
    for (const c of some(['$groupBy', '$with', '$search', '$sort'], 3))
      controls[c] = (c === '$groupBy' || c === '$with') && chance(0.6) ? some(['i', 'j', 'one', 'two'], 3) : false
    out.controls = controls
  }
  if (chance(0.4)) out.nestedWrites = some(RELATIONS, 2)
  if (chance(0.5)) out.checkRefs = chance(0.4) ? true : some(['i', 'j'], 2)
  if (depth < 2 && chance(0.3)) out.with = Object.fromEntries(some(RELATIONS, 2).map(r => [r, scope(depth + 1)]))
  return out
}

/** What a list of scopes comes to, its relations included. */
function facts(scopes: readonly TDbScope[]): Record<string, unknown> {
  const e = effectiveScope(scopes)
  return {
    filter: e.filter ?? null,
    check: e.check ?? null,
    projection: e.projection,
    shown: PATHS.filter(p => isFieldAllowed(p, e.projection)),
    controls: e.controls,
    writes: e.allowedFields ? [...e.allowedFields] : null,
    set: e.set ?? {},
    nested: [...e.nestedWrites].toSorted(),
    refs: e.checkRefs === true ? true : [...e.checkRefs].toSorted(),
    inherits: scopes.some(needsInheritedConjunction),
    with: Object.fromEntries([...e.withNames].map(name => [name, facts(e.withScopes(name))])),
  }
}

const scopes = Array.from({ length: 1500 }, () => {
  const a = Array.from({ length: 1 + Math.floor(next() * 3) }, () => scope())
  const b = Array.from({ length: 1 + Math.floor(next() * 2) }, () => scope())
  return { a, b, either: facts(a), both: facts([conjoinScopes(a, b, { childrenOf: p => CHILDREN[p] ?? [] })]) }
})

// ── Roles ────────────────────────────────────────────────────────────────────

const RESOURCES = ['tickets', 'tickets.notes', 'users', 'a+b', '']
const ACTIONS = ['query', 'insert', 'admin.open', 'admin.open.all']
const RESOURCE_NAMES = [...RESOURCES, '*', '**', 'tickets.*', 'tick*', '*s', '**.notes', 'a+*', '***']
const ACTION_NAMES = [...ACTIONS, '*', '**', 'admin.*', 'admin.**', '*.open', 'q*y']

let id = 0
const rule = () => ({
  resource: pick(RESOURCE_NAMES),
  action: pick(ACTION_NAMES),
  ...(chance(0.06) ? { effect: 'deny' as const } : pick([{}, { id: ++id }, { id: ++id }, { id: ++id, from: pick(['a', 'b']) }])),
})
type TUser = { group: string }
type TGiven = { resource: string; action: string; effect?: 'deny'; id?: number; from?: string }

const roles = Array.from({ length: 200 }, () => {
  const given = Array.from({ length: 3 }, (_, i) => ({ id: `r${i}`, rules: Array.from({ length: Math.floor(next() * 9) }, rule) as TGiven[] }))
  const arbac = new Arbac<TUser, object>()
  for (const role of given)
    arbac.registerRole({
      id: role.id,
      rules: role.rules.map(r =>
        r.effect ? { resource: r.resource, action: r.action, effect: 'deny' }
        : r.id === undefined ? { resource: r.resource, action: r.action }
        // (one that depends on the user is for some of them only)
        : { resource: r.resource, action: r.action, scope: (user: TUser) => (r.from && r.from !== user.group ? null : { id: r.id }) }),
    } as TArbacRole<TUser, object>)
  return { given, arbac }
})
const real = console.warn
console.warn = () => {}
const evaluated = []
for (const { given, arbac } of roles) {
  const asked = []
  for (let i = 0; i < 12; i++) {
    const user = { id: 'u', roles: some(['r0', 'r1', 'r2', 'none'], 3), attrs: { group: pick(['a', 'b']) } }
    const attenuate = chance(0.4)
      ? { ...(chance(0.8) ? { roles: some(['r0', 'r1', 'r2', 'none'], 2) } : {}), ...(chance(0.5) ? { attrs: { group: pick(['a', 'b']) } } : {}), ...(chance(0.3) ? { allowUnheldRoles: true } : {}) }
      : undefined
    const res = { resource: pick(RESOURCES), action: pick(ACTIONS) }
    const out = await arbac.evaluate(res, { ...user, ...(attenuate && { attenuate }) })
    asked.push({ ...res, user, attenuate, scopes: out.allowed ? out.scopes : null, narrowed: out.credScopes })
  }
  evaluated.push({ roles: given, asked })
}
console.warn = real

// ── Access to a table ────────────────────────────────────────────────────────

const ops = Object.keys(TABLE_OP_ACTIONS)
/** (in Java an empty part of a scope is one that is not there, and the shared one holds) */
const said = (s: TDbScope): TDbScope =>
  Object.fromEntries(Object.entries(s).filter(([key, value]) => !['set', 'controls', 'with', 'checkRefs'].includes(key) || value === true || Object.keys(value).length > 0))
const part = () => (chance(0.3) ? undefined : chance(0.1) ? null : said(scope(1)))
const access = Array.from({ length: 300 }, () => {
  const given = {
    scope: part(),
    read: chance(0.7) ? { scope: part() } : undefined,
    write: chance(0.7) ? { ops: some(ops.filter(o => o !== 'read'), 4), scope: part() } : undefined,
    actions: chance(0.5) ? { names: some(['close', 'open', 'query'], 2), scope: part() } : undefined,
  }
  const fn = (s: TDbScope | null | undefined) => (s === undefined ? undefined : () => s)
  const rules = defineTableAccess<object, TDbScope>('t', {
    scope: fn(given.scope),
    read: given.read && { scope: fn(given.read.scope) },
    write: given.write && { ops: given.write.ops as never, scope: fn(given.write.scope) },
    actions: given.actions && { names: given.actions.names, scope: fn(given.actions.scope) },
  })()
  return {
    given,
    rules: rules.map(r => {
      const s = r.scope ? r.scope({}, 'u') : {}
      return { action: r.action, scope: s == null ? null : facts([s]) }
    }),
  }
})

const out = path.join(import.meta.dirname, 'golden/arbac.json')
writeFileSync(out, `{"children":${JSON.stringify(CHILDREN)},"paths":${JSON.stringify(PATHS)},\n"scopes":[\n${scopes.map(s => JSON.stringify(s)).join(',\n')}\n],"roles":[\n${evaluated.map(s => JSON.stringify(s)).join(',\n')}\n],"access":[\n${access.map(s => JSON.stringify(s)).join(',\n')}\n]}\n`)
