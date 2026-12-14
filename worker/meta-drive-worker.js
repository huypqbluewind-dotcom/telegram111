// Cloudflare Worker RIÊNG cho Meta: tải ảnh/video từ Google Drive rồi đẩy lên tài khoản quảng cáo Meta.
// Dùng cho tab "Lên QC" của Ads Optimizer. Không liên quan TikTok.
//
// Cài đặt (Cloudflare dashboard › Workers & Pages › Create › Worker):
//   1. Đặt tên, ví dụ: meta-drive-bridge → Deploy → Edit code → xoá code mẫu, dán toàn bộ file này → Deploy.
//   2. Settings › Variables and Secrets › Add:
//        APP_KEY (Secret)        chuỗi bí mật tự đặt — nhập giống hệt vào app (Lên QC › ⚙️ › Mã khoá Worker)
//        ALLOWED_ORIGIN (tuỳ chọn) địa chỉ web của app, ví dụ https://metaadsminiapp.vercel.app
//   3. Copy địa chỉ https://meta-drive-bridge.<tên>.workers.dev dán vào app.
//
// Đường dẫn:
//   GET  /ping                                  kiểm tra kết nối + mã khoá
//   POST /drive-to-meta {file_id, act, token}   → {code:0, kind:"image", hash} | {code:0, kind:"video", video_id}
// Token Meta chỉ đi qua để gửi file lên Meta, Worker không lưu. Chỉ tải từ Google Drive, chỉ gửi tới Meta.

const META_VER = 'v23.0';
const MAX_BYTES = 95 * 1024 * 1024;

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

async function driveToMeta(env, b) {
  const fileId = String(b.file_id || ''), act = String(b.act || ''), token = String(b.token || '');
  if (!/^[\w-]{10,}$/.test(fileId) || !/^act_\d+$/.test(act) || token.length < 20) return out(env, { code: 400, message: 'Tham số không hợp lệ' }, 400);
  const dl = await fetch('https://drive.usercontent.google.com/download?id=' + fileId + '&export=download&confirm=t', { redirect: 'follow' });
  const type = (dl.headers.get('content-type') || '').toLowerCase();
  if (!dl.ok || type.includes('text/html')) return out(env, { code: 422, message: 'Không tải được file Drive — kiểm tra file đã để "Bất kỳ ai có link đều xem được" và link đúng là file (không phải thư mục)' });
  const len = +(dl.headers.get('content-length') || 0);
  if (len > MAX_BYTES) return out(env, { code: 413, message: 'File quá lớn (' + Math.round(len / 1048576) + 'MB) — tối đa khoảng 95MB, hãy nén lại' });
  const disp = dl.headers.get('content-disposition') || '';
  let name = (disp.match(/filename\*=UTF-8\x27\x27([^;]+)/i) || [])[1] || (disp.match(/filename=\x22?([^\x22;]+)\x22?/i) || [])[1] || fileId;
  try { name = decodeURIComponent(name); } catch (e) { /* giữ nguyên */ }
  const isVideo = type.startsWith('video/') || /\.(mp4|mov|m4v|avi|mkv|webm)$/i.test(name);
  const isImage = type.startsWith('image/') || /\.(jpe?g|png|gif|webp|bmp)$/i.test(name);
  if (!isVideo && !isImage) return out(env, { code: 415, message: 'File không phải ảnh hoặc video (' + (type || name) + ')' });
  const blob = await dl.blob();
  if (blob.size > MAX_BYTES) return out(env, { code: 413, message: 'File quá lớn — tối đa khoảng 95MB, hãy nén lại' });
  const safe = name.replace(/[^\w.-]/g, '_');
  const fd = new FormData();
  fd.append('access_token', token);
  if (isImage) {
    fd.append('filename', new File([blob], safe, { type: type || 'image/jpeg' }));
    const r = await fetch('https://graph.facebook.com/' + META_VER + '/' + act + '/adimages', { method: 'POST', body: fd });
    const j = await r.json().catch(() => ({}));
    if (j.error) return out(env, { code: 502, message: 'Meta từ chối ảnh: ' + (j.error.error_user_msg || j.error.message) });
    const img = Object.values(j.images || {})[0] || {};
    if (!img.hash) return out(env, { code: 502, message: 'Meta không trả về mã ảnh' });
    return out(env, { code: 0, kind: 'image', hash: img.hash });
  }
  fd.append('source', new File([blob], safe, { type: type || 'video/mp4' }));
  fd.append('name', name);
  const r = await fetch('https://graph-video.facebook.com/' + META_VER + '/' + act + '/advideos', { method: 'POST', body: fd });
  const j = await r.json().catch(() => ({}));
  if (j.error) return out(env, { code: 502, message: 'Meta từ chối video: ' + (j.error.error_user_msg || j.error.message) });
  if (!j.id) return out(env, { code: 502, message: 'Meta không trả về mã video' });
  return out(env, { code: 0, kind: 'video', video_id: j.id });
}

export default {
  async fetch(req, env) {
    if (req.method === 'OPTIONS') return new Response(null, { status: 204, headers: cors(env) });
    if (!env.APP_KEY) return out(env, { code: 500, message: 'Worker chưa đặt APP_KEY' }, 500);
    if (req.headers.get('x-app-key') !== env.APP_KEY) return out(env, { code: 401, message: 'Sai mã khoá Worker' }, 401);
    const p = new URL(req.url).pathname.replace(/\/+$/, '');
    try {
      if (p === '/ping') return out(env, { code: 0, message: 'ok' });
      if (p === '/drive-to-meta' && req.method === 'POST') return await driveToMeta(env, await req.json());
      return out(env, { code: 404, message: 'Không có đường dẫn này' }, 404);
    } catch (e) {
      return out(env, { code: 500, message: 'Lỗi Worker: ' + e.message }, 500);
    }
  }
};
