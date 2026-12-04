#!/usr/bin/env node
// 用途：浏览本机演示租户页面，报告已显示样本的列表、空列表和需要人工核对的页面。
// 用法：node scripts/local/console-demo-pages.cjs --help；参见 scripts/local/README.md。

const fs = require('node:fs')
const path = require('node:path')
const { parseArgs } = require('node:util')

const { values } = parseArgs({
  options: {
    'base-url': { type: 'string', default: 'http://127.0.0.1:5173' },
    tenant: { type: 'string', default: 'dev-console-demo' },
    'frontend-root': { type: 'string', default: path.resolve(__dirname, '../../../batch-console') },
    'all-menus': { type: 'boolean' },
    report: { type: 'string' },
    help: { type: 'boolean' },
  },
})

async function main() {
  if (values.help) {
    console.log('node scripts/local/console-demo-pages.cjs [--tenant ID] [--all-menus] [--report PATH]')
    return
  }
  const base = new URL(values['base-url'])
  if (!['http:', 'https:'].includes(base.protocol) ||
      !['127.0.0.1', 'localhost', '[::1]'].includes(base.hostname) ||
      base.username || base.password || base.pathname !== '/' || base.search || base.hash ||
      !/^dev-console-demo(?:-[a-z0-9]{1,16})?$/.test(values.tenant)) {
    throw new Error('仅支持本机 Console 和专用演示租户')
  }
  const root = path.resolve(values['frontend-root'])
  const { chromium, expect } = require(path.join(root, 'node_modules/@playwright/test'))
  const keys = require(path.join(root, 'src/constants/storageKeys.json'))
  const tenant = values.tenant
  const browser = await chromium.launch()
  try {
    const page = await browser.newPage({ viewport: { width: 1440, height: 920 } })
    // 沿用本机开发服务的认证配置，浏览器状态只存在于独立测试上下文中。
    await page.addInitScript(({ keys, tenant }) => {
      localStorage.setItem(keys.session, '1')
      localStorage.setItem(keys.tenantId, tenant)
      localStorage.setItem(keys.locale, 'zh-CN')
      localStorage.setItem(keys.onboardingDone, '1')
    }, { keys, tenant })
    const headers = { 'X-Tenant-Id': tenant }
    const me = await page.request.get(new URL('/api/console/auth/me', base).href, { headers })
    const profile = await me.json()
    if (!me.ok() || profile.code !== 'SUCCESS' || !profile.data?.menus?.length) {
      throw new Error('本机认证或菜单不可用')
    }
    const workflowPage = await page.request.get(
      new URL('/api/console/queries/workflow-runs?tenantId=' + tenant + '&workflowCode=DEMO_CHECK', base).href,
      { headers },
    )
    const run = (await workflowPage.json()).data?.items?.find((item) => item.runStatus === 'SUCCESS')
    if (!run) throw new Error('未查询到成功的演示运行')
    const jobsResponse = await page.request.get(
      new URL('/api/console/queries/job-definitions?tenantId=' + tenant + '&jobCode=DEMO_ATOMIC', base).href,
      { headers },
    )
    const jobs = (await jobsResponse.json()).data?.items?.filter(
      (item) => /^DEMO_ATOMIC(?:_[A-F0-9]{12})?$/.test(item.jobCode),
    )
    if (jobs?.length !== 1) throw new Error('预期恰有一项演示 Atomic 作业')
    const jobCode = jobs[0].jobCode
    const baseline = new Map([
      ['/ops/summary', null],
      ['/jobs/definitions', jobCode],
      ['/workflow/definitions', 'DEMO_CHECK'],
      ['/monitor/job-instances', jobCode],
      ['/monitor/workflow-runs', page.locator('a[href="/monitor/workflow-runs/' + run.id + '"]')],
    ])
    const menus = profile.data.menus.flatMap((group) => group.children.map((item) => item.path))
    const inventory = values['all-menus'] ? [...new Set([...baseline.keys(), ...menus])] : [...baseline.keys()]
    const results = []
    for (const route of inventory) {
      const url = new URL(route, base)
      if (url.origin !== base.origin) continue
      const apiErrors = []
      const track = (response) => {
        const target = new URL(response.url())
        if (target.pathname.startsWith('/api/console/') &&
            !target.pathname.endsWith('/auth/stream/ticket') && response.status() >= 400) {
          apiErrors.push({ path: target.pathname, status: response.status() })
        }
      }
      page.on('response', track)
      try {
        await page.goto(url.href, { waitUntil: 'domcontentloaded' })
        await expect(page).toHaveURL((actual) => actual.pathname === url.pathname, { timeout: 6000 })
        await expect(page.locator('main').first()).toBeVisible({ timeout: 6000 })
        const sample = baseline.get(route)
        if (sample) {
          const locator = typeof sample === 'string' ? page.getByText(sample, { exact: true }) : sample
          await expect(locator.first()).toBeVisible({ timeout: 9000 })
        }
        await page.waitForLoadState('networkidle', { timeout: 3000 }).catch(() => {})
        const rows = await page.locator('tbody tr:visible').count()
        results.push({ route, rows, apiErrors, status: apiErrors.length ? 'error' :
          sample ? 'sample-verified' : rows > 0 ? 'rows-observed' : 'needs-page-check' })
      } catch (error) {
        results.push({ route, status: 'error', apiErrors, reason: error.message.split('\n')[0] })
      } finally {
        page.off('response', track)
      }
    }
    try {
      await page.goto(new URL('/monitor/workflow-runs', base).href)
      const row = page.locator('tr').filter({
        has: page.locator('a[href="/monitor/workflow-runs/' + run.id + '"]'),
      })
      const detail = row.locator('a[href="/monitor/workflow-runs/' + run.id + '"]').first()
      await detail.click()
      await expect(page).toHaveURL((url) => url.pathname === '/monitor/workflow-runs/' + run.id)
      await page.goto(new URL('/monitor/workflow-runs', base).href)
      const trace = row.locator('a[href^="/observability/trace?traceId="]').first()
      const snapshot = page.waitForResponse((response) => {
        const url = new URL(response.url())
        return url.pathname.endsWith('/queries/trace-snapshot') &&
          url.searchParams.get('traceId') === run.traceId && url.searchParams.get('tenantId') === tenant
      })
      await trace.click()
      const response = await snapshot
      expect(response.ok()).toBe(true)
      const payload = await response.json()
      expect(payload.data.workflowRuns.some((item) => item.id === run.id)).toBe(true)
      expect(payload.data.jobInstances.some((item) => item.jobCode === jobCode)).toBe(true)
      results.push({ route: '/monitor/workflow-runs/' + run.id, status: 'detail-verified' })
      results.push({ route: '/observability/trace', status: 'trace-verified', runId: run.id })
    } catch (error) {
      results.push({ route: '/monitor/workflow-runs/' + run.id,
        status: 'error', reason: error.message.split('\n')[0] })
    }
    const report = JSON.stringify({ tenant, mode: values['all-menus'] ? 'menus' : 'baseline', results }, null, 2) + '\n'
    if (values.report) fs.writeFileSync(values.report, report)
    process.stdout.write(report)
    if (results.some((result) => result.status === 'error')) process.exitCode = 1
  } finally {
    await browser.close()
  }
}

main().catch((error) => { console.error(error.message); process.exitCode = 1 })
