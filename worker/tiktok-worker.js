// Cloudflare tự cập nhật file này từ nhánh main trên GitHub, không cần dán tay.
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
//   GET  /creatives?advertiser_id=&store_id=&start=&end=&campaign_id=      từng sản phẩm và từng video trong chiến dịch sản phẩm
//   GET  /changes?advertiser_id=&store_id=              nhật ký đổi ngân sách, ROI, bật/tắt và kết quả trước/sau
//   GET  /live-videos?advertiser_id=&campaign_id=      3 ngày gần nhất: từng video trong chiến dịch LIVE tốn bao nhiêu
//   GET  /potential?advertiser_id=                      sản phẩm bán được trong live 30 ngày mà chưa có trong chiến dịch sản phẩm
//   GET  /suggest?advertiser_id=&ids=                  ROI nên đặt cho camp sản phẩm mới: gợi ý của TikTok và kết quả camp cũ
//   GET  /tests?advertiser_id=                          chấm các camp sản phẩm đang bật theo quy tắc test
//   POST /create  {advertiser_id, ids, name, budget, roi, aov, rec}   tạo camp sản phẩm mới, chạy ngay
//   POST /video   {advertiser_id, campaign_id, item_id, on, title, name, spu}   loại hoặc thêm lại video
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
const CREATIVE_METRICS = ['title', 'tt_account_name', 'creative_delivery_status', 'cost', 'orders', 'gross_revenue', 'product_impressions', 'product_clicks', 'ad_video_view_rate_6s'];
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
  const bk = 'bad:' + (req.headers.get('cf-connecting-ip') || '?'), hour = Math.floor(Date.now() / 36e5);
  if (await sha(req.headers.get('x-sync-auth') || '') !== want) {
    const b = (await getRow(env, bk)).v, n = b && b.h === hour ? b.n + 1 : 1;
    if (n > 10) return out(env, { code: 429, message: 'Nhập sai quá nhiều lần, thử lại sau 1 giờ' }, 429);
    await put(env, bk, { h: hour, n });
    return out(env, { code: 401, message: 'Sai mật khẩu đồng bộ' }, 401);
  }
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
const RULE = { on: true, adv: '7565089197942472720', store: '7495989448521320840', campaign: '1881542884741137', name: 'camp Huy', spend: 50000, before: 720, back: 810,   // before, back: phút trong ngày (12h, 13h30)
  cap: 100000, report: true, live: true, quiet: 45 };   // cap: tiền tối đa cho buổi sáng (0 = không giới hạn), quiet: số phút live chưa có đơn thì báo
const SHOPS = [{ adv: '7565089197942472720', store: '7495989448521320840', name: 'Gomie' }, { adv: '7284109572678270978', store: '7495303750484724550', name: 'Seleen' }];
const hm = m => Math.floor(m / 60) + 'h' + String(m % 60).padStart(2, '0');
const vnd = n => String(Math.round(n)).replace(/\B(?=(\d{3})+$)/g, '.') + 'đ';
const vnNow = () => { const t = new Date(Date.now() + VN).toISOString(); return { day: t.slice(0, 10), min: +t.slice(11, 13) * 60 + +t.slice(14, 16) }; };
const getRule = async env => Object.assign({}, RULE, (await getRow(env, 'tg:rule')).v);
async function tg(env, method, body) {
  const x = await fetch('https://api.telegram.org/bot' + env.TELEGRAM_TOKEN + '/' + method, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body || {}) });
  return x.json().catch(() => ({ ok: false, description: 'Telegram trả về dữ liệu lạ' }));
}
// Lệnh cũ campaign/status/update/ ngừng nhận chiến dịch GMV Max từ 28/02/2027. Dùng lệnh mới, lỗi thì mới thử lệnh cũ.
async function setStatus(env, adv, id, status) {
  const j = await tiktok(env, 'campaign/gmv_max/status/update/', { method: 'POST', body: { advertiser_id: adv, campaign_id: id, operation_status: status } });
  if (j.code === 0) return j;
  const o = await tiktok(env, 'campaign/status/update/', { method: 'POST', body: { advertiser_id: adv, campaign_ids: [id], operation_status: status } });
  return o.code === 0 ? o : j;
}
async function campaignToday(env, u, day) {
  const j = await report(env, u.adv, u.store, day, day, ['campaign_id'], CAMPAIGN_METRICS, { gmv_max_promotion_types: ['LIVE'], campaign_ids: [u.campaign] });
  if (j.code !== 0) throw new Error(j.message || 'TikTok báo lỗi ' + j.code);
  const m = (((j.data || {}).list || []).find(x => String(x.dimensions.campaign_id) === u.campaign) || {}).metrics;
  return m ? { on: m.operation_status === 'ENABLE', cost: num(m.cost), orders: num(m.orders), rev: num(m.gross_revenue) } : null;
}
/** Bật lại chiến dịch do bot tắt. Thành công thì mới xoá dấu, lỗi thì lần sau thử tiếp. */
async function turnOn(env, chat, off, why) {
  const j = await setStatus(env, off.adv, off.campaign, 'ENABLE');
  if (j.code === 0) { await put(env, 'tg:off', null); await tg(env, 'sendMessage', { chat_id: chat, text: '✅ Đã bật lại ' + off.name + why + '.' }); return true; }
  if (!off.warned) { await put(env, 'tg:off', Object.assign({}, off, { warned: true })); await tg(env, 'sendMessage', { chat_id: chat, text: '❗ Chưa bật lại được ' + off.name + ': ' + (j.message || 'lỗi ' + j.code) + '. Bot sẽ thử lại sau 10 phút, bạn nên kiểm tra trên TikTok Ads.' }); }
  return false;
}
const ask = (env, chat, u, n, text) => tg(env, 'sendMessage', { chat_id: chat, text, reply_markup: { inline_keyboard: [[{ text: 'Tắt, ' + hm(u.back) + ' bật lại', callback_data: 'off:' + n.day }], [{ text: 'Để chạy tiếp', callback_data: 'keep:' + n.day }]] } });
const kd = n => n >= 1e6 ? (n / 1e6).toFixed(n >= 1e8 ? 0 : 1).replace('.', ',') + 'tr' : Math.round(n / 1000) + 'k';
const x1 = n => n.toFixed(1).replace('.', ',');
const addDay = (d, k) => new Date(Date.parse(d + 'T00:00:00Z') + k * 864e5).toISOString().slice(0, 10);
const rowsOf = j => { if (j.code !== 0) throw new Error(j.message || 'TikTok báo lỗi ' + j.code); return (j.data || {}).list || []; };
async function campaigns(env, sh, start, end) {
  const L = [];
  for (const kind of ['LIVE', 'PRODUCT']) rowsOf(await report(env, sh.adv, sh.store, start, end, ['campaign_id'], kind === 'LIVE' ? CAMPAIGN_METRICS : PRODUCT_CAMPAIGN_METRICS, { gmv_max_promotion_types: [kind] })).forEach(x => {
    const m = x.metrics; L.push({ id: String(x.dimensions.campaign_id), kind, name: m.campaign_name || '', on: m.operation_status === 'ENABLE', cost: num(m.cost), orders: num(m.orders), rev: num(m.gross_revenue), budget: num(m.target_roi_budget), roiT: num(m.roas_bid) });
  });
  return L;
}

