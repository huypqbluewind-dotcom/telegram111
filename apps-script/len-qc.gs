/**
 * Ads Optimizer · "Cửa" đọc/ghi Google Sheet cho tab Lên QC
 * - Chỉ đọc/ghi sheet Content_ OS1. KHÔNG giữ token Meta, KHÔNG gọi Meta.
 * - Cài đặt: Extensions › Apps Script (hoặc script.new) → dán file này → đổi KEY → Deploy › New deployment
 *   › Type: Web app · Execute as: Me · Who has access: Anyone → Deploy → copy địa chỉ /exec dán vào app.
 * - Mỗi lần sửa code này: Deploy › Manage deployments › Edit (bút chì) › Version: New version › Deploy.
 */
const VERSION = '1.1';
const KEY = 'DOI_THANH_MA_BI_MAT_CUA_BAN';        // ⚠️ đổi thành chuỗi bí mật, nhập giống hệt vào app
const SHEET_ID = '1VBm4t055dDraycaUkf9N-zSUmQ0XO03xRBVDCwT4ikM';
const HEADER_ROW = 2;                              // dòng tiêu đề cột
const ALLOWED_TABS = ['Content 5-7', 'Content 1-2'];
const COLS = {                                     // tìm cột theo TÊN tiêu đề, không theo vị trí
  code: 'Mã content', text: 'Nội dung bài viết', headline: 'CTA', media: 'Link media',
  link: 'Link rút gọn', status: 'Trạng thái lên', page: 'Page'
};
// Phương án A: thêm phiên bản 2, 3 cho cùng 1 quảng cáo (không bắt buộc — sheet không có các cột này vẫn chạy)
const OPT_COLS = {
  text2: 'Nội dung 2', text3: 'Nội dung 3', headline2: 'Tiêu đề 2', headline3: 'Tiêu đề 3',
  media2: 'Link media 2', media3: 'Link media 3'
};
const REQUIRED = ['code', 'text', 'headline', 'media', 'link', 'page'];
const LABEL = { code: 'Mã content', text: 'Nội dung', headline: 'Tiêu đề (cột CTA)', media: 'Link media', link: 'Link đích', page: 'Page' };
const RED = '#f4cccc';

function doPost(e) {
  let b = {};
  try { b = JSON.parse((e && e.postData && e.postData.contents) || '{}'); } catch (x) { return out({ ok: false, error: 'Dữ liệu gửi lên không hợp lệ' }); }
  if (!KEY || KEY === 'DOI_THANH_MA_BI_MAT_CUA_BAN') return out({ ok: false, error: 'Chưa đổi KEY trong Apps Script' });
  if (b.key !== KEY) return out({ ok: false, error: 'Sai mã khoá Apps Script' });
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(20000)) return out({ ok: false, error: 'Sheet đang bận, thử lại sau vài giây' });
  try {
    if (b.action === 'ping') return out({ ok: true, version: VERSION, tabs: ALLOWED_TABS });
    if (b.action === 'list') return out(list(b.tab));
    if (b.action === 'update') return out(update(b));
    return out({ ok: false, error: 'Lệnh không hợp lệ' });
  } catch (err) {
    return out({ ok: false, error: String((err && err.message) || err) });
  } finally { lock.releaseLock(); }
}
function doGet() { return out({ ok: true, version: VERSION, note: 'Dùng POST' }); }
function out(o) { return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON); }
function norm(s) { return String(s == null ? '' : s).replace(/\s+/g, ' ').trim().toLowerCase(); }

function open_(tab) {
  if (ALLOWED_TABS.indexOf(tab) < 0) throw new Error('Tab "' + tab + '" không được phép');
  const sh = SpreadsheetApp.openById(SHEET_ID).getSheetByName(tab);
  if (!sh) throw new Error('Không tìm thấy tab "' + tab + '" — có thể đã bị đổi tên');
  const hdr = sh.getRange(HEADER_ROW, 1, 1, sh.getLastColumn()).getDisplayValues()[0].map(norm);
  const idx = {};
  Object.keys(COLS).forEach(k => {
    const i = hdr.indexOf(norm(COLS[k]));
    if (i < 0) throw new Error('Không thấy cột "' + COLS[k] + '" ở dòng ' + HEADER_ROW + ' của tab ' + tab);
    idx[k] = i;
  });
  Object.keys(OPT_COLS).forEach(k => { const i = hdr.indexOf(norm(OPT_COLS[k])); if (i >= 0) idx[k] = i; });
  return { sh, idx };
}

