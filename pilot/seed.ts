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
const [Customer, Visit, VisitRow] = ['Customer', 'Visit', 'VisitRow'].map(name => models.get('customer.as')!.get(name)!) as [any, any, any]
const WorkflowState = models.get('stay.as')!.get('WorkflowState')! as any
const Preset = models.get('presets.as')!.get('TablePreset')! as any
await syncSchema(space, [Customer, Visit, VisitRow, Preset, WorkflowState])
await (space.getTable(Preset) as any).deleteMany({})
await (space.getTable(WorkflowState) as any).deleteMany({})
const customers = space.getTable(Customer) as any
const visits = space.getTable(Visit) as any
await visits.deleteMany({})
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
const ids = (await customers.findMany({ controls: { $select: ['id'], $sort: { id: 1 } } })).map((c: any) => c.id)
// (every fourth customer never came; of the others, one to nine visits)
const made = ids.flatMap((customerId: number, i: number) =>
  Array.from({ length: i % 4 === 3 ? 0 : 1 + (i % 9) }, (_, n) => ({
    customerId,
    room: ['quiet', 'open', 'meeting'][(i + n) % 3],
    from: 1700000000000 + (i * 31 + n) * 3600000,
    hours: 1 + ((i + n) % 8),
  }))
)
for (let at = 0; at < made.length; at += 5000) await visits.insertMany(made.slice(at, at + 5000))
console.log(`${await customers.count()} customers, ${await visits.count()} visits`)
await space.close()
