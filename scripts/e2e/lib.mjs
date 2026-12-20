export const BASE = (process.env.PAYFLOW_API ?? 'http://localhost:8080') + '/api/v1';
export const results = { pass: 0, fail: 0 };
export const check = (name, cond, extra) => {
  if (cond) { results.pass++; console.log('PASS', name); }
  else { results.fail++; console.log('FAIL', name, extra === undefined ? '' : JSON.stringify(extra).slice(0, 500)); }
};
export class Session {
  constructor() { this.jar = {}; this.token = null; }
  cookieHeader() { return Object.entries(this.jar).filter(([, v]) => v).map(([k, v]) => `${k}=${v}`).join('; '); }
  async call(method, path, body, { csrf = true, noAuth = false, headers: extra = {} } = {}) {
    const headers = { 'Content-Type': 'application/json', ...extra };
    if (this.token && !noAuth) headers.Authorization = 'Bearer ' + this.token;
    const cookie = this.cookieHeader();
    if (cookie) headers.Cookie = cookie;
    if (csrf && this.jar['XSRF-TOKEN']) headers['X-XSRF-TOKEN'] = this.jar['XSRF-TOKEN'];
    const res = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    const setCookies = res.headers.getSetCookie();
    for (const c of setCookies) { const [kv] = c.split(';'); const i = kv.indexOf('='); this.jar[kv.slice(0, i)] = kv.slice(i + 1); }
    let json = null; try { json = await res.json(); } catch {}
    if (json?.data?.accessToken) this.token = json.data.accessToken;
    return { status: res.status, json, setCookies };
  }
  async upload(path, fileName, content, type = 'text/csv') {
    const headers = {};
    if (this.token) headers.Authorization = 'Bearer ' + this.token;
    const form = new FormData();
    form.append('file', new Blob([content], { type }), fileName);
    const res = await fetch(BASE + path, { method: 'POST', headers, body: form });
    let json = null; try { json = await res.json(); } catch {}
    return { status: res.status, json };
  }
  async raw(path) {
    const res = await fetch(BASE + path, { headers: this.token ? { Authorization: 'Bearer ' + this.token } : {} });
    return { status: res.status, headers: res.headers, bytes: new Uint8Array(await res.arrayBuffer()) };
  }
  clone() { const s = new Session(); s.jar = { ...this.jar }; s.token = this.token; return s; }
}
export const done = () => { console.log(`\n${results.pass} passed, ${results.fail} failed`); process.exitCode = results.fail ? 1 : 0; };