// ---------- Nhật ký thay đổi: so cấu hình lần này với lần trước, bắt được cả thay đổi làm ngoài app ----------
const getLog = async (env, sh) => ((await getRow(env, 'log:' + sh.adv)).v || []).filter(x => !((x.f === 'budget' || x.f === 'roi') && (!x.a || !x.b)));   // bỏ các dòng ghi nhầm do TikTok trả số 0
async function trackChanges(env, sh, list) {
  const key = 'snap:' + sh.adv, old = (await getRow(env, key)).v, now = {}, log = [];
  list.forEach(c => {
    const o = old && old[c.id];
    now[c.id] = [c.on ? 1 : 0, c.budget || (o && o[1]) || 0, c.roiT || (o && o[2]) || 0]; if (!o) return;   // TikTok đôi lúc trả ngân sách, ROI bằng 0 trong ít phút: giữ số cũ
    [['on', 0], ['budget', 1], ['roi', 2]].forEach(([f, i]) => { if (o[i] !== now[c.id][i] && (f === 'on' || o[i])) log.push({ t: Date.now(), id: c.id, name: c.name, f, a: o[i], b: now[c.id][i] }); });
  });
  if (log.length) await put(env, 'log:' + sh.adv, log.concat((await getRow(env, 'log:' + sh.adv)).v || []).slice(0, 200));
  if (JSON.stringify(old) !== JSON.stringify(now)) await put(env, key, now);
}
/** Trung bình ngày trong 3 ngày đủ trước và tối đa 3 ngày đủ sau ngày thay đổi. Ngày thay đổi không tính. */
async function changes(env, sh) {
  const log = (await getLog(env, sh)).slice(0, 40), today = vnNow().day; if (!log.length) return [];
  const days = {};
  if (log.some(x => x.f !== 'on' && x.f !== 'new')) for (const kind of ['LIVE', 'PRODUCT']) rowsOf(await report(env, sh.adv, sh.store, addDay(today, -29), today, ['campaign_id', 'stat_time_day'], ['cost', 'orders', 'gross_revenue'], { gmv_max_promotion_types: [kind], campaign_ids: [...new Set(log.map(x => x.id))] }, { page_size: 1000 }))
    .forEach(x => { days[x.dimensions.campaign_id + '|' + String(x.dimensions.stat_time_day).slice(0, 10)] = x.metrics; });
  const avg = (id, L) => { const g = L.map(d => days[id + '|' + d]).filter(Boolean); if (!g.length) return null; const z = f => g.reduce((q, m) => q + num(m[f]), 0); const c = z('cost'), v = z('gross_revenue'); return { n: g.length, cost: c / g.length, orders: z('orders') / g.length, rev: v / g.length, roi: c ? v / c : 0 }; };
  return log.map(x => {
    if (x.f === 'on' || x.f === 'new') return x;
    const d = new Date(x.t + VN).toISOString().slice(0, 10), before = [3, 2, 1].map(k => addDay(d, -k)), after = [1, 2, 3].map(k => addDay(d, k)).filter(y => y < today);
    const mix = log.some(y => y !== x && y.id === x.id && y.f !== 'on' && y.f !== x.f && Math.abs(y.t - x.t) < 3 * 864e5) || log.some(y => y !== x && y.id === x.id && y.f === x.f && Math.abs(y.t - x.t) < 3 * 864e5);
    return Object.assign({}, x, { before: avg(x.id, before), after: after.length ? avg(x.id, after) : null, mix });
  });
}

