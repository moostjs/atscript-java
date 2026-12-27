import assert from 'node:assert/strict'

import { Client, StreamableHTTPClientTransport } from '@modelcontextprotocol/client'

/**
 * The tools of the server at `url`, used by the official client of the protocol. It checks each
 * result with data against the output schema it was served. `version`: what the client speaks.
 */
export async function tools(url, version, visits) {
  const client = new Client({ name: 'pilot', version: '1.0.0' }, { versionNegotiation: { mode: version } })
  await client.connect(new StreamableHTTPClientTransport(new URL('/mcp', url)))
  try {
    const served = new Map((await client.listTools()).tools.map(tool => [tool.name, tool]))
    assert.deepEqual([...served.keys()].sort(), ['book_visit', 'find_customers'])
    assert.equal(served.get('find_customers').annotations.readOnlyHint, true)
    assert.equal(served.get('book_visit').title, 'Book a visit')
    const use = (name, input) => client.callTool({ name, arguments: input })

    const found = await use('find_customers', { country: 'NL', level: 'gold', limit: 3 })
    const { rows, total } = found.structuredContent
    assert(!found.isError && rows.length === 3 && total > 3)
    assert(rows.every(row => row.address.country === 'NL' && row.level === 'gold' && !('note' in row)))
    assert(Number(rows[0].spent) >= Number(rows[2].spent))

    const visit = { customerId: rows[0].id, room: 'quiet', from: Date.UTC(2025, 0, 9), hours: 2 }
    const { id } = (await use('book_visit', visit)).structuredContent
    assert.deepEqual(await visits.one(id), { id, ...visit, customerName: rows[0].name, until: Date.UTC(2025, 0, 9, 2) })
    await visits.remove(id)

    const nobody = await use('book_visit', { ...visit, customerId: 999999999 })
    assert(nobody.isError && /NO_CUSTOMER/.test(nobody.content[0].text))
    const long = await use('book_visit', { ...visit, hours: 13 })
    assert(long.isError && /hours/.test(long.content[0].text))
    return client.getNegotiatedProtocolVersion()
  } finally {
    await client.close()
  }
}
