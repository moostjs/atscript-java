import assert from 'node:assert/strict'

/** Tiles, charts and groups: every number on the page is a total Java was asked for. */
export async function totals(page, customers, presets, shot) {
  const mine = { filter: { app: 'pilot', tableKey: 'customer-totals' } }
  for (const { id } of await presets.query(mine)) await presets.remove(id)

  // What the page has to show, added up here from the rows themselves
  const day = text => new Date(`${text}T00:00`).getTime()
  const rowsOf = async (from, to, filter = {}) => {
    const controls = { $select: ['level', 'address.country', 'spent', 'stays'], $sort: { id: 1 }, $limit: 1000 }
    const all = []
    for (let $skip = 0; $skip === all.length; $skip += 1000)
      all.push(...(await customers.query({ filter: { lastVisit: { $gte: day(from), $lt: day(to) }, ...filter }, controls: { ...controls, $skip } })))
    return all
  }
  const spent = rows => rows.reduce((sum, row) => sum + Math.round(Number(row.spent) * 100), 0) / 100
  const euro = value => new Intl.NumberFormat('en-US', { style: 'currency', currency: 'EUR' }).format(value)
  const rows = await rowsOf('2025-01-01', '2025-07-01')
  const before = await rowsOf('2024-01-01', '2024-07-01')
  assert(rows.length > 500 && before.length > 500)

  const failed = []
  page.on('response', r => r.url().includes('/api/') && r.status() >= 400 && failed.push(r.url()))
  await page.setViewportSize({ width: 1500, height: 1500 })
  await page.goto('http://localhost:5191/totals')
  const table = page.getByRole('table', { name: 'Customers by group' })
  const group = name => table.locator('tbody tr, tfoot tr').filter({ has: page.getByRole('rowheader', { name, exact: true }) })
  const shows = (row, value) => row.getByText(value, { exact: true }).waitFor()
  const from = (list, field, value) => list.filter(row => (field === 'level' ? row.level : row.address.country) === value)

  // Tiles, with the same months of the year before
  const tile = name => page.locator('.as-kpi', { hasText: name })
  await tile('Customers').getByText(rows.length.toLocaleString('en-US'), { exact: true }).waitFor()
  await tile('Spent').getByText(euro(Math.round(spent(rows))).replace(/\.00$/, ''), { exact: true }).waitFor()
  const change = Math.abs(spent(rows) / spent(before) - 1) * 100
  assert((await tile('Spent').textContent()).includes(`${change.toFixed(1)}%`), 'compared with the year before')

  // Groups: the first level, a group opened twice, and the total
  await shows(group('Total'), euro(spent(rows)))
  await shows(group('DE'), euro(spent(from(rows, 'country', 'DE'))))
  await group('DE').locator('.as-analytical-table-group-label').click()
  const gold = from(from(rows, 'country', 'DE'), 'level', 'gold')
  await shows(table.locator('tbody tr', { hasText: 'gold' }), euro(spent(gold)))
  await shot('t1-totals')

  // A search counts for the totals too
  const search = page.getByRole('searchbox', { name: 'Search' })
  await search.fill('cork')
  await shows(group('Total'), euro(spent(from(rows, 'country', 'IE'))))
  await search.fill('')
  await shows(group('Total'), euro(spent(rows)))

  // A view keeps its groups
  await page.getByRole('button', { name: 'Remove Country' }).click()
  await shows(group('gold'), euro(spent(from(rows, 'level', 'gold'))))
  const chart = page.getByRole('button', { name: 'Spent by Country' })
  await page.getByRole('button', { name: 'Spent by Level' }).click()
  await page.getByRole('menuitemradio', { name: 'Country' }).click()
  await chart.waitFor()
  await page.keyboard.press('Escape')
  const picker = page.locator('.as-preset-picker-trigger')
  await picker.click()
  await page.getByRole('menuitem', { name: /Save as/i }).click()
  await page.locator('.as-preset-picker-popover-input').fill('By level')
  await page.locator('.as-preset-picker-popover-save').click()
  await picker.getByText('By level').waitFor()
  const [kept] = await presets.query(mine)
  assert.deepEqual(kept.data.content.grouping.by.map(level => level.field), ['level', 'lastVisit'])
  assert.deepEqual(kept.data.content.charts, [{ name: 'second', by: 'address.country' }])
  assert.equal(kept.aspects.at(-1), 'charts')
  await page.reload()
  await shows(group('DE'), euro(spent(from(rows, 'country', 'DE'))))
  await picker.click()
  await page.getByRole('menuitem', { name: /By level/ }).click()
  await chart.waitFor()
  await shows(group('gold'), euro(spent(from(rows, 'level', 'gold'))))
  await shot('t2-view')

  const [file] = await Promise.all([page.waitForEvent('download'), page.getByRole('button', { name: 'Export' }).click()])
  assert.equal(file.suggestedFilename(), 'customers.xlsx')
  for (const { id } of await presets.query(mine)) await presets.remove(id)
  assert.deepEqual(failed, [])
  console.log('tiles, charts, groups and a view of them with totals of Java')
}
