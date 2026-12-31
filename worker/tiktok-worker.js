// Cloudflare Worker: cầu nối giữa app Ads Optimizer và TikTok Business API (GMV Max).
// Token TikTok nằm ở biến bí mật TIKTOK_TOKEN của Worker — không bao giờ nằm trong app.
//
// Biến cần đặt (Settings → Variables and Secrets của Worker):
//   TIKTOK_TOKEN  (Secret)  Access token của TikTok Business API
//   APP_KEY       (Secret)  Mã khóa tự đặt, app gửi kèm mỗi yêu cầu để người lạ không dùng được Worker. Thiếu mã này thì Worker chỉ cho đọc, không cho đổi chiến dịch
//   TELEGRAM_TOKEN (Secret, tuỳ chọn) Token bot Telegram để báo và tắt/bật chiến dịch
//   DB            (D1 database binding, cần cho Đồng bộ và Telegram) Bảng được tạo tự động
//   Cron Trigger  */10 * * * *  (cần cho Telegram) 10 phút kiểm tra một lần
//   ALLOWED_ORIGIN (tuỳ chọn) Địa chỉ web của app, ví dụ https://tenapp.vercel.app (mặc định cho mọi nơi, vẫn cần APP_KEY)
//
// Đường dẫn:
//   GET  /ping?advertiser_ids=a,b                      kiểm tra token + tên tài khoản
//   GET  /report?advertiser_id=&store_id=&start=&end=&type=LIVE|PRODUCT   báo cáo theo chiến dịch
//   GET  /daily?advertiser_id=&store_id=&start=&end=    báo cáo theo ngày (cả tài khoản, gồm LIVE và sản phẩm)
//   GET  /sessions?advertiser_id=&store_id=&start=&end=&campaign_ids=a,b   từng phiên live (tối đa 5 chiến dịch)
//   GET  /products?advertiser_id=&store_id=&start=&end=&campaign_id=       từng sản phẩm trong một chiến dịch sản phẩm
//   GET  /watch?advertiser_id=&store_id=                hôm nay theo giờ + phiên live + phát hiện dừng tiêu sớm
//   POST /status  {advertiser_id, campaign_id, status: "ENABLE"|"DISABLE"}
//   POST /update  {advertiser_id, campaign_id, budget?, roas_bid?}
//   Đồng bộ (dữ liệu được mã hoá sẵn trong app, Worker không đọc được):
//   GET  /sync/state    đã đặt mật khẩu chưa          POST /sync/setup {auth}  đặt mật khẩu (cần APP_KEY)
//   GET  /sync          lấy bản mới nhất              POST /sync {rev, blob}   ghi, báo 409 nếu máy khác vừa ghi
//   Telegram:
//   GET  /tg/state      POST /tg/setup {force?}       POST /tg/rule {...}      POST /tg  (Telegram gọi vào)

const API = 'https://business-api.tiktok.com/open_api/v1.3/';

const CAMPAIGN_METRICS = [
  'campaign_name', 'operation_status', 'schedule_type', 'bid_type',
  'target_roi_budget', 'max_delivery_budget', 'roas_bid',
  'cost', 'net_cost', 'orders', 'cost_per_order', 'gross_revenue', 'roi',
  'live_views', 'cost_per_live_view', '10_second_live_views', 'cost_per_10_second_live_view', 'live_follows'
];
const PRODUCT_CAMPAIGN_METRICS = CAMPAIGN_METRICS.filter(m => !m.includes('live'));   // chiến dịch sản phẩm không có số liệu phiên live
const ROOM_METRICS = ['live_name', 'live_status', 'live_launched_time', 'live_duration', 'cost', 'orders', 'gross_revenue', 'live_views', '10_second_live_views', 'live_follows'];
const DAILY_METRICS = ['cost', 'net_cost', 'orders', 'cost_per_order', 'gross_revenue', 'roi'];

