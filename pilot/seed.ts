/** Creates the pilot's tables and fills them: `pnpm --filter @atscript/java-pilot seed`. */
import { syncSchema } from '@atscript/db/sync'
import { createAdapter } from '@atscript/db-postgres'

import { loadModels } from '../packages/java/src/graph.ts'
import config from './atscript.config.mjs'

const CUSTOMERS = 5000
const NAMES = ['Ann', 'Bo', 'Chloé', 'Dirk', 'Émile', 'Fatima', "Gus O'Neil", 'Hana', 'Iris', 'Jörg', 'Kim']
const PLACES = [['Utrecht', 'NL'], ['Paris', 'FR'], ['Köln', 'DE'], ['Porto', 'PT'], ['Cork', 'IE']]

const space = createAdapter(config.db.connection)
const models = await loadModels({ rootDir: `${import.meta.dirname}/${config.rootDir}`, plugins: config.plugins })
const Customer = models.get('customer.as')!.get('Customer')!
await syncSchema(space, [Customer])
const customers = space.getTable(Customer as never) as any
await customers.deleteMany({})
await customers.insertMany(
  Array.from({ length: CUSTOMERS }, (_, i) => {
    const [city, country] = PLACES[i % PLACES.length]!
    return {
      name: `${NAMES[i % NAMES.length]} ${i + 1}`,
      email: `Customer${i + 1}@example.com`,
      level: ['basic', 'silver', 'gold'][(i * 7) % 3],
      newsletter: i % 4 === 0,
      address: { city, country },
      stays: (i * 13) % 41,
      spent: ((i * 7919) % 100000) / 100 + '',
      lastVisit: i % 6 === 0 ? undefined : 1700000000000 + ((i * 104729) % 700) * 86400000,
      note: i % 3 === 0 ? 'prefers a quiet room' : undefined,
    }
  })
)
console.log(`${await customers.count()} customers`)
await space.close()
