#!/usr/bin/env node
/**
 * Generates Java classes for the project of the `atscript.config` found from the working directory.
 *
 *   atscript-java --package com.acme.models --out build/generated/java [--resources <dir>]
 */
import { parseArgs } from 'node:util'
import { pathToFileURL } from 'node:url'

import { loadConfig, resolveConfigFile } from '@atscript/core'

import { generateJava } from './generate.ts'

const { values } = parseArgs({
  options: {
    package: { type: 'string' },
    out: { type: 'string' },
    resources: { type: 'string' },
    config: { type: 'string' },
  },
})
if (!values.package || !values.out) {
  console.error('Usage: atscript-java --package <java package> --out <dir> [--resources <dir>] [--config <file>]')
  process.exit(2)
}
try {
  const file = values.config ?? (await resolveConfigFile(pathToFileURL(`${process.cwd()}/x.as`).href))
  if (!file) {
    throw new Error('No atscript.config found')
  }
  const { rootDir, include, exclude, plugins } = await loadConfig(file)
  const written = await generateJava({
    rootDir,
    include,
    exclude,
    plugins,
    package: values.package,
    outDir: values.out,
    resourcesDir: values.resources,
  })
  console.log(`${written.length} files in ${values.out}`)
} catch (error) {
  console.error((error as Error).message)
  process.exit(1)
}
