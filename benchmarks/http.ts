/**
 * The same requests to the pilot's tables, answered by the Java server and by the TypeScript one in
 * turns, so that whatever else the machine does slows both: `node benchmarks/http.ts [warm-up ms]`.
 * Needs the server jar and the filled database, as the pilot's e2e does. Tells the answers per second of 8 clients, their median time, and the
 * processor time the server itself spends on one, which does not depend on the database.
 */
import { execFileSync, spawn } from 'node:child_process'
import { globSync } from 'node:fs'
import http from 'node:http'
import path from 'node:path'

const PORTS = { java: 8093, typescript: 8094 }
const pilot = path.join(import.meta.dirname, '../pilot')
const CLIENTS = 8
const ROUNDS = 4
const ROUND = 600


async function serveTypeScript() {
  const { AsDbController, TableController } = await import('@atscript/moost-db')
  const { createAdapter } = await import('@atscript/db-postgres')
  const { MoostHttp } = await import('@moostjs/event-http')
  const { Inherit, Moost } = await import('moost')
  const { loadModels } = await import('../packages/java/src/graph.ts')
  const { default: config } = await import(path.join(pilot, 'atscript.config.mjs'))
  const models = await loadModels({ rootDir: path.join(pilot, config.rootDir), plugins: config.plugins })
  const space = createAdapter(config.db.connection) as any
  class Customers extends AsDbController<any> {}
  class Visits extends AsDbController<any> {
    computeHost(rows: any[]) {
      for (const row of rows) row.until = row.from + row.hours * 3600000
    }
  }
  const app = new Moost()
  for (const [type, Controller, at] of [['Customer', Customers, 'api/customers'], ['VisitRow', Visits, 'api/visits']] as const) {
    Inherit()(Controller)
    TableController(space.get(models.get('customer.as')!.get(type)!), at)(Controller as never)
    app.registerControllers(Controller as never)
  }
  const server = new MoostHttp()
  app.adapter(server)
  await server.listen(PORTS.typescript)
  await app.init()
}

const requests: Array<[name: string, path: string, body?: (i: number) => unknown]> = [
  ['one row', 'customers/one/ID'],
  ['a page of 50', 'customers/pages?$size=50&$page=3'],
  ['filter, sort', "customers/query?level{gold,silver}^stays>20&$sort=-stays,name&$limit=20&$select=name,stays"],
  ['1000 rows', 'visits/query?$limit=1000&$select=id,customerId,room,from,hours'],
  ['related rows', 'customers/query?$limit=50&$sort=id&$with=visits($sort=-from&$limit=2)'],
  ['by related rows', "customers/query?visits=$some(room=quiet^hours>7)&$limit=20&$sort=id"],
  ['totals', 'visits/query?$groupBy=room&$select=room,sum(hours):h,count(*):n&$sort=room'],
  ['view, computed', 'visits/query?$limit=100&$sort=id&$select=customerName,until'],
  ['meta', 'customers/meta'],
  ['change a row', 'customers', i => ({ id: i, stays: i % 40 })],
  ['change 20 rows', 'customers', i => Array.from({ length: 20 }, (_, n) => ({ id: i + n, stays: (i + n) % 40 }))],
]

const agent = new http.Agent({ keepAlive: true, maxSockets: CLIENTS })
const send = (port: number, at: string, body?: unknown) =>
  new Promise<{ status: number; text: string }>((done, fail) => {
    const sent = body === undefined ? undefined : JSON.stringify(body)
    const request = http.request(
      { agent, port, host: '127.0.0.1', path: `/api/${encodeURI(at)}`, method: sent ? 'PATCH' : 'GET', headers: sent ? { 'content-type': 'application/json', 'content-length': Buffer.byteLength(sent) } : {} },
      response => {
        const chunks: Buffer[] = []
        response.on('data', chunk => chunks.push(chunk)).on('end', () => done({ status: response.statusCode!, text: Buffer.concat(chunks).toString() }))
      }
    )
    request.on('error', fail).end(sent)
  })

/** Milliseconds a process has used of the processor. */
const used = (pid: number) => {
  const parts = execFileSync('ps', ['-o', 'cputime=', '-p', String(pid)]).toString().trim().split(':').map(Number)
  return parts.reduce((sum, part) => sum * 60 + part, 0) * 1000
}

type TServer = keyof typeof PORTS

function start(name: TServer) {
  if (name === 'typescript') return spawn(process.execPath, [import.meta.filename, 'serve'], { stdio: 'ignore' })
  const jar = globSync(path.join(pilot, 'build/libs/pilot-*.jar')).find(f => !/-(plain|sources)\./.test(f))!
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin/java') : 'java'
  return spawn(java, ['-jar', jar, `--server.port=${PORTS.java}`], { stdio: 'ignore' })
}

async function measure(warm: number) {
  const names = Object.keys(PORTS) as TServer[]
  const servers = names.map(name => ({ name, port: PORTS[name], process: start(name) }))
  const table: Record<string, Record<string, string>> = {}
  try {
    for (const { name, port } of servers) {
      for (let i = 0; ; i++) {
        if (await send(port, 'customers/meta').then(r => r.status === 200, () => false)) break
        if (i > 100) throw new Error(`the ${name} server did not start`)
        await new Promise(done => setTimeout(done, 200))
      }
    }
    const first = JSON.parse((await send(PORTS.java, 'customers/query?$select=id&$sort=id&$limit=1')).text)[0].id
    for (const [what, at, body] of requests) {
      let next = 0
      const run = async (port: number, ms: number) => {
        const times: number[] = []
        const until = performance.now() + ms
        await Promise.all(Array.from({ length: CLIENTS }, async (_, client) => {
          while (performance.now() < until) {
            const begun = performance.now()
            // (each client has rows of its own to change: none waits for another)
            const r = await send(port, at.replace('ID', String(first + (next++ % 5000))), body?.(first + client * 600 + (next % 500)))
            if (r.status !== 200) throw new Error(`${what}: ${r.status} ${r.text.slice(0, 200)}`)
            times.push(performance.now() - begun)
          }
        }))
        return times
      }
      const told = servers.map(server => ({ ...server, times: [] as number[], cpu: 0 }))
      for (const { port } of told) await run(port, warm)
      for (let round = 0; round < ROUNDS; round++) {
        for (const server of round % 2 ? told.toReversed() : told) {
          const before = used(server.process.pid!)
          server.times.push(...(await run(server.port, ROUND)))
          server.cpu += used(server.process.pid!) - before
        }
      }
      table[what] = Object.fromEntries(told.map(({ name, times, cpu }) => {
        times.sort((a, b) => a - b)
        const perSecond = Math.round((times.length / (ROUNDS * ROUND)) * 1000)
        return [name, `${perSecond}/s  ${times[times.length >> 1]!.toFixed(1)} ms  ${(cpu / times.length).toFixed(2)} ms`]
      }))
    }
  } finally {
    for (const server of servers) server.process.kill()
  }
  return table
}

if (process.argv[2] === 'serve') {
  await serveTypeScript()
} else {
  console.table(await measure(Number(process.argv[2] ?? 1500)))
  process.exit(0)
}
