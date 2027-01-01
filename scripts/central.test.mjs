/** `node --test scripts/central.test.mjs`: nothing here asks the Keychain or the network. */
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import { after, beforeEach, test } from 'node:test'

import { check, main, tokenFromKeychain, upload } from './central.mjs'

const ID = '28570f16-da32-4c14-bd2e-c1acc0782365'
const TOKEN = Buffer.from('made-up-name:made-up-password').toString('base64')
const root = mkdtempSync(path.join(tmpdir(), 'central-'))
after(() => rmSync(root, { recursive: true }))
globalThis.fetch = () => assert.fail('a test went to the network')

const POM = `<project><name>x</name><description>x</description><url>x</url><licenses><license/></licenses>
<developers><developer/></developers><scm><connection>x</connection><developerConnection>x</developerConnection></scm></project>`

let dir
let said
const say = text => said.push(text)
const at = (artifact, version = '1.2.3') => path.join(dir, 'dev/atscript', artifact, version)
function put(artifact, name, content = name, version = '1.2.3') {
  const file = path.join(at(artifact, version), name)
  mkdirSync(path.dirname(file), { recursive: true })
  writeFileSync(file, content)
  writeFileSync(`${file}.asc`, 'signature')
  writeFileSync(`${file}.asc.md5`, 'left out')
  for (const kind of ['md5', 'sha1', 'sha256']) writeFileSync(`${file}.${kind}`, createHash(kind).update(content).digest('hex'))
}
function library(artifact, version = '1.2.3') {
  for (const end of ['.jar', '-sources.jar', '-javadoc.jar', '.module']) put(artifact, `${artifact}-${version}${end}`, undefined, version)
  put(artifact, `${artifact}-${version}.pom`, POM, version)
}
beforeEach(() => {
  dir = mkdtempSync(path.join(root, 'repo-'))
  said = []
  library('atscript-db')
  put('dev.atscript.gradle.plugin', 'dev.atscript.gradle.plugin-1.2.3.pom', POM.replace('<name>', '<packaging>pom</packaging><name>'))
  writeFileSync(path.join(dir, 'dev/atscript/atscript-db/maven-metadata.xml'), 'left out')
})

/** Central, as far as it is asked. */
function central(...states) {
  const asked = []
  const answers = [new Response(ID, { status: 201 }), ...states.map(one => (one instanceof Response ? one : Response.json({ deploymentId: ID, ...one })))]
  return {
    asked,
    fetch: async (url, init) => {
      asked.push({ url: String(url), ...init })
      return answers.shift() ?? assert.fail('asked too often')
    },
    pause: async () => {},
  }
}

test('takes the files of the version, and no others', () => {
  library('atscript-db', '1.2.2')
  const { files, artifacts, problems } = check(dir, '1.2.3')
  assert.deepEqual(problems, [])
  assert.deepEqual(artifacts, ['atscript-db', 'dev.atscript.gradle.plugin'])
  assert.equal(files.length, 6 * 5)
  assert(files.every(file => file.includes('/1.2.3/') && !/metadata|\.asc\./.test(file)))
})

test('tells what Central would refuse', () => {
  const file = path.join(at('atscript-db'), 'atscript-db-1.2.3')
  rmSync(`${file}.jar.asc`)
  rmSync(`${file}-javadoc.jar`)
  rmSync(`${file}-sources.jar.sha1`)
  writeFileSync(`${file}.module.md5`, 'other')
  put('atscript-db', 'atscript-db-1.2.3.pom', POM.replace('<developerConnection>x</developerConnection>', '').replace('<name>x', '<name>x-SNAPSHOT'))
  library('atscript-old', '1.2.2')
  assert.deepEqual(check(dir, '1.2.3').problems.sort(), [
    'The md5 checksum of atscript-db-1.2.3.module is wrong',
    'atscript-db-1.2.3-sources.jar has no sha1 checksum',
    'atscript-db-1.2.3.jar is not signed',
    'atscript-db-1.2.3.pom has no <developerConnection>',
    'atscript-db-1.2.3.pom refers to a SNAPSHOT',
    'atscript-old has no version 1.2.3',
    'dev/atscript/atscript-db/1.2.3 has no atscript-db-1.2.3-javadoc.jar',
  ])
  for (const version of ['1.2.3-SNAPSHOT', 'v1.2.3', '../1.2.3', '']) assert.equal(check(dir, version).problems.length, 1)
  assert.equal(check(path.join(dir, 'none'), '1.2.3').problems.length, 1)
})

test('tells of a dependency without a version', () => {
  const needs = (version, more = '') =>
    POM.replace('</project>', `${more}<dependencies><dependency><artifactId>a</artifactId><version>1</version></dependency>
      <dependency><artifactId>b</artifactId>${version}</dependency></dependencies></project>`)
  const problems = pom => (put('atscript-db', 'atscript-db-1.2.3.pom', pom), check(dir, '1.2.3').problems)
  assert.deepEqual(problems(needs('')), ['atscript-db-1.2.3.pom has no version for b'])
  assert.deepEqual(problems(needs('<version>2</version>')), [])
  assert.deepEqual(problems(needs('', '<dependencyManagement><dependencies/></dependencyManagement>')), [])
})

const never = { read: () => assert.fail('the token was read'), fetch: () => assert.fail('something was sent') }

