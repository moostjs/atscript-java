/** Classes come from the config an app has for `asc db sync`, whatever database it names. */
import assert from 'node:assert/strict'
import { execFileSync, spawnSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { test } from 'node:test'

const cli = path.join(import.meta.dirname, '../src/cli.ts')
const databases = [
  { name: 'postgres', plugin: 'PostgresPlugin', connection: 'postgresql://shop:secret@localhost:5432/shop' },
  { name: 'mysql', plugin: 'MysqlPlugin', connection: 'mysql://shop:secret@localhost:3306/shop' },
  { name: 'mongo', plugin: 'MongoPlugin', connection: 'mongodb://localhost:27017/shop?replicaSet=rs0' },
  { name: 'sqlite', plugin: undefined, connection: 'shop.db' },
]

for (const { name, plugin, connection } of databases) {
  test(`the config of ${name}`, () => {
    // (in the repository: the packages the config names are looked for from where it is)
    const dir = mkdtempSync(path.join(import.meta.dirname, '../../../.config-test-'))
    try {
      mkdirSync(path.join(dir, 'models'))
      writeFileSync(
        path.join(dir, 'models/product.as'),
        "@db.table 'products'\nexport interface Product {\n    @meta.id\n    id: number.int\n    name: string\n}\n"
      )
      const file = path.join(dir, 'atscript.config.mjs')
      writeFileSync(
        file,
        `import dbPlugin from '@atscript/db/plugin'
${plugin ? `import { ${plugin} } from '@atscript/db-${name}/plugin'\n` : ''}
export default {
  rootDir: 'models',
  plugins: [dbPlugin()${plugin ? `, ${plugin}()` : ''}],
  db: { adapter: '@atscript/db-${name}', connection: '${connection}' },
}
`
      )
      execFileSync(process.execPath, [cli, '--package', 'shop', '--out', 'out', '--config', file], { cwd: dir, stdio: 'pipe', timeout: 60_000 })
      const written = readdirSync(path.join(dir, 'out'), { recursive: true }).map(String)
      assert.ok(written.includes(path.join('shop', 'Product.java')), written.join(', '))
      assert.match(readFileSync(path.join(dir, 'out/shop/Product.java'), 'utf8'), /record Product\(/)
    } finally {
      rmSync(dir, { recursive: true })
    }
  })
}

test('a table says whose its rows are', () => {
  const dir = mkdtempSync(path.join(import.meta.dirname, '../../../.config-test-'))
  try {
    mkdirSync(path.join(dir, 'models'))
    writeFileSync(
      path.join(dir, 'models/invoice.as'),
      "@db.table 'invoices'\n@db.table.ownedBy 'tenantId'\nexport interface Invoice {\n    @meta.id\n    id: number.int\n    @db.column.collate 'binary'\n    tenantId: string\n}\n\n@db.view 'amounts'\n@db.view.for Invoice\nexport interface Amount {\n    id: Invoice.id\n}\n"
    )
    writeFileSync(
      path.join(dir, 'atscript.config.mjs'),
      "import dbPlugin from '@atscript/db/plugin'\nexport default { rootDir: 'models', plugins: [dbPlugin()], db: { adapter: '@atscript/db-sqlite', connection: 'shop.db' } }\n"
    )
    const run = spawnSync(process.execPath, [cli, '--package', 'shop', '--out', 'out'], { cwd: dir, encoding: 'utf8', timeout: 60_000 })
    assert.equal(run.status, 0, run.stderr)
    const all = readdirSync(path.join(dir, 'out'), { recursive: true }).map(String).filter(name => name.endsWith('.json'))
    const text = all.map(name => readFileSync(path.join(dir, 'out', name), 'utf8')).join('\n')
    assert.match(text, /"owner":\s*\{\s*"fields":\s*\[\s*\{\s*"name":\s*"tenantId",\s*"path":\s*"tenantId"/)
    // (libraries that do not know owners must not take it)
    assert.match(text, /"\$graph":\s*2/)
    assert.match(text, /"owner":\s*\{\s*"problem":\s*"it does not show/)
  } finally {
    rmSync(dir, { recursive: true })
  }
})