function cors(env) {
  return {
    'Access-Control-Allow-Origin': env.ALLOWED_ORIGIN || '*',
    'Access-Control-Allow-Headers': 'content-type, x-app-key, x-sync-auth',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Access-Control-Max-Age': '86400'
  };
}
function out(env, body, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: Object.assign({ 'content-type': 'application/json; charset=utf-8' }, cors(env)) });
}
/** Lệnh đọc bị TikTok báo quá nhiều yêu cầu thì chờ rồi gọi lại. Lệnh thay đổi thì không tự gọi lại. */
async function tiktok(env, path, o = {}) {
  for (let i = 0; ; i++) {
    const j = await tiktokOnce(env, path, o);
    if (i >= 3 || (o.method || 'GET') !== 'GET' || !/too many requests/i.test(j.message || '')) return j;
    await new Promise(ok => setTimeout(ok, 700 * 2 ** i + Math.random() * 400));
  }
}
async function tiktokOnce(env, path, { method = 'GET', query, body } = {}) {
  let url = API + path;
  if (query) {
    const q = new URLSearchParams();
    for (const [k, v] of Object.entries(query)) q.set(k, typeof v === 'string' ? v : JSON.stringify(v));   // TikTok nhận mảng/đối tượng dạng JSON
    url += '?' + q.toString();
  }
  const res = await fetch(url, {
    method,
    headers: { 'Access-Token': env.TIKTOK_TOKEN, 'Content-Type': 'application/json' },
    body: body ? JSON.stringify(body) : undefined
  });
  const txt = await res.text();
  try { return JSON.parse(txt); } catch (e) { return { code: -1, message: 'TikTok trả về dữ liệu lạ (' + res.status + ')' }; }
}
const isDate = s => /^\d{4}-\d{2}-\d{2}$/.test(s || '');
const isId = s => /^\d{5,25}$/.test(s || '');

const num = v => { const x = parseFloat(v); return isFinite(x) ? x : 0; };
const VN = 7 * 3600e3;   // cả hai tài khoản dùng giờ Việt Nam. Thời điểm mở live TikTok trả về là giờ UTC.

function report(env, adv, store, start, end, dimensions, metrics, filtering, extra) {
  return tiktok(env, 'gmv_max/report/get/', { query: Object.assign({ advertiser_id: adv, store_ids: [store], start_date: start, end_date: end, dimensions, metrics, filtering, page_size: 200 }, extra) });
}
/** Các phiên live của một chiến dịch, mở trong khoảng ngày start..end (giờ Việt Nam). */
async function sessions(env, adv, store, start, end, campaign) {
  const j = await report(env, adv, store, start, end, ['room_id'], ROOM_METRICS, { campaign_ids: [campaign] }, { page_size: 1000 });
  if (j.code !== 0) throw new Error(j.message || 'TikTok báo lỗi ' + j.code);
  return ((j.data || {}).list || []).map(x => {
    const m = x.metrics || {}, t = Date.parse(String(m.live_launched_time || '').replace(' ', 'T') + 'Z') + VN;
    const d = /(\d+)h\s*(\d+)m/.exec(m.live_duration || '') || [0, 0, 0];
    return { id: String((x.dimensions || {}).room_id || ''), campaign, name: m.live_name || '', live: !!m.live_status && m.live_status !== 'END',
      at: isFinite(t) ? new Date(t).toISOString().slice(0, 16) : '', min: +d[1] * 60 + +d[2],
      cost: num(m.cost), orders: num(m.orders), rev: num(m.gross_revenue), views: num(m.live_views), v10: num(m['10_second_live_views']), follows: num(m.live_follows) };
  }).filter(x => x.at && x.at.slice(0, 10) >= start && x.at.slice(0, 10) <= end).sort((a, b) => a.at < b.at ? 1 : -1);
}
/**
 * Dừng tiêu sớm: live vẫn chạy mà quảng cáo gần như không tiêu nữa.
 * Giờ "có tiêu" là giờ chi từ 10% giờ cao nhất trong ngày. Tính từ cuối giờ có tiêu gần nhất (hoặc lúc mở live nếu mở sau đó),
 * live còn chạy thêm 60 phút (đang live, chừa thời gian số liệu về trễ) hoặc 45 phút (đã kết thúc) thì coi là dừng sớm.
 */