test('uploads nothing and reads no token unless it is asked to', async () => {
  assert.equal(await main(['1.2.3'], { dir, out: dir, say, ...never }), 0)
  const listed = execFileSync('unzip', ['-Z1', path.join(dir, 'atscript-java-1.2.3.zip')], { encoding: 'utf8' })
  assert.deepEqual(listed.trim().split('\n').sort(), check(dir, '1.2.3').files.sort())
  assert.deepEqual(readdirSync(dir).sort(), ['atscript-java-1.2.3.zip', 'dev'])
  assert.match(said.at(-1), /Nothing was uploaded/)
  for (const args of [[], ['--upload'], ['1.2.3', '--uplaod'], ['1.2.3', '--upload', 'more']]) {
    assert.equal(await main(args, { dir, out: dir, say, ...never }), 2)
  }
})

test('reads no token for a bundle with problems', async () => {
  rmSync(path.join(at('atscript-db'), 'atscript-db-1.2.3.jar.asc'))
  assert.equal(await main(['1.2.3', '--upload'], { dir, out: dir, say, ...never }), 1)
})

test('uploads a bundle that a person publishes', async () => {
  const { asked, ...ways } = central({ deploymentState: 'PENDING' }, { deploymentState: 'VALIDATING' }, { deploymentState: 'VALIDATED' })
  assert.equal(await main(['1.2.3', '--upload'], { dir, out: dir, say, read: async () => TOKEN, ...ways }), 0)
  assert.deepEqual(asked.map(one => one.url), [
    'https://central.sonatype.com/api/v1/publisher/upload?name=atscript-java-1.2.3&publishingType=USER_MANAGED',
    ...Array(3).fill(`https://central.sonatype.com/api/v1/publisher/status?id=${ID}`),
  ])
  for (const one of asked) {
    assert.equal(one.method, 'POST')
    assert.equal(one.redirect, 'error')
    // (as it is in the Keychain: not encoded again)
    assert.deepEqual(one.headers, { Authorization: `Bearer ${TOKEN}` })
  }
  const file = asked[0].body.get('bundle')
  assert.equal(file.name, 'atscript-java-1.2.3.zip')
  assert.equal(Buffer.from(await file.arrayBuffer()).toString('latin1', 0, 2), 'PK')
  assert.match(said.at(-1), /not published/)
  assert(!said.join('\n').includes(TOKEN))
})

test('tells why Central refuses a bundle', async () => {
  const { asked, ...ways } = central({ deploymentState: 'FAILED', errors: { 'pkg:maven/x': ['No public key'] } })
  assert.equal(await main(['1.2.3', '--upload'], { dir, out: dir, say, read: async () => TOKEN, ...ways }), 1)
  assert.equal(asked.length, 2)
  assert.match(said.at(-1), /No public key/)
})

test('never tells the token', async () => {
  const bundle = new Blob(['x'])
  const refused = [
    { fetch: async () => new Response(`Bearer ${TOKEN} is unknown`, { status: 401 }) },
    { fetch: async () => { throw new Error(`header ${TOKEN}`) } },
    { fetch: async () => new Response(TOKEN, { status: 201 }) },
    central(new Response(`no ${TOKEN}`, { status: 500 })),
  ]
  for (const ways of refused) {
    await assert.rejects(upload(bundle, 'x', TOKEN, { say, pause: async () => {}, ...ways }), error => {
      assert(!`${error.stack} ${error.cause}`.includes(TOKEN), 'the token is in the error')
      return /\*\*\*/.test(error.message)
    })
  }
  const { fetch, pause } = central({ deploymentState: 'FAILED', errors: { a: [TOKEN] } })
  assert.deepEqual((await upload(bundle, 'x', TOKEN, { say, fetch, pause })).errors, { a: ['***'] })
  assert(!said.join('\n').includes(TOKEN))
})

test('asks the Keychain for the item of the user', async () => {
  const asked = []
  const keychain = stdout => async (...command) => (asked.push(command), { stdout })
  assert.equal(await tokenFromKeychain(keychain(`${TOKEN}\n`), 'someone'), TOKEN)
  assert.deepEqual(asked, [['/usr/bin/security', ['find-generic-password', '-a', 'someone', '-s', 'maven-central-token', '-w']]])
  for (const wrong of ['made-up-name:made-up-password', Buffer.from('nothing').toString('base64'), '', 'a b']) {
    await assert.rejects(tokenFromKeychain(keychain(wrong), 'someone'), error => wrong === '' || !error.message.includes(wrong))
  }
  const failing = async () => { throw Object.assign(new Error(TOKEN), { stdout: TOKEN }) }
  await assert.rejects(tokenFromKeychain(failing, 'someone'), error => !`${error.stack} ${error.cause}`.includes(TOKEN))
})

test('the npm package asks for no older versions than it is tested with', () => {
  const read = file => JSON.parse(readFileSync(path.join(import.meta.dirname, '..', file), 'utf8'))
  const { version, peerDependencies, devDependencies } = read('packages/java/package.json')
  const example = read('example/package.json').devDependencies
  for (const [name, range] of Object.entries(peerDependencies)) {
    assert.equal(range, `^${devDependencies[name]}`, name)
    assert.equal(example[name], range, `${name} in the example`)
  }
  assert.equal(example['@atscript/java'], version)
})