// ---------- Video trong chiến dịch LIVE ----------
// TikTok ghi toàn bộ đơn của chiến dịch LIVE cho phiên live (item_id "-1"), video chỉ có số tiền. Vì vậy trả về cả kết quả chung của chiến dịch để app xét.
async function liveVideos(env, sh, id) {
  const end = addDay(vnNow().day, -1), start = addDay(end, -2), F = { campaign_ids: [id] };
  const c = rowsOf(await report(env, sh.adv, sh.store, start, end, ['campaign_id'], CAMPAIGN_METRICS, { gmv_max_promotion_types: ['LIVE'], campaign_ids: [id] }))[0], m = c ? c.metrics : {};
  const off = (await getRow(env, 'vid:' + id)).v || {}, res = { start, end, cost: num(m.cost), orders: num(m.orders), rev: num(m.gross_revenue), live: 0, vcost: 0, videos: [], off };
  const groups = rowsOf(await report(env, sh.adv, sh.store, start, end, ['item_group_id'], ['cost'], F, { page_size: 1000 })).map(x => [String(x.dimensions.item_group_id), num(x.metrics.cost)]).filter(x => x[1] > 0).sort((a, b) => b[1] - a[1]).slice(0, 100).map(x => x[0]);
  if (!groups.length) return res;
  const items = (a, b) => report(env, sh.adv, sh.store, a, b, ['item_group_id', 'item_id'], ['cost'], { campaign_ids: [id], item_group_ids: groups }, { page_size: 1000 }).then(rowsOf);
  const by = {};
  (await items(start, end)).forEach(x => {
    const k = String(x.dimensions.item_id), v = num(x.metrics.cost); if (k === '-1') { res.live += v; return; }
    const o = by[k] = by[k] || { id: k, title: '', cost: 0, g: '', top: 0, old: false }; o.cost += v; res.vcost += v; if (v > o.top) { o.top = v; o.g = String(x.dimensions.item_group_id); }
  });
  (await items(addDay(start, -11), start)).forEach(x => { const o = by[String(x.dimensions.item_id)]; if (o && num(x.metrics.cost) > 0) o.old = true; });   // đã tiêu từ ngày đầu kỳ trở về trước: chạy đủ 3 ngày
  const L = Object.values(by).filter(v => v.cost > 0).sort((a, b) => b.cost - a.cost); res.n = L.length; const top = L.slice(0, 12);
  for (const g of [...new Set(top.map(v => v.g))].slice(0, 6)) rowsOf(await report(env, sh.adv, sh.store, start, end, ['item_id'], ['title', 'cost'], { campaign_ids: [id], item_group_ids: [g] })).forEach(x => { const o = by[String(x.dimensions.item_id)]; if (o && !o.title) o.title = String(x.metrics.title || '').slice(0, 160); });
  res.videos = top.map(v => ({ id: v.id, title: v.title, cost: v.cost, old: v.old }));
  return res;
}

// ---------- Sản phẩm tiềm năng ----------
async function potential(env, sh) {
  const end = vnNow().day, start = addDay(end, -29), by = {}, busy = new Set(), res = { start, end, stock: false, list: [] };
  const all = await campaigns(env, sh, start, end), live = all.filter(c => c.kind === 'LIVE' && c.cost > 0).sort((a, b) => b.cost - a.cost).slice(0, 5);
  if (!live.length) return res;
  rowsOf(await report(env, sh.adv, sh.store, start, end, ['item_group_id'], ['product_name', 'cost', 'orders', 'gross_revenue'], { campaign_ids: live.map(c => c.id) }, { page_size: 1000 })).forEach(x => {
    const k = String(x.dimensions.item_group_id), m = x.metrics, o = by[k] = by[k] || { id: k, name: m.product_name || '', cost: 0, orders: 0, rev: 0 }; o.cost += num(m.cost); o.orders += num(m.orders); o.rev += num(m.gross_revenue);
  });
  for (const c of all.filter(x => x.kind === 'PRODUCT' && x.on).slice(0, 5)) rowsOf(await report(env, sh.adv, sh.store, start, end, ['item_group_id'], ['cost'], { campaign_ids: [c.id] }, { page_size: 1000 })).forEach(x => busy.add(String(x.dimensions.item_group_id)));
  const info = await tiktok(env, 'campaign/gmv_max/info/', { query: { advertiser_id: sh.adv, campaign_id: live[0].id } }), bc = info.code === 0 && (info.data || {}).store_authorized_bc_id;
  const want = Object.values(by).filter(x => x.orders > 0 && !busy.has(x.id)).sort((a, b) => b.rev - a.rev).slice(0, 40);
  if (bc) try {
    for (let i = 0; i < want.length; i += 10) {
      const j = await tiktok(env, 'store/product/get/', { query: { bc_id: bc, store_id: sh.store, advertiser_id: sh.adv, filtering: { ad_creation_eligible: 'GMV_MAX', item_group_ids: want.slice(i, i + 10).map(x => x.id) }, page_size: 10 } });
      if (j.code !== 0) throw new Error(j.message);
      ((j.data || {}).store_products || []).forEach(x => { const o = by[String(x.item_group_id)]; if (o) Object.assign(o, { stock: num(x.quantity), ok: x.status === 'AVAILABLE', busy: x.gmv_max_ads_status === 'OCCUPIED', price: num(x.min_price) }); });
    }
    res.stock = true;
  } catch (e) { res.why = e.message; }
  res.list = want.filter(x => !x.busy);
  return res;
}

