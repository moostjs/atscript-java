/**
 * Compares the Java side with the TypeScript server on PostgreSQL, MySQL, MariaDB, SQL Server or MongoDB: both are asked some of the
 * requests of `db.ts` and `writes.ts`, of the same tables. Nothing of it is kept.
 *
 *   node conformance/live.ts postgresql://postgres:<password>@127.0.0.1:5432/library [--every 20]
 *   node conformance/live.ts mysql://root:<password>@127.0.0.1:3306/library [--every 20]
 *   node conformance/live.ts mariadb://root:<password>@127.0.0.1:3306/library [--every 20]
 *   node conformance/live.ts 'mssql://sa:<password>@127.0.0.1:1433/library?trustServerCertificate=true' [--every 20]
 *   node conformance/live.ts mongodb://127.0.0.1:27017/library?replicaSet=rs0 [--every 20]
 *
 * The address may be in LIVE_DATABASE instead: others on the computer can read the arguments of a
 * program. The programs started here get it that way.
 *
 * With `--report <path>` all differences are written to files that begin so.
 *
 * For a server of its own: the databases `library` and (MySQL) `warehouse` there are dropped and made
 * anew. The address must name `library`; that of MySQL may need `?allowPublicKeyRetrieval=true`, and
 * MongoDB has to be a replica set. PostgreSQL needs PostGIS, pgvector and an empty database: tables of
 * the same names are dropped there, and the schemas `library` and `warehouse`.
 * SQL Server needs a database that is there, of any name: everything in it is dropped. With `--new` it
 * is made for the run and dropped afterwards; on Azure SQL, MSSQL_ELASTIC_POOL names the elastic pool for it.
 */
import { spawnSync } from 'node:child_process'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { dropMssql, makeMssql, mssqlAddress } from './space.ts'

const { values, positionals } = parseArgs({ allowPositionals: true, options: { every: { type: 'string', default: '20' }, report: { type: 'string' }, new: { type: 'boolean', default: false } } })
// (one adapter is for both; the driver of Java is another)
const given = positionals[0] ?? process.env.LIVE_DATABASE
if (!given) throw new Error('Which database? Give its address, or put it into LIVE_DATABASE')
const maria = given.startsWith('mariadb:')
const url = new URL(given.replace(/^mariadb:/, 'mysql:'))
const mongo = url.protocol === 'mongodb:'
let address = url.href
if (url.protocol === 'mssql:') {
  address = `${mssqlAddress(url)};user=${decodeURIComponent(url.username)};password={${decodeURIComponent(url.password).replaceAll('}', '}}')}}`
} else if (!mongo) {
  const jdbc = new URL(url)
  jdbc.username = jdbc.password = ''
  jdbc.searchParams.set('user', decodeURIComponent(url.username))
  jdbc.searchParams.set('password', decodeURIComponent(url.password))
  address = `jdbc:${maria ? jdbc.href.replace(/^mysql:/, 'mariadb:') : jdbc.href}`
}

const here = import.meta.dirname
const run = (cwd: string, database: string, command: string, ...args: string[]) =>
  spawnSync(command, args, { cwd, stdio: 'inherit', env: { ...process.env, LIVE_DATABASE: database } }).status === 0
const checks = {
  'db.ts': ['TableReaderTest.answersAsTheT*', 'TotalsReaderTest.answersAsTheT*', 'TableMetaTest.answersAsTheT*'],
  'writes.ts': ['TableWriterTest.answersAsTheT*'],
}
const own = { 'mongodb:': 'MongoTest', 'postgresql:': 'PostgresTest', 'mssql:': 'MssqlTest' }[url.protocol] ?? 'MysqlTest'
const compare = (out: string, tests: string[], module = 'atscript-db') =>
  run(path.join(here, '..'), address, './gradlew', `:${module}:test`, `-Ptables.dir=${out}`, ...(values.report ? [`-Ptables.report=${values.report}-${module}-${tests[0]!.split('.')[0]}`] : []), ...tests.flatMap(test => ['--tests', `*${test}`]))
// (made at the server's own database)
const name = url.pathname.slice(1)
const server = Object.assign(new URL(url), { pathname: '/master' }).href
if (values.new) await makeMssql(server, name)
let right = true
for (const [script, tests] of Object.entries(checks)) {
  const out = mkdtempSync(path.join(tmpdir(), 'atscript-live-'))
  right =
    run(here, url.href, process.execPath, path.join(here, script), '--out', out, '--every', values.every) &&
    compare(out, tests) &&
    right
  // (last: it changes a row the answers are about)
  if (script === 'writes.ts') right = compare(out, [own, 'OpLimitsTest']) && right
  // (by itself: the one before empties the table both write)
  if (script === 'writes.ts') right = compare(out, ['ScopedWritesTest']) && right
  if (script === 'writes.ts' && own === 'PostgresTest') right = compare(out, ['AtscriptAutoConfigurationTest'], 'atscript-spring-boot-starter') && right
  rmSync(out, { recursive: true })
}
if (values.new) await dropMssql(server, name)
process.exit(right ? 0 : 1)
