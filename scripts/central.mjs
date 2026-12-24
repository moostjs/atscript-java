/**
 * The modules in `build/central` for Maven Central. RELEASING.md tells what comes before.
 *
 *   node scripts/central.mjs <version>             checks them and makes the bundle; nothing leaves the computer
 *   node scripts/central.mjs <version> --upload    uploads it as well
 *
 * An uploaded bundle is checked by Central and then waits: a person publishes or drops it in the portal. Nothing
 * here can publish it. The token is read from the macOS Keychain, only for an upload, and is never shown.
 */
import { execFile } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, openAsBlob, readdirSync, readFileSync, rmSync } from 'node:fs'
import { userInfo } from 'node:os'
import path from 'node:path'
import { pathToFileURL } from 'node:url'
import { promisify } from 'node:util'

const API = 'https://central.sonatype.com/api/v1/publisher'
const PORTAL = 'https://central.sonatype.com/publishing/deployments'
const GROUP = 'dev/atscript'
const SERVICE = 'maven-central-token'
const DERIVED = /\.(asc|md5|sha1|sha256|sha512)$/

const run = promisify(execFile)
const wait = ms => new Promise(done => setTimeout(done, ms))

/**
 * The files of a version that Central gets, by their paths in `dir`, and what it would refuse them for.
 * Other versions in the directory are left out.
 */
export function check(dir, version) {
  const problems = []
  const files = []
  if (!/^\d+\.\d+\.\d+(-[A-Za-z0-9.]+)?$/.test(version) || /snapshot/i.test(version)) {
    return { files, artifacts: [], problems: [`"${version}" is no version for a release`] }
  }
  const group = path.join(dir, GROUP)
  const artifacts = existsSync(group) ? readdirSync(group, { withFileTypes: true }).filter(one => one.isDirectory()).map(one => one.name).sort() : []
  if (artifacts.length === 0) problems.push(`Nothing is in ${group}: run ./gradlew publish`)
  for (const artifact of artifacts) {
    const at = `${GROUP}/${artifact}/${version}`
    const there = existsSync(path.join(dir, at)) ? readdirSync(path.join(dir, at)).sort() : []
    const main = there.filter(name => !DERIVED.test(name))
    if (main.length === 0) {
      problems.push(`${artifact} has no version ${version}`)
      continue
    }
    const base = `${artifact}-${version}`
    const pom = main.includes(`${base}.pom`) ? readFileSync(path.join(dir, at, `${base}.pom`), 'utf8') : undefined
    if (pom === undefined) problems.push(`${at} has no ${base}.pom`)
    else {
      for (const tag of ['name', 'description', 'url', 'licenses', 'developers', 'scm', 'connection', 'developerConnection']) {
        if (!new RegExp(`<${tag}>\\s*\\S`).test(pom)) problems.push(`${base}.pom has no <${tag}>`)
      }
      if (/-SNAPSHOT/.test(pom)) problems.push(`${base}.pom refers to a SNAPSHOT`)
      // (Central looks for a version only in the file itself, or in what its dependencyManagement brings)
      if (!pom.includes('<dependencyManagement>')) {
        for (const [one] of pom.matchAll(/<dependency>[\s\S]*?<\/dependency>/g)) {
          if (!/<version>\s*\S/.test(one)) problems.push(`${base}.pom has no version for ${/<artifactId>(.*?)</.exec(one)?.[1]}`)
        }
      }
    }
    // (that of a Gradle plugin's id only points to the plugin)
    const needed = /<packaging>pom<\/packaging>/.test(pom ?? '') ? [] : [`${base}.jar`, `${base}-sources.jar`, `${base}-javadoc.jar`]
    for (const name of needed) if (!main.includes(name)) problems.push(`${at} has no ${name}`)
    for (const name of main) {
      const content = readFileSync(path.join(dir, at, name))
      files.push(`${at}/${name}`)
      if (there.includes(`${name}.asc`)) files.push(`${at}/${name}.asc`)
      else problems.push(`${name} is not signed`)
      for (const kind of ['md5', 'sha1', 'sha256', 'sha512']) {
        if (!there.includes(`${name}.${kind}`)) {
          if (kind === 'md5' || kind === 'sha1') problems.push(`${name} has no ${kind} checksum`)
          continue
        }
        const told = readFileSync(path.join(dir, at, `${name}.${kind}`), 'utf8').trim()
        if (told !== createHash(kind).update(content).digest('hex')) problems.push(`The ${kind} checksum of ${name} is wrong`)
        files.push(`${at}/${name}.${kind}`)
      }
    }
  }
  return { files, artifacts, problems }
}

