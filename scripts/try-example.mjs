/**
 * Builds and runs `example/` with nothing of this repository but what would be published:
 *
 *   node scripts/try-example.mjs <empty directory> [gradle] [maven] [client]
 *
 * Needs npm and a JDK in JAVA_HOME; for Maven its `mvn` in PATH, or MVN.
 */
import assert from 'node:assert/strict'
import { spawn } from 'node:child_process'
import { cpSync, globSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import path from 'node:path'

const root = path.join(import.meta.dirname, '..')
const [given, ...asked] = process.argv.slice(2)
assert(given, 'Name a directory to build in')
const dir = path.resolve(given)
mkdirSync(dir, { recursive: true })
assert.equal(readdirSync(dir).length, 0, `${dir} is not empty`)
const wants = what => asked.length === 0 || asked.includes(what)
/** (what it says is shown when it is done: some run side by side) */
const run = (cwd, command, ...args) =>
  new Promise((done, fail) => {
    const name = [path.basename(command), ...args].join(' ')
    const started = Date.now()
    const child = spawn(command, args, { cwd, stdio: ['ignore', 'pipe', 'pipe'] })
    let said = ''
    for (const stream of [child.stdout, child.stderr]) stream.on('data', data => (said += data))
    child.on('error', fail)
    child.on('close', code => {
      console.log(`$ ${name}  (${((Date.now() - started) / 1000).toFixed(1)} s)`)
      if (code !== 0) fail(new Error(`${name}\n${said}`))
      else done()
    })
  })
const edit = (file, change) => writeFileSync(file, change(readFileSync(file, 'utf8')))

await Promise.all([
  run(root, './gradlew', '--quiet', 'publish'),
  run(root, 'pnpm', '--filter', '@atscript/java', 'pack', '--pack-destination', dir),
])
const [generator] = globSync('atscript-java-*.tgz', { cwd: dir })
const version = /^atscriptJavaVersion=(.*)$/m.exec(readFileSync(path.join(root, 'gradle.properties'), 'utf8'))[1]
const central = `file://${root}/build/central`

/** A copy of the example that takes what is to be published. Its build fetches Node, npm packages and creates the tables. */
function copy(name) {
  const app = path.join(dir, name)
  cpSync(path.join(root, 'example'), app, { recursive: true })
  edit(path.join(app, 'package.json'), text => text.replace(/("@atscript\/java": )"[^"]+"/, `$1"file:../${generator}"`))
  for (const file of ['build.gradle.kts', 'pom.xml']) {
    edit(path.join(app, file), text => text.replaceAll(/(dev\.atscript"\) version "|starter:|<atscript\.version>)\d+\.\d+\.\d+/g, `$1${version}`))
  }
  return app
}

const PORT = 8093
const SERVER = `http://localhost:${PORT}`
/** What the application answers, from adding a product to a saved preset. */
async function check(app, jar) {
  const server = spawn(path.join(process.env.JAVA_HOME, 'bin/java'), ['-jar', path.join(app, jar), `--server.port=${PORT}`, '--logging.level.root=warn'], { cwd: app, stdio: 'inherit' })
  try {
    for (let i = 0; !(await fetch(`${SERVER}/api/products/meta`).then(r => r.ok, () => false)); i++) {
      assert(i < 100 && server.exitCode === null, 'the server did not start')
      await new Promise(done => setTimeout(done, 200))
    }
    const { Client } = await import(path.join(app, 'node_modules/@atscript/db-client/dist/index.mjs'))
    const products = new Client('/api/products', { baseUrl: SERVER })
    const { insertedId } = await products.insert({ name: `Tea ${Date.now()}`, price: '3.75', kind: 'tea', stock: 2 })
    await products.action('restock', { id: insertedId })
    const product = await products.one(insertedId)
    assert.deepEqual([product.price, product.stock], ['3.75', 12])
    await assert.rejects(products.insert({ name: 'x', price: '1', kind: 'tea', stock: 0 }), /Give at least two letters/)
    const presets = new Client('/api/presets', { baseUrl: SERVER })
    const preset = await presets.insert({ type: 'preset', app: 'shop', tableKey: 'products', data: { label: 'Mine' } })
    assert.equal((await presets.query({ filter: { app: 'shop', tableKey: 'products' } }))[0].label, 'Mine')
    await presets.remove(preset.insertedId)
    if (wants('client')) {
      await import(path.join(root, 'scripts/example-client.mjs')).then(client => client.look(app, SERVER))
    }
  } finally {
    // (the next one is to get the port)
    const gone = new Promise(done => server.on('exit', done))
    if (server.kill()) await gone
  }
}

/**
 * Maven keeps what it has taken from here, and never asks for a release again: another trial of the version, or an
 * app that wants the published one, would get these.
 */
function forget() {
  const cache = path.join(process.env.MAVEN_LOCAL ?? path.join(homedir(), '.m2/repository'), 'dev/atscript')
  for (const note of globSync(`*/${version}/_remote.repositories`, { cwd: cache })) {
    if (readFileSync(path.join(cache, note), 'utf8').includes('>staged=')) {
      rmSync(path.join(cache, path.dirname(note)), { recursive: true })
    }
  }
}

const builds = []
if (wants('gradle')) {
  const app = copy('shop-gradle')
  const init = path.join(dir, 'staged.init.gradle.kts')
  const repository = `maven { url = uri("${central}") }`
  writeFileSync(
    init,
    `beforeSettings { pluginManagement { repositories { ${repository}; mavenCentral(); gradlePluginPortal() } } }\n` +
      `allprojects { repositories { ${repository} } }\n`
  )
  builds.push(run(app, path.join(root, 'gradlew'), '--quiet', '--init-script', init, '-p', app, 'syncDatabase', 'bootJar'))
}
if (wants('maven')) {
  const app = copy('shop-maven')
  const settings = path.join(dir, 'settings.xml')
  const repository = name => `<${name}><id>staged</id><url>${central}</url><snapshots><enabled>true</enabled></snapshots></${name}>`
  writeFileSync(
    settings,
    `<settings><profiles><profile><id>staged</id><repositories>${repository('repository')}</repositories>` +
      `<pluginRepositories>${repository('pluginRepository')}</pluginRepositories></profile></profiles>` +
      '<activeProfiles><activeProfile>staged</activeProfile></activeProfiles></settings>\n'
  )
  const local = process.env.MAVEN_LOCAL ? [`-Dmaven.repo.local=${process.env.MAVEN_LOCAL}`] : []
  forget()
  const mvn = (...goals) => run(app, process.env.MVN ?? 'mvn', '-q', '-B', '-U', '-s', settings, ...local, ...goals)
  builds.push(mvn('package').then(() => mvn('frontend:npx@sync-database')))
}
try {
  await Promise.all(builds)
} finally {
  if (wants('maven')) forget()
}
if (wants('gradle')) {
  await check(path.join(dir, 'shop-gradle'), 'build/libs/shop.jar')
  console.log('built with Gradle, and answers')
}
if (wants('maven')) {
  await check(path.join(dir, 'shop-maven'), 'target/shop-1.0.0.jar')
  console.log('built with Maven, and answers')
}