// Trả về các dòng "Đợi" (và "Đang lên…" bị gián đoạn). Dòng thiếu thông tin: tô đỏ ô thiếu, ghi "Thiếu: …".
function list(tab) {
  const { sh, idx } = open_(tab);
  const last = sh.getLastRow(); if (last <= HEADER_ROW) return { ok: true, rows: [] };
  const n = last - HEADER_ROW, width = sh.getLastColumn();
  const rng = sh.getRange(HEADER_ROW + 1, 1, n, width);
  const v = rng.getDisplayValues(), bg = rng.getBackgrounds();
  const count = {};
  v.forEach(r => { const c = String(r[idx.code]).trim(); if (c) count[c] = (count[c] || 0) + 1; });
  const rows = [];
  v.forEach((r, i) => {
    const st = String(r[idx.status]).trim(), ns = norm(st);
    if (ns !== 'đợi' && ns.indexOf('đang lên') !== 0) return;
    const rowNum = HEADER_ROW + 1 + i, o = { row: rowNum, status: st };
    Object.keys(COLS).forEach(k => { o[k] = String(r[idx[k]] == null ? '' : r[idx[k]]).trim(); });
    Object.keys(OPT_COLS).forEach(k => { if (idx[k] != null) o[k] = String(r[idx[k]] == null ? '' : r[idx[k]]).trim(); });
    // bỏ tô đỏ ở ô đã bổ sung, tô đỏ ô còn thiếu
    REQUIRED.forEach(k => {
      const cell = sh.getRange(rowNum, idx[k] + 1), isRed = String(bg[i][idx[k]]).toLowerCase() === RED;
      if (o[k] && isRed) cell.setBackground(null);
      if (!o[k] && !isRed) cell.setBackground(RED);
    });
    const miss = REQUIRED.filter(k => !o[k]);
    if (miss.length) {
      o.missing = miss.map(k => LABEL[k]);
      sh.getRange(rowNum, idx.status + 1).setValue('Thiếu: ' + o.missing.join(', '));
    } else if (count[o.code] > 1) {
      o.error = 'Mã content "' + o.code + '" bị trùng trong tab';
      sh.getRange(rowNum, idx.status + 1).setValue('Lỗi: mã content trùng');
    }
    rows.push(o);
  });
  return { ok: true, rows };
}

// Ghi trạng thái theo MÃ CONTENT (không theo số dòng) — người khác chèn/xoá/sắp xếp dòng vẫn ghi đúng.
function update(b) {
  const { sh, idx } = open_(b.tab);
  const code = String(b.code || '').trim(); if (!code) throw new Error('Thiếu mã content');
  const last = sh.getLastRow(); if (last <= HEADER_ROW) throw new Error('Tab trống');
  const codes = sh.getRange(HEADER_ROW + 1, idx.code + 1, last - HEADER_ROW, 1).getDisplayValues().map(r => String(r[0]).trim());
  const hits = []; codes.forEach((c, i) => { if (c === code) hits.push(HEADER_ROW + 1 + i); });
  if (!hits.length) throw new Error('Không tìm thấy mã content "' + code + '"');
  if (hits.length > 1) throw new Error('Mã content "' + code + '" bị trùng');
  const cell = sh.getRange(hits[0], idx.status + 1);
  cell.setValue(String(b.status || '').slice(0, 250));
  if (b.note) cell.setNote(String(b.note).slice(0, 500));
  if (/^Đã lên/.test(b.status || '')) REQUIRED.forEach(k => {
    const c = sh.getRange(hits[0], idx[k] + 1);
    if (String(c.getBackground()).toLowerCase() === RED) c.setBackground(null);
  });
  return { ok: true, row: hits[0] };
}
