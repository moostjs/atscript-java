/**
 * The golden answers from SQLite: some of the requests of `db.ts` and `writes.ts`, to tables in a
 * real database, which is kept beside the answers for the Java side to be asked the same.
 *
 *   node conformance/sqlite.ts
 */
import { spawnSync } from 'node:child_process'
import path from 'node:path'

const here = import.meta.dirname
const out = path.join(here, 'golden/sqlite')
// (one after the other: each makes the same database anew)
for (const script of ['db.ts', 'writes.ts']) {
  const { status } = spawnSync(
    process.execPath,
    [path.join(here, script), '--out', out, '--database', `sqlite:${path.join(out, 'tables.db')}`, '--every', '40'],
    { stdio: 'inherit' }
  )
  if (status !== 0) process.exit(status ?? 1)
}
