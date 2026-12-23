import path from 'node:path'

import { openTables } from '../conformance/space.ts'

/** The models of `as-test/packages/db-ops/src`, without those only MongoDB can hold. */
export const openModels = (root: string, driver: unknown) =>
  openTables(path.join(root, 'schema'), driver, [
    '**/*-mongo.as', '**/search-people.as', '**/search-variants.as', '**/search-dealers.as', '**/grouped-search-atlas.as',
  ])
