import { cpSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'

import { Mongo, openTables } from '../conformance/space.ts'

/** The files with a variant for MongoDB, `<name>-mongo.as`: the same tables, declared for its indexes. */
const VARIANTS = ['article', 'vec-note', 'search-snippets']

/** The models of `as-test/packages/db-ops/src`, without those the database cannot hold. */
export async function openModels(root: string, driver: unknown) {
  const schema = path.join(root, 'schema')
  if (!(driver instanceof Mongo)) {
    return openTables(schema, driver, [
      '**/*-mongo.as', '**/search-people.as', '**/search-variants.as', '**/search-dealers.as', '**/grouped-search-atlas.as',
    ])
  }
  // (a variant takes the place of the other file, and its names: the controllers are the same)
  const own = mkdtempSync(path.join(tmpdir(), 'as-test-schema-'))
  try {
    for (const file of readdirSync(schema)) {
      if (file.endsWith('.as')) cpSync(path.join(schema, file), path.join(own, file))
    }
    for (const name of VARIANTS) {
      const variant = path.join(own, `${name}-mongo.as`)
      writeFileSync(path.join(own, `${name}.as`), readFileSync(variant, 'utf8').replace(/^(export interface \w+)Mongo\b/gm, '$1'))
      rmSync(variant)
    }
    return await openTables(own, driver)
  } finally {
    rmSync(own, { recursive: true })
  }
}