// ---------- Tạo camp sản phẩm và quy tắc test ----------
async function suggestRoi(env, sh, ids) {
  const end = vnNow().day, j = await tiktok(env, 'gmv_max/bid/recommend/', { query: { advertiser_id: sh.adv, store_id: sh.store, shopping_ads_type: 'PRODUCT', optimization_goal: 'VALUE', item_group_ids: ids } });
  const rec = j.code === 0 ? num((j.data || {}).roas_bid) : 0;
  const past = rowsOf(await report(env, sh.adv, sh.store, addDay(end, -360), end, ['campaign_id'], PRODUCT_CAMPAIGN_METRICS, { gmv_max_promotion_types: ['PRODUCT'] }))
    .map(x => ({ roiT: num(x.metrics.roas_bid), cost: num(x.metrics.cost), orders: num(x.metrics.orders), rev: num(x.metrics.gross_revenue) })).filter(x => x.orders >= 5 && x.cost >= 50000 && x.roiT).sort((a, b) => b.rev - a.rev).slice(0, 6);
  const good = past.filter(x => x.roiT >= rec && x.rev / x.cost >= x.roiT * 0.9)[0];   // camp cũ đặt ROI không thấp hơn gợi ý mà vẫn đạt
  return { rec, past, roi: good ? good.roiT : rec || 8, from: good ? 'past' : rec ? 'tiktok' : 'default' };
}
async function createCampaign(env, sh, b) {
  const today = vnNow().day, all = await campaigns(env, sh, addDay(today, -29), today);
  const info = async c => { if (!c) return {}; const j = await tiktok(env, 'campaign/gmv_max/info/', { query: { advertiser_id: sh.adv, campaign_id: c.id } }); return j.code === 0 ? j.data || {} : {}; };
  const P = await info(all.filter(c => c.kind === 'PRODUCT' && c.on)[0]), bc = P.store_authorized_bc_id || (await info(all.filter(c => c.kind === 'LIVE').sort((x, y) => y.on - x.on || y.cost - x.cost)[0])).store_authorized_bc_id;
  if (!bc) return { code: 400, message: 'Không lấy được mã doanh nghiệp của shop' };
  let who = P.identity_list || [];   // dùng lại đúng các kênh của camp sản phẩm đang chạy
  if (!who.length) { const j = await tiktok(env, 'gmv_max/identity/get/', { query: { advertiser_id: sh.adv, store_id: sh.store, store_authorized_bc_id: bc } }); if (j.code !== 0) return j; who = ((j.data || {}).identity_list || []).filter(x => x.product_gmv_max_available && x.identity_type === 'TTS_TT'); }
  const ident = who.map(x => { const o = { identity_id: x.identity_id, identity_type: x.identity_type }; ['store_id', 'identity_authorized_bc_id', 'identity_authorized_shop_id'].forEach(f => { if (x[f]) o[f] = x[f]; }); return o; }).slice(0, 20);
  const body = { advertiser_id: sh.adv, request_id: String(Date.now()) + String(Math.floor(Math.random() * 1000)).padStart(3, '0'), store_id: sh.store, store_authorized_bc_id: bc, shopping_ads_type: 'PRODUCT', optimization_goal: 'VALUE', deep_bid_type: 'VO_MIN_ROAS', roas_bid: Math.round(b.roi * 10) / 10, budget: b.budget,
    schedule_type: 'SCHEDULE_FROM_NOW', schedule_start_time: new Date(Date.now()).toISOString().slice(0, 19).replace('T', ' '), campaign_name: b.name, product_specific_type: 'CUSTOMIZED_PRODUCTS', item_group_ids: b.ids, product_video_specific_type: 'AUTO_SELECTION' };
  if (ident.length) body.identity_list = ident;
  const j = await tiktok(env, 'campaign/gmv_max/create/', { method: 'POST', body }); if (j.code !== 0) return j;
  const id = String((j.data || {}).campaign_id || ''), key = 'tests:' + sh.adv;
  if (id) {
    const T = (await getRow(env, key)).v || {}; T[id] = { t: Date.now(), aov: num(b.aov), rec: num(b.rec) };
    await put(env, key, Object.fromEntries(Object.entries(T).sort((x, y) => y[1].t - x[1].t).slice(0, 30)));
    await put(env, 'log:' + sh.adv, [{ t: Date.now(), id, name: b.name, f: 'new', a: body.roas_bid, b: b.budget }].concat((await getRow(env, 'log:' + sh.adv)).v || []).slice(0, 200));
  }
  return { code: 0, id };
}
/** Quy tắc test. cap = tiền quảng cáo tối đa cho một đơn. Tiêu gấp 3 lần cap mà 0 đơn thì gần như chắc là không đạt. */
function judge(t) {
  const cap = t.aov / t.roiT, roi = t.cost ? t.rev / t.cost : 0, floor = t.rec || 7, stop = 3 * cap, R = (v, text, x) => Object.assign({ v, text, stop, roi }, x);
  if (!t.orders && t.cost >= stop) return R('stop', `Đã tiêu ${vnd(t.cost)} mà chưa có đơn, vượt mức dừng ${vnd(stop)}. Nên tắt camp, đổi sản phẩm hoặc video rồi test lại.`);
  if (t.days < 3) return R('wait', `Mới chạy ${t.days} ngày đủ. Để yên đến khi đủ 3 ngày, đừng đổi ngân sách hay ROI.`);
  if (!t.orders) { const n = Math.max(floor, t.roiT - (t.roiT > 8 ? 2 : 1)); return n < t.roiT ? R('low', `Đủ 3 ngày mà mới tiêu ${vnd(t.cost)}, TikTok khó tìm khách ở ROI ${x1(t.roiT)}. Nên hạ còn ${x1(n)}, đừng hạ dưới ROI hòa vốn.`, { set: n }) : R('swap', `Đủ 3 ngày mà vẫn ít tiêu dù ROI đã ở ${x1(t.roiT)}. Đừng hạ nữa, nên đổi sản phẩm hoặc thêm video.`); }
  if (t.cost >= stop && roi < t.roiT * 0.7) return R('drop', `ROI ${x1(roi)}, thấp hơn nhiều so với mục tiêu ${x1(t.roiT)}. Vào Chấm điểm để bỏ sản phẩm và video chỉ tốn tiền.`);
  if (t.orders >= 5 && roi >= t.roiT) return t.budget && t.cost / (t.days + 1) >= t.budget * 0.7 ? R('up', `${t.orders} đơn, ROI ${x1(roi)} và gần hết ngân sách. Có thể tăng ngân sách 20%.`, { setB: Math.round(t.budget * 1.2 / 1000) * 1000 }) : R('keep', `${t.orders} đơn, ROI ${x1(roi)}, đang đạt. Chưa dùng hết ngân sách nên giữ nguyên.`);
  return R('keep', `Có ${t.orders} đơn, ROI ${x1(roi)}. Chưa đủ rõ để kết luận, để chạy tiếp đến 5 đơn.`);
}
async function tests(env, sh) {
  const today = vnNow().day, cs = (await campaigns(env, sh, today, today)).filter(c => c.kind === 'PRODUCT' && c.on).slice(0, 6); if (!cs.length) return [];
  const T = (await getRow(env, 'tests:' + sh.adv)).v || {}, log = await getLog(env, sh), from = addDay(today, -13), day = t => new Date(t + VN).toISOString().slice(0, 10), D = {};
  rowsOf(await report(env, sh.adv, sh.store, from, today, ['campaign_id', 'stat_time_day'], ['cost', 'orders', 'gross_revenue'], { gmv_max_promotion_types: ['PRODUCT'], campaign_ids: cs.map(c => c.id) }, { page_size: 1000 })).forEach(x => (D[x.dimensions.campaign_id] = D[x.dimensions.campaign_id] || []).push({ d: String(x.dimensions.stat_time_day).slice(0, 10), c: num(x.metrics.cost), o: num(x.metrics.orders), v: num(x.metrics.gross_revenue) }));
  let shop = 0; if (cs.some(c => !(T[c.id] || {}).aov)) { let o = 0, v = 0; rowsOf(await report(env, sh.adv, sh.store, from, today, ['campaign_id'], ['orders', 'gross_revenue'], { gmv_max_promotion_types: ['LIVE'] })).forEach(x => { o += num(x.metrics.orders); v += num(x.metrics.gross_revenue); }); shop = o ? v / o : 0; }
  return cs.map(c => {
    const L = (D[c.id] || []).sort((a, b) => a.d < b.d ? -1 : 1), first = T[c.id] ? day(T[c.id].t) : (L.find(x => x.c > 0) || {}).d || today, ch = log.find(x => x.id === c.id && (x.f === 'budget' || x.f === 'roi'));
    let start = ch && addDay(day(ch.t), 1) > first ? addDay(day(ch.t), 1) : first; if (start < from) start = from;
    const W = L.filter(x => x.d >= start), z = f => W.reduce((q, x) => q + x[f], 0), orders = z('o'), rev = z('v');
    const t = { id: c.id, name: c.name, start, days: Math.max(0, Math.round((Date.parse(today) - Date.parse(start)) / 864e5)), cost: z('c'), orders, rev, roiT: c.roiT || 8, budget: c.budget, aov: orders >= 3 ? rev / orders : (T[c.id] || {}).aov || shop || 200000, rec: (T[c.id] || {}).rec || 0 };
    return Object.assign(t, judge(t));
  });
}

