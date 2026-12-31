/* HuangguoAI (huangguoai.com) SourceProtocol V2 source: catalog, JS pages and HLS playback.
 * Requests target the site's officially published CloudFront high-speed origin, so the
 * source stays reachable without a proxy. Playback uses the site's edge API handshake
 * (HKDF-SHA256 + AES-256-GCM) performed entirely in ES5 JavaScript. */
var __FP_SOURCE_V2 = (function () {
'use strict';
var SOURCE_ID = 'huangguoai-v2';
var ORIGIN = 'https://d2f1636icqru0f.cloudfront.net';
var IMAGE_ORIGIN = 'https://pic.bnghgs.cn';
var PAGE_SIZE = 24;
var MAX_CACHE = 24;
var cache = { detail: {}, episodes: {}, order: [], tagNames: null, tagsAt: 0 };
var G_PUB_B64 = 'BGsX0fLhLEJH-Lzm5WOkQPJ3A32BLeszoPShOUXYmMKWT-NC4v4af5uO5-tKfA-eFivOM1drMV7Oy7ZAaDe_UfU';

var CATE_NAMES = { '24': 'AI短剧', '25': 'AI漫剧', '26': 'AI换脸', '27': 'AI魔改' };
var CATE_ROUTES = { '24': 'ai-duanju', '25': 'ai-manju', '26': 'ai-huanlian', '27': 'ai-mogai' };
var CARD_BADGES = {
    '原创': { bg: '#f5b301', fg: '#1a1200' },
    '热播': { bg: '#ef4444', fg: '#ffffff' },
    '新片': { bg: '#16a34a', fg: '#ffffff' },
    'TOP1': { bg: '#f5b301', fg: '#1a1200' },
    'TOP2': { bg: '#cbd5e1', fg: '#111827' },
    'TOP3': { bg: '#d97706', fg: '#ffffff' }
};
var PLAIN_DECRYPTION = { location: 'none', scheme: 'none', required: false };

/* ------------------------------------------------------------------ helpers */

function txt(v) {
    if (typeof v === 'string') return v;
    if (typeof v === 'number' && isFinite(v)) return String(v);
    return '';
}
function trim(v) { return txt(v).replace(/^\s+|\s+$/g, ''); }
function isObj(v) { return v !== null && typeof v === 'object' && Object.prototype.toString.call(v) !== '[object Array]'; }
function has(o, k) { return Object.prototype.hasOwnProperty.call(o, k); }
function ok(data) { return { type: 'result', data: data }; }
function fail(code, message) { return { type: 'error', code: code, message: message }; }
function nowSec() { return Math.floor((new Date()).getTime() / 1000); }
function clampInt(v, lo, hi, dflt) {
    var n = parseInt(v, 10);
    if (!isFinite(n)) n = dflt;
    if (n < lo) n = lo;
    if (n > hi) n = hi;
    return n;
}
function parseJson(text) {
    try { return JSON.parse(String(text || '')); } catch (e) { return null; }
}
function httpStep(state, method, url, headers, body) {
    var req = { method: method, url: url, headers: headers || {} };
    if (body !== undefined && body !== null) req.body = body;
    return { type: 'http', request: req, state: state };
}
function getStep(state, url, headers) { return httpStep(state, 'GET', url, headers || {}); }
function postStep(state, url, headers, body) { return httpStep(state, 'POST', url, headers || {}, body); }
function apiHeaders() { return { 'Accept': 'application/json' }; }
function edgeHeaders() { return { 'Accept': 'application/json', 'Content-Type': 'application/json' }; }
function api(path) { return ORIGIN + path; }
function validId(v) {
    var s = trim(txt(v));
    return /^[1-9][0-9]{0,18}$/.test(s) ? s : '';
}
function validEpisode(v, itemId) {
    var s = trim(txt(v));
    if (!/^[1-9][0-9]{0,9}$/.test(s)) return '1';
    var n = parseInt(s, 10);
    if (!isFinite(n) || n < 1 || n > 2147483647) return '1';
    if (itemId && s === itemId) return '1';
    return String(n);
}
function pad2(n) { return n < 10 ? '0' + n : String(n); }
function formatDuration(sec) {
    sec = parseInt(sec, 10);
    if (!isFinite(sec) || sec <= 0) return '';
    var h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = Math.floor(sec % 60);
    return h > 0 ? h + ':' + pad2(m) + ':' + pad2(s) : m + ':' + pad2(s);
}
function formatCount(n) {
    n = Number(n);
    if (!isFinite(n) || n <= 0) return '';
    if (n >= 100000000) return (n / 100000000).toFixed(1).replace(/\.0$/, '') + '亿';
    if (n >= 10000) return (n / 10000).toFixed(1).replace(/\.0$/, '') + '万';
    return String(Math.round(n));
}
function shortText(s, max) {
    s = trim(txt(s));
    if (!max || s.length <= max) return s;
    return s.slice(0, max) + '…';
}
function compactHot(n) {
    n = Number(n);
    if (!isFinite(n) || n <= 0) return '';
    if (n >= 100000000) return (n / 100000000).toFixed(1).replace(/\.0$/, '') + '亿';
    if (n >= 10000000) return String(Math.round(n / 10000)) + '万';
    if (n >= 10000) return (n / 10000).toFixed(1).replace(/\.0$/, '') + '万';
    return String(Math.round(n));
}
function randomHex(n) {
    var out = '', chars = '0123456789abcdef', i;
    var x = (((new Date()).getTime() & 0xffffffff) ^ Math.floor(Math.random() * 4294967296)) >>> 0;
    for (i = 0; i < n; i++) {
        x ^= x << 13; x ^= x >>> 17; x ^= x << 5; x >>>= 0;
        out += chars.charAt((x >>> 28) & 15);
    }
    return out;
}
function cleanCover(raw) {
    var u = trim(txt(raw));
    if (!u) return '';
    if (u.charAt(0) === '/') u = IMAGE_ORIGIN + u;
    if (/^https?:\/\/pic\.(?:bnghgs|efzstic|aluxvl)\.cn\//i.test(u)) {
        var q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
    }
    return u;
}
function tagsOf(v) {
    var out = [], seen = {}, i, t;
    if (!v || typeof v.length !== 'number') return out;
    for (i = 0; i < v.length && out.length < 16; i++) {
        t = trim(txt(v[i]));
        if (!t || seen[t]) continue;
        seen[t] = 1;
        out.push(t);
    }
    return out;
}
function authorName(v) {
    if (!v) return '';
    if (isObj(v)) return trim(txt(v.name || v.nickname || v.username));
    return trim(txt(v));
}
function badgesFor(v) {
    var out = [], seen = {}, i;
    function add(b) { if (b && !seen[b]) { seen[b] = 1; out.push(b); } }
    if (Number(v && v.is_original) === 1) add('原创');
    if (Number(v && v.is_hot) === 1) add('热播');
    var newAt = Number(v && v.new_at) || 0;
    if (newAt > 0 && nowSec() - newAt < 7 * 86400) add('新片');
    return out;
}
function truthy(v) { return v === true || v === 1 || v === '1' || v === 'true'; }
function episodeCountOf(v) {
    var finished = truthy(v && v.is_finished);
    var cur = parseInt(v && v.episode_count, 10);
    if (!isFinite(cur) || cur < 0) cur = 0;
    var total = parseInt(v && v.total_episodes, 10);
    if (!isFinite(total) || total < 0) total = 0;
    if (finished && total > 0) return total;
    return cur > 0 ? cur : total;
}
function episodeLabelOf(v, count) {
    if (!(count > 0)) return '';
    return truthy(v && v.is_finished) ? ('全' + count + '集') : ('更新至' + count + '集');
}
function scoreTextOf(score) {
    score = Number(score);
    return isFinite(score) && score > 0 ? score.toFixed(1) : '';
}
function hotOf(v) {
    var hot = Number(v && v.hot);
    if (!isFinite(hot) || hot <= 0) hot = Number(v && v.play_count);
    if (!isFinite(hot) || hot < 0) hot = 0;
    return hot;
}
function cateNameOf(v) {
    var cateId = txt(v && v.cate_id);
    return CATE_NAMES[cateId] || trim(txt(v && v.cate_name)) || '';
}
function displayTagsOf(v, cateName) {
    var out = [], seen = {}, i, src;
    function add(x) {
        x = trim(txt(x));
        if (x && !seen[x]) { seen[x] = 1; out.push(x); }
    }
    if (cateName) add(cateName);
    if (Number(v && v.is_original) === 1) add('原创');
    src = tagsOf(v && v.tags);
    for (i = 0; i < src.length; i++) add(src[i]);
    return out;
}
function cardBadgesOf(v, epCount, score, hot) {
    var out = [], seen = {};
    function add(b) {
        b = trim(txt(b));
        if (b && !seen[b]) { seen[b] = 1; out.push(b); }
    }
    var ep = episodeLabelOf(v, epCount);
    if (ep) add(ep);
    var scoreText = scoreTextOf(score);
    if (scoreText) add(scoreText + '分');
    if (hot > 0) add(compactHot(hot) + '热度');
    if (out.length < 3) {
        if (Number(v && v.is_original) === 1) add('原创');
        if (Number(v && v.is_hot) === 1) add('热播');
        var newAt = Number(v && v.new_at) || 0;
        if (newAt > 0 && nowSec() - newAt < 7 * 86400) add('新片');
        if (out.length < 3 && truthy(v && v.is_finished)) add('完结');
    }
    return out;
}

/* ------------------------------------------------------------------ crypto */

var B64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
function b64Enc(bytes) {
    var out = [], i, n;
    for (i = 0; i < bytes.length; i += 3) {
        n = (bytes[i] << 16) | ((i + 1 < bytes.length ? bytes[i + 1] : 0) << 8) | (i + 2 < bytes.length ? bytes[i + 2] : 0);
        out.push(B64_CHARS.charAt((n >>> 18) & 63), B64_CHARS.charAt((n >>> 12) & 63));
        out.push(i + 1 < bytes.length ? B64_CHARS.charAt((n >>> 6) & 63) : '=');
        out.push(i + 2 < bytes.length ? B64_CHARS.charAt(n & 63) : '=');
    }
    return out.join('');
}
function b64EncUrl(bytes) {
    return b64Enc(bytes).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
function b64Dec(str) {
    var s = String(str || '').replace(/-/g, '+').replace(/_/g, '/').replace(/[^A-Za-z0-9+/=]/g, '');
    var out = [], i, n = 0, bits = 0, c;
    for (i = 0; i < s.length; i++) {
        c = B64_CHARS.indexOf(s.charAt(i));
        if (c < 0) continue;
        n = (n << 6) | c; bits += 6;
        if (bits >= 8) { bits -= 8; out.push((n >>> bits) & 255); }
    }
    return out;
}
function utf8Bytes(str) {
    var out = [], i, c, c2;
    str = String(str);
    for (i = 0; i < str.length; i++) {
        c = str.charCodeAt(i);
        if (c < 0x80) out.push(c);
        else if (c < 0x800) out.push(0xc0 | (c >> 6), 0x80 | (c & 63));
        else if (c >= 0xd800 && c <= 0xdbff && i + 1 < str.length) {
            c2 = str.charCodeAt(++i);
            if (c2 >= 0xdc00 && c2 <= 0xdfff) {
                c = 0x10000 + ((c - 0xd800) << 10) + (c2 - 0xdc00);
                out.push(0xf0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
            } else { i--; out.push(0xef, 0xbf, 0xbd); }
        } else out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
    }
    return out;
}
function utf8Str(bytes) {
    var out = '', i = 0, c, c2, c3, c4;
    while (i < bytes.length) {
        c = bytes[i++];
        if (c < 0x80) out += String.fromCharCode(c);
        else if ((c & 0xe0) === 0xc0 && i < bytes.length) out += String.fromCharCode(((c & 31) << 6) | (bytes[i++] & 63));
        else if ((c & 0xf0) === 0xe0 && i + 1 < bytes.length) {
            c2 = bytes[i++]; c3 = bytes[i++];
            out += String.fromCharCode(((c & 15) << 12) | ((c2 & 63) << 6) | (c3 & 63));
        } else if ((c & 0xf8) === 0xf0 && i + 2 < bytes.length) {
            c2 = bytes[i++]; c3 = bytes[i++]; c4 = bytes[i++];
            c = 0x10000 + (((c & 7) << 18) | ((c2 & 63) << 12) | ((c3 & 63) << 6) | (c4 & 63));
            c -= 0x10000;
            out += String.fromCharCode(0xd800 + (c >> 10), 0xdc00 + (c & 1023));
        } else out += '\ufffd';
    }
    return out;
}
function concatBytes() {
    var out = [], i, j, a;
    for (i = 0; i < arguments.length; i++) {
        a = arguments[i];
        for (j = 0; j < a.length; j++) out.push(a[j] & 255);
    }
    return out;
}
function bytesEqual(a, b) {
    if (a.length !== b.length) return false;
    var d = 0, i;
    for (i = 0; i < a.length; i++) d |= (a[i] ^ b[i]);
    return d === 0;
}

var SHA256_K = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
];
function sha256(data) {
    var msg = [], i, j;
    for (i = 0; i < data.length; i++) msg.push(data[i] & 255);
    var bitLen = data.length * 8;
    msg.push(0x80);
    while (msg.length % 64 !== 56) msg.push(0);
    msg.push(0, 0, 0, 0, (bitLen >>> 24) & 255, (bitLen >>> 16) & 255, (bitLen >>> 8) & 255, bitLen & 255);
    var h0 = 0x6a09e667, h1 = 0xbb67ae85, h2 = 0x3c6ef372, h3 = 0xa54ff53a;
    var h4 = 0x510e527f, h5 = 0x9b05688c, h6 = 0x1f83d9ab, h7 = 0x5be0cd19;
    for (i = 0; i < msg.length; i += 64) {
        var w = [], a = h0, b = h1, c = h2, d = h3, e = h4, f = h5, g = h6, h = h7;
        for (j = 0; j < 16; j++) w[j] = ((msg[i + j * 4] << 24) | (msg[i + j * 4 + 1] << 16) | (msg[i + j * 4 + 2] << 8) | msg[i + j * 4 + 3]) >>> 0;
        for (j = 16; j < 64; j++) {
            var x = w[j - 15], y = w[j - 2];
            var s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
            var s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
            w[j] = (w[j - 16] + s0 + w[j - 7] + s1) >>> 0;
        }
        for (j = 0; j < 64; j++) {
            var S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
            var ch = (e & f) ^ ((~e) & g);
            var t1 = (h + S1 + ch + SHA256_K[j] + w[j]) >>> 0;
            var S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
            var maj = (a & b) ^ (a & c) ^ (b & c);
            var t2 = (S0 + maj) >>> 0;
            h = g; g = f; f = e; e = (d + t1) >>> 0; d = c; c = b; b = a; a = (t1 + t2) >>> 0;
        }
        h0 = (h0 + a) >>> 0; h1 = (h1 + b) >>> 0; h2 = (h2 + c) >>> 0; h3 = (h3 + d) >>> 0;
        h4 = (h4 + e) >>> 0; h5 = (h5 + f) >>> 0; h6 = (h6 + g) >>> 0; h7 = (h7 + h) >>> 0;
    }
    var out = [], hs = [h0, h1, h2, h3, h4, h5, h6, h7];
    for (i = 0; i < 8; i++) out.push((hs[i] >>> 24) & 255, (hs[i] >>> 16) & 255, (hs[i] >>> 8) & 255, hs[i] & 255);
    return out;
}
function hmacSha256(key, data) {
    var k = key.length > 64 ? sha256(key) : key.slice();
    while (k.length < 64) k.push(0);
    var ipad = [], opad = [], i;
    for (i = 0; i < 64; i++) { ipad.push(k[i] ^ 0x36); opad.push(k[i] ^ 0x5c); }
    return sha256(concatBytes(opad, sha256(concatBytes(ipad, data))));
}
function hkdfSha256(ikm, salt, info) {
    var z = [], i;
    if (!salt || !salt.length) { for (i = 0; i < 32; i++) z.push(0); salt = z; }
    return hmacSha256(hmacSha256(salt, ikm), concatBytes(info, [1]));
}

var AES_SBOX = (function () {
    var hex = '637c777bf26b6fc53001672bfed7ab76ca82c97dfa5947f0add4a2af9ca472c0b7fd9326363ff7cc34a5e5f171d8311504c723c31896059a071280e2eb27b27509832c1a1b6e5aa0523bd6b329e32f8453d100ed20fcb15b6acbbe394a4c58cfd0efaafb434d338545f9027f503c9fa851a3408f929d38f5bcb6da2110fff3d2cd0c13ec5f974417c4a77e3d645d197360814fdc222a908846eeb814de5e0bdbe0323a0a4906245cc2d3ac629195e479e7c8376d8dd54ea96c56f4ea657aae08ba78252e1ca6b4c6e8dd741f4bbd8b8a703eb5664803f60e613557b986c11d9ee1f8981169d98e949b1e87e9ce5528df8ca1890dbfe6426841992d0fb054bb16';
    var out = [], i;
    for (i = 0; i < hex.length; i += 2) out.push(parseInt(hex.substr(i, 2), 16));
    return out;
})();
function aesXtime(v) { var x = (v << 1) & 0xff; return (v & 0x80) ? (x ^ 0x1b) : x; }
function aesSubWord(v) {
    return ((AES_SBOX[(v >>> 24) & 255] << 24) | (AES_SBOX[(v >>> 16) & 255] << 16) | (AES_SBOX[(v >>> 8) & 255] << 8) | AES_SBOX[v & 255]) >>> 0;
}
function aesExpand256(key) {
    var w = [], i, temp, rcon = 1;
    for (i = 0; i < 8; i++) w[i] = ((key[i * 4] << 24) | (key[i * 4 + 1] << 16) | (key[i * 4 + 2] << 8) | key[i * 4 + 3]) >>> 0;
    for (i = 8; i < 60; i++) {
        temp = w[i - 1];
        if (i % 8 === 0) {
            temp = ((temp << 8) | (temp >>> 24)) >>> 0;
            temp = (aesSubWord(temp) ^ (rcon << 24)) >>> 0;
            rcon = aesXtime(rcon);
        } else if (i % 8 === 4) temp = aesSubWord(temp);
        w[i] = (w[i - 8] ^ temp) >>> 0;
    }
    return w;
}
function aesBlock256(block, w) {
    var s = [], i, r, t, a, b, c, d;
    for (i = 0; i < 16; i++) s[i] = (block[i] ^ ((w[i >> 2] >>> (24 - (i & 3) * 8)) & 255)) & 255;
    for (r = 1; r <= 14; r++) {
        for (i = 0; i < 16; i++) s[i] = AES_SBOX[s[i]];
        t = [s[0], s[5], s[10], s[15], s[4], s[9], s[14], s[3], s[8], s[13], s[2], s[7], s[12], s[1], s[6], s[11]];
        s = t;
        if (r !== 14) {
            for (i = 0; i < 4; i++) {
                a = s[i * 4]; b = s[i * 4 + 1]; c = s[i * 4 + 2]; d = s[i * 4 + 3];
                var x = a ^ b ^ c ^ d;
                s[i * 4] = a ^ x ^ aesXtime(a ^ b);
                s[i * 4 + 1] = b ^ x ^ aesXtime(b ^ c);
                s[i * 4 + 2] = c ^ x ^ aesXtime(c ^ d);
                s[i * 4 + 3] = d ^ x ^ aesXtime(d ^ a);
            }
        }
        for (i = 0; i < 16; i++) s[i] = (s[i] ^ ((w[r * 4 + (i >> 2)] >>> (24 - (i & 3) * 8)) & 255)) & 255;
    }
    return s;
}
function ghashMul(x, y) {
    var z = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0], v = y.slice(), i, j, bit, lsb;
    for (i = 0; i < 128; i++) {
        bit = (x[i >> 3] >>> (7 - (i & 7))) & 1;
        if (bit) for (j = 0; j < 16; j++) z[j] ^= v[j];
        lsb = v[15] & 1;
        for (j = 15; j > 0; j--) v[j] = ((v[j] >>> 1) | ((v[j - 1] & 1) << 7)) & 255;
        v[0] = (v[0] >>> 1) & 255;
        if (lsb) v[0] ^= 0xe1;
    }
    return z;
}
function ghashBlocks(h, y, data) {
    var pos = 0, end = data.length, block, i;
    while (pos < end) {
        block = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
        for (i = 0; i < 16 && pos + i < end; i++) block[i] = data[pos + i];
        for (i = 0; i < 16; i++) y[i] ^= block[i];
        y = ghashMul(y, h);
        pos += 16;
    }
    return y;
}
function ghashTag(h, aad, ct, ej0) {
    var y = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0], i;
    y = ghashBlocks(h, y, aad);
    y = ghashBlocks(h, y, ct);
    var lb = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
    var abits = aad.length * 8, cbits = ct.length * 8;
    var ahi = Math.floor(abits / 4294967296), alo = abits >>> 0;
    var chi = Math.floor(cbits / 4294967296), clo = cbits >>> 0;
    lb[0] = (ahi >>> 24) & 255; lb[1] = (ahi >>> 16) & 255; lb[2] = (ahi >>> 8) & 255; lb[3] = ahi & 255;
    lb[4] = (alo >>> 24) & 255; lb[5] = (alo >>> 16) & 255; lb[6] = (alo >>> 8) & 255; lb[7] = alo & 255;
    lb[8] = (chi >>> 24) & 255; lb[9] = (chi >>> 16) & 255; lb[10] = (chi >>> 8) & 255; lb[11] = chi & 255;
    lb[12] = (clo >>> 24) & 255; lb[13] = (clo >>> 16) & 255; lb[14] = (clo >>> 8) & 255; lb[15] = clo & 255;
    for (i = 0; i < 16; i++) y[i] ^= lb[i];
    y = ghashMul(y, h);
    var out = [];
    for (i = 0; i < 16; i++) out.push(y[i] ^ ej0[i]);
    return out;
}
function inc32(b) {
    var i;
    for (i = 15; i >= 12; i--) { b[i] = (b[i] + 1) & 255; if (b[i] !== 0) break; }
}
function aesGcmEncrypt(key, iv, aad, plain) {
    var w = aesExpand256(key);
    var zero = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
    var h = aesBlock256(zero, w);
    var j0 = iv.slice(); j0.push(0, 0, 0, 1);
    var ctr = j0.slice(), ct = [], pos, ks, j;
    for (pos = 0; pos < plain.length; pos += 16) {
        inc32(ctr);
        ks = aesBlock256(ctr, w);
        for (j = 0; j < 16 && pos + j < plain.length; j++) ct.push((plain[pos + j] ^ ks[j]) & 255);
    }
    var tag = ghashTag(h, aad, ct, aesBlock256(j0, w));
    return ct.concat(tag);
}
function aesGcmDecrypt(key, iv, aad, enc) {
    if (enc.length < 16) throw new Error('invalid ciphertext');
    var ct = enc.slice(0, enc.length - 16), tag = enc.slice(enc.length - 16);
    var w = aesExpand256(key);
    var zero = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
    var h = aesBlock256(zero, w);
    var j0 = iv.slice(); j0.push(0, 0, 0, 1);
    var expected = ghashTag(h, aad, ct, aesBlock256(j0, w));
    if (!bytesEqual(expected, tag)) throw new Error('gcm tag mismatch');
    var ctr = j0.slice(), out = [], pos, ks, j;
    for (pos = 0; pos < ct.length; pos += 16) {
        inc32(ctr);
        ks = aesBlock256(ctr, w);
        for (j = 0; j < 16 && pos + j < ct.length; j++) out.push((ct[pos + j] ^ ks[j]) & 255);
    }
    return out;
}
function seqIv(seq) {
    return [0, 0, 0, 0, 0, 0, 0, 0, (seq >>> 24) & 255, (seq >>> 16) & 255, (seq >>> 8) & 255, seq & 255];
}

/* -------------------------------------------------------------- item mapping */

function itemExtraBase(id, v, epCount, duration) {
    var cateId = txt(v && v.cate_id);
    var cateName = cateNameOf(v);
    var finished = truthy(v && v.is_finished);
    var scoreText = scoreTextOf(v && v.score);
    var hot = hotOf(v);
    var displayTags = displayTagsOf(v, cateName);
    var author = authorName(v && v.author);
    var favorite = Number(v && v.favorite_count);
    if (!isFinite(favorite)) favorite = Number(v && v.collect_count) || 0;
    var extra = {
        page_url: ORIGIN + '/video/' + id + '/',
        duration_sec: duration || 0,
        vid: '1',
        episode_id: '1',
        cover_large: cleanCover(v && v.cover),
        backdrop: cleanCover(v && v.cover),
        score: scoreText || 0,
        hot: hot,
        heat: hot,
        play_count: hot,
        collect_count: Number(v && v.collect_count) || 0,
        favorite_count: favorite,
        like_count: Number(v && v.like_count) || 0,
        comment_count: Number(v && v.comment_count) || 0,
        episode_cnt: epCount || 0,
        finished: finished ? 'true' : 'false',
        status: finished ? 1 : 0,
        is_finished: finished,
        is_original: Number(v && v.is_original) || 0,
        is_hot: Number(v && v.is_hot) || 0,
        author: author,
        author_id: v && v.author && v.author.id ? txt(v.author.id) : '',
        cate_id: cateId,
        cate_name: cateName,
        category: cateName,
        tags: displayTags
    };
    if (v && v.new_at) extra.new_at = Number(v.new_at) || 0;
    if (v && v.publish_at) extra.publish_at = txt(v.publish_at);
    return extra;
}
function itemFromApi(v) {
    if (!isObj(v)) return null;
    var id = validId(v.id);
    if (!id) return null;
    var title = trim(txt(v.title)) || ('短剧 ' + id);
    var cover = cleanCover(v.cover);
    var description = txt(v.description);
    var epCount = episodeCountOf(v);
    var duration = parseInt(v.duration, 10);
    if (!isFinite(duration) || duration < 0) duration = 0;
    var cateName = cateNameOf(v);
    var tags = displayTagsOf(v, cateName);
    var score = Number(v.score);
    var hot = hotOf(v);
    var subtitle = tags.slice(0, 3).join(' · ');
    if (!subtitle) subtitle = txt(v.created_at || v.play_at || '');
    return {
        source: SOURCE_ID, id: id, item_id: id, type: 'video',
        title: title, cover: cover, description: description,
        episode_count: epCount, updated_at: subtitle,
        badges: cardBadgesOf(v, epCount, score, hot), tags: tags,
        extra: itemExtraBase(id, v, epCount, duration)
    };
}
function itemFromRank(v) {
    if (!isObj(v)) return null;
    var id = validId(v.video_id || v.id);
    if (!id) return null;
    var title = trim(txt(v.title)) || ('短剧 ' + id);
    var cover = cleanCover(v.cover);
    var metrics = isObj(v.metrics) ? v.metrics : {};
    var metricLabel = trim(txt(v.metric_label)) || '热度';
    var metricValue = Number(v.metric_value);
    if (!isFinite(metricValue)) metricValue = 0;
    var rank = parseInt(v.rank, 10);
    if (!isFinite(rank) || rank < 0) rank = 0;
    var cateName = trim(txt(v.cate_name));
    var score = Number(v.score);
    if (!isFinite(score)) score = 0;
    var epCount = parseInt(v.episode_count, 10) || 0;
    var finished = truthy(v.is_finished);
    var hot = Number(metrics.play) || 0;
    var meta = {
        episode_count: epCount, is_finished: finished, is_original: 0, is_hot: 0,
        hot: hot, cate_name: cateName, tags: tagsOf(v.tags), new_at: 0
    };
    var tags = displayTagsOf(meta, cateName);
    var metaBadges = cardBadgesOf(meta, epCount, score, hot);
    var badges = rank > 0 ? ['TOP' + rank].concat(metaBadges).slice(0, 3) : metaBadges;
    var description = metricLabel + ' ' + (formatCount(metricValue) || String(metricValue));
    if (cateName) description += ' · ' + cateName;
    if (tags.length) description += ' · ' + tags.join(' / ');
    var scoreText = scoreTextOf(score);
    return {
        source: SOURCE_ID, id: id, item_id: id, type: 'video',
        title: title, cover: cover, description: description,
        episode_count: epCount, updated_at: tags.slice(0, 3).join(' · '),
        badges: badges, tags: tags,
        extra: {
            page_url: ORIGIN + '/video/' + id + '/',
            duration_sec: 0, vid: '1', episode_id: '1',
            cover_large: cover, backdrop: cover,
            score: scoreText || 0, rank: rank, metric_label: metricLabel, metric_value: metricValue,
            hot: hot, heat: hot, play_count: hot,
            collect_count: Number(metrics.collect) || 0,
            favorite_count: Number(metrics.collect) || 0,
            like_count: Number(metrics.like) || 0,
            comment_count: Number(metrics.comment) || 0,
            episode_cnt: epCount, finished: finished ? 'true' : 'false', status: finished ? 1 : 0,
            is_finished: finished, cate_name: cateName, category: cateName,
            tags: tags, metrics: metrics
        }
    };
}
function mapItems(rows, mapper) {
    var out = [], seen = {}, i, it;
    if (!rows || typeof rows.length !== 'number') return out;
    for (i = 0; i < rows.length; i++) {
        it = mapper(rows[i]);
        if (!it || seen[it.id]) continue;
        seen[it.id] = 1;
        out.push(it);
    }
    return out;
}
function applyCategoryContext(items, cateId, cateName) {
    if ((!cateId && !cateName) || !items) return items;
    for (var i = 0; i < items.length; i++) {
        var it = items[i];
        if (!it) continue;
        if (!it.extra) it.extra = {};
        if (cateId && !it.extra.cate_id) it.extra.cate_id = cateId;
        if (cateName) {
            if (!it.extra.cate_name) it.extra.cate_name = cateName;
            if (!it.extra.category) it.extra.category = cateName;
            var hasCate = false, j;
            for (j = 0; j < it.tags.length; j++) if (it.tags[j] === cateName) { hasCate = true; break; }
            if (!hasCate) {
                it.tags = [cateName].concat(it.tags);
                it.extra.tags = it.tags;
                it.updated_at = it.tags.slice(0, 3).join(' · ');
            }
        }
    }
    return items;
}
function listResult(data, page, cateId, cateName) {
    var rows = data && data.items && typeof data.items.length === 'number' ? data.items : [];
    var items = mapItems(rows, itemFromApi);
    applyCategoryContext(items, cateId, cateName);
    var pg = data && isObj(data.pagination) ? data.pagination : {};
    var cur = parseInt(pg.page, 10) || page;
    var pages = parseInt(pg.pages, 10) || 0;
    var total = parseInt(pg.total, 10);
    if (!isFinite(total)) total = items.length;
    var more = pages > cur && items.length > 0;
    return {
        items: items, has_more: more,
        next_cursor: more ? String(cur + 1) : '',
        total: total,
        page: cur, pages: pages > 0 ? pages : 1
    };
}
function envelopeData(res) {
    if (!res || res.status !== 200) return { error: 'HTTP ' + (res ? res.status : 0), code: 'upstream' };
    var j = parseJson(res.body);
    if (!j || !isObj(j)) return { error: '接口返回格式异常', code: 'upstream' };
    if (Number(j.status) !== 1) return { error: trim(txt(j.msg)) || '接口返回失败', code: 'upstream' };
    return { data: isObj(j.data) ? j.data : {} };
}

/* ------------------------------------------------------------- cache helpers */

function rememberDetail(id, item, episodes) {
    if (!id) return;
    if (!cache.detail[id] && !cache.episodes[id]) {
        cache.order.push(id);
        if (cache.order.length > MAX_CACHE) {
            var old = cache.order.shift();
            delete cache.detail[old];
            delete cache.episodes[old];
        }
    }
    if (item) cache.detail[id] = item;
    if (episodes) cache.episodes[id] = episodes;
}
function episodesFromDetail(data, fallbackCount) {
    var out = [], raw = data && data.episodes && typeof data.episodes.length === 'number' ? data.episodes : [];
    var i, ep, num, seen = {};
    for (i = 0; i < raw.length; i++) {
        ep = raw[i];
        if (!isObj(ep)) continue;
        num = parseInt(ep.ep_num, 10);
        if (!isFinite(num) || num < 1 || num > 2147483647) continue;
        if (seen[num]) continue;
        seen[num] = 1;
        out.push({
            id: String(num), episode_id: String(num), index: num,
            title: trim(txt(ep.title)) || ('第' + num + '集'),
            duration_sec: parseInt(ep.duration, 10) || 0
        });
    }
    out.sort(function (a, b) { return a.index - b.index; });
    if (!out.length && fallbackCount > 0) {
        for (i = 1; i <= fallbackCount && i <= 1000; i++) {
            out.push({ id: String(i), episode_id: String(i), index: i, title: '第' + i + '集', duration_sec: 0 });
        }
    }
    return out;
}
function categoryMetaResult(tagNames) {
    var tagOpts = [{ id: 'all', label: '全部' }], i;
    if (tagNames && typeof tagNames.length === 'number') {
        for (i = 0; i < tagNames.length && tagOpts.length < 16; i++) {
            var name = trim(txt(tagNames[i]));
            if (name) tagOpts.push({ id: name, label: name });
        }
    }
    return {
        groups: [
            {
                key: 'category', title: '分类', multi: false,
                options: [
                    { id: 'all', label: '全部' },
                    { id: 'original', label: '黄果原创' },
                    { id: 'duanju', label: 'AI短剧' },
                    { id: 'manju', label: 'AI漫剧' }
                ]
            },
            {
                key: 'sort', title: '排序', multi: false,
                options: [
                    { id: 'hot_window', label: '当前热播' },
                    { id: 'new', label: '最近更新' },
                    { id: 'collect', label: '最多收藏' },
                    { id: 'hot', label: '总热度' }
                ]
            },
            { key: 'tag', title: '标签', multi: false, options: tagOpts }
        ]
    };
}
function episodeDuration(id, ep) {
    var list = cache.episodes[id];
    if (!list) return 0;
    for (var i = 0; i < list.length; i++) if (list[i].id === ep) return list[i].duration_sec || 0;
    return 0;
}
function nextEpisodeId(id, ep) {
    var list = cache.episodes[id];
    if (!list || !list.length) return '';
    for (var i = 0; i < list.length; i++) {
        if (list[i].id === ep) return i + 1 < list.length ? list[i + 1].id : '';
    }
    return '';
}

/* ------------------------------------------------------------ detail builder */

function metaFieldValue(text, target) {
    var v = { text: text };
    if (target) v.target = target;
    return v;
}
function tagTarget(tag) {
    return { kind: 'page', page: 'tag', args: { tag: tag, title: tag } };
}
function channelTarget(cateId, title) {
    var route = CATE_ROUTES[cateId] || '';
    if (!route) return null;
    return { kind: 'page', page: 'channel', args: { route: route, cate_id: cateId, title: title } };
}
function buildMetaFields(data, item) {
    var rows = [], seen = {}, ex = item.extra || {};
    function row(label, values) {
        if (!values || !values.length) return;
        var values2 = [], i;
        for (i = 0; i < values.length; i++) {
            var v = values[i];
            if (!v || !trim(txt(v.text))) continue;
            var key = label + '|' + v.text;
            if (seen[key]) continue;
            seen[key] = 1;
            values2.push(v);
        }
        if (values2.length) rows.push({ label: label, values: values2 });
    }
    var author = authorName(data.author) || ex.author || '';
    if (author) row('作者', [metaFieldValue(author, { kind: 'search', q: author })]);
    var score = Number(data.score);
    if (isFinite(score) && score > 0) row('评分', [metaFieldValue(score.toFixed(1) + ' 分')]);
    var epCount = Number(item.episode_count) || (data.episodes && data.episodes.length) || 0;
    if (epCount > 0) row('集数', [metaFieldValue(data.is_finished ? '全 ' + epCount + ' 集' : '更新至 ' + epCount + ' 集')]);
    row('状态', [metaFieldValue(data.is_finished ? '已完结' : '连载中')]);
    var dur = parseInt(data.duration, 10) || 0;
    if (dur > 0) row('单集片长', [metaFieldValue(formatDuration(dur))]);
    if (trim(txt(data.created_at))) row('上架日期', [metaFieldValue(trim(txt(data.created_at)))]);
    var typeName = '';
    if (isObj(data.tracking_video)) typeName = trim(txt(data.tracking_video.video_type_name));
    if (!typeName) typeName = ex.cate_name || '';
    if (typeName) {
        var ct = channelTarget(txt(data.cate_id || ex.cate_id), CATE_NAMES[txt(data.cate_id || ex.cate_id)] || typeName);
        row('类型', [metaFieldValue(typeName, ct)]);
    }
    var linkTags = [];
    if (data.tag_links && typeof data.tag_links.length === 'number') {
        for (var i = 0; i < data.tag_links.length; i++) {
            var name = trim(txt(data.tag_links[i] && data.tag_links[i].name));
            if (name) linkTags.push(name);
        }
    }
    if (!linkTags.length) linkTags = tagsOf(data.tags);
    if (linkTags.length) {
        var vals = [];
        for (var j = 0; j < linkTags.length; j++) vals.push(metaFieldValue(linkTags[j], tagTarget(linkTags[j])));
        row('标签', vals);
    }
    var counts = isObj(data.counts) ? data.counts : {};
    var hot = Number(counts.hot) || Number(data.hot) || 0;
    if (hot > 0) row('播放热度', [metaFieldValue(formatCount(hot))]);
    if (Number(counts.collect) > 0) row('收藏', [metaFieldValue(formatCount(counts.collect))]);
    if (Number(counts.like) > 0) row('点赞', [metaFieldValue(formatCount(counts.like))]);
    if (Number(counts.comment) > 0) row('评论', [metaFieldValue(formatCount(counts.comment))]);
    return rows;
}
function detailItem(data, itemId) {
    if (!isObj(data)) return null;
    var id = validId(data.id) || itemId;
    if (!id) return null;
    var base = itemFromApi(data);
    var item;
    if (base) {
        item = base;
    } else {
        var cover = cleanCover(data.cover);
        var tags = tagsOf(data.tags);
        item = {
            source: SOURCE_ID, id: id, item_id: id, type: 'video',
            title: trim(txt(data.title)) || ('短剧 ' + id),
            cover: cover, description: txt(data.description),
            episode_count: parseInt(data.episode_count, 10) || 0,
            updated_at: txt(data.created_at || ''), badges: badgesFor(data), tags: tags,
            extra: itemExtraBase(id, data, 0, parseInt(data.duration, 10) || 0)
        };
    }
    item.id = id;
    item.item_id = id;
    var duration = parseInt(data.duration, 10);
    if (!isFinite(duration) || duration < 0) duration = 0;
    var ex = item.extra;
    var tv = isObj(data.tracking_video) ? data.tracking_video : {};
    var counts = isObj(data.counts) ? data.counts : {};
    var finished = truthy(data.is_finished);
    var epCount = Number(item.episode_count) || episodeCountOf(data);
    if (epCount <= 0 && data.episodes && typeof data.episodes.length === 'number') epCount = data.episodes.length;
    var hot = Number(counts.hot) || Number(data.hot) || 0;
    var score = Number(data.score) || 0;
    var cateId = txt(data.cate_id) || txt(tv.video_type_id) || ex.cate_id || '';
    var cateName = CATE_NAMES[cateId] || trim(txt(tv.video_type_name)) || ex.cate_name || '';
    var dtags = displayTagsOf(data, cateName);
    item.episode_count = epCount;
    item.tags = dtags;
    item.updated_at = dtags.slice(0, 3).join(' · ') || txt(data.created_at || '');
    item.badges = cardBadgesOf({
        episode_count: epCount, is_finished: data.is_finished,
        is_original: data.is_original, is_hot: data.is_hot, new_at: 0
    }, epCount, score, hot);
    ex.page_url = ORIGIN + '/video/' + id + '/';
    ex.duration_sec = duration;
    ex.vid = '1';
    ex.episode_id = '1';
    ex.cover_large = item.cover;
    ex.backdrop = item.cover;
    ex.description = item.description;
    ex.hot = hot;
    ex.heat = hot;
    ex.play_count = hot;
    ex.collect_count = Number(counts.collect) || 0;
    ex.favorite_count = Number(counts.collect) || 0;
    ex.like_count = Number(counts.like) || 0;
    ex.comment_count = Number(counts.comment) || 0;
    ex.score = scoreTextOf(score) || 0;
    ex.episode_cnt = epCount;
    ex.finished = finished ? 'true' : 'false';
    ex.status = finished ? 1 : 0;
    ex.is_finished = finished;
    ex.is_original = Number(data.is_original) || 0;
    ex.is_hot = Number(data.is_hot) || 0;
    ex.author = authorName(data.author) || ex.author || '';
    ex.author_id = data.author && data.author.id ? txt(data.author.id) : ex.author_id || '';
    ex.cate_id = cateId;
    ex.cate_name = cateName;
    ex.category = cateName;
    ex.tags = dtags;
    if (data.tag_links && typeof data.tag_links.length === 'number') ex.tag_links = data.tag_links;
    if (data.breadcrumb && typeof data.breadcrumb.length === 'number') ex.breadcrumb = data.breadcrumb;
    ex.meta_fields = buildMetaFields(data, item);
    return item;
}
function attachRelated(item, data) {
    if (!item || !item.extra) return item;
    var raw = data && data.items && typeof data.items.length === 'number' ? data.items : (data && typeof data.length === 'number' ? data : []);
    var list = mapItems(raw, itemFromApi);
    var out = [], i;
    for (i = 0; i < list.length && out.length < 12; i++) {
        if (list[i].id === item.id) continue;
        out.push(list[i]);
    }
    item.extra.related_groups = out.length ? [{ title: '猜你喜欢', items: out }] : [];
    item.extra.related = out;
    item.extra.recommendations = out;
    return item;
}

/* ------------------------------------------------------------------- ui_page */

var SORT_ALL = [
    { id: 'hot_window', title: '热播' },
    { id: 'new', title: '最近更新' },
    { id: 'collect', title: '最多收藏' }
];
var ORIGINAL_TABS = [
    { id: 'all', title: '全部原创' },
    { id: 'duanju', title: '原创短剧' },
    { id: 'manju', title: '原创漫剧' }
];
var CHANNEL_TABS = [
    { id: 'hot_window', title: '当前热播' },
    { id: 'new', title: '最近更新' },
    { id: 'collect', title: '最多收藏' }
];
var RANK_TABS = [
    { id: 'hot', title: '热播榜' },
    { id: 'recommend', title: '推荐榜' },
    { id: 'potential', title: '飙升榜' }
];
var SORT_KEYS = { hot_window: 1, new: 1, collect: 1, hot: 1, latest: 1 };
function pickFrom(list, value, key) {
    value = trim(txt(value));
    var i;
    for (i = 0; i < list.length; i++) if (list[i][key] === value) return value;
    return list[0][key];
}
function pickSort(value) {
    value = trim(txt(value));
    if (SORT_KEYS[value]) return value;
    return 'hot_window';
}
function publicOptions(list, titleKey) {
    var out = [], i;
    for (i = 0; i < list.length; i++) {
        out.push({ id: list[i].id, title: list[i][titleKey || 'title'] });
    }
    return out;
}
function uiListStateOut(state, result, extra) {
    var out = {
        title: state.title || '', layout: 'grid',
        items: result.items,
        tabs: state.tabs ? publicOptions(state.tabs) : [],
        active_tab: state.active_tab || ''
    };
    if (state.sorts && state.sorts.length) {
        out.sorts = publicOptions(state.sorts);
        out.active_sort = state.active_sort || state.sorts[0].id;
    } else {
        out.sorts = [];
        out.active_sort = state.active_sort || '';
    }
    out.filters = [];
    out.active_filter = '';
    out.page = result.page || (parseInt(state.pageNum, 10) || 1);
    out.total_pages = result.pages || 1;
    out.has_more = !!result.has_more;
    out.next_cursor = result.has_more ? result.next_cursor : '';
    out.total = result.total || result.items.length;
    if (!result.items.length) out.empty_text = (extra && extra.empty_text) || '暂无内容';
    else if (extra && extra.empty_text) out.empty_text = extra.empty_text;
    return out;
}
function uiPageStart(args) {
    var params = isObj(args.params) ? args.params : {};
    var pageName = trim(txt(args.page) || txt(args.id) || txt(params.page)).toLowerCase();
    var tab = trim(txt(args.tab) || txt(params.tab));
    var cursor = clampInt(args.cursor, 1, 100000, 1);
    var title = trim(txt(args.title) || txt(params.title));
    var sortArg = trim(txt(args.sort) || txt(params.sort));
    if (!pageName) return fail('bad_request', 'page is required');

    if (pageName === 'search') {
        var q = trim(txt(args.q) || txt(params.q));
        if (!q) {
            return ok({
                title: title || '搜索', layout: 'grid', tabs: [], active_tab: '',
                sorts: [], active_sort: '', filters: [], active_filter: '',
                items: [], page: 1, total_pages: 1, has_more: false, total: 0,
                empty_text: '请输入关键词搜索'
            });
        }
        if (q.length > 200) q = q.slice(0, 200);
        var st = { op: 'ui_page', kind: 'search', pageNum: cursor, q: q, title: title || ('搜索：' + q) };
        var url = api('/api/search?q=' + encodeURIComponent(q) + '&page=' + cursor + '&size=' + PAGE_SIZE);
        return getStep(st, url, apiHeaders());
    }

    if (pageName === 'original') {
        var oTab = tab === 'duanju' || tab === 'manju' ? tab : 'all';
        var oSort = pickSort(sortArg);
        var oQuery = 'is_original=1';
        if (oTab === 'duanju') oQuery += '&cate_id=24';
        else if (oTab === 'manju') oQuery += '&cate_id=25';
        oQuery += '&sort=' + oSort;
        var oCateId = oTab === 'duanju' ? '24' : (oTab === 'manju' ? '25' : '');
        var os = {
            op: 'ui_page', kind: 'original', pageNum: cursor,
            title: title || '黄果原创', tabs: ORIGINAL_TABS, active_tab: oTab,
            sorts: SORT_ALL, active_sort: oSort,
            cateId: oCateId, cateName: oCateId ? CATE_NAMES[oCateId] : ''
        };
        return getStep(os, api('/api/videos?' + oQuery + '&page=' + cursor + '&size=' + PAGE_SIZE), apiHeaders());
    }

    if (pageName === 'channel' || pageName === 'duanju' || pageName === 'manju') {
        var route = trim(txt(args.route) || txt(params.route));
        var cateId = trim(txt(args.cate_id) || txt(params.cate_id));
        if (pageName === 'duanju') {
            if (!cateId) cateId = '24';
            if (!route) route = 'ai-duanju';
        } else if (pageName === 'manju') {
            if (!cateId) cateId = '25';
            if (!route) route = 'ai-manju';
        } else {
            if (!cateId) {
                if (route === 'ai-duanju') cateId = '24';
                else if (route === 'ai-manju') cateId = '25';
            }
            if (!route) route = CATE_ROUTES[cateId] || '';
        }
        var chTab = pickFrom(CHANNEL_TABS, tab || sortArg, 'id');
        var chTitle = title || (cateId === '25' || route === 'ai-manju' ? 'AI漫剧' : 'AI短剧');
        var chQuery = cateId ? ('cate_id=' + encodeURIComponent(cateId)) : ('cate_id=' + (route === 'ai-manju' ? '25' : '24'));
        chQuery += '&sort=' + chTab;
        var cs = {
            op: 'ui_page', kind: 'channel', pageNum: cursor,
            title: chTitle, tabs: CHANNEL_TABS, active_tab: chTab,
            sorts: [], active_sort: '',
            cateId: cateId, cateName: CATE_NAMES[cateId] || chTitle
        };
        return getStep(cs, api('/api/videos?' + chQuery + '&page=' + cursor + '&size=' + PAGE_SIZE), apiHeaders());
    }

    if (pageName === 'tag') {
        var tag = trim(txt(args.tag) || txt(params.tag));
        if (!tag) return fail('bad_request', 'tag is required');
        var tSort = pickSort(sortArg);
        var ts = {
            op: 'ui_page', kind: 'tag', pageNum: cursor,
            title: title || ('标签：' + tag), tabs: [], active_tab: '',
            sorts: SORT_ALL, active_sort: tSort
        };
        var turl = api('/api/videos/tag/' + encodeURIComponent(tag) + '?page=' + cursor + '&size=' + PAGE_SIZE + '&sort=' + tSort);
        return getStep(ts, turl, apiHeaders());
    }

    if (pageName === 'topics') {
        var tps = { op: 'ui_page', kind: 'topics', pageNum: cursor, title: title || '专题' };
        return getStep(tps, api('/api/topics?page=' + cursor + '&size=' + PAGE_SIZE), apiHeaders());
    }

    if (pageName === 'topic') {
        var slug = trim(txt(args.slug) || txt(params.slug) || txt(args.topic) || txt(params.topic));
        if (!slug) return fail('bad_request', 'topic slug is required');
        var td = {
            op: 'ui_page', kind: 'topic', pageNum: cursor, slug: slug,
            title: title || ''
        };
        return getStep(td, api('/api/topics/' + encodeURIComponent(slug) + '?page=' + cursor + '&size=' + PAGE_SIZE), apiHeaders());
    }

    if (pageName === 'ranking' || pageName === 'rank') {
        var rType = pickFrom(RANK_TABS, tab || trim(txt(args.type) || txt(params.type)) || 'hot', 'id');
        var rs = {
            op: 'ui_page', kind: 'ranking', pageNum: 1, rType: rType,
            title: title || '排行榜', tabs: RANK_TABS, active_tab: rType
        };
        return getStep(rs, api('/api/ranks/' + rType), apiHeaders());
    }

    return fail('unsupported', 'unknown page: ' + pageName);
}
function uiPageResume(state, res) {
    var env = envelopeData(res);
    if (env.error) return fail(env.code || 'upstream', env.error);
    var data = env.data;
    var page = clampInt(state.pageNum, 1, 100000, 1);
    var kind = state.kind;

    if (kind === 'search') {
        var sr = listResult(data, page);
        var sout = uiListStateOut({
            title: state.title, tabs: [], active_tab: '', sorts: [], active_sort: '', pageNum: page
        }, sr, { empty_text: '没有找到相关内容' });
        sout.layout = 'grid';
        return ok(sout);
    }
    if (kind === 'original' || kind === 'channel' || kind === 'tag') {
        var lr = listResult(data, page, state.cateId, state.cateName);
        var out = uiListStateOut(state, lr, { empty_text: '暂无内容' });
        return ok(out);
    }
    if (kind === 'topics') {
        var rows = data.items && typeof data.items.length === 'number' ? data.items : [];
        var items = [], seen = {}, i;
        for (i = 0; i < rows.length; i++) {
            var t = rows[i];
            if (!isObj(t)) continue;
            var tid = validId(t.id) || trim(txt(t.slug));
            if (!tid || seen[tid]) continue;
            seen[tid] = 1;
            var count = parseInt(t.video_count, 10) || 0;
            items.push({
                id: tid,
                title: trim(txt(t.title)) || '专题',
                image: cleanCover(t.cover),
                subtitle: shortText(t.intro, 60),
                badge: count > 0 ? (count + ' 部') : '',
                badge_color: '#f5b301',
                target: { kind: 'page', page: 'topic', args: { slug: trim(txt(t.slug)), title: trim(txt(t.title)) } }
            });
        }
        var pg = isObj(data.pagination) ? data.pagination : {};
        var cur = parseInt(pg.page, 10) || page;
        var pages = parseInt(pg.pages, 10) || 1;
        var more = pages > cur && items.length > 0;
        var tout = {
            title: state.title || '专题', layout: 'data', items: items,
            tabs: [], active_tab: '', sorts: [], active_sort: '', filters: [], active_filter: '',
            page: cur, total_pages: pages > 0 ? pages : 1,
            has_more: more, next_cursor: more ? String(cur + 1) : '',
            total: parseInt(pg.total, 10) || items.length
        };
        if (!items.length) tout.empty_text = '暂无专题';
        return ok(tout);
    }
    if (kind === 'topic') {
        var topic = isObj(data.topic) ? data.topic : {};
        var vdata = isObj(data.videos) ? data.videos : {};
        var lr2 = listResult(vdata, page);
        var tstate = {
            title: trim(txt(topic.title)) || state.title || '专题',
            tabs: [], active_tab: '', sorts: [], active_sort: '', pageNum: page
        };
        var out2 = uiListStateOut(tstate, lr2, { empty_text: '该专题暂无内容' });
        return ok(out2);
    }
    if (kind === 'ranking') {
        var rrows = data.items && typeof data.items.length === 'number' ? data.items : [];
        var ritems = mapItems(rrows, itemFromRank);
        return ok({
            title: state.title || '排行榜', layout: 'grid', items: ritems,
            tabs: publicOptions(state.tabs || RANK_TABS), active_tab: state.active_tab || state.rType || 'hot',
            sorts: [], active_sort: '', filters: [], active_filter: '',
            page: 1, total_pages: 1, has_more: false, next_cursor: '', total: ritems.length,
            empty_text: '暂无榜单数据'
        });
    }
    return fail('bad_request', 'unknown ui page state');
}

/* ---------------------------------------------------------------- operations */

var FEED_QUERIES = {
    '': 'sort=hot_window',
    'recommend': 'sort=hot_window',
    'hot': 'sort=hot_window',
    'new': 'sort=new',
    'latest': 'sort=new',
    'collect': 'sort=collect',
    'original': 'sort=hot_window&is_original=1',
    'duanju': 'sort=hot_window&cate_id=24',
    'manju': 'sort=hot_window&cate_id=25'
};

function startInner(operation, args) {
    if (!isObj(args)) return fail('bad_request', 'invalid operation arguments');

    if (operation === 'feed') {
        var channel = trim(txt(args.channel)).toLowerCase();
        var base = has(FEED_QUERIES, channel) ? FEED_QUERIES[channel] : FEED_QUERIES[''];
        var fpage = clampInt(args.cursor, 1, 100000, 1);
        var fCateId = channel === 'duanju' ? '24' : (channel === 'manju' ? '25' : '');
        var fstate = {
            op: 'feed', page: fpage, base: base, channel: channel,
            cateId: fCateId, cateName: fCateId ? CATE_NAMES[fCateId] : ''
        };
        return getStep(fstate, api('/api/videos?' + base + '&page=' + fpage + '&size=' + PAGE_SIZE), apiHeaders());
    }

    if (operation === 'hero') {
        var hstate = { op: 'hero', page: 1 };
        return getStep(hstate, api('/api/videos?sort=hot_window&page=1&size=10'), apiHeaders());
    }

    if (operation === 'new') {
        var npage = clampInt(args.cursor, 1, 100000, 1);
        var nstate = { op: 'new', page: npage };
        return getStep(nstate, api('/api/videos?sort=new&page=' + npage + '&size=' + PAGE_SIZE), apiHeaders());
    }

    if (operation === 'search') {
        var q = trim(txt(args.q));
        if (!q) return fail('bad_request', 'search query is required');
        if (q.length > 200) q = q.slice(0, 200);
        var spage = clampInt(args.cursor, 1, 100000, 1);
        var sstate = { op: 'search', page: spage, q: q };
        return getStep(sstate, api('/api/search?q=' + encodeURIComponent(q) + '&page=' + spage + '&size=' + PAGE_SIZE), apiHeaders());
    }

    if (operation === 'detail') {
        var did = validId(args.item_id || args.id);
        if (!did) return fail('bad_request', 'invalid item_id');
        if (args.__parallel) {
            return {
                type: 'parallel',
                requests: [
                    { method: 'GET', url: api('/api/videos/' + did), headers: apiHeaders() },
                    { method: 'GET', url: api('/api/videos/' + did + '/related?page=1&size=20'), headers: apiHeaders() }
                ],
                state: { op: 'detail', stage: 'all', itemId: did }
            };
        }
        return getStep({ op: 'detail', stage: 'detail', itemId: did }, api('/api/videos/' + did), apiHeaders());
    }

    if (operation === 'episodes') {
        var eid = validId(args.item_id || args.id);
        if (!eid) return fail('bad_request', 'invalid item_id');
        if (cache.episodes[eid]) {
            return ok({
                item_id: eid, has_more: false,
                items: cache.episodes[eid], total: cache.episodes[eid].length
            });
        }
        return getStep({ op: 'episodes', itemId: eid }, api('/api/videos/' + eid), apiHeaders());
    }

    if (operation === 'play') {
        var pid = validId(args.item_id || args.id);
        if (!pid) return fail('bad_request', 'invalid item_id');
        var pep = validEpisode(args.episode_id, pid);
        var pmeta = {
            itemId: pid, ep: pep,
            preview: !!args.preview,
            maxHeight: clampInt(args.max_height, 0, 100000, 0),
            quality: trim(txt(args.quality))
        };
        return edgeStart('play', 'playback', 'POST',
            '/api/videos/' + pid + '/episodes/' + pep + '/playback',
            '{}', 'application/json', pmeta);
    }

    if (operation === 'comments' || operation === 'comments_reply') {
        var cidItem = validId(args.item_id || args.id);
        if (!cidItem) return fail('bad_request', 'invalid item_id');
        var cep = validEpisode(args.episode_id, cidItem);
        var cpage = clampInt(args.cursor, 1, 100000, 1);
        var climit = clampInt(args.limit, 1, 50, 20);
        var cmeta = {
            itemId: cidItem, ep: cep, page: cpage, limit: climit,
            reply: operation === 'comments_reply', kind: trim(txt(args.kind))
        };
        if (operation === 'comments_reply') {
            var parentId = validId(args.comment_id);
            if (!parentId) return fail('bad_request', 'invalid comment_id');
            return edgeStart('comments_reply', 'dynamic', 'GET',
                '/api/videos/' + cidItem + '/comments/' + parentId + '/replies?page=' + cpage + '&size=' + climit,
                '', '', cmeta);
        }
        return edgeStart('comments', 'dynamic', 'GET',
            '/api/videos/' + cidItem + '/comments?ep=' + cep + '&page=' + cpage + '&size=' + climit,
            '', '', cmeta);
    }

    if (operation === 'rank_meta') {
        return ok({
            groups: [{
                key: 'type', title: '榜单', multi: false,
                options: [
                    { id: 'hot', label: '热播榜' },
                    { id: 'recommend', label: '推荐榜' },
                    { id: 'potential', label: '飙升榜' }
                ]
            }],
            defaults: { type: 'hot' }
        });
    }

    if (operation === 'rank') {
        var rtype = pickFrom(RANK_TABS, trim(txt(args.type) || txt(args.sub) || 'hot'), 'id');
        return getStep({ op: 'rank', rtype: rtype }, api('/api/ranks/' + rtype), apiHeaders());
    }

    if (operation === 'category_meta') {
        if (cache.tagNames && nowSec() - cache.tagsAt < 600) return ok(categoryMetaResult(cache.tagNames));
        return getStep({ op: 'category_meta' }, api('/api/search/tags/hot'), apiHeaders());
    }

    if (operation === 'category') {
        var params = isObj(args.params) ? args.params : {};
        var page = clampInt(args.cursor, 1, 100000, 1);
        var cat = trim(txt(params.category) || txt(params.cate));
        var sort = pickSort(trim(txt(params.sort) || txt(args.sort) || 'hot_window'));
        var tag = trim(txt(params.tag) || txt(params.tag_filter));
        var atag = trim(txt(args.tag));
        if (cat === 'all' || cat === '') cat = '';
        if (tag === 'all') tag = '';
        if (!cat && atag && (atag === 'original' || atag === 'duanju' || atag === 'manju' || atag === 'ai-duanju' || atag === 'ai-manju'))
            cat = atag;
        if (!tag && atag && atag !== cat && atag !== 'all') tag = atag;
        var cCateId = '';
        if (!tag) {
            if (cat === 'duanju' || cat === 'ai-duanju') cCateId = '24';
            else if (cat === 'manju' || cat === 'ai-manju') cCateId = '25';
        }
        var cstate = {
            op: 'category', page: page,
            cateId: cCateId, cateName: cCateId ? CATE_NAMES[cCateId] : ''
        };
        var curl;
        if (tag) {
            curl = api('/api/videos/tag/' + encodeURIComponent(tag) + '?page=' + page + '&size=' + PAGE_SIZE + '&sort=' + sort);
        } else {
            var cq = '';
            if (cat === 'original') cq = 'sort=' + sort + '&is_original=1';
            else if (cat === 'duanju' || cat === 'ai-duanju') cq = 'sort=' + sort + '&cate_id=24';
            else if (cat === 'manju' || cat === 'ai-manju') cq = 'sort=' + sort + '&cate_id=25';
            else cq = 'sort=' + sort;
            curl = api('/api/videos?' + cq + '&page=' + page + '&size=' + PAGE_SIZE);
        }
        return getStep(cstate, curl, apiHeaders());
    }

    if (operation === 'ui_page') {
        return uiPageStart(args);
    }

    return fail('unsupported', 'operation is not supported');
}

function edgeStart(flow, scope, method, path, body, contentType, meta) {
    var st = {
        op: 'edge', flow: flow, stage: 'hello', scope: scope,
        method: method, path: path, body: body || '', contentType: contentType || '',
        meta: meta || {}, visitor: randomHex(32)
    };
    var helloBody = JSON.stringify({ v: 1, type: 'hello', client_pub: G_PUB_B64 });
    return postStep(st, api('/api/' + scope + '/request'), edgeHeaders(), helloBody);
}
function parseSiteTime(v) {
    var m = /^(\d{4})-(\d{1,2})-(\d{1,2})(?:[ T](\d{1,2}):(\d{2})(?::(\d{2}))?)?/.exec(trim(txt(v)));
    if (!m) return 0;
    var y = parseInt(m[1], 10), mo = parseInt(m[2], 10), d = parseInt(m[3], 10);
    var h = parseInt(m[4] || '0', 10), mi = parseInt(m[5] || '0', 10), sec = parseInt(m[6] || '0', 10);
    return Math.floor(Date.UTC(y, mo - 1, d, h - 8, mi, sec) / 1000);
}
function mapCommentItem(c, isReply) {
    if (!isObj(c)) return null;
    var id = trim(txt(c.id));
    if (!id) return null;
    var name = trim(txt(c.nickname || c.author || c.user_name)) || '匿名用户';
    var images = [], rawImages = c.images;
    if (rawImages && typeof rawImages.length === 'number') {
        for (var i = 0; i < rawImages.length; i++) {
            var im = rawImages[i];
            var url = typeof im === 'string' ? im : (isObj(im) ? txt(im.url || im.src) : '');
            if (!url) continue;
            images.push({
                url: url,
                thumb_url: isObj(im) ? txt(im.thumb_url || im.thumb) : '',
                width: isObj(im) ? (parseInt(im.width, 10) || 0) : 0,
                height: isObj(im) ? (parseInt(im.height, 10) || 0) : 0
            });
        }
    }
    return {
        id: id,
        text: txt(c.text || c.content),
        user_name: name,
        avatar: txt(c.avatar),
        created_at: parseSiteTime(c.created_at),
        like_count: parseInt(c.like_count, 10) || 0,
        reply_count: parseInt(c.reply_count, 10) || 0,
        liked: !!c.liked,
        is_mine: false,
        score: '',
        reply_to: isReply ? trim(txt(c.reply_to_nickname || '')) : '',
        is_reply: !!isReply,
        images: images
    };
}
function commentsFromEdge(meta, data) {
    var rows = data && data.items && typeof data.items.length === 'number' ? data.items : [];
    var items = [], seen = {}, i;
    for (i = 0; i < rows.length; i++) {
        var it = mapCommentItem(rows[i], !!(meta && meta.reply));
        if (!it || seen[it.id]) continue;
        seen[it.id] = 1;
        items.push(it);
    }
    var pg = data && isObj(data.pagination) ? data.pagination : {};
    var page = parseInt(pg.page, 10) || (meta && meta.page) || 1;
    var pages = parseInt(pg.pages, 10) || 1;
    var total = parseInt(pg.total, 10);
    if (!isFinite(total)) total = Number(data && data.total) || items.length;
    var more = pages > page && items.length > 0;
    return ok({
        items: items,
        total: total,
        next: more ? String(page + 1) : '',
        has_more: more,
        source: SOURCE_ID,
        score: '',
        score_count: 0
    });
}
function edgeResume(st, res) {
    if (st.stage === 'hello') {
        if (res.status !== 200) return fail('upstream', '接口握手 HTTP ' + res.status);
        var hello = parseJson(res.body);
        if (!isObj(hello) || Number(hello.v) !== 1 || hello.type !== 'hello' || !hello.kid || !hello.sid || !hello.site || !hello.server_pub || !hello.salt || !isFinite(Number(hello.server_time)))
            return fail('upstream', '接口握手响应无效');
        var serverPub = b64Dec(hello.server_pub);
        if (serverPub.length !== 65 || serverPub[0] !== 4) return fail('upstream', '接口握手公钥无效');
        var shared = serverPub.slice(1, 33);
        var salt = b64Dec(hello.salt);
        if (!salt.length) return fail('upstream', '接口握手盐值无效');
        var scope = st.scope || 'playback';
        var info = ['dx150-edge-v1', scope, hello.site, hello.kid, hello.sid].join('\n');
        var reqKey = hkdfSha256(shared, salt, utf8Bytes(info + '\nreq'));
        var resKey = hkdfSha256(shared, salt, utf8Bytes(info + '\nres'));
        var seq = 1;
        var ts = Number(hello.server_time);
        var iv = seqIv(seq);
        var packet = {
            request: {
                method: st.method || 'GET',
                path: st.path || '',
                body: st.body ? b64Enc(utf8Bytes(st.body)) : '',
                content_type: st.contentType || '',
                visitor_id: st.visitor || '0123456789abcdef0123456789abcdef',
                channel_code: ''
            }
        };
        var plain = utf8Bytes(JSON.stringify(packet));
        var reqAad = utf8Bytes([info, 'req', seq, ts].join('\n'));
        var ct = aesGcmEncrypt(reqKey, iv, reqAad, plain);
        var callBody = JSON.stringify({
            v: 1, type: 'call', kid: hello.kid, sid: hello.sid,
            seq: seq, ts: ts, ciphertext: b64EncUrl(ct)
        });
        var next = {
            op: 'edge', flow: st.flow, stage: 'call', scope: scope, meta: st.meta || {},
            info: info, resKey: b64Enc(resKey), iv: b64Enc(iv),
            seq: seq, ts: ts, kid: hello.kid, sid: hello.sid,
            visitor: st.visitor
        };
        return postStep(next, api('/api/' + scope + '/request'), edgeHeaders(), callBody);
    }
    if (st.stage === 'call') {
        if (res.status !== 200) return fail('upstream', '接口 HTTP ' + res.status);
        var call = parseJson(res.body);
        if (!isObj(call) || call.type !== 'result' || call.sid !== st.sid || call.kid !== st.kid ||
            Number(call.seq) !== Number(st.seq) || Number(call.ts) !== Number(st.ts) || !call.ciphertext)
            return fail('upstream', '接口响应不匹配');
        var inner;
        try {
            var resKey2 = b64Dec(st.resKey);
            var iv2 = b64Dec(st.iv);
            var resAad = utf8Bytes([st.info, 'res', st.seq, st.ts].join('\n'));
            inner = parseJson(utf8Str(aesGcmDecrypt(resKey2, iv2, resAad, b64Dec(call.ciphertext))));
        } catch (e) {
            return fail('upstream', '接口凭据解密失败');
        }
        if (!isObj(inner)) return fail('upstream', '接口响应无效');
        var innerStatus = Number(inner.status) || 0;
        var innerBody = txt(inner.body);
        var payload = null;
        if (innerBody) {
            try { payload = parseJson(utf8Str(b64Dec(innerBody))); } catch (e2) { payload = null; }
        }
        if (innerStatus < 200 || innerStatus >= 300) {
            var emsg = payload && (payload.error || payload.msg) ? txt(payload.error || payload.msg) : '接口请求失败';
            return fail('upstream', emsg);
        }
        if (!isObj(payload) || Number(payload.status) !== 1 || !isObj(payload.data))
            return fail('upstream', (payload && trim(txt(payload.msg))) || '接口参数无效');
        if (st.flow === 'play') return playBuildPlan(st.meta || {}, payload.data);
        if (st.flow === 'comments' || st.flow === 'comments_reply') return commentsFromEdge(st.meta || {}, payload.data);
        return fail('bad_request', 'unknown edge flow');
    }
    return fail('bad_request', 'unknown edge stage');
}
function playBuildPlan(state, data) {
    if (!isObj(data) || !isObj(data.streams)) return fail('upstream', '播放参数无效');
    var mainUrl = trim(txt(data.streams.main));
    var hevcUrl = trim(txt(data.streams.hevc));
    if (!/^https:\/\//i.test(mainUrl)) return fail('upstream', '播放地址无效');
    var effH = 720, effW = 1280;
    var mh = clampInt(state.maxHeight, 0, 100000, 0);
    if (mh > 0 && mh < effH) {
        effH = mh;
        effW = Math.round(effH * 16 / 9);
        if (effW < 1) effW = 1;
    }
    var streams = [];
    streams.push({
        id: 'main', protocol: 'hls', container: 'hls', codec: 'h264',
        mime_type: 'application/vnd.apple.mpegurl', url: mainUrl,
        quality: '720p', width: effW, height: effH,
        decryption: { location: 'none', scheme: 'none', required: false }
    });
    if (/^https:\/\//i.test(hevcUrl) && hevcUrl !== mainUrl) {
        streams.push({
            id: 'hevc', protocol: 'hls', container: 'hls', codec: 'hevc',
            mime_type: 'application/vnd.apple.mpegurl', url: hevcUrl,
            quality: '720p HEVC', width: effW, height: effH,
            decryption: { location: 'none', scheme: 'none', required: false }
        });
    }
    var timestamp = Number(data.timestamp);
    var expiresAt = isFinite(timestamp) && timestamp > nowSec() + 30 ? Math.floor(timestamp) : nowSec() + 3600;
    var dur = episodeDuration(state.itemId, state.ep);
    var nextEp = nextEpisodeId(state.itemId, state.ep);
    return ok({
        source: SOURCE_ID,
        item_id: state.itemId,
        episode_id: state.ep,
        expires_at: expiresAt,
        duration_ms: dur > 0 ? dur * 1000 : 0,
        streams: streams,
        decryption: { location: 'none', scheme: 'none', required: false },
        next_episode_id: nextEp,
        extra: { preview: !!state.preview, vid: state.itemId, episode_id: state.ep }
    });
}

function resumeInner(state, response) {
    if (!isObj(state) || !isObj(response)) return fail('bad_request', 'invalid step state');
    var res = response;
    var st = state;

    if (st.op === 'feed' || st.op === 'new') {
        var fenv = envelopeData(res);
        if (fenv.error) return fail(fenv.code, fenv.error);
        return ok(listResult(fenv.data, st.page, st.cateId, st.cateName));
    }
    if (st.op === 'hero') {
        var henv = envelopeData(res);
        if (henv.error) return fail(henv.code, henv.error);
        var hl = listResult(henv.data, 1);
        var hitems = hl.items.slice(0, 10);
        return ok({ items: hitems, has_more: false, next_cursor: '', total: hitems.length });
    }
    if (st.op === 'search') {
        var senv = envelopeData(res);
        if (senv.error) return fail(senv.code, senv.error);
        return ok(listResult(senv.data, st.page));
    }
    if (st.op === 'rank') {
        var renv = envelopeData(res);
        if (renv.error) return fail(renv.code, renv.error);
        var rrows = renv.data.items && typeof renv.data.items.length === 'number' ? renv.data.items : [];
        var ritems = mapItems(rrows, itemFromRank);
        return ok({ items: ritems, has_more: false, next_cursor: '', total: ritems.length });
    }
    if (st.op === 'category') {
        var cenv = envelopeData(res);
        if (cenv.error) return fail(cenv.code, cenv.error);
        return ok(listResult(cenv.data, st.page, st.cateId, st.cateName));
    }
    if (st.op === 'category_meta') {
        var menv = envelopeData(res);
        var tagRows = (!menv.error && menv.data.items && typeof menv.data.items.length === 'number') ? menv.data.items : [];
        var names = [], i;
        for (i = 0; i < tagRows.length && names.length < 15; i++) {
            var name = trim(txt(tagRows[i] && tagRows[i].name));
            if (name) names.push(name);
        }
        if (names.length) {
            cache.tagNames = names;
            cache.tagsAt = nowSec();
        } else if (cache.tagNames) {
            names = cache.tagNames;
        } else {
            names = ['都市', '现代', '乱伦', '熟女', '母子', '大男主', '绿帽'];
        }
        return ok(categoryMetaResult(names));
    }
    if (st.op === 'detail') {
        if (st.stage === 'all') {
            var responses = res && res.responses && typeof res.responses.length === 'number' ? res.responses : [];
            var dres = responses[0];
            var ddataEnv = envelopeData(dres);
            if (ddataEnv.error) return fail(ddataEnv.code === 'upstream' && dres && dres.status !== 200 ? 'upstream' : ddataEnv.code, ddataEnv.error);
            var ditem = detailItem(ddataEnv.data, st.itemId);
            if (!ditem) return fail('not_found', '短剧不存在');
            var eps = episodesFromDetail(ddataEnv.data, Number(ditem.episode_count) || 0);
            if (responses[1]) {
                var relEnv = envelopeData(responses[1]);
                if (!relEnv.error) attachRelated(ditem, relEnv.data);
            }
            if (!ditem.extra.related_groups) attachRelated(ditem, null);
            rememberDetail(st.itemId, ditem, eps);
            return ok(ditem);
        }
        if (st.stage === 'detail') {
            var denv = envelopeData(res);
            if (denv.error) return fail(denv.code, denv.error);
            var item = detailItem(denv.data, st.itemId);
            if (!item) return fail('not_found', '短剧不存在');
            var dep = episodesFromDetail(denv.data, Number(item.episode_count) || 0);
            rememberDetail(st.itemId, item, dep);
            return getStep(
                { op: 'detail', stage: 'related', itemId: st.itemId, item: item },
                api('/api/videos/' + st.itemId + '/related?page=1&size=20'),
                apiHeaders()
            );
        }
        if (st.stage === 'related') {
            var item2 = st.item;
            if (!isObj(item2)) return fail('bad_request', 'missing detail item');
            var relEnv2 = envelopeData(res);
            if (!relEnv2.error) attachRelated(item2, relEnv2.data);
            else attachRelated(item2, null);
            rememberDetail(st.itemId, item2, null);
            return ok(item2);
        }
        return fail('bad_request', 'unknown detail stage');
    }
    if (st.op === 'episodes') {
        var eenv = envelopeData(res);
        if (eenv.error) return fail(eenv.code, eenv.error);
        var eitem = detailItem(eenv.data, st.itemId);
        if (!eitem) return fail('not_found', '短剧不存在');
        var eplist = episodesFromDetail(eenv.data, Number(eitem.episode_count) || 0);
        rememberDetail(st.itemId, null, eplist);
        return ok({ item_id: st.itemId, has_more: false, items: eplist, total: eplist.length });
    }
    if (st.op === 'edge') {
        return edgeResume(st, res);
    }
    if (st.op === 'ui_page') {
        return uiPageResume(st, res);
    }
    return fail('bad_request', 'unknown operation state');
}

return {
    manifest: {
        id: SOURCE_ID, name: '黄果短剧', protocol: '2', version: '1.0.3',
        short_drama: true,
        extra: { short_drama: true },
        policy: {
            origins: ['https://d2f1636icqru0f.cloudfront.net', 'https://d2prlw64zv3q3a.cloudfront.net'],
            media_domains: ['bustvg.cn', 'bnghgs.cn', 'aluxvl.cn', 'efzstic.cn']
        },
        images: {
            decrypt: [{
                hosts: ['bnghgs.cn', 'aluxvl.cn', 'efzstic.cn'],
                algorithm: 'aes-128-cbc',
                padding: 'none',
                key: 'f5d965df75336270',
                iv: '97b60394abc2fbe1'
            }]
        },
        ui: {
            default_page: 'home.feed',
            home_tabs: [
                { key: 'recommend', title: '推荐', channel: 'recommend' },
                { key: 'original', title: '原创', channel: 'original' },
                { key: 'duanju', title: '短剧', channel: 'duanju' },
                { key: 'manju', title: '漫剧', channel: 'manju' },
                { key: 'new', title: '上新', channel: 'new' }
            ],
            navigation: [
                {
                    title: '', items: [
                        { title: '推荐', icon: 'home', page: 'home.feed' },
                        { title: '搜索', icon: 'search', page: 'page', params: { page: 'search' } }
                    ]
                },
                {
                    title: '浏览', items: [
                        { title: '黄果原创', icon: 'new', page: 'page', params: { page: 'original', title: '黄果原创' } },
                        { title: 'AI短剧', icon: 'category', page: 'page', params: { page: 'duanju', route: 'ai-duanju', cate_id: '24', title: 'AI短剧' } },
                        { title: 'AI漫剧', icon: 'category', page: 'page', params: { page: 'manju', route: 'ai-manju', cate_id: '25', title: 'AI漫剧' } },
                        { title: '专题', icon: 'category', page: 'page', params: { page: 'topics', title: '专题' } },
                        { title: '排行榜', icon: 'leaderboard', page: 'page', params: { page: 'ranking', title: '排行榜' } }
                    ]
                },
                {
                    title: '我的', items: [
                        { title: '历史记录', icon: 'history', page: 'library.history' },
                        { title: '收藏 / 点赞', icon: 'favorite', page: 'library.favorites' },
                        { title: '下载', icon: 'download', page: 'library.downloads' }
                    ]
                }
            ],
            display: {
                cover_aspect: 'portrait',
                paging: 'pages',
                hover_preview: false,
                preview_muted: true,
                show_badges: true,
                show_duration: true,
                badge_styles: CARD_BADGES
            }
        },
        capabilities: [
            'feed', 'hero', 'search', 'detail', 'episodes', 'play', 'download',
            'comments', 'comments_reply',
            'rank', 'rank_meta', 'new', 'category', 'category_meta', 'ui_page'
        ]
    },
    start: startInner,
    resume: resumeInner
};
}());
