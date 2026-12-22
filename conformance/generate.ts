/** Generates the Java classes of the fixtures: `node conformance/generate.ts <sources> <resources>`. */
import path from 'node:path'

import { generateJava } from '../packages/java/src/index.ts'
import { testAnnotations } from './annotations.ts'

const [outDir, resourcesDir] = process.argv.slice(2)
await generateJava({
  rootDir: path.join(import.meta.dirname, 'fixtures'),
  package: 'dev.atscript.fixtures',
  outDir,
  resourcesDir,
  plugins: [testAnnotations],
})