// ---------- Báo cáo 8h sáng ----------
function advice(c) {
  const roi = c.cost ? c.rev / c.cost : 0, n = '“' + (c.name.length > 40 ? c.name.slice(0, 38) + '…' : c.name) + '”';
  if (!c.on) return null;
  if (!c.cost) return [2, `${n} đang bật nhưng hôm qua không tiêu. Kiểm tra lịch live và trạng thái camp.`];
  if (c.cost >= 50000 && !c.orders) return [5, `${n} tiêu ${kd(c.cost)} mà chưa có đơn. Xem lại sản phẩm ghim, giá và video.`];
  if (c.cost >= 100000 && c.roiT && roi < c.roiT * 0.8) return [4, `${n} ROI ${x1(roi)}, dưới mục tiêu ${x1(c.roiT)}. Chưa nên tăng ngân sách.`];
  if (c.budget && c.cost >= c.budget * 0.8 && c.roiT && roi >= c.roiT * 1.3) return [3, `${n} ROI ${x1(roi)}, đã dùng ${Math.round(c.cost / c.budget * 100)}% ngân sách. Có thể thử tăng 20%, rồi xem doanh thu có tăng theo không vì ROI này gồm cả đơn tự nhiên.`];
  if (c.budget && c.cost < c.budget * 0.5 && c.roiT && roi >= c.roiT) return [1, `${n} mới dùng ${Math.round(c.cost / c.budget * 100)}% ngân sách dù ROI đạt. Live thêm giờ hoặc hạ nhẹ ROI mục tiêu nếu muốn tiêu nhiều hơn.`];
  return null;
}
async function morning(env, chat, n) {
  const y = addDay(n.day, -1), out2 = ['☀️ Báo cáo hôm qua ' + y.slice(8) + '/' + y.slice(5, 7)], todo = [];
  for (const sh of SHOPS) {
    const day = rowsOf(await report(env, sh.adv, sh.store, addDay(y, -7), y, ['advertiser_id', 'stat_time_day'], DAILY_METRICS, { gmv_max_promotion_types: ['LIVE', 'PRODUCT'] })).map(x => ({ d: String(x.dimensions.stat_time_day).slice(0, 10), c: num(x.metrics.cost), o: num(x.metrics.orders), v: num(x.metrics.gross_revenue) }));
    const t = day.find(x => x.d === y) || { c: 0, o: 0, v: 0 }, p = day.filter(x => x.d < y), av = p.reduce((q, x) => q + x.v, 0) / (p.length || 1), df = av ? Math.round((t.v / av - 1) * 100) : 0;
    out2.push('', sh.name.toUpperCase(), `Chi ${vnd(t.c)} · ${t.o} đơn · thu ${vnd(t.v)}`, `ROI ${t.c ? x1(t.v / t.c) : '—'}${av ? ` · doanh thu ${df >= 0 ? 'cao hơn' : 'thấp hơn'} TB 7 ngày ${Math.abs(df)}%` : ''}`);
    const T = await tests(env, sh).catch(() => []), done = new Set(T.map(t => t.id));
    T.forEach(t => { const w = { stop: 6, low: 4, swap: 4, drop: 4, up: 3 }[t.v]; if (w) todo.push([w, `${sh.name}: “${t.name.slice(0, 38)}” (test): ${t.text}`]); });
    (await campaigns(env, sh, y, y)).forEach(c => { if (done.has(c.id)) return; const a = advice(c); if (a) todo.push([a[0], sh.name + ': ' + a[1]]); });
  }
  todo.sort((a, b) => b[0] - a[0]);
  out2.push('', todo.length ? 'VIỆC NÊN LÀM HÔM NAY' : '✅ Không có việc gấp.'); todo.slice(0, 3).forEach((x, i) => out2.push((i + 1) + '. ' + x[1]));
  return (await tg(env, 'sendMessage', { chat_id: chat, text: out2.join('\n') })).ok;
}

