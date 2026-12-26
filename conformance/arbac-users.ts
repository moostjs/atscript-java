/**
 * The golden users: which roles and attributes @aooth/arbac-moost reads from the tables of annotated
 * models, and the database they are in.
 *
 *   node conformance/arbac-users.ts
 */
import { writeFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import path from 'node:path'

import arbacPlugin from '@aooth/arbac-moost/plugin'
import { syncSchema } from '@atscript/db/sync'
import { Get, MoostHttp } from '@moostjs/event-http'
import { Controller, Moost, Param } from 'moost'

import { dumpGraph } from '../packages/java/src/graph.ts'
import { driverOf, openTables, sameEachTime } from './space.ts'

// (Node cannot load the model of the package. No user here is of it: that it has these fields is enough)
const MODEL = `
import { defineAnnotatedType as $ } from '@atscript/typescript/utils'
export class AoothUserCredentials {
  static __is_atscript_annotated_type = true
  static type = {}
  static metadata = new Map()
}
const type = $('object', AoothUserCredentials)
for (const name of ['id', 'username', 'version', 'password', 'account', 'mfa', 'trustedDevices', 'seenDevices', 'passkeys', 'recoveryCodes'])
  type.prop(name, $().designType('string').$type)
`
registerHooks({
  load: (url, context, next) => (url.endsWith('.as') ? { format: 'module', source: MODEL, shortCircuit: true } : next(url, context)),
})
const { AtscriptArbacUserProvider } = await import('@aooth/arbac-moost/atscript')

const out = path.join(import.meta.dirname, 'golden/users')
const driver = driverOf(`sqlite:${path.join(out, 'users.db')}`)
const { models, space, runtime } = await openTables(path.join(import.meta.dirname, 'users'), driver, [], [arbacPlugin()])
const types = models.get('users.as')!

const ROWS: Record<string, Record<string, unknown>[]> = {
  Staff: [
    { id: 1, email: 'ann@x', roles: ['clerk', 'lead', 'clerk', ''], team: 'a', level: 3, note: 'n' },
    { id: 2, email: 'bob@x', roles: [], level: 1.5 },
    { id: 3, email: '1', roles: ['odd'], team: '', level: 0 },
  ],
  Agent: [{ id: 'x', code: 7, role: 'seller' }, { id: '7', code: 8 }, { id: 'y', code: 9, role: '' }],
  Member: [{ id: 'm1', region: 'eu' }, { id: 'm2' }],
  MemberGrant: [
    { no: 1, role: 'reader', reason: 'r', memberId: 'm1' },
    { no: 2, role: 'writer', reason: 'r', memberId: 'm1' },
    { no: 3, role: 'reader', reason: 'r', memberId: 'm1' },
  ],
  Guest: [{ id: 'g', name: 'Guest' }],
}
sameEachTime()
await syncSchema(space, [...types.values()])
for (const [name, rows] of Object.entries(ROWS)) await space.getTable(types.get(name)!).insertMany(rows)

const providers = new Map(
  ['Staff', 'Agent', 'Member', 'Guest'].map(name => {
    class Users extends AtscriptArbacUserProvider<object> {
      getUserId = () => ''
    }
    return [name, new Users(types.get(name)!, space.getTable(types.get(name)!))] as const
  })
)

/** (what was read is kept for the request) */
class Asking {
  async of(type: string, id: string) {
    const users = providers.get(type)!
    return { roles: await users.getRoles(id), attributes: await users.getAttrs(id) }
  }
}
const of = Object.getOwnPropertyDescriptor(Asking.prototype, 'of')!
Param('type')(Asking.prototype, 'of', 0)
Param('id')(Asking.prototype, 'of', 1)
Get(':type/:id')(Asking.prototype, 'of', of as never)
Controller('users')(Asking)
const app = new Moost()
const http = new MoostHttp()
app.adapter(http)
app.registerControllers(Asking)
await app.init()

const IDS: Record<string, string[]> = {
  Staff: ['ann@x', 'bob@x', '1', '2', 'nobody'],
  Agent: ['7', '8', '9', 'x', '7.5', ' 7'],
  Member: ['m1', 'm2', 'm3'],
  Guest: ['g', 'Guest'],
}
const answers: unknown[] = []
for (const [type, ids] of Object.entries(IDS)) {
  for (const id of ids) {
    const response = (await http.request(`/users/${type}/${encodeURIComponent(id)}`))!
    answers.push([type, id, await response.json()])
  }
}
writeFileSync(path.join(out, 'graph.json'), `${JSON.stringify(dumpGraph(models, runtime))}\n`)
writeFileSync(path.join(out, 'answers.json'), `${JSON.stringify(answers)}\n`)
process.exit(0)