function findStall(c, hours, rooms, nowMin) {
  const peak = Math.max(0, ...hours.map(h => h.cost)), floor = Math.max(1000, peak * 0.1);
  let last = -1; hours.forEach((h, i) => { if (h.cost >= floor) last = i; });
  const stop = Math.min(nowMin, (last + 1) * 60);
  let from = null, idle = 0, live = false;
  rooms.slice().sort((a, b) => a.at < b.at ? -1 : 1).forEach(r => {
    const s = +r.at.slice(11, 13) * 60 + +r.at.slice(14, 16), e = r.live ? nowMin : Math.min(1440, s + r.min), f = Math.max(s, stop);
    if (e - f < (r.live ? 60 : 45)) return;
    if (from === null) from = f;
    idle += e - f; live = live || r.live;
  });
  if (from === null) return null;
  return { from, idle, live, left: Math.max(0, c.budget - c.cost), reason: !c.cost ? 'none' : c.budget && c.cost >= c.budget * 0.95 ? 'budget' : 'limit' };
}

// ---------- Lưu trữ D1: một bảng khoá → giá trị, có số phiên bản để hai máy không ghi đè nhau ----------
let ready = false;
async function db(env) {
  if (!env.DB) throw new Error('Worker chưa nối cơ sở dữ liệu D1 (tên biến là DB)');
  if (!ready) { await env.DB.prepare('CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT NOT NULL, rev INTEGER NOT NULL)').run(); ready = true; }
  return env.DB;
}
async function getRow(env, k) { const x = await (await db(env)).prepare('SELECT v, rev FROM kv WHERE k = ?').bind(k).first(); return x ? { v: JSON.parse(x.v), rev: x.rev } : { v: null, rev: 0 }; }
/** Chỉ ghi khi phiên bản hiện tại đúng là rev. Trả về false nếu đã có nơi khác ghi trước. */
async function putIf(env, k, v, rev) {
  const d = await db(env), t = JSON.stringify(v);
  const q = rev ? d.prepare('UPDATE kv SET v = ?, rev = rev + 1 WHERE k = ? AND rev = ?').bind(t, k, rev) : d.prepare('INSERT INTO kv (k, v, rev) VALUES (?, ?, 1) ON CONFLICT(k) DO NOTHING').bind(k, t);
  return (await q.run()).meta.changes > 0;
}
async function put(env, k, v) { await (await db(env)).prepare('INSERT INTO kv (k, v, rev) VALUES (?, ?, 1) ON CONFLICT(k) DO UPDATE SET v = excluded.v, rev = rev + 1').bind(k, JSON.stringify(v)).run(); }
async function sha(t) { return [...new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(t)))].map(x => x.toString(16).padStart(2, '0')).join(''); }

// ---------- Đồng bộ ----------
async function sync(req, env, p) {
  if (p === '/sync/state') return out(env, { code: 0, ready: !!(await getRow(env, 'sync:auth')).v });
  if (p === '/sync/setup' && req.method === 'POST') {
    if (!env.APP_KEY || req.headers.get('x-app-key') !== env.APP_KEY) return out(env, { code: 401, message: 'Sai mã khóa app' }, 401);
    const b = await req.json();
    if (!/^[A-Za-z0-9+/=]{40,60}$/.test(b.auth || '')) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
    await put(env, 'sync:auth', await sha(b.auth));
    await put(env, 'sync:data', '');   // bản cũ mã hoá bằng mật khẩu cũ, không mở được nữa
    return out(env, { code: 0 });
  }
  if (p !== '/sync') return null;
  const want = (await getRow(env, 'sync:auth')).v;
  if (!want) return out(env, { code: 404, message: 'Chưa đặt mật khẩu đồng bộ' }, 404);
  if (await sha(req.headers.get('x-sync-auth') || '') !== want) return out(env, { code: 401, message: 'Sai mật khẩu đồng bộ' }, 401);
  if (req.method === 'POST') {
    const b = await req.json();
    if (typeof b.blob !== 'string' || !b.blob || b.blob.length > 900000 || !(b.rev >= 0)) return out(env, { code: 400, message: 'Dữ liệu đồng bộ không hợp lệ hoặc quá lớn' }, 400);
    if (await putIf(env, 'sync:data', b.blob, b.rev)) return out(env, { code: 0, rev: b.rev + 1 });
    const c = await getRow(env, 'sync:data');
    return out(env, { code: 409, message: 'Máy khác vừa ghi', rev: c.rev, blob: c.v || '' }, 409);
  }
  const c = await getRow(env, 'sync:data');
  return out(env, { code: 0, rev: c.rev, blob: c.v || '' });
}

