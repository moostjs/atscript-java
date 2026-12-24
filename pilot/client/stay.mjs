/** The workflow form of `@atscript/vue-wf`, as it is, with the workflow `Stays` of the Java server. */
import assert from 'node:assert/strict'

export async function stay(page, server, shot) {
  const answers = []
  page.on('response', async r => {
    if (!r.url().endsWith('/api/workflows')) return
    answers.push({ status: r.status(), sent: JSON.parse(r.request().postData()), body: await r.json().catch(() => null) })
  })
  const step = n => page.getByTestId('step').getByText(`Step ${n} of 3`).waitFor()
  const press = name => page.getByRole('button', { name }).click()
  const mails = async () => (await fetch(`${server}/api/workflows/mails`)).json()

  await page.goto('http://localhost:5191/stay')
  await step(1)
  await shot('w1-guest')
  await press('Next')
  await page.getByText('We need a name').waitFor()
  assert.equal(answers.length, 1, 'the browser checks what the type says')

  // An error only the server knows is at its field
  await page.getByLabel('Name').fill('Nobody')
  await page.getByLabel('Email').fill('ann@example.com')
  await press('Next')
  await page.getByText('Nobody cannot stay here').waitFor()
  await shot('w2-refused')
  await page.getByLabel('Name').fill('Ann')
  await press('Next')
  await step(2)
  // (what the form does not name stays on the server)
  assert.deepEqual(answers.at(-1).body.inputRequired.context, { step: 2, name: 'Ann' })

  // The page is loaded again: the workflow goes on where it was
  await page.reload()
  await step(2)
  await page.getByLabel('Nights').fill('3')
  await page.getByRole('radio', { name: 'garden' }).or(page.getByLabel('Room')).first().click()
  const option = page.getByRole('option', { name: 'garden' })
  if (await option.isVisible().catch(() => false)) await option.click()
  await shot('w3-room')
  await press('Next')
  for (let i = 0; answers.at(-1).body.sent === undefined && i < 40; i++) await page.waitForTimeout(50)
  assert.deepEqual(answers.at(-1).body, { sent: true, outlet: 'email' })

  // The link in the email, in a browser that knows nothing
  const mail = (await mails()).at(-1)
  assert.equal(mail.target, 'ann@example.com')
  await page.evaluate(() => sessionStorage.clear())
  await page.goto(`http://localhost:5191/stay?wfs=${encodeURIComponent(mail.token)}`)
  await page.getByText('Shall we book it?').waitFor()
  await shot('w4-confirm')
  await page.getByLabel('I pay on arrival').check()
  await press('Book it')
  await page.getByText('See you soon, Ann!').first().waitFor()
  await page.getByRole('button', { name: 'Go now' }).waitFor()
  await shot('w5-finished')
  assert.deepEqual(JSON.parse(await page.getByTestId('answer').textContent()).data, { name: 'Ann', nights: 3, room: 'garden' })

  // The link works once
  await page.evaluate(() => sessionStorage.clear())
  await page.goto(`http://localhost:5191/stay?wfs=${encodeURIComponent(mail.token)}`)
  await page.getByRole('button', { name: /start over|again|retry/i }).first().waitFor()
  assert.equal(answers.at(-1).status, 410)
  await shot('w6-expired')

  // An action that needs no form, and one that ends the workflow
  await page.evaluate(() => sessionStorage.clear())
  await page.goto('http://localhost:5191/stay')
  await step(1)
  await page.getByLabel('Name').fill('Bo')
  await page.getByLabel('Email').fill('bo@example.com')
  await press('Next')
  await step(2)
  await press('I do not mind')
  for (let i = 0; answers.at(-1).body.sent === undefined && i < 40; i++) await page.waitForTimeout(50)
  await page.evaluate(() => sessionStorage.clear())
  await page.goto(`http://localhost:5191/stay?wfs=${encodeURIComponent((await mails()).at(-1).token)}`)
  await press('Cancel')
  await page.getByText('Nothing was booked.').first().waitFor()
  assert.equal(answers.at(-1).body.reason, 'cancelled')
  assert.deepEqual(answers.filter(one => ![201, 410].includes(one.status)), [])
  console.log('a workflow went through its steps, an email and a reload with Java')
}
