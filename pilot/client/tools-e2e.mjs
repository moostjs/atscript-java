/**
 * The tools of the app, used by the official MCP client: `pnpm --filter @atscript/java-pilot e2e:tools`.
 * One server for each form of the protocol. Needs what `e2e` needs.
 */
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { globSync } from 'node:fs'
import path from 'node:path'

import { Client } from '@atscript/db-client'

import { tools } from './tools.mjs'

const jar = globSync(path.join(import.meta.dirname, '../build/libs/pilot-*.jar')).find(f => !/-(plain|sources)\./.test(f))
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin/java') : 'java'

async function check(protocol, port, versions) {
  const url = `http://localhost:${port}`
  const server = spawn(java, ['-jar', jar, `--server.port=${port}`, `--spring.ai.mcp.server.protocol=${protocol}`], {
    stdio: ['ignore', 'ignore', 'inherit'],
  })
  try {
    for (let i = 0; ; i++) {
      if (await fetch(`${url}/api/bookings`).then(r => r.ok, () => false)) break
      assert(i < 150, 'the server did not start')
      await new Promise(done => setTimeout(done, 200))
    }
    const visits = new Client('/api/visits', { baseUrl: url })
    for (const version of versions) console.log(`${protocol}, client ${version}: ${await tools(url, version, visits)}`)
  } finally {
    server.kill()
  }
}

await Promise.all([
  check('STATELESS', 8093, ['legacy', 'auto']),
  check('STREAMABLE', 8094, ['legacy', 'auto']),
  check('MODERN', 8095, ['auto']),
])
