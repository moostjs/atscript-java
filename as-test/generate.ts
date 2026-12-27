/**
 * Java classes for the models of the `as-test` repository, and a controller for each table its server
 * serves without rules of its own. Those with rules are written by hand in `src/main/java`: a path
 * found there is left out here.
 *
 *   node as-test/generate.ts --root <as-test>/packages/db-ops/src --out <dir> [--database sqlite|mysql|mssql|mongodb]
 */
import { mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { parseArgs } from 'node:util'

import { MssqlDriver } from '@atscript/db-mssql'
import { Mysql2Driver } from '@atscript/db-mysql'
import { BetterSqlite3Driver } from '@atscript/db-sqlite'

import { dumpGraph } from '../packages/java/src/graph.ts'
import { renderJava } from '../packages/java/src/render.ts'
import { Mongo } from '../conformance/space.ts'
import { jsonSchemas, TOOL_INPUT } from '../packages/java/src/schemas.ts'
import { openModels } from './models.ts'

const PACKAGE = 'dev.atscript.astest'
const { values: args } = parseArgs({ options: { root: { type: 'string' }, out: { type: 'string' }, database: { type: 'string', default: 'postgres' } } })
const root = path.resolve(args.root!)
const out = path.resolve(args.out!)

// (none of a server is used: only what its kind makes of the models)
const drivers: Record<string, () => unknown> = {
  sqlite: () => new BetterSqlite3Driver(':memory:'),
  mysql: () => new Mysql2Driver('mysql://127.0.0.1/none'),
  mssql: () => new MssqlDriver('mssql://127.0.0.1/none'),
  mongodb: () => new Mongo('mongodb://127.0.0.1/none'),
}
const { models: types, runtime, refused } = await openModels(root, drivers[args.database]?.() ?? {})
rmSync(out, { recursive: true, force: true })
const classes = new Set<string>()
for (const file of renderJava(dumpGraph(types, runtime), { package: `${PACKAGE}.models`, schemas: jsonSchemas(types), toolSchemas: jsonSchemas(types, TOOL_INPUT) })) {
  const target = path.join(out, file.resource ? 'resources' : 'java', file.path)
  mkdirSync(path.dirname(target), { recursive: true })
  writeFileSync(target, file.content)
  classes.add(path.basename(file.path, '.java'))
}

const read = (...at: string[]) => readFileSync(path.join(root, ...at), 'utf8')

/** `tasksTable` → `Task` */
const models = new Map<string, string>()
for (const [, name, type] of read('init-tables.ts').matchAll(/export const (\w+)\s*(?::[^=]+)?=\s*(?:\w+Type \? )?(?:db\.get|db\.getTable|db\.getView|view)\((\w+)/g)) {
  models.set(name!, type!.replace(/Type$/, ''))
}

/** By class name: the table it is bound to, whether it is the one others refer to, and what it allows. */
const controllers = new Map<string, { model?: string; primary: boolean; reads: boolean }>()
const bases = new Map<string, string>()
for (const file of readdirSync(path.join(root, 'controllers'))) {
  const text = read('controllers', file).replace(/\/\*.*?\*\//gs, '')
  for (const [, name, base] of text.matchAll(/class (\w+) extends (\w+)/g)) bases.set(name!, base!)
  for (const [, marks, name] of text.matchAll(/((?:^@\w+\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)\s*)+)export class (\w+)/gm)) {
    const bound = /@(TableController|ReadableController|ViewController)\(\s*(\w+)/.exec(marks!)
    if (bound) {
      controllers.set(name!, {
        model: models.get(bound[2]!) ?? (classes.has(bound[2]!) ? bound[2] : undefined),
        primary: /canonical:\s*true/.test(marks!),
        reads: bound[1] !== 'TableController',
      })
    }
  }
}
const reads = (name: string): boolean => name === 'AsDbReadableController' || (bases.has(name) && reads(bases.get(name)!))

const own = path.join(import.meta.dirname, 'src')
const byHand = new Set(
  readdirSync(own, { recursive: true, encoding: 'utf8' })
    .filter(file => file.endsWith('.java') && ['main', args.database].includes(file.split(path.sep)[0]!))
    .flatMap(file => [...readFileSync(path.join(own, file), 'utf8').matchAll(/@RequestMapping\("\/([^"]+)"\)/g)].map(m => m[1]!))
)
const missing: string[] = []
const lines: string[] = []
// (what is pushed later is for MongoDB only)
const mounts = args.database === 'mongodb' ? /^  (?:controllers\.push\()?\["(db\/[^"]+)", (\w+)/gm : /^  \["(db\/[^"]+)", (\w+)\]/gm
for (const [, mount, name] of read('main.ts').matchAll(mounts)) {
  const found = controllers.get(name!)
  if (byHand.has(mount!)) continue
  if (!found?.model || !classes.has(found.model) || mount!.includes(':')) {
    missing.push(`${mount} (${name})`)
    continue
  }
  const base = reads(name!) ? 'AtReadOnlyTableController' : 'AtTableController'
  lines.push(
    ...(found.primary ? ['  @Primary'] : []),
    '  @RestController',
    `  @RequestMapping("/${mount}")`,
    `  static class ${name} extends ${base}<${found.model}> {`,
    `    ${name}(Database database) {`,
    `      super(${found.model}.TYPE, database);`,
    '    }',
    '  }',
    ''
  )
}
const target = path.join(out, 'java', ...PACKAGE.split('.'), 'PlainControllers.java')
mkdirSync(path.dirname(target), { recursive: true })
writeFileSync(
  target,
  `package ${PACKAGE};

import ${PACKAGE}.models.*;
import dev.atscript.db.Database;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtTableController;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The tables served without rules of their own. */
final class PlainControllers {
  private PlainControllers() {}

${lines.join('\n')}}
`
)
// The German texts of its translator
const { I18N_DE } = await import(path.join(root, 'i18n.ts'))
writeFileSync(path.join(out, 'resources/german.json'), JSON.stringify(I18N_DE))
console.log(`${classes.size} tables, ${byHand.size} controllers by hand\nno models: ${refused.join('\n  ') || '-'}\nno controllers: ${missing.join(', ') || '-'}`)
process.exit(0)
