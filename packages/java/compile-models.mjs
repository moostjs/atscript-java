/** The models of this package for Node: `asc db sync` loads them beside those of an app. */
import { writeFileSync } from 'node:fs'
import path from 'node:path'

import { build } from '@atscript/core'
import dbPlugin from '@atscript/db/plugin'
import { tsPlugin } from '@atscript/typescript'

const repo = await build({ rootDir: path.join(import.meta.dirname, 'models'), include: ['**/*.as'], plugins: [tsPlugin(), dbPlugin()] })
const problems = [...(await repo.diagnostics()).values()].flat().filter(one => one.severity === 1)
if (problems.length > 0) throw new Error(problems.map(one => one.message).join('\n'))
for (const format of ['js', 'dts']) {
  for (const { fileName, content } of await repo.generate({ outDir: '.', format })) {
    if (/^(presets|workflow-states)\./.test(fileName)) writeFileSync(path.join(import.meta.dirname, 'dist', fileName.replace('.as.', '.')), content)
  }
}
