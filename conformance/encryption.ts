/**
 * Sealed values as `@atscript/db` makes them, but the same each time: the number that must never be used
 * twice is made of the value here.
 *
 *   node conformance/encryption.ts     the golden ones, with keys of every form and values that cannot be read
 */
import { createCipheriv, createHash } from 'node:crypto'
import { writeFileSync } from 'node:fs'
import path from 'node:path'

import { DbEncryption } from '@atscript/db'

export const KEY = Buffer.alloc(32).toString('base64')

export function sealed(value: unknown, key = Buffer.from(KEY, 'base64'), id = 'k'): string {
  const text = JSON.stringify(value)
  const iv = createHash('sha256').update(text).digest().subarray(0, 12)
  const cipher = createCipheriv('aes-256-gcm', key, iv)
  const made = Buffer.concat([cipher.update(text, 'utf8'), cipher.final()])
  return ['aes1', id, ...[iv, cipher.getAuthTag(), made].map(part => part.toString('base64url'))].join('$')
}

if (import.meta.main) {
  const bytes = Buffer.from(Array.from({ length: 32 }, (_, i) => (i * 37 + 200) % 256))
  const keys: Record<string, string> = {
    hex: bytes.toString('hex'), HEX: bytes.toString('hex').toUpperCase(), base64: bytes.toString('base64'), base64url: bytes.toString('base64url'), text: '0123456789 abcdefghijklmnopqr-é', 'short.er_1-2': 'YWJj/+'.repeat(6).slice(0, 32),
  }
  const values: unknown[] = ['', 'pin 1234', '\u{1F600} \u00e9\ud800', 0, -1.5, 1e21, 5e-324, true, false, [], {}, [1, null, 'x'], { b: 1, a: { c: [] }, 2: 'x' }, '12.50', '9223372036854775807', 'aes1$k$a$b$c', 'x'.repeat(5000), '"\\/\n\u2028']
  const made: unknown[] = []
  for (const id of Object.keys(keys)) {
    const own = new DbEncryption({ defaultKeyId: id, keys })
    for (const value of values) {
      const text = await own.encrypt(value)
      made.push([id, value, text])
    }
  }
  const reader = new DbEncryption({ defaultKeyId: 'hex', keys })
  const good = (made[1] as string[])[2]!
  const [version, id, iv, tag, text] = good.split('$') as [string, string, string, string, string]
  const other = (part: string) => (part[0] === 'A' ? 'B' : 'A') + part.slice(1)
  const broken: unknown[] = []
  for (const bad of [
    [version, 'none', iv, tag, text], [version, 'base64', iv, tag, text], [version, 'text', iv, tag, text], [version, id, other(iv), tag, text], [version, id, iv, other(tag), text], [version, id, iv, tag, other(text)],
    [version, id, iv.slice(4), tag, text], [version, id, iv, tag.slice(4), text], [version, id, iv, tag, text.slice(4)], [version, id, 'a', tag, text],
  ].map(parts => parts.join('$'))) {
    broken.push([bad, await reader.decrypt(bad, { table: 'vaults', field: 'pin' }).then(value => ({ value }), error => ({ code: error.code, message: error.message }))])
  }
  const plain = ['', 'pin', `${good} `, good.replace('aes1', 'aes2'), `${good}$x`, 5, true, good].map(value => [value, reader.isEnvelope(value)])
  writeFileSync(path.join(import.meta.dirname, 'golden/encryption.json'), `${JSON.stringify({ keys, sealed: made, broken, plain })}\n`)
}
