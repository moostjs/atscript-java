/** The models of a directory as the TypeScript server has them: tables of a PostgreSQL adapter. */
import type { TAtscriptPlugin } from '@atscript/core'
import * as db from '@atscript/db'
import dbPlugin from '@atscript/db/plugin'
import * as rel from '@atscript/db/rel'
import { MongoPlugin } from '@atscript/db-mongo/plugin'
import { PostgresAdapter } from '@atscript/db-postgres'
import { PostgresPlugin } from '@atscript/db-postgres/plugin'
import { AsDbReadableController } from '@atscript/moost-db'
import { Moost } from 'moost'

import { loadModels, type TLoadedModels } from '../packages/java/src/graph.ts'
import type { TDbRuntime } from '../packages/java/src/tables.ts'
import { KEY, sealed } from './encryption.ts'

// (the framework lists every route it adds)
process.stdout.write = ((write) => (text: any, ...rest: any[]) =>
  /^\d+ tables,/.test(String(text)) ? write(text, ...rest) : true)(process.stdout.write.bind(process.stdout)) as never

export interface TOpened {
  models: TLoadedModels
  space: any
  runtime: TDbRuntime
  /** Test models may be wrong on purpose: what the server refuses has no answer to compare. */
  refused: string[]
}

/** `driver`: a `PgDriver`, or one that records the statements. */
export async function openTables(rootDir: string, driver: unknown, exclude?: string[], plugins: TAtscriptPlugin[] = []): Promise<TOpened> {
  const models = await loadModels({ rootDir, exclude, plugins: [dbPlugin(), MongoPlugin(), PostgresPlugin(), ...plugins] })
  const space = new db.DbSpace(() => new PostgresAdapter(driver as never), {
    encryption: { defaultKeyId: 'k', keys: { k: KEY } },
  } as never) as any
  space._encryption.encrypt = async (value: unknown) => sealed(value)
  const refused: string[] = []
  const probe = new Moost()
  class Probe extends AsDbReadableController<any> {
    computeHost() {}
  }
  for (const [file, types] of models) {
    for (const [name, type] of types) {
      try {
        if (!db.isDbEntityType(type)) continue
        const table = space.get(type)
        table.fieldDescriptors
        new Probe(probe, table)
      } catch (error) {
        types.delete(name)
        refused.push(`${file}#${name}: ${(error as Error).message.slice(0, 110)}`)
      }
    }
  }
  return { models, space, runtime: { db, rel, space }, refused }
}