// ---------- Theo dõi live đang chạy ----------
async function watchLive(env, chat, u, sh, list, n) {
  const key = 'live:' + sh.adv, old = (await getRow(env, key)).v || {}, was = JSON.stringify(old), now = {}, t = Date.now();
  for (const c of list.filter(x => x.kind === 'LIVE' && x.on).slice(0, 3)) for (const x of await sessions(env, sh.adv, sh.store, addDay(n.day, -1), n.day, c.id)) {
    if (!x.live) continue;
    const start = Date.parse(x.at + 'Z') - VN, o = old[x.id] || { last: Math.max(start, t - 15 * 60e3), orders: x.orders, seen: [], told: 0, drop: false };
    if (x.orders > o.orders) { o.last = t; o.told = 0; } o.orders = x.orders;
    o.seen = o.seen.concat([[t, x.views, x.v10, x.cost]]).slice(-9); now[x.id] = o;
    const ref = o.seen.find(q => t - q[0] <= 35 * 60e3), first = o.seen[0], spent = ref && x.cost > ref[3];
    // Chỉ báo khi quảng cáo đang tiêu: lúc quảng cáo nghỉ thì TikTok không trả đủ đơn nên không kết luận được
    const mins = Math.round((t - o.last) / 60e3);
    if (spent && mins >= u.quiet && !o.told) {
      const m = await tg(env, 'sendMessage', { chat_id: chat, text: `🔴 ${sh.name} đang live, khoảng ${mins} phút chưa có đơn mới.\nPhiên này: chi ${vnd(x.cost)}, ${x.orders} đơn, ${x.views} lượt xem.\n\nThử đổi sản phẩm ghim, nói lại giá và ưu đãi. Số TikTok có thể về trễ.` });
      if (m.ok) o.told = t;
    }
    if (!o.drop && ref && first[1] >= 0 && ref !== o.seen[o.seen.length - 1]) {
      const dv = x.views - ref[1], d10 = x.v10 - ref[2], base = ref[1] ? ref[2] / ref[1] : 0, cur = dv ? d10 / dv : 0;
      if (dv >= 100 && ref[1] >= 100 && base > 0 && cur < base * 0.6) {
        const m = await tg(env, 'sendMessage', { chat_id: chat, text: `📉 ${sh.name} đang live, người xem rời đi nhanh hơn.\nỞ lại 10 giây: ${Math.round(cur * 100)}% trong 30 phút qua, trước đó ${Math.round(base * 100)}%.\n\nThử đưa sản phẩm đẹp sát camera và nói ưu đãi ngay câu đầu.` });
        if (m.ok) o.drop = true;
      }
    }
  }
  if (was !== JSON.stringify(now)) await put(env, key, now);
}

