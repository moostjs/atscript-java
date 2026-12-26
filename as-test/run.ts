/**
 * Runs the HTTP tests of `as-test` against the Java server, and compares what fails with
 * `expected.ts`.
 *
 *   POSTGRES_URI=postgresql://… node as-test/run.ts [--root <as-test>] [--parts 5] [<file filter>…]
 *   MYSQL_URI=mysql://… node as-test/run.ts --database mysql …
 *   MSSQL_URI=mssql://… node as-test/run.ts --database mssql …
 *   MONGODB_URI=mongodb://127.0.0.1:… node as-test/run.ts --database mongodb …
 *   MONGODB_URI=mongodb://127.0.0.1:…/?directConnection=true node as-test/run.ts --database mongodb --atlas …
 *   node as-test/run.ts --database sqlite …
 *
 * Needs `./gradlew :as-test:bootJar` (with `-Pdatabase=` for another than PostgreSQL), and a server
 * where databases may be made: PostgreSQL with PostGIS and pgvector, SQL Server 2022 or later (with
 * `--parts 1`: it fills the search indexes of new databases slowly), MongoDB as a replica set. Each
 * part of the tests has its own. With filters, only the files whose names hold one run.
 */
import { spawn } from 'node:child_process'
import { mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { EXPECTED, type Expected } from './expected.ts'

/** They need Atlas Search: other databases skip them, and on MongoDB without it they would wait. */
const OTHERS = /^(85-mongo|86-mongo|180-search-snippets)/

interface Report {
  testResults: {
    name: string
    status: string
    message: string
    assertionResults: { title: string; status: string; failureMessages: string[] }[]
  }[]
}

const { values, positionals } = parseArgs({
  allowPositionals: true,
  options: {
    root: { type: 'string', default: path.join(import.meta.dirname, '../../as-test') },
    parts: { type: 'string', default: '5' },
    port: { type: 'string', default: '3561' },
    database: { type: 'string', default: 'postgres' },
    atlas: { type: 'boolean', default: false },
  },
})
const address = { postgres: 'POSTGRES_URI', mysql: 'MYSQL_URI', mssql: 'MSSQL_URI', mongodb: 'MONGODB_URI' }[values.database]
if (address && !process.env[address]) {
  console.error(`${address} is not set`)
  process.exit(2)
}
// (as-test drops databases of its own there, whose names others may use on a shared server)
if (address === 'MONGODB_URI' && !['127.0.0.1', 'localhost'].includes(new URL(process.env[address]!).hostname)) {
  console.error(`${address} is not of this computer`)
  process.exit(2)
}
const home = path.resolve(values.root, 'packages/db-ops')
const files = readdirSync(path.join(home, 'test/suites'))
  .filter(name => name.endsWith('.test.ts') && !(values.database === 'mongodb' && !values.atlas && OTHERS.test(name)))
  .filter(name => positionals.length === 0 || positionals.some(one => name.includes(one)))
  .sort((a, b) => parseInt(a) - parseInt(b) || a.localeCompare(b))
const parts = Math.min(Number(values.parts), files.length)
const size = Math.ceil(files.length / parts)
const out = mkdtempSync(path.join(tmpdir(), 'as-test-'))

/** The report of some files, run one after another on a server of their own. */
function run(part: number): Promise<Report> {
  const file = path.join(out, `${part}.json`)
  const names = files.slice(part * size, (part + 1) * size).map(name => `test/suites/${name}`)
  return new Promise((resolve, reject) => {
    let said = ''
    const child = spawn('node_modules/.bin/vitest', ['run', '--reporter=json', `--outputFile=${file}`, ...names], {
      cwd: home,
      env: {
        ...process.env,
        SERVER_CMD: `node ${path.join(import.meta.dirname, 'serve.ts')}`,
        TEST_PORT: String(Number(values.port) + part),
        DB_ADAPTER: values.database,
        E2E_ADAPTER: values.database,
        // (as-test need not be built: nothing of its server runs)
        E2E_PREFLIGHT_DONE: '1',
        // (the tables take minutes on a server far away)
        E2E_SERVER_STARTUP_MS: process.env.E2E_SERVER_STARTUP_MS ?? '60000',
      },
    })
    for (const stream of [child.stdout, child.stderr]) stream.on('data', chunk => (said += chunk))
    child.on('error', reject)
    child.on('exit', () => {
      try {
        const report: Report = JSON.parse(readFileSync(file, 'utf8'))
        // (the server did not start, or did not take the first rows)
        if (report.testResults.length === 0) throw new Error('none')
        resolve(report)
      } catch {
        reject(new Error(`Part ${part + 1} did not run:\n${said.slice(-3000)}`))
      }
    })
  })
}

const reports = await Promise.all(
  Array.from({ length: parts }, (_, part) => part).filter(part => part * size < files.length).map(run)
)
rmSync(out, { recursive: true })

const reasonOf = (id: string): Expected | undefined =>
  EXPECTED.find(one => (one.on ?? values.database) === values.database && one.tests.some(test => (test.endsWith('*') ? id.startsWith(test.slice(0, -1)) : test === id)))
const idOf = (title: string) => /^\d+\w*\.\w+/.exec(title)?.[0] ?? title
const count = { passed: 0, skipped: 0, missing: 0, differs: 0, inside: 0 }
const problems: string[] = []
/** By number: several tests may share one, and then one that fails is enough. */
const outcomes = new Map<string, { failed: boolean; title: string }>()
for (const { testResults } of reports) {
  for (const suite of testResults) {
    const name = path.basename(suite.name, '.test.ts')
    // (what is prepared for the tests failed: none of them counts as failed, and all have to be expected)
    const unprepared = suite.status === 'failed' && !suite.assertionResults.some(test => test.status === 'failed')
    if (unprepared && !suite.assertionResults.every(test => test.status !== 'skipped' || reasonOf(idOf(test.title)))) {
      problems.push(`${name} did not run: ${suite.message.slice(0, 500)}`)
    }
    for (const { title, status, failureMessages } of suite.assertionResults) {
      const id = idOf(title)
      const reason = reasonOf(id)
      const failed = status === 'failed' || (unprepared && status === 'skipped' && reason !== undefined)
      if (failed && reason) count[reason.kind]++
      else if (failed) problems.push(`${name}: ${title}\n    ${failureMessages[0]?.split('\n    at ')[0]?.slice(0, 700)}`)
      else count[status === 'passed' ? 'passed' : 'skipped']++
      if (reason && !reason.either && (failed || status === 'passed')) {
        outcomes.set(id, { failed: failed || (outcomes.get(id)?.failed ?? false), title })
      }
    }
  }
}
for (const { failed, title } of outcomes.values()) {
  if (!failed) problems.push(`Passes, and is still in expected.ts: ${title}`)
}
console.log(
  `${count.passed} passed, ${count.skipped} skipped by as-test; expected not to: ` +
    `${count.missing} missing, ${count.differs} differ on purpose, ${count.inside} look inside the TypeScript server`
)
if (problems.length > 0) {
  console.error(`\n${problems.length} not as expected:\n\n${problems.join('\n\n')}`)
  process.exit(1)
}