/** Puts the files into a ZIP. */
export async function pack(dir, files, out) {
  rmSync(out, { force: true })
  const zip = run('zip', ['-q', '-X', '-@', path.resolve(out)], { cwd: dir })
  zip.child.stdin.end(`${files.join('\n')}\n`)
  await zip
}

/**
 * The token, as the portal gives it for the `Authorization` header: Base64 of `username:password`. What goes
 * wrong is told without anything of what was read.
 */
export async function tokenFromKeychain(command = run, account = userInfo().username) {
  let value
  try {
    value = (await command('/usr/bin/security', ['find-generic-password', '-a', account, '-s', SERVICE, '-w'])).stdout.trim()
  } catch {
    throw new Error(`The Keychain gave no item "${SERVICE}" of the account "${account}"`)
  }
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(value) || !/^[^:\s]+:\S+$/.test(Buffer.from(value, 'base64').toString('utf8'))) {
    throw new Error(`The Keychain item "${SERVICE}" is not Base64 of username:password`)
  }
  return value
}

/**
 * Uploads a bundle and waits until Central has checked it. It is not published: `USER_MANAGED` leaves that to a
 * person in the portal.
 *
 * @returns {Promise<{ id: string, state: string, errors?: unknown }>}
 */
export async function upload(bundle, name, token, { fetch: send = fetch, say = console.log, pause = wait, rounds = 120 } = {}) {
  const hidden = text => text.replaceAll(token, '***').slice(0, 2000)
  const ask = async (what, url, body) => {
    let response
    let text
    try {
      // (a redirect would take the token elsewhere)
      response = await send(url, { method: 'POST', redirect: 'error', headers: { Authorization: `Bearer ${token}` }, body })
      text = await response.text()
    } catch (error) {
      throw new Error(`${what} failed: ${hidden(String(error?.message))}`)
    }
    if (!response.ok) throw new Error(`${what} was answered with ${response.status}: ${hidden(text)}`)
    return text
  }
  const form = new FormData()
  form.append('bundle', bundle, `${name}.zip`)
  const id = (await ask('The upload', `${API}/upload?${new URLSearchParams({ name, publishingType: 'USER_MANAGED' })}`, form)).trim()
  if (!/^[0-9a-f-]{36}$/i.test(id)) throw new Error(`The upload was answered with no id: ${hidden(id)}`)
  say(`Uploaded as ${id}. Central checks it now`)
  for (let i = 0; i < rounds; i++) {
    let status
    try {
      status = JSON.parse(await ask('The question for its state', `${API}/status?${new URLSearchParams({ id })}`))
    } catch (error) {
      throw new Error(`${error.message}\nThe bundle is uploaded all the same, do not upload it again: ${PORTAL}`)
    }
    const state = status.deploymentState
    if (state === 'FAILED') return { id, state, errors: JSON.parse(hidden(JSON.stringify(status.errors ?? {}))) }
    if (state !== 'PENDING' && state !== 'VALIDATING') return { id, state }
    await pause(5000)
  }
  return { id, state: 'VALIDATING' }
}

/** What the command does; tests bring their own ways out of the computer. */
export async function main(args, { dir, out, read = tokenFromKeychain, say = console.log, ...ways }) {
  const version = args[0]
  const uploads = args[1] === '--upload'
  if (!version || version.startsWith('-') || args.length > (uploads ? 2 : 1)) {
    say('node scripts/central.mjs <version> [--upload]')
    return 2
  }
  const { files, artifacts, problems } = check(dir, version)
  if (problems.length > 0) {
    say(`Central would refuse this:\n${problems.map(one => `- ${one}`).join('\n')}`)
    return 1
  }
  const name = `atscript-java-${version}`
  const bundle = path.join(out, `${name}.zip`)
  await pack(dir, files, bundle)
  say(`${bundle}: ${files.length} files of\n${artifacts.map(one => `- dev.atscript:${one}:${version}`).join('\n')}`)
  if (!uploads) {
    say('Nothing was uploaded. To do that: --upload')
    return 0
  }
  const { state, errors } = await upload(await openAsBlob(bundle), name, await read(), { say, ...ways })
  if (state === 'FAILED') {
    say(`Central refuses it: ${JSON.stringify(errors, undefined, 2)}\nDrop it in the portal: ${PORTAL}`)
    return 1
  }
  say(`${state === 'VALIDATED' ? 'It is in order, and not published' : `Its state is ${state}`}. Publish or drop it in the portal: ${PORTAL}`)
  return 0
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const build = path.join(import.meta.dirname, '../build')
  try {
    process.exitCode = await main(process.argv.slice(2), { dir: path.join(build, 'central'), out: build })
  } catch (error) {
    console.error(error.message)
    process.exitCode = 1
  }
}
