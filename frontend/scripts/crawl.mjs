import { chromium } from 'playwright'
import { readFileSync, mkdirSync } from 'node:fs'

const env = Object.fromEntries(readFileSync(new URL('../../.env', import.meta.url), 'utf8').split(/\r?\n/).filter((l) => l.includes('=') && !l.startsWith('#'))
  .map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]))
const out = process.argv[2] ?? 'shots'
const width = Number(process.argv[3] ?? 1440)
const only = process.argv[4]?.split(',')
mkdirSync(out, { recursive: true })
const accounts = {
  admin: [env.DEMO_ADMIN_EMAIL, env.DEMO_PASSWORD],
  finance: [env.DEMO_FINANCE_EMAIL, env.DEMO_PASSWORD],
  manager: [env.DEMO_MANAGER_EMAIL, env.DEMO_PASSWORD],
  employee: [env.DEMO_EMPLOYEE_EMAIL, env.DEMO_PASSWORD],
  platform: [env.PLATFORM_E2E_EMAIL, env.PLATFORM_E2E_PASSWORD],
}
const browser = await chromium.launch({ channel: 'chrome', headless: true })
let failures = 0

async function crawl(who, [email, password]) {
  const context = await browser.newContext({ viewport: { width, height: 900 } })
  const page = await context.newPage()
  const problems = []
  page.on('console', (m) => m.type() === 'error' && problems.push('console: ' + m.text().slice(0, 300)))
  page.on('pageerror', (e) => problems.push('crash: ' + String(e).slice(0, 300)))
  page.on('response', (r) => r.status() >= 400 && problems.push(`${r.status()} ${new URL(r.url()).pathname}`))
  await page.goto('http://localhost:5173/login')
  await page.getByLabel('Work email').fill(email)
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await page.waitForURL(/\/app/, { timeout: 20000 })
  await page.waitForLoadState('networkidle')
  if (width < 1024) await page.getByRole('button', { name: 'Open menu' }).click()
  const links = await page.locator('nav[aria-label="Main"] a').evaluateAll((all) => all.map((a) => a.getAttribute('href')))
  for (const link of new Set(links)) {
    problems.length = 0
    await page.goto('http://localhost:5173' + link)
    await page.waitForLoadState('networkidle')
    await page.waitForTimeout(200)
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
    if (overflow > 1) problems.push(`page is ${overflow}px too wide`)
    if (await page.getByText('Loading', { exact: true }).count()) problems.push('still loading')
    await page.screenshot({ path: `${out}/${who}${link.replace(/\//g, '_')}-${width}.png`, fullPage: true })
    const buttons = page.locator('main [aria-label="Sections"] button')
    for (let i = 1; i < (await buttons.count()); i++) {
      const name = (await buttons.nth(i).innerText()).split('\n')[0]
      await buttons.nth(i).click()
      await page.waitForLoadState('networkidle')
      await page.waitForTimeout(150)
      await page.screenshot({ path: `${out}/${who}${link.replace(/\//g, '_')}-${i}-${width}.png`, fullPage: true })
      if (await page.getByRole('alert').count()) problems.push('error shown on ' + name)
    }
    if (problems.length) failures++
    console.log(problems.length ? 'FAIL' : 'ok  ', who, link, [...new Set(problems)].join(' | '))
  }
  await context.close()
}

await Promise.all(Object.entries(accounts).filter(([who]) => !only || only.includes(who)).map(([who, account]) => crawl(who, account).catch((e) => { failures++; console.log('FAIL', who, String(e).slice(0, 300)) })))
await browser.close()
process.exitCode = failures ? 1 : 0
