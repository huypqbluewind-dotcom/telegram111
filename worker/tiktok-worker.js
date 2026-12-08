// Cloudflare Worker: cầu nối giữa app Ads Optimizer và TikTok Business API (GMV Max).
// Token TikTok nằm ở biến bí mật TIKTOK_TOKEN của Worker — không bao giờ nằm trong app.
//
// Biến cần đặt (Settings → Variables and Secrets của Worker):
//   TIKTOK_TOKEN  (Secret)  Access token của TikTok Business API
//   APP_KEY       (Secret)  Mã khóa tự đặt, app gửi kèm mỗi yêu cầu để người lạ không dùng được Worker
//   ALLOWED_ORIGIN (tuỳ chọn) Địa chỉ web của app, ví dụ https://tenapp.vercel.app (mặc định cho mọi nơi, vẫn cần APP_KEY)
//
// Đường dẫn:
//   GET  /ping?advertiser_ids=a,b                      kiểm tra token + tên tài khoản
//   GET  /report?advertiser_id=&store_id=&start=&end=   báo cáo theo chiến dịch (GMV Max LIVE)
//   GET  /daily?advertiser_id=&store_id=&start=&end=    báo cáo theo ngày (cả tài khoản)
//   POST /status  {advertiser_id, campaign_id, status: "ENABLE"|"DISABLE"}
//   POST /update  {advertiser_id, campaign_id, budget?, roas_bid?}

const API = 'https://business-api.tiktok.com/open_api/v1.3/';

const CAMPAIGN_METRICS = [
  'campaign_name', 'operation_status', 'schedule_type', 'bid_type',
  'target_roi_budget', 'max_delivery_budget', 'roas_bid',
  'cost', 'net_cost', 'orders', 'cost_per_order', 'gross_revenue', 'roi',
  'live_views', 'cost_per_live_view', '10_second_live_views', 'cost_per_10_second_live_view', 'live_follows'
];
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
        const daily = p === '/daily';
        return out(env, await tiktok(env, 'gmv_max/report/get/', { query: {
          advertiser_id: adv, store_ids: [store], start_date: start, end_date: end,
          dimensions: daily ? ['advertiser_id', 'stat_time_day'] : ['campaign_id'],
          metrics: daily ? DAILY_METRICS : CAMPAIGN_METRICS,
          filtering: { gmv_max_promotion_types: ['LIVE'] },
          enable_total_metrics: true, page_size: 200
        } }));
      }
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