// ---------- Telegram: báo khi buổi sáng tiêu mà không ra đơn, bấm nút để tắt, đến giờ tự bật lại ----------
const RULE = { on: true, adv: '7565089197942472720', store: '7495989448521320840', campaign: '1881542884741137', name: 'camp Huy', spend: 50000, before: 720, back: 810 };   // before, back: phút trong ngày (12h, 13h30)
const hm = m => Math.floor(m / 60) + 'h' + String(m % 60).padStart(2, '0');
const vnd = n => String(Math.round(n)).replace(/\B(?=(\d{3})+$)/g, '.') + 'đ';
const vnNow = () => { const t = new Date(Date.now() + VN).toISOString(); return { day: t.slice(0, 10), min: +t.slice(11, 13) * 60 + +t.slice(14, 16) }; };
const getRule = async env => Object.assign({}, RULE, (await getRow(env, 'tg:rule')).v);
async function tg(env, method, body) {
  const x = await fetch('https://api.telegram.org/bot' + env.TELEGRAM_TOKEN + '/' + method, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body || {}) });
  return x.json().catch(() => ({ ok: false, description: 'Telegram trả về dữ liệu lạ' }));
}
const setStatus = (env, adv, id, status) => tiktok(env, 'campaign/status/update/', { method: 'POST', body: { advertiser_id: adv, campaign_ids: [id], operation_status: status } });
async function campaignToday(env, u, day) {
  const j = await report(env, u.adv, u.store, day, day, ['campaign_id'], CAMPAIGN_METRICS, { gmv_max_promotion_types: ['LIVE'], campaign_ids: [u.campaign] });
  if (j.code !== 0) throw new Error(j.message || 'TikTok báo lỗi ' + j.code);
  const m = (((j.data || {}).list || []).find(x => String(x.dimensions.campaign_id) === u.campaign) || {}).metrics;
  return m ? { on: m.operation_status === 'ENABLE', cost: num(m.cost), orders: num(m.orders) } : null;
}
/** Bật lại chiến dịch do bot tắt. Thành công thì mới xoá dấu, lỗi thì lần sau thử tiếp. */
async function turnOn(env, chat, off, why) {
  const j = await setStatus(env, off.adv, off.campaign, 'ENABLE');
  if (j.code === 0) { await put(env, 'tg:off', null); await tg(env, 'sendMessage', { chat_id: chat, text: '✅ Đã bật lại ' + off.name + why + '.' }); return true; }
  if (!off.warned) { await put(env, 'tg:off', Object.assign({}, off, { warned: true })); await tg(env, 'sendMessage', { chat_id: chat, text: '❗ Chưa bật lại được ' + off.name + ': ' + (j.message || 'lỗi ' + j.code) + '. Bot sẽ thử lại sau 10 phút, bạn nên kiểm tra trên TikTok Ads.' }); }
  return false;
}
async function tick(env) {
  if (!env.TELEGRAM_TOKEN || !env.TIKTOK_TOKEN || !env.DB) return;
  const chat = (await getRow(env, 'tg:chat')).v; if (!chat) return;
  const n = vnNow(), off = (await getRow(env, 'tg:off')).v;
  if (off && (n.day > off.day || n.min >= off.back)) { await turnOn(env, chat, off, ' theo lịch ' + hm(off.back)); return; }
  const u = await getRule(env);
  if (!u.on || off || n.min < 360 || n.min >= u.before) return;
  if ((await getRow(env, 'tg:asked')).v === n.day) return;   // mỗi ngày chỉ hỏi một lần
  const c = await campaignToday(env, u, n.day);
  if (!c || !c.on || c.cost < u.spend || c.orders > 0) return;
  const m = await tg(env, 'sendMessage', { chat_id: chat, text: `⚠️ ${u.name} đã tiêu ${vnd(c.cost)} mà chưa có đơn.\n\nSố TikTok có thể về trễ, bạn xem live có đơn mới không trước khi tắt.`,
    reply_markup: { inline_keyboard: [[{ text: 'Tắt, ' + hm(u.back) + ' bật lại', callback_data: 'off:' + n.day }], [{ text: 'Để chạy tiếp', callback_data: 'keep:' + n.day }]] } });
  if (m.ok) await put(env, 'tg:asked', n.day);
}
async function onTelegram(env, x) {
  const msg = x.message, cb = x.callback_query;
  if (msg && msg.chat && msg.chat.type === 'private') {
    const code = (/^\/start ([a-f0-9]{32})$/.exec(msg.text || '') || [])[1], pair = code && (await getRow(env, 'tg:pair')).v;
    if (pair && pair.code === code && Date.now() < pair.until) {
      await put(env, 'tg:pair', null); await put(env, 'tg:chat', msg.chat.id);
      const u = await getRule(env);
      await tg(env, 'sendMessage', { chat_id: msg.chat.id, text: `✅ Đã nối với Ads Optimizer.\n\nTrước ${hm(u.before)}, nếu ${u.name} tiêu từ ${vnd(u.spend)} mà chưa có đơn, bot sẽ hỏi bạn có muốn tắt không.` });
    }
    return;
  }
  if (!cb) return;
  const chat = (await getRow(env, 'tg:chat')).v, say = (text, alert) => tg(env, 'answerCallbackQuery', { callback_query_id: cb.id, text, show_alert: !!alert });
  if (!chat || String(cb.from.id) !== String(chat)) { await say('Bạn không có quyền dùng nút này', true); return; }
  const [act, day] = String(cb.data || '').split(':'), n = vnNow(), u = await getRule(env);
  const edit = (text, kb) => cb.message ? tg(env, 'editMessageText', { chat_id: chat, message_id: cb.message.message_id, text, reply_markup: { inline_keyboard: kb || [] } }) : null;
  if (act === 'keep') { await edit('👌 ' + u.name + ' chạy tiếp. Hôm nay bot không hỏi lại nữa.'); await say(''); return; }
  if (act === 'off') {
    if (day !== n.day || n.min >= u.back) { await edit('Nút này đã hết hạn, ' + u.name + ' không thay đổi.'); await say('Nút đã hết hạn'); return; }
    if ((await getRow(env, 'tg:off')).v) { await say('Đã tắt rồi'); return; }
    // Ghi dấu trước khi tắt: lỡ đứt giữa chừng thì vẫn được bật lại
    await put(env, 'tg:off', { day: n.day, adv: u.adv, campaign: u.campaign, name: u.name, back: u.back });
    const j = await setStatus(env, u.adv, u.campaign, 'DISABLE');
    if (j.code !== 0) { await put(env, 'tg:off', null); await say('Chưa tắt được: ' + (j.message || j.code), true); return; }
    await edit(`⏸ Đã tắt ${u.name} lúc ${hm(n.min)}. Bot sẽ tự bật lại lúc ${hm(u.back)}.`, [[{ text: 'Bật lại ngay', callback_data: 'on:' + n.day }]]); await say('Đã tắt');
    return;
  }
  if (act === 'on') {
    const off = (await getRow(env, 'tg:off')).v;
    if (off) { if (!await turnOn(env, chat, off, '')) { await say('Chưa bật được', true); return; } await edit('▶️ ' + off.name + ' đã được bật lại.'); }
    await say(off ? 'Đã bật lại' : 'Chiến dịch đã được bật rồi');
  }
}
async function telegram(req, env, p, origin) {
  if (p === '/tg/state') { const chat = (await getRow(env, 'tg:chat')).v; return out(env, { code: 0, token: !!env.TELEGRAM_TOKEN, paired: !!chat, off: (await getRow(env, 'tg:off')).v, rule: await getRule(env) }); }
  if (req.method !== 'POST') return null;
  const b = await req.json().catch(() => ({}));
  if (p === '/tg/rule') {
    const u = await getRule(env), int = (v, a, z) => Number.isInteger(v) && v >= a && v <= z;
    if (typeof b.on !== 'boolean' || !int(b.spend, 1000, 100000000) || !int(b.before, 420, 1380) || !int(b.back, 420, 1410) || b.back < b.before) return out(env, { code: 400, message: 'Giờ bật lại phải sau giờ kết thúc kiểm tra, số tiền từ 1.000đ' }, 400);
    await put(env, 'tg:rule', { on: b.on, spend: b.spend, before: b.before, back: b.back });
    return out(env, { code: 0, rule: Object.assign(u, { on: b.on, spend: b.spend, before: b.before, back: b.back }) });
  }
  if (p === '/tg/setup') {
    if (!env.TELEGRAM_TOKEN) return out(env, { code: 400, message: 'Worker chưa có TELEGRAM_TOKEN' }, 400);
    await db(env);
    const me = await tg(env, 'getMe'), hook = await tg(env, 'getWebhookInfo'), url = origin + '/tg';
    if (!me.ok) return out(env, { code: 400, message: 'Token bot Telegram không đúng' }, 400);
    const cur = (hook.result || {}).url || '';
    if (cur && cur !== url && !b.force) return out(env, { code: 409, message: 'Bot @' + me.result.username + ' đang nối với ' + new URL(cur).host + '. Nối sang đây thì việc cũ của bot sẽ ngừng.' }, 409);
    const s = await tg(env, 'setWebhook', { url, secret_token: await sha('tg:' + env.APP_KEY), allowed_updates: ['message', 'callback_query'] });
    if (!s.ok) return out(env, { code: 400, message: 'Telegram: ' + s.description }, 400);
    const code = [...crypto.getRandomValues(new Uint8Array(16))].map(x => x.toString(16).padStart(2, '0')).join('');
    await put(env, 'tg:pair', { code, until: Date.now() + 15 * 60e3 });
    return out(env, { code: 0, link: 'https://t.me/' + me.result.username + '?start=' + code, bot: me.result.username });
  }
  return null;
}

