/**
 * The golden tables: `/meta` of every table as the TypeScript controller answers it over HTTP.
 *
 *   node conformance/db.ts                                    the committed ones
 *   node conformance/db.ts --root <dir> --out <dir>            any other models
 */
import { mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import * as db from '@atscript/db'
import dbPlugin from '@atscript/db/plugin'
import { MongoPlugin } from '@atscript/db-mongo/plugin'
import { PostgresAdapter } from '@atscript/db-postgres'
import { PostgresPlugin } from '@atscript/db-postgres/plugin'
import { AsDbReadableController, ReadableController } from '@atscript/moost-db'
import { MoostHttp } from '@moostjs/event-http'
import { Inherit, Moost } from 'moost'

import { dumpGraph, loadModels } from '../packages/java/src/graph.ts'
import { offlineSpace, type TDbRuntime } from '../packages/java/src/tables.ts'

const here = import.meta.dirname
const { values: args } = parseArgs({
  options: {
    root: { type: 'string', default: path.join(here, 'tables') },
    out: { type: 'string', default: path.join(here, 'golden/tables') },
  },
})

// (the framework lists every route it adds)
process.stdout.write = ((write) => (text: any, ...rest: any[]) =>
  /^\d+ tables,/.test(String(text)) ? write(text, ...rest) : true)(process.stdout.write.bind(process.stdout)) as never

const runtime: TDbRuntime = { db, adapter: driver => new PostgresAdapter(driver as never) }
const models = await loadModels({
  rootDir: args.root,
  plugins: [dbPlugin(), MongoPlugin(), PostgresPlugin()],
})
const space = offlineSpace(runtime)
// (test models may be wrong on purpose: what `@atscript/db` refuses has no answer to compare)
const refused: string[] = []
for (const [file, types] of models) {
  for (const [name, type] of types) {
    try {
      if (db.isDbEntityType(type)) space.get(type).fieldDescriptors
    } catch (error) {
      types.delete(name)
      refused.push(`${file}#${name}: ${(error as Error).message.slice(0, 110)}`)
    }
  }
}
const paths = new Map<string, string>()
const controllers: Function[] = []
for (const [file, types] of models) {
  for (const [name, type] of types) {
    if (!db.isDbEntityType(type)) continue
    const mount = `t${paths.size}`
    const Controller = class extends AsDbReadableController<any> {
      // (required by views with fields the host computes; `/meta` never calls it)
      computeHost() {}
    }
    Inherit()(Controller)
    ReadableController(space.get(type), mount)(Controller as never)
    paths.set(`${file}#${name}`, mount)
    controllers.push(Controller)
  }
}
const app = new Moost()
const http = new MoostHttp()
app.adapter(http)
app.registerControllers(...(controllers as never[]))
await app.init()

const meta: Record<string, unknown> = {}
for (const [name, mount] of paths) {
  const response = await http.request(`/${mount}/meta`)
  const text = await response!.text()
  meta[name] = { path: `/${mount}`, status: response!.status, body: text }
}
mkdirSync(args.out, { recursive: true })
const write = (file: string, data: unknown) =>
  writeFileSync(path.join(args.out, file), `${JSON.stringify(data)}\n`)
write('graph.json', dumpGraph(models, runtime))
write('meta.json', meta)
process.stdout.write(`${paths.size} tables, ${refused.length} refused\n${refused.join('\n')}\n`)
process.exit(0)
