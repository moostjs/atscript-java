/**
 * Starts the Java server in place of the TypeScript one of `as-test`: the HTTP tests there run it
 * when `SERVER_CMD` names it, with the environment they give their own.
 *
 *   SERVER_CMD="node <atscript-java>/as-test/serve.ts" DB_ADAPTER=postgres POSTGRES_URI=… \
 *     vitest run        (in as-test/packages/db-ops)
 *
 * or DB_ADAPTER=mysql with a MYSQL_URI, or DB_ADAPTER=mssql with a MSSQL_URI, or DB_ADAPTER=mongodb with a
 * MONGODB_URI (a replica set), or
 * DB_ADAPTER=sqlite, which needs no address. E2E_SERVER=mariadb says that the MYSQL_URI is that of a MariaDB.
 *
 * The tables are made here, in a database of the run: the tests drop it, and a file of SQLite
 * and a database of MongoDB go with the server. Needs `:as-test:bootJar`, with `-Pdatabase=` for
 * other databases than PostgreSQL.
 */
import { spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { createWriteStream, mkdtempSync, readFileSync, rmSync, writeSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'

import { isDbEntityType } from '@atscript/db'
import { SchemaSync } from '@atscript/db/sync'
import { MssqlDriver } from '@atscript/db-mssql'
import { Mysql2Driver } from '@atscript/db-mysql'
import { PgDriver } from '@atscript/db-postgres'
import { BetterSqlite3Driver } from '@atscript/db-sqlite'
import { Mongo, mssqlAddress } from '../conformance/space.ts'
import { openModels } from './models.ts'

const { PORT, DB_ADAPTER, POSTGRES_URI, MYSQL_URI, MSSQL_URI, MONGODB_URI, E2E_SERVER, E2E_RUN_ID, JAVA_HOME } = process.env

interface Made {
  driver: PgDriver | BetterSqlite3Driver | Mysql2Driver | MssqlDriver | Mongo
  /** Where the Java server finds it. */
  env: Record<string, string>
  drop?: () => unknown
}

async function postgres(uri: string): Promise<Made> {
  const name = `astest_${E2E_RUN_ID}_${randomBytes(4).toString('hex')}`
  const url = new URL(uri)
  const admin = new PgDriver({ connectionString: uri, max: 1 })
  // (one at a time: adding PostGIS takes much memory, and several servers may start at once)
  await admin.all('SELECT pg_advisory_lock(20261223)')
  // (texts in the order of their characters, as the tests sort them)
  await admin.exec(`CREATE DATABASE "${name}" TEMPLATE template0 LOCALE 'C.UTF-8'`)
  const driver = new PgDriver(Object.assign(new URL(url), { pathname: `/${name}` }).href)
  await driver.exec('CREATE EXTENSION IF NOT EXISTS postgis')
  await driver.exec('CREATE EXTENSION IF NOT EXISTS vector')
  await admin.close()
  return {
    driver,
    env: {
      SPRING_DATASOURCE_URL: `jdbc:postgresql://${url.host}/${name}`,
      SPRING_DATASOURCE_USERNAME: decodeURIComponent(url.username),
      SPRING_DATASOURCE_PASSWORD: decodeURIComponent(url.password),
    },
  }
}

async function mysql(uri: string): Promise<Made> {
  const name = `astest_${E2E_RUN_ID}_${randomBytes(4).toString('hex')}`
  const url = new URL(uri)
  const admin = new Mysql2Driver(uri)
  await admin.exec(`CREATE DATABASE \`${name}\``)
  await admin.close()
  const own = Object.assign(new URL(url), { pathname: `/${name}` })
  return {
    driver: new Mysql2Driver(own.href),
    env: {
      SPRING_DATASOURCE_URL: `jdbc:${E2E_SERVER === 'mariadb' ? 'mariadb' : 'mysql'}://${url.host}/${name}${url.search}`,
      SPRING_DATASOURCE_USERNAME: decodeURIComponent(url.username),
      SPRING_DATASOURCE_PASSWORD: decodeURIComponent(url.password),
    },
  }
}

async function mssql(uri: string): Promise<Made> {
  const name = `astest_${E2E_RUN_ID}_${randomBytes(4).toString('hex')}`
  const own = Object.assign(new URL(uri), { pathname: `/${name}` })
  const admin = new MssqlDriver(uri)
  await admin.exec(`CREATE DATABASE "${name}"`)
  // (a read does not wait for a write then, as on the other servers)
  await admin.exec(`ALTER DATABASE "${name}" SET READ_COMMITTED_SNAPSHOT ON`)
  await admin.close()
  return {
    driver: new MssqlDriver(own.href),
    env: {
      SPRING_DATASOURCE_URL: mssqlAddress(own),
      SPRING_DATASOURCE_USERNAME: decodeURIComponent(own.username),
      SPRING_DATASOURCE_PASSWORD: decodeURIComponent(own.password),
    },
  }
}

function sqlite(): Made {
  const home = mkdtempSync(path.join(tmpdir(), 'as-test-db-'))
  const file = path.join(home, 'test.db')
  const driver = new BetterSqlite3Driver(file)
  // (kept in the file: reads do not wait for a write then)
  driver.exec('PRAGMA journal_mode = WAL')
  return {
    driver,
    env: { SPRING_DATASOURCE_URL: `jdbc:sqlite:${file}?foreign_keys=true&transaction_mode=IMMEDIATE` },
    drop: () => rmSync(home, { recursive: true, force: true }),
  }
}

async function mongodb(uri: string): Promise<Made> {
  const name = `astest_${E2E_RUN_ID}_${randomBytes(4).toString('hex')}`
  const own = Object.assign(new URL(uri), { pathname: `/${name}` })
  return {
    driver: new Mongo(own.href),
    env: { SPRING_MONGODB_URI: own.href },
    drop: async () => {
      const { client, db } = new Mongo(own.href)
      await db.dropDatabase()
      await client.close()
    },
  }
}

const made =
  DB_ADAPTER === 'sqlite' ? sqlite()
  : DB_ADAPTER === 'postgres' && POSTGRES_URI ? await postgres(POSTGRES_URI)
  : DB_ADAPTER === 'mysql' && MYSQL_URI ? await mysql(MYSQL_URI)
  : DB_ADAPTER === 'mssql' && MSSQL_URI ? await mssql(MSSQL_URI)
  : DB_ADAPTER === 'mongodb' && MONGODB_URI ? await mongodb(MONGODB_URI)
  : undefined
if (!made) {
  console.error('Only DB_ADAPTER=sqlite, or postgres, mysql, mssql or mongodb with a POSTGRES_URI, MYSQL_URI, MSSQL_URI or MONGODB_URI')
  process.exit(2)
}
const { driver, env, drop } = made
const { models, space } = await openModels(path.resolve('src'), driver)
// (it takes the name of another table: a test asks what is said then)
const tables = [...models.values()].flatMap(types => [...types].filter(([name, type]) => name !== 'TsMarkSeries' && isDbEntityType(type)).map(([, type]) => type))
await new SchemaSync(space).run(tables as never, { force: true })
await (driver instanceof Mongo ? driver.client : driver).close()

// (the jar can connect to both kinds)
const without =
  driver instanceof Mongo
    ? 'org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration'
    : 'org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration'
const [, version] = /^atscriptJavaVersion=(.*)$/m.exec(readFileSync(path.join(import.meta.dirname, '../gradle.properties'), 'utf8'))!
const jar = path.join(import.meta.dirname, `build/libs/as-test-${version}-${DB_ADAPTER}.jar`)
const server = spawn(JAVA_HOME ? path.join(JAVA_HOME, 'bin/java') : 'java', ['-XX:TieredStopAtLevel=1', '-jar', jar], {
  env: { ...process.env, SERVER_PORT: PORT, ...env, SPRING_AUTOCONFIGURE_EXCLUDE: without },
  stdio: ['ignore', 'pipe', 'inherit'],
})
// (the tests start at the first word of the port: not before the server is ready)
const log = process.env.SERVER_LOG ? createWriteStream(process.env.SERVER_LOG) : undefined
server.stdout.on('data', (chunk: Buffer) => {
  log?.write(chunk)
  if (chunk.includes('Started AsTestApplication')) {
    // (not through process.stdout, which the opened models keep quiet)
    writeSync(1, `Serves on port ${PORT}\n`)
  }
})
server.on('exit', async code => {
  await drop?.()
  process.exit(code ?? 0)
})
for (const signal of ['SIGTERM', 'SIGINT'] as const) {
  process.on(signal, () => server.kill('SIGTERM'))
}
