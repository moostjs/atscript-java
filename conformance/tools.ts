/**
 * The golden tools: what the TypeScript server tells an AI assistant about a tool, and what the assistant
 * reads when it calls it.
 *
 *   node conformance/tools.ts
 */
import { writeFileSync } from 'node:fs'
import path from 'node:path'

import { validatorPipe } from '@atscript/moost-validator'
import { buildJsonSchema } from '@atscript/typescript/utils'
import { MoostHttp } from '@moostjs/event-http'
import { Mcp, McpInput, McpTool, McpToolError, MoostMcp } from '@moostjs/event-mcp'
import { Controller, getMoostMate, Moost } from 'moost'

import { loadModels } from '../packages/java/src/graph.ts'
import { testAnnotations } from './annotations.ts'

const models = await loadModels({ rootDir: path.join(import.meta.dirname, 'fixtures'), entries: ['tools.as'], plugins: [testAnnotations] })
const { FindAnimals, FoundAnimals } = Object.fromEntries(models.get('tools.as')!) as Record<string, never>

/** (as `ToolsTest.java` has them) */
class Tools {
  find({ name }: { name: string }) {
    if (name === 'wrong') return { rows: [{ id: '1', kind: 'dog' }], total: 1 }
    return { rows: [{ id: '9007199254740993', name, kind: 'cat', weight: '4.20' }], total: 1 }
  }
  say({ name }: { name: string }) {
    if (name === 'tool') throw new McpToolError('The day is full', { code: 'DAY_FULL', data: { next: '2027-01-04' } })
    if (name === 'bug') throw new Error('secret')
    return `Hello ${name}`
  }
  route() {}
}
const method = (name: string, ...decorators: MethodDecorator[]) =>
  decorators.forEach(one => one(Tools.prototype, name, Object.getOwnPropertyDescriptor(Tools.prototype, name)!))
for (const name of ['find', 'say']) {
  McpInput()(Tools.prototype, name, 0)
  ;(getMoostMate().decorate('type', FindAnimals) as ParameterDecorator)(Tools.prototype, name, 0)
}
method('find', McpTool('find_animals', { readOnly: true, output: FoundAnimals }))
method('say', McpTool('say', { description: 'Fails as it is told' }))
method('route', Mcp('mcp'))
Controller()(Tools)

process.stdout.write = (() => true) as never
process.stderr.write = (() => true) as never
const app = new Moost({ diagnostics: { paramTypes: 'off' } })
const http = new MoostHttp()
app.adapter(http)
app.adapter(new MoostMcp({ name: 'Practice', jsonSchema: buildJsonSchema }))
app.applyGlobalPipes(validatorPipe())
app.registerControllers(Tools)
await app.init()

async function send(message: string, params: object): Promise<any> {
  const response = await http.request('/mcp', {
    method: 'POST',
    headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', 'mcp-protocol-version': '2025-06-18' },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: message, params }),
  })
  const text = await response!.text()
  const body = JSON.parse(text.startsWith('{') ? text : text.split('\n').find(line => line.startsWith('data:'))!.slice(5))
  if (!body.result) throw new Error(text)
  return body.result
}
const calls = []
for (const [name, input] of [
  ['find_animals', { name: 'Rex', limit: 3 }],
  ['find_animals', { name: 'wrong' }],
  ['find_animals', { name: 'R', limit: 99 }],
  ['find_animals', { name: 'Rex', nick: 'x' }],
  ['find_animals', { name: 'Rex', weight: [1] }],
  ['find_animals', {}],
  ['say', { name: 'Ann' }],
  ['say', { name: 'tool' }],
  ['say', { name: 'bug' }],
] as const) {
  calls.push({ name, input, answer: await send('tools/call', { name, arguments: input }) })
}
writeFileSync(path.join(import.meta.dirname, 'golden/tools.json'), `${JSON.stringify({ tools: (await send('tools/list', {})).tools, calls }, null, 1)}\n`)
process.exit(0)
