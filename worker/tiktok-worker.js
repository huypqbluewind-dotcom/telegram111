// Cloudflare Worker: cầu nối giữa app Ads Optimizer và TikTok Business API (GMV Max).
// Token TikTok nằm ở biến bí mật TIKTOK_TOKEN của Worker — không bao giờ nằm trong app.
//
// Biến cần đặt (Settings → Variables and Secrets của Worker):
//   TIKTOK_TOKEN  (Secret)  Access token của TikTok Business API
//   APP_KEY       (Secret)  Mã khóa tự đặt, app gửi kèm mỗi yêu cầu để người lạ không dùng được Worker. Thiếu mã này thì Worker chỉ cho đọc, không cho đổi chiến dịch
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
    'Access-Control-Allow-Headers': 'content-type, x-app-key',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Access-Control-Max-Age': '86400'
  };
}
function out(env, body, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: Object.assign({ 'content-type': 'application/json; charset=utf-8' }, cors(env)) });
}
async function tiktok(env, path, { method = 'GET', query, body } = {}) {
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

export default {
  async fetch(req, env) {
    if (req.method === 'OPTIONS') return new Response(null, { status: 204, headers: cors(env) });
    if (!env.TIKTOK_TOKEN) return out(env, { code: 500, message: 'Worker chưa có TIKTOK_TOKEN' }, 500);
    if (env.APP_KEY && req.headers.get('x-app-key') !== env.APP_KEY) return out(env, { code: 401, message: 'Sai mã khóa app' }, 401);
    const u = new URL(req.url), p = u.pathname.replace(/\/+$/, ''), q = u.searchParams;
    try {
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
        const all = await Promise.all(ids.map(id => sessions(env, adv, store, start, end, id)));
        return out(env, { code: 0, data: { list: all.flat() } });
      }
      if (p === '/watch') {
        const adv = q.get('advertiser_id'), store = q.get('store_id');
        if (!isId(adv) || !isId(store)) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
        const now = new Date(Date.now() + VN).toISOString(), day = now.slice(0, 10), nowMin = +now.slice(11, 13) * 60 + +now.slice(14, 16);
        const j = await report(env, adv, store, day, day, ['campaign_id'], CAMPAIGN_METRICS, { gmv_max_promotion_types: ['LIVE'] });
        if (j.code !== 0) return out(env, j);
        const on = ((j.data || {}).list || []).filter(x => x.metrics.operation_status === 'ENABLE').slice(0, 5);
        const list = await Promise.all(on.map(async x => {
          const m = x.metrics, id = String(x.dimensions.campaign_id);
          const c = { id, name: m.campaign_name || id, cost: num(m.cost), orders: num(m.orders), rev: num(m.gross_revenue), budget: num(m.target_roi_budget), roiT: num(m.roas_bid) };
          const [h, rooms] = await Promise.all([
            report(env, adv, store, day, day, ['campaign_id', 'stat_time_hour'], ['cost', 'orders', 'gross_revenue'], { campaign_ids: [id], gmv_max_promotion_types: ['LIVE'] }),
            sessions(env, adv, store, day, day, id)
          ]);
          if (h.code !== 0) throw new Error(h.message || 'TikTok báo lỗi ' + h.code);
          const hours = Array.from({ length: 24 }, () => ({ cost: 0, orders: 0 }));
          ((h.data || {}).list || []).forEach(y => { const i = +String(y.dimensions.stat_time_hour || '').slice(11, 13); if (hours[i]) hours[i] = { cost: num(y.metrics.cost), orders: num(y.metrics.orders) }; });
          return Object.assign(c, { hours, rooms, stall: findStall(c, hours, rooms, nowMin) });
        }));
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
