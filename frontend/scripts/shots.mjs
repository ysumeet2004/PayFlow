import { chromium } from 'playwright'
import { readFileSync, mkdirSync } from 'node:fs'

const env = Object.fromEntries(readFileSync(new URL('../../.env', import.meta.url), 'utf8').split(/\r?\n/).filter((l) => l.includes('=') && !l.startsWith('#'))
  .map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]))
const [, , who = 'ADMIN', pathsArg = '/app', width = '1440', out = 'shots'] = process.argv
const paths = pathsArg.split(',')
mkdirSync(out, { recursive: true })
const browser = await chromium.launch({ channel: 'chrome', headless: true })
const page = await browser.newPage({ viewport: { width: Number(width), height: 900 } })
const errors = []
page.on('console', (m) => m.type() === 'error' && errors.push(m.text()))
page.on('pageerror', (e) => errors.push(String(e)))
if (who !== 'NONE') {
  await page.goto('http://localhost:5173/login')
  await page.getByLabel('Work email').fill(env[`DEMO_${who}_EMAIL`])
  await page.getByLabel('Password').fill(env.DEMO_PASSWORD)
  await page.getByRole('button', { name: 'Sign in' }).click()
  await page.waitForURL(/\/app/, { timeout: 15000 })
}
for (const p of paths) {
  await page.goto('http://localhost:5173' + p)
  await page.waitForLoadState('networkidle')
  await page.waitForTimeout(400)
  const name = `${out}/${who.toLowerCase()}${p.replace(/[/?=&]/g, '_')}-${width}.png`
  await page.screenshot({ path: name, fullPage: true })
  console.log('shot', name)
}
if (errors.length) console.log('console errors:', errors.slice(0, 5).join(' | '))
await browser.close()
