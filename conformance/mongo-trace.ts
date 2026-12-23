/**
 * What a request does to a database of MongoDB, and undoing it. No transaction is around the
 * request: the server would act differently in one. The log of the replica set tells what changed.
 */
import { BSON, type Document, type ObjectId, type Timestamp } from 'mongodb'

import type { Mongo } from './space.ts'

const { EJSON } = BSON

interface TEntry extends Document {
  op: string
  ns: string
  o: Document
  o2?: Document
}

const sorted = (value: any): any =>
  Array.isArray(value) ? value.map(sorted)
  : value && typeof value === 'object' ? Object.fromEntries(Object.keys(value).sort().map(key => [key, sorted(value[key])]))
  : value

export async function traceOf({ client, db }: Mongo) {
  const log = client.db('local').collection('oplog.rs')
  const stored = new Map<string, Document>()
  let from: Timestamp
  const now = async () => (await log.find().sort({ $natural: -1 }).limit(1).next())!.ts as Timestamp
  const keyOf = (name: string, id: unknown) => `${name} ${EJSON.stringify(id, { relaxed: false })}`
  const line = (name: string, doc: Document) => `${name} ${JSON.stringify(sorted(EJSON.serialize(doc, { relaxed: false })))}`

  /** The documents that were written, by collection and id. */
  async function changed(): Promise<Map<string, [string, unknown]>> {
    const out = new Map<string, [string, ObjectId]>()
    const add = (entry: TEntry) => {
      for (const inner of (entry.o?.applyOps ?? []) as TEntry[]) add(inner)
      if (!'iud'.includes(entry.op) || !entry.ns.startsWith(`${db.databaseName}.`)) return
      const name = entry.ns.slice(db.databaseName.length + 1)
      const id = (entry.op === 'u' ? entry.o2! : entry.o)._id
      out.set(keyOf(name, id), [name, id])
    }
    for await (const entry of log.find({ ts: { $gt: from } })) add(entry as unknown as TEntry)
    return out
  }

  return {
    /** Keeps the documents there are. */
    async start() {
      for (const { name } of await db.listCollections({ type: 'collection' }).toArray()) {
        for await (const doc of db.collection(name).find({}, { promoteValues: false } as never)) stored.set(keyOf(name, doc._id), doc)
      }
      from = await now()
    },

    /** The documents gone and the new ones since the last time, as text; the old ones are put back. */
    async takeBack(): Promise<[string[], string[]]> {
      const gone: string[] = []
      const made: string[] = []
      const writes = await changed()
      for (const [key, [name, id]] of writes) {
        const [before, after] = [stored.get(key), await db.collection(name).findOne({ _id: id as never }, { promoteValues: false })]
        const [old, fresh] = [before && line(name, before), after && line(name, after)]
        if (old === fresh) continue
        if (old) gone.push(old)
        if (fresh) made.push(fresh)
      }
      // (all go before any comes back: their keys may be in the way)
      for (const [name, id] of writes.values()) await db.collection(name).deleteOne({ _id: id as never })
      for (const [key, [name]] of writes) if (stored.has(key)) await db.collection(name).insertOne(stored.get(key)!)
      if (writes.size > 0) from = await now()
      return [gone.sort(), made.sort()]
    },
  }
}
