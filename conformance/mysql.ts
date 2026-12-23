/**
 * Compares the Java side with the TypeScript server on MySQL: both are asked some of the requests of
 * `db.ts` and `writes.ts`, of the same tables. Nothing of it is kept.
 *
 *   node conformance/mysql.ts mysql://root:<password>@127.0.0.1:3306/library [--every 20]
 *
 * For a server of its own: the databases `library` and `warehouse` there are dropped and made anew.
 * The address must name `library`, and may need `?allowPublicKeyRetrieval=true`.
 */
import { spawnSync } from 'node:child_process'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { parseArgs } from 'node:util'

const { values, positionals } = parseArgs({ allowPositionals: true, options: { every: { type: 'string', default: '20' } } })
const url = new URL(positionals[0]!)
const jdbc = new URL(url)
jdbc.username = jdbc.password = ''
jdbc.searchParams.set('user', decodeURIComponent(url.username))
jdbc.searchParams.set('password', decodeURIComponent(url.password))

const here = import.meta.dirname
const run = (cwd: string, command: string, ...args: string[]) =>
  spawnSync(command, args, { cwd, stdio: 'inherit' }).status === 0
const checks = {
  'db.ts': ['TableReaderTest.answersAsTheT*', 'TotalsReaderTest.answersAsTheT*', 'TableMetaTest.answersAsTheT*'],
  'writes.ts': ['TableWriterTest.answersAsTheT*'],
}
const compare = (out: string, tests: string[]) =>
  run(path.join(here, '..'), './gradlew', ':atscript-db:test', `-Ptables.dir=${out}`, `-Pdatabase.url=jdbc:${jdbc.href}`, ...tests.flatMap(test => ['--tests', `*${test}`]))
let right = true
for (const [script, tests] of Object.entries(checks)) {
  const out = mkdtempSync(path.join(tmpdir(), 'atscript-mysql-'))
  right =
    run(here, process.execPath, path.join(here, script), '--database', url.href, '--out', out, '--every', values.every) &&
    compare(out, tests) &&
    right
  // (last: it changes a row the answers are about)
  if (script === 'writes.ts') right = compare(out, ['MysqlTest']) && right
  rmSync(out, { recursive: true })
}
process.exit(right ? 0 : 1)
