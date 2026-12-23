/**
 * Starts the Java server in place of the TypeScript one of `as-test`: the HTTP tests there run it
 * when `SERVER_CMD` names it, with the environment they give their own.
 *
 *   SERVER_CMD="node <atscript-java>/as-test/serve.ts" DB_ADAPTER=postgres POSTGRES_URI=… \
 *     vitest run        (in as-test/packages/db-ops)
 *
 * The tables are made here, in a database of the run: the tests drop it. Needs `:as-test:bootJar`.
 */
import { spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { createWriteStream, writeSync } from 'node:fs'
import path from 'node:path'

import { isDbEntityType } from '@atscript/db'
import { SchemaSync } from '@atscript/db/sync'
import { PgDriver } from '@atscript/db-postgres'
import { openModels } from './models.ts'

const { PORT, DB_ADAPTER, POSTGRES_URI, E2E_RUN_ID, JAVA_HOME } = process.env
if (DB_ADAPTER !== 'postgres' || !POSTGRES_URI) {
  console.error('Only DB_ADAPTER=postgres, with a POSTGRES_URI')
  process.exit(2)
}
const name = `astest_${E2E_RUN_ID}_${randomBytes(4).toString('hex')}`
const url = new URL(POSTGRES_URI)
const admin = new PgDriver({ connectionString: POSTGRES_URI, max: 1 })
// (one at a time: adding PostGIS takes much memory, and several servers may start at once)
await admin.all('SELECT pg_advisory_lock(20261223)')
// (texts in the order of their characters, as the tests sort them)
await admin.exec(`CREATE DATABASE "${name}" TEMPLATE template0 LOCALE 'C.UTF-8'`)

const driver = new PgDriver(Object.assign(new URL(url), { pathname: `/${name}` }).href)
await driver.exec('CREATE EXTENSION IF NOT EXISTS postgis')
await driver.exec('CREATE EXTENSION IF NOT EXISTS vector')
await admin.close()
const { models, space } = await openModels(path.resolve('src'), driver)
const tables = [...models.values()].flatMap(types => [...types.values()].filter(isDbEntityType))
await new SchemaSync(space).run(tables as never, { force: true })
await driver.close()

const jar = path.join(import.meta.dirname, 'build/libs/as-test-0.1.0-SNAPSHOT.jar')
const server = spawn(JAVA_HOME ? path.join(JAVA_HOME, 'bin/java') : 'java', ['-XX:TieredStopAtLevel=1', '-jar', jar], {
  env: {
    ...process.env,
    SERVER_PORT: PORT,
    SPRING_DATASOURCE_URL: `jdbc:postgresql://${url.host}/${name}`,
    SPRING_DATASOURCE_USERNAME: decodeURIComponent(url.username),
    SPRING_DATASOURCE_PASSWORD: decodeURIComponent(url.password),
  },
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
server.on('exit', code => process.exit(code ?? 0))
for (const signal of ['SIGTERM', 'SIGINT'] as const) {
  process.on(signal, () => server.kill('SIGTERM'))
}
