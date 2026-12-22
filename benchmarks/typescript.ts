/** The TypeScript validator on the value of ModelBenchmark: `node benchmarks/typescript.ts`. */
import path from 'node:path'

import { Validator, serializeAnnotatedType } from '@atscript/typescript/utils'

import { loadModels } from '../packages/java/src/graph.ts'

const pilot = path.join(import.meta.dirname, '../pilot')
const { default: config } = await import(path.join(pilot, 'atscript.config.mjs'))
const models = await loadModels({ ...config, rootDir: path.join(pilot, config.rootDir) })
const type = models.get('booking.as')!.get('Booking')!
const valid = {
  email: 'ann@example.com', name: 'Ann', seats: 2, room: 'quiet', budget: '10.50',
  payment: { kind: 'invoice', company: 'Shop' }, guests: [{ name: 'Bo' }, { name: 'Cy' }], rules: true,
}
const invalid = { ...valid, email: 'annexample.com', seats: 20 }
const validator = new Validator(type)

function measure(name: string, run: () => unknown) {
  const until = (ms: number) => {
    let n = 0
    const start = performance.now()
    while (performance.now() - start < ms) {
      for (let i = 0; i < 500; i++) run()
      n += 500
    }
    return ((performance.now() - start) * 1e6) / n
  }
  until(1000)
  console.log(name.padEnd(18), Math.min(until(1000), until(1000), until(1000)).toFixed(0), 'ns')
}
measure('validateValid', () => validator.validate(valid, true))
measure('validateInvalid', () => validator.validate(invalid, true))
measure('serializeType', () => JSON.stringify(serializeAnnotatedType(type, { refDepth: 0.5 })))