export default {
  async scheduled(ev, env, ctx) { ctx.waitUntil(tick(env)); },
  async fetch(req, env) {
    if (req.method === 'OPTIONS') return new Response(null, { status: 204, headers: cors(env) });
    const u = new URL(req.url), p = u.pathname.replace(/\/+$/, ''), q = u.searchParams;
    try {
      if (p === '/tg' && req.method === 'POST') {   // Telegram gọi vào, xác thực bằng mã bí mật đã đặt khi nối bot
        if (!env.APP_KEY || !env.TELEGRAM_TOKEN || req.headers.get('x-telegram-bot-api-secret-token') !== await sha('tg:' + env.APP_KEY)) return new Response('', { status: 403 });
        await onTelegram(env, await req.json()); return new Response('ok');
      }
      if (p === '/sync' || p.startsWith('/sync/')) { const a = await sync(req, env, p); if (a) return a; }
    } catch (e) { return out(env, { code: 500, message: 'Lỗi Worker: ' + e.message }, 500); }
    if (!env.TIKTOK_TOKEN) return out(env, { code: 500, message: 'Worker chưa có TIKTOK_TOKEN' }, 500);
    if (env.APP_KEY && req.headers.get('x-app-key') !== env.APP_KEY) return out(env, { code: 401, message: 'Sai mã khóa app' }, 401);
    try {
      if (p.startsWith('/tg/')) {
        if (!env.APP_KEY) return out(env, { code: 403, message: 'Worker chưa đặt APP_KEY' }, 403);
        const a = await telegram(req, env, p, u.origin); if (a) return a;
      }
      if (p === '/ping') {
        const ids = (q.get('advertiser_ids') || '').split(',').filter(isId);
        if (!ids.length) return out(env, { code: 400, message: 'Thiếu advertiser_ids' }, 400);
        return out(env, await tiktok(env, 'advertiser/info/', { query: { advertiser_ids: ids, fields: ['advertiser_id', 'name', 'currency', 'timezone', 'status'] } }));
      }
      if (p === '/report' || p === '/daily') {
        const adv = q.get('advertiser_id'), store = q.get('store_id'), start = q.get('start'), end = q.get('end');
        if (!isId(adv) || !isId(store) || !isDate(start) || !isDate(end)) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        const daily = p === '/daily', kind = q.get('type') === 'PRODUCT' ? 'PRODUCT' : 'LIVE';
        const j = daily ? await report(env, adv, store, start, end, ['advertiser_id', 'stat_time_day'], DAILY_METRICS, { gmv_max_promotion_types: ['LIVE', 'PRODUCT'] })
          : await report(env, adv, store, start, end, ['campaign_id'], kind === 'LIVE' ? CAMPAIGN_METRICS : PRODUCT_CAMPAIGN_METRICS, { gmv_max_promotion_types: [kind] });
        return out(env, daily ? j : Object.assign({ kind }, j));   // app dựa vào kind để biết Worker đã là bản mới
      }
      if (p === '/sessions' || p === '/products') {
        const adv = q.get('advertiser_id'), store = q.get('store_id'), start = q.get('start'), end = q.get('end');
        const ids = (q.get('campaign_ids') || q.get('campaign_id') || '').split(',').filter(isId).slice(0, 5);
        if (!isId(adv) || !isId(store) || !isDate(start) || !isDate(end) || !ids.length) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        if (p === '/products') return out(env, await report(env, adv, store, start, end, ['item_group_id'], ['product_name', 'product_status', 'cost', 'orders', 'gross_revenue', 'roi'], { campaign_ids: [ids[0]] }));
        const all = []; for (const id of ids) all.push(await sessions(env, adv, store, start, end, id));
        return out(env, { code: 0, data: { list: all.flat() } });
      }
      if (p === '/watch') {
        const adv = q.get('advertiser_id'), store = q.get('store_id');
        if (!isId(adv) || !isId(store)) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        const now = new Date(Date.now() + VN).toISOString(), day = now.slice(0, 10), nowMin = +now.slice(11, 13) * 60 + +now.slice(14, 16);
        const j = await report(env, adv, store, day, day, ['campaign_id'], CAMPAIGN_METRICS, { gmv_max_promotion_types: ['LIVE'] });
        if (j.code !== 0) return out(env, j);
        const on = ((j.data || {}).list || []).filter(x => x.metrics.operation_status === 'ENABLE').slice(0, 5);
        const list = [];   // lần lượt từng chiến dịch để không vượt giới hạn của TikTok
        for (const x of on) {
          const m = x.metrics, id = String(x.dimensions.campaign_id);
          const c = { id, name: m.campaign_name || id, cost: num(m.cost), orders: num(m.orders), rev: num(m.gross_revenue), budget: num(m.target_roi_budget), roiT: num(m.roas_bid) };
          const [h, rooms] = await Promise.all([
            report(env, adv, store, day, day, ['campaign_id', 'stat_time_hour'], ['cost', 'orders', 'gross_revenue'], { campaign_ids: [id], gmv_max_promotion_types: ['LIVE'] }),
            sessions(env, adv, store, day, day, id)
          ]);
          if (h.code !== 0) throw new Error(h.message || 'TikTok báo lỗi ' + h.code);
          const hours = Array.from({ length: 24 }, () => ({ cost: 0, orders: 0 }));
          ((h.data || {}).list || []).forEach(y => { const i = +String(y.dimensions.stat_time_hour || '').slice(11, 13); if (hours[i]) hours[i] = { cost: num(y.metrics.cost), orders: num(y.metrics.orders) }; });
          list.push(Object.assign(c, { hours, rooms, stall: findStall(c, hours, rooms, nowMin) }));
        }
        return out(env, { code: 0, data: { day, now: nowMin, list } });
      }
      if (req.method === 'POST' && !env.APP_KEY) return out(env, { code: 403, message: 'Worker chưa đặt APP_KEY nên chỉ đọc được, chưa đổi được chiến dịch' }, 403);
      if (p === '/status' && req.method === 'POST') {
        const b = await req.json();
        if (!isId(b.advertiser_id) || !isId(b.campaign_id) || !['ENABLE', 'DISABLE'].includes(b.status)) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        return out(env, await tiktok(env, 'campaign/status/update/', { method: 'POST', body: { advertiser_id: b.advertiser_id, campaign_ids: [b.campaign_id], operation_status: b.status } }));
      }
      if (p === '/update' && req.method === 'POST') {
        const b = await req.json();
        if (!isId(b.advertiser_id) || !isId(b.campaign_id)) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        const body = { advertiser_id: b.advertiser_id, campaign_id: b.campaign_id };
        if (b.budget > 0) body.budget = Math.round(b.budget);
        if (b.roas_bid > 0) body.roas_bid = Math.round(b.roas_bid * 10) / 10;
        if (!body.budget && !body.roas_bid) return out(env, { code: 400, message: 'Không có gì để cập nhật' }, 400);
        return out(env, await tiktok(env, 'campaign/gmv_max/update/', { method: 'POST', body }));
      }
      return out(env, { code: 404, message: 'Không có đường dẫn này' }, 404);
    } catch (e) {
      return out(env, { code: 500, message: 'Lỗi Worker: ' + e.message }, 500);
    }
  }
};
