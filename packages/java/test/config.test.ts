/** Classes come from the config an app has for `asc db sync`, whatever database it names. */
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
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