async function tick(env) {
  if (!env.TIKTOK_TOKEN || !env.DB) return;
  const n = vnNow(), chat = env.TELEGRAM_TOKEN ? (await getRow(env, 'tg:chat')).v : null, u = await getRule(env);
  let bad = '';
  const safe = async (what, f) => { try { await f(); } catch (e) { bad = e.message; console.log(what + ': ' + e.message); } };   // một phần lỗi thì các phần khác vẫn chạy
  if (chat) await safe('quy tắc sáng', async () => {
    const off = (await getRow(env, 'tg:off')).v;
    if (off) { if (n.day > off.day || n.min >= off.back) await turnOn(env, chat, off, ' theo lịch ' + hm(off.back)); return; }
    if (!u.on || n.min < 360 || n.min >= u.before) return;
    const a1 = (await getRow(env, 'tg:asked')).v === n.day, a2 = !u.cap || (await getRow(env, 'tg:capped')).v === n.day; if (a1 && a2) return;
    const c = await campaignToday(env, u, n.day); if (!c || !c.on) return;
    if (!a1 && c.cost >= u.spend && !c.orders) {
      if ((await ask(env, chat, u, n, `⚠️ ${u.name} đã tiêu ${vnd(c.cost)} mà chưa có đơn.\n\nSố TikTok có thể về trễ, bạn xem live có đơn mới không trước khi tắt.`)).ok) await put(env, 'tg:asked', n.day);
    } else if (!a2 && c.cost >= u.cap) {
      if ((await ask(env, chat, u, n, `💰 ${u.name} đã dùng hết phần tiền buổi sáng: ${vnd(c.cost)} / ${vnd(u.cap)}.\nSáng nay: ${c.orders} đơn, ROI ${x1(c.rev / c.cost)}.\n\nTắt để dành tiền cho buổi chiều?`)).ok) await put(env, 'tg:capped', n.day);
    }
  });
  if (chat && u.report && n.min >= 480 && n.min < 660 && (await getRow(env, 'tg:report')).v !== n.day) await safe('báo cáo sáng', async () => { if (await morning(env, chat, n)) await put(env, 'tg:report', n.day); });
  for (const sh of SHOPS) await safe(sh.name, async () => {
    const list = await campaigns(env, sh, n.day, n.day);
    await trackChanges(env, sh, list);
    if (chat && u.live) await watchLive(env, chat, u, sh, list, n);
  });
  // Lỗi 3 lượt liền (khoảng 30 phút) thì báo một lần, chạy lại được cũng báo
  const f = (await getRow(env, 'tick:fail')).v || { n: 0 };
  if (bad) {
    const k = f.n + 1, tell = chat && k >= 3 && !f.told && (await tg(env, 'sendMessage', { chat_id: chat, text: '❗ Khoảng 30 phút nay bot không lấy được số TikTok: ' + bad.slice(0, 200) + '\n\nTrong lúc này cảnh báo và báo cáo có thể thiếu.' })).ok;
    await put(env, 'tick:fail', { n: k, told: !!(f.told || tell) });
  } else if (f.n) {
    if (f.told && chat) await tg(env, 'sendMessage', { chat_id: chat, text: '✅ Đã lấy lại được số TikTok, bot chạy bình thường.' });
    await put(env, 'tick:fail', null);
  }
}
async function onTelegram(env, x) {
  const msg = x.message, cb = x.callback_query;
  if (msg && msg.chat && msg.chat.type === 'private') {
    const code = (/^\/start ([a-f0-9]{32})$/.exec(msg.text || '') || [])[1], pair = code && (await getRow(env, 'tg:pair')).v;
    if (pair && pair.code === code && Date.now() < pair.until) {
      await put(env, 'tg:pair', null); await put(env, 'tg:chat', msg.chat.id);
      const u = await getRule(env);
      await tg(env, 'sendMessage', { chat_id: msg.chat.id, text: `✅ Đã nối với Ads Optimizer.\n\nTrước ${hm(u.before)}, nếu ${u.name} tiêu từ ${vnd(u.spend)} mà chưa có đơn, bot sẽ hỏi bạn có muốn tắt không.${u.report ? '\nMỗi sáng 8h bot gửi báo cáo hôm qua.' : ''}` });
    }
    return;
  }
  if (!cb) return;
  const chat = (await getRow(env, 'tg:chat')).v, say = (text, alert) => tg(env, 'answerCallbackQuery', { callback_query_id: cb.id, text, show_alert: !!alert });
  if (!chat || String(cb.from.id) !== String(chat)) { await say('Bạn không có quyền dùng nút này', true); return; }
  const [act, day] = String(cb.data || '').split(':'), n = vnNow(), u = await getRule(env);
  const edit = (text, kb) => cb.message ? tg(env, 'editMessageText', { chat_id: chat, message_id: cb.message.message_id, text, reply_markup: { inline_keyboard: kb || [] } }) : null;
  if (act === 'keep') { await edit('👌 ' + u.name + ' chạy tiếp.'); await say(''); return; }
  if (act === 'off') {
    if (day !== n.day || n.min >= u.back) { await edit('Nút này đã hết hạn, ' + u.name + ' không thay đổi.'); await say('Nút đã hết hạn'); return; }
    if ((await getRow(env, 'tg:off')).v) { await say('Đã tắt rồi'); return; }
    const c0 = await campaignToday(env, u, n.day).catch(() => null);
    if (c0 && !c0.on) { await edit(u.name + ' đang tắt sẵn nên bot không làm gì. Bot cũng sẽ không tự bật lại.'); await say('Camp đang tắt sẵn'); return; }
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
    const v = { on: b.on, spend: b.spend, before: b.before, back: b.back, cap: b.cap === undefined ? u.cap : b.cap, report: b.report === undefined ? u.report : b.report, live: b.live === undefined ? u.live : b.live, quiet: b.quiet === undefined ? u.quiet : b.quiet };
    if (!int(v.cap, 0, 100000000) || !int(v.quiet, 20, 240) || typeof v.report !== 'boolean' || typeof v.live !== 'boolean') return out(env, { code: 400, message: 'Số phút chưa có đơn phải từ 20 đến 240' }, 400);
    await put(env, 'tg:rule', v);
    return out(env, { code: 0, rule: Object.assign(u, v) });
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
      if (req.method === 'POST' && !env.APP_KEY) return out(env, { code: 403, message: 'Worker chưa đặt APP_KEY nên chỉ đọc được, chưa đổi được chiến dịch' }, 403);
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
      if (p === '/changes') {
        const sh = SHOPS.find(x => x.adv === q.get('advertiser_id')); if (!sh) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        return out(env, { code: 0, data: { since: ((await getRow(env, 'snap:' + sh.adv)).v ? 1 : 0), list: await changes(env, sh) } });
      }
      if (p === '/live-videos' || p === '/potential') {
        const sh = SHOPS.find(x => x.adv === q.get('advertiser_id')), id = q.get('campaign_id'); if (!sh || (p === '/live-videos' && !isId(id))) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        return out(env, { code: 0, data: p === '/potential' ? await potential(env, sh) : await liveVideos(env, sh, id) });
      }
      if (p === '/suggest' || p === '/tests') {
        const sh = SHOPS.find(x => x.adv === q.get('advertiser_id')), ids = (q.get('ids') || '').split(',').filter(Boolean); if (!sh || (p === '/suggest' && (!ids.length || ids.length > 20 || !ids.every(isId)))) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        return out(env, { code: 0, data: p === '/tests' ? { list: await tests(env, sh) } : await suggestRoi(env, sh, ids) });
      }
      if (p === '/create' && req.method === 'POST') {
        const b = await req.json(), sh = SHOPS.find(x => x.adv === b.advertiser_id), ids = Array.isArray(b.ids) ? [...new Set(b.ids.map(String))] : [], name = String(b.name || '').trim();
        if (!sh || !ids.length || ids.length > 20 || !ids.every(isId) || !name || name.length > 100) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        if (!Number.isInteger(b.budget) || b.budget < 50000 || b.budget > 5000000) return out(env, { code: 400, message: 'Ngân sách phải từ 50.000đ đến 5.000.000đ' }, 400);
        if (!(b.roi >= 1 && b.roi <= 100)) return out(env, { code: 400, message: 'ROI phải từ 1 đến 100' }, 400);
        return out(env, await createCampaign(env, sh, { ids, name, budget: b.budget, roi: +b.roi, aov: b.aov, rec: b.rec }));
      }
      if (p === '/video' && req.method === 'POST') {
        const b = await req.json(), sh = SHOPS.find(x => x.adv === b.advertiser_id), spu = Array.isArray(b.spu) ? b.spu.map(String) : [];
        if (!sh || !isId(b.campaign_id) || !isId(b.item_id) || typeof b.on !== 'boolean' || !spu.every(isId) || spu.length > 50) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        const j = await tiktok(env, 'gmv_max/creative/update/', { method: 'POST', body: { advertiser_id: sh.adv, campaign_id: b.campaign_id, action: b.on ? 'ADD' : 'REMOVE', item_list: [Object.assign({ item_id: b.item_id }, spu.length ? { spu_id_list: spu } : {})] } });
        if (j.code !== 0) return out(env, j);
        const title = String(b.title || '').slice(0, 120), key = 'vid:' + b.campaign_id, off = (await getRow(env, key)).v || {};
        if (b.on) delete off[b.item_id]; else off[b.item_id] = { t: Date.now(), title, spu };
        await put(env, key, off);
        await put(env, 'log:' + sh.adv, [{ t: Date.now(), id: b.campaign_id, name: String(b.name || '').slice(0, 120), f: 'vid', a: title || 'Video ' + b.item_id.slice(-6), b: b.on ? 1 : 0 }].concat((await getRow(env, 'log:' + sh.adv)).v || []).slice(0, 200));
        return out(env, { code: 0, off });
      }
      if (p === '/creatives') {
        const adv = q.get('advertiser_id'), store = q.get('store_id'), start = q.get('start'), end = q.get('end'), id = q.get('campaign_id');
        if (!isId(adv) || !isId(store) || !isDate(start) || !isDate(end) || !isId(id)) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        const products = rowsOf(await report(env, adv, store, start, end, ['item_group_id'], ['product_name', 'cost', 'orders', 'gross_revenue'], { campaign_ids: [id] })).map(x => ({ id: String(x.dimensions.item_group_id), name: x.metrics.product_name || '', cost: num(x.metrics.cost), orders: num(x.metrics.orders), rev: num(x.metrics.gross_revenue) })).sort((a, b) => b.cost - a.cost);
        const by = {}; let cut = Math.max(0, products.length - 15);
        for (const g of products.slice(0, 15)) rowsOf(await report(env, adv, store, start, end, ['item_id'], CREATIVE_METRICS, { campaign_ids: [id], item_group_ids: [g.id] })).forEach(x => {
          const m = x.metrics, k = String(x.dimensions.item_id), card = k === '-1', v = by[k] = by[k] || { id: k, title: card ? 'Ảnh và thẻ sản phẩm' : m.title || '', acc: card ? '' : m.tt_account_name || '', card, st: [], sp: [], cost: 0, orders: 0, rev: 0, imp: 0, clk: 0, w6: 0 };
          const i = num(m.product_impressions); v.st.push(m.creative_delivery_status); v.sp.push(g.id); v.cost += num(m.cost); v.orders += num(m.orders); v.rev += num(m.gross_revenue); v.imp += i; v.clk += num(m.product_clicks); v.w6 += num(m.ad_video_view_rate_6s) * i;
        });
        return out(env, { code: 0, data: { products, cut, videos: Object.values(by).map(v => Object.assign(v, { st: [...new Set(v.st)], w6: v.imp ? v.w6 / v.imp : 0 })).sort((a, b) => b.cost - a.cost || b.rev - a.rev).slice(0, 200) } });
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
      if (p === '/status' && req.method === 'POST') {
        const b = await req.json();
        if (!isId(b.advertiser_id) || !isId(b.campaign_id) || !['ENABLE', 'DISABLE'].includes(b.status)) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        return out(env, await setStatus(env, b.advertiser_id, b.campaign_id, b.status));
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
