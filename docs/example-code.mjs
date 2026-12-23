/**
 * Keeps the code in the pages equal to `example/`, which `scripts/try-example.mjs` builds and runs. A
 * block that shows a file of it says so: ```java [Name.java] example=src/main/java/…/Name.java
 *
 *   node example-code.mjs          fails where one differs
 *   node example-code.mjs --write  puts the files into the pages
 */
import { globSync, readFileSync, writeFileSync } from 'node:fs'
import path from 'node:path'

const write = process.argv.includes('--write')
const example = path.join(import.meta.dirname, '../example')
let wrong = 0
let found = 0
for (const page of globSync('{guide,models,tables,access}/*.md', { cwd: import.meta.dirname })) {
  const file = path.join(import.meta.dirname, page)
  const text = readFileSync(file, 'utf8')
  const now = text.replace(/(^```\w+ \[[^\]\n]+\] example=(\S+)\n)([\s\S]*?)(^```$)/gm, (_, head, name, __, end) => {
    found++
    return `${head}${readFileSync(path.join(example, name), 'utf8').trimEnd()}\n${end}`
  })
  if (now !== text) {
    wrong++
    if (write) writeFileSync(file, now)
    else console.error(`${page}: its code is not that of example/`)
  }
}
console.log(`${found} files of example/ in the pages`)
if (wrong > 0 && !write) process.exit(1)
