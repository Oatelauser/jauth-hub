import assert from 'node:assert/strict'

const issuer = new URL(process.argv[2] ?? 'http://127.0.0.1:5173')
const expected = process.argv.slice(3)
const endpoints = new Map([
  ['github', 'https://github.com/login/oauth/authorize'],
  ['google', 'https://accounts.google.com/o/oauth2/v2/auth'],
])

async function request(path) {
  return fetch(new URL(path, issuer), { redirect: 'manual', signal: AbortSignal.timeout(5000) })
}

async function checkProvider(id) {
  const response = await request('/oauth2/authorization/' + id)
  assert.equal(response.status, 302, id + ' should redirect')
  const target = new URL(response.headers.get('location'))
  assert.equal(target.origin + target.pathname, endpoints.get(id))
  assert.equal(target.searchParams.get('redirect_uri'), issuer.origin + '/login/oauth2/code/' + id)
  assert.equal(target.searchParams.get('response_type'), 'code')
  assert.equal(target.searchParams.get('code_challenge_method'), 'S256')
  assert(target.searchParams.get('code_challenge'), id + ' is missing the PKCE challenge')
  assert(target.searchParams.get('state'), id + ' is missing state')
  assert(!target.searchParams.has('client_secret'), id + ' redirect must not contain a secret')
  console.log(id + '：入口、精确回调及 S256 验证通过')
}

try {
  assert(expected.length > 0 && expected.every(id => endpoints.has(id)),
    '用法：node scripts/check-upstream-demo.mjs http://127.0.0.1:5173 github google')
  const discovery = await request('/.well-known/openid-configuration')
  assert(discovery.ok, '无法读取 OIDC 发现文档')
  assert.equal((await discovery.json()).issuer, issuer.origin, '对外地址与 JAUTH_ISSUER 不一致')

  const listing = await request('/api/session/providers')
  assert(listing.ok, '无法读取登录提供方列表')
  const ids = new Set((await listing.json()).map(provider => provider.id))
  for (const id of new Set(expected)) {
    assert(ids.has(id), '登录提供方未启用：' + id)
    await checkProvider(id)
  }
  console.log('本地发起流程通过。请在浏览器完成提供方授权和回调验收。')
} catch (error) {
  console.error(error instanceof Error ? error.message : '提供方检查失败')
  process.exitCode = 1
}
