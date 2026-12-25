/** The models of a directory as the TypeScript server has them: tables of an adapter for PostgreSQL, SQLite, MySQL, SQL Server or MongoDB. */
import { mkdirSync, rmSync } from 'node:fs'
import path from 'node:path'

import type { TAtscriptPlugin } from '@atscript/core'
import * as db from '@atscript/db'
import dbPlugin from '@atscript/db/plugin'
import * as rel from '@atscript/db/rel'
import { MongoAdapter } from '@atscript/db-mongo'
import { MongoPlugin } from '@atscript/db-mongo/plugin'
import { MssqlAdapter, MssqlDriver } from '@atscript/db-mssql'
import { MysqlAdapter, Mysql2Driver } from '@atscript/db-mysql'
import { PgDriver, PostgresAdapter } from '@atscript/db-postgres'
import { PostgresPlugin } from '@atscript/db-postgres/plugin'
import { BetterSqlite3Driver, SqliteAdapter } from '@atscript/db-sqlite'
import { AsDbReadableController } from '@atscript/moost-db'
import { type Db, MongoClient } from 'mongodb'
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

/** A database of MongoDB: its adapter has no driver of its own. */
export class Mongo {
  readonly client: MongoClient
  readonly db: Db
  constructor(url: string) {
    this.client = new MongoClient(url)
    this.db = this.client.db()
  }
}

/** The address of a SQL Server for Java, without who signs in. */
export function mssqlAddress(url: URL): string {
  const settings = [...url.searchParams].map(([name, value]) => `;${name}=${value}`).join('')
  return `jdbc:sqlserver://${url.host};databaseName=${url.pathname.slice(1)}${settings}`
}

export type TDriver = PgDriver | BetterSqlite3Driver | Mysql2Driver | MssqlDriver | Mongo

/** The driver for a database; that of a `sqlite:<file>` is created anew. */
export function driverOf(url: string): TDriver {
  if (url.startsWith('mysql:')) return new Mysql2Driver(url)
  if (url.startsWith('mssql:')) return new MssqlDriver(url)
  if (url.startsWith('mongodb:')) return new Mongo(url)
  if (!url.startsWith('sqlite:')) return new PgDriver(url)
  const file = url.slice('sqlite:'.length)
  mkdirSync(path.dirname(file), { recursive: true })
  rmSync(file, { force: true })
  return new BetterSqlite3Driver(file)
}

/** The time and the ids of the rows a database is filled with. */
export function sameEachTime(): void {
  let made = 0
  Date.now = () => 1750000000000 + made++
  Object.defineProperty(crypto, 'randomUUID', { value: () => `cccccccc-0000-4000-8000-${String(made++).padStart(12, '0')}`, configurable: true })
}

/** (a recorder counts as PostgreSQL) */
function adapterOf(driver: unknown): unknown {
  if (driver instanceof Mongo) return new MongoAdapter(driver.db, driver.client)
  if (driver instanceof BetterSqlite3Driver) return new SqliteAdapter(driver)
  if (driver instanceof MssqlDriver) return new MssqlAdapter(driver)
  return driver instanceof Mysql2Driver ? new MysqlAdapter(driver) : new PostgresAdapter(driver as never)
}

/** `driver`: one of `driverOf`, or one that records the statements sent to PostgreSQL. */
export async function openTables(rootDir: string, driver: unknown, without?: string[], plugins: TAtscriptPlugin[] = []): Promise<TOpened> {
  // (MongoDB has one text index for a collection: a table with several is none there, nor what refers to it)
  // (SQLite has no collation by the name of 'unicode')
  const exclude = [
    ...(without ?? []),
    driver instanceof Mongo ? '**/search.as' : '**/mongo.as',
    ...(driver instanceof BetterSqlite3Driver ? ['**/swatches.as'] : []),
  ]
  const models = await loadModels({ rootDir, exclude, plugins: [dbPlugin(), MongoPlugin(), PostgresPlugin(), ...plugins] })
  const space = new db.DbSpace(() => adapterOf(driver) as never, {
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
