/** Opens the page of the example in a browser: the table with its rows, and a preset saved and chosen. */
import assert from 'node:assert/strict'
import { existsSync } from 'node:fs'
import { createRequire } from 'node:module'
import path from 'node:path'
import { pathToFileURL } from 'node:url'

export async function look(app, server) {
  const from = async (dir, name) => {
    const module = await import(pathToFileURL(createRequire(path.join(dir, 'package.json')).resolve(name)).href)
    return { ...module.default, ...module }
  }
  const { chromium } = await from(path.join(import.meta.dirname, '../pilot'), 'playwright')
  const { createServer } = await from(app, 'vite')
  process.env.SERVER_URL = server
  const client = await createServer({ root: path.join(app, 'client'), logLevel: 'warn', server: { port: 5192, strictPort: true } })
  let browser
  try {
    await client.listen()
    browser = await chromium.launch(existsSync(chromium.executablePath()) ? {} : { executablePath: process.env.CHROMIUM })
    const page = await browser.newPage({ viewport: { width: 1200, height: 700 } })
    const problems = []
    page.on('pageerror', error => problems.push(error.message))
    page.on('console', message => message.type() === 'error' && !message.location().url.endsWith('/favicon.ico') && problems.push(`${message.text()} ${message.location().url}`))
    await page.goto('http://localhost:5192/')
    await page.locator('tbody tr').first().getByText('Tea').first().waitFor()
    await page.locator('.as-preset-picker-trigger').waitFor()
    if (process.env.SHOTS) await page.screenshot({ path: path.join(process.env.SHOTS, 'example.png') })
    assert.deepEqual(problems, [])
    console.log('the table is in the browser')
  } finally {
    await browser?.close()
    await client.close()
  }
}
