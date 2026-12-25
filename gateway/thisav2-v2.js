/* ThisAV SourceProtocol V2 source: catalog and HLS playback plan.
 * The manifest declares that thisav2.com must be reached over ECH; the host
 * enables ECH only for the declared domain inside this plugin's allowlist. */
var __FP_SOURCE_V2 = (function () {
'use strict';
var SOURCE_ID = 'thisav2-v2';
var ORIGIN = 'https://thisav2.com';
var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
var MAX_CACHE = 24;
var cache = { detail: {}, order: [] };

// Channel/tag -> server-rendered listing path. Unknown channels use newest.
var LISTS = {
    '': '/dm540/cn/new',
    'new': '/dm540/cn/new',
    'today': '/dm301/cn/today-hot',
    'weekly': '/dm170/cn/weekly-hot',
    'monthly': '/dm273/cn/monthly-hot',
    'sub': '/dm278/cn/chinese-subtitle',
    'chinese-subtitle': '/dm278/cn/chinese-subtitle',
    'leak': '/dm817/cn/uncensored-leak',
    'uncensored-leak': '/dm817/cn/uncensored-leak',
    'release': '/dm635/cn/release',
    'vr': '/cn/genres/VR'
};
var RESERVED = {
    'actresses': 1, 'actors': 1, 'genres': 1, 'makers': 1, 'directors': 1, 'labels': 1,
    'saved': 1, 'playlists': 1, 'history': 1, 'search': 1, 'new': 1, 'release': 1,
    'today-hot': 1, 'weekly-hot': 1, 'monthly-hot': 1, 'chinese-subtitle': 1,
    'uncensored-leak': 1, 'klive': 1, 'clive': 1, 'ranking': 1, 'legacy': 1
};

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
function httpStep(state, method, url, headers) {
    return { type: 'http', request: { method: method, url: url, headers: headers || {} }, state: state };
}
function getStep(state, url, headers) { return httpStep(state, 'GET', url, headers); }

function decodeEntities(s) {
    return String(s || '')
        .replace(/&#x([0-9a-fA-F]+);/g, function (m, h) {
            var n = parseInt(h, 16);
            return isFinite(n) && n > 0 && n < 0x110000 ? String.fromCharCode(n) : m;
        })
        .replace(/&#(\d+);/g, function (m, d) {
            var n = parseInt(d, 10);
            return isFinite(n) && n > 0 && n < 0x110000 ? String.fromCharCode(n) : m;
        })
        .replace(/&nbsp;/g, ' ')
        .replace(/&amp;/g, '&')
        .replace(/&lt;/g, '<')
        .replace(/&gt;/g, '>')
        .replace(/&quot;/g, '"')
        .replace(/&#0?39;|&apos;/g, "'");
}
function stripTags(s) {
    s = String(s || '').replace(/<script\b[\s\S]*?<\/script>/ig, ' ').replace(/<style\b[\s\S]*?<\/style>/ig, ' ');
    return trim(decodeEntities(s.replace(/<[^>]*>/g, ' ')).replace(/\s+/g, ' '));
}
function attr(tag, name) {
    var re = new RegExp(name + '\\s*=\\s*"([^"]*)"', 'i');
    var m = re.exec(tag || '');
    return m ? decodeEntities(m[1]) : '';
}
function validSlug(s) {
    return /^[a-z0-9][a-z0-9_-]{1,80}$/i.test(s) && !RESERVED[s.toLowerCase()];
}
function normalizeSlug(raw) {
    var s = trim(txt(raw)).toLowerCase();
    if (!s) return '';
    s = s.replace(/^https?:\/\/[^/]+/i, '');
    s = s.replace(/^\/+/, '');
    s = s.replace(/^(?:dm\d+\/)?cn\//i, '');
    s = s.replace(/[?#].*$/, '').replace(/\/+$/, '');
    return validSlug(s) ? s : '';
}
function itemUrl(slug) { return ORIGIN + '/cn/' + encodeURIComponent(slug); }
function headerMap(extra) {
    var h = {
        'User-Agent': UA,
        'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
        'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8'
    };
    if (extra) for (var k in extra) if (has(extra, k)) h[k] = extra[k];
    return h;
}
function mediaHeaders() {
    return headerMap({
        'Referer': ORIGIN + '/',
        'Origin': ORIGIN,
        'Accept': '*/*'
    });
}

/* ----------------------------------------------------------- list parsing */

function parseCards(html) {
    var chunks = String(html || '').split('class="thumbnail group"');
    var out = [], seen = {}, i;
    for (i = 1; i < chunks.length; i++) {
        var chunk = chunks[i];
        if (chunk.length > 9000) chunk = chunk.slice(0, 9000);
        var m = /href="https:\/\/thisav2\.com\/(?:dm\d+\/)?cn\/([a-z0-9][a-z0-9-]*)"[^>]*alt="\1"/i.exec(chunk);
        var slug = m ? m[1].toLowerCase() : '';
        if (!slug) {
            var cm0 = /data-src="https:\/\/[a-z0-9.-]*surrit\.com\/([a-z0-9][a-z0-9_-]*)\/cover-t\.jpg"/i.exec(chunk);
            if (cm0) slug = cm0[1].toLowerCase();
        }
        if (!slug || !validSlug(slug) || seen[slug]) continue;
        seen[slug] = 1;
        var coverM = /data-src="(https?:\/\/[^"]+\/cover-t\.jpg)"/i.exec(chunk);
        var cover = coverM ? coverM[1] : ('https://d.surrit.com/' + encodeURIComponent(slug) + '/cover-t.jpg');
        var titleM = /class="text-secondary group-hover:text-primary"[^>]*>\s*([\s\S]*?)<\/a>/i.exec(chunk);
        var title = titleM ? stripTags(titleM[1]) : '';
        var imgM = /<img[^>]*data-src="[^"]+"[^>]*>/i.exec(chunk);
        var alt = imgM ? attr(imgM[0], 'alt') : '';
        if (!title) title = alt || slug.toUpperCase();
        var durM = /bottom-1 right-1[^>]*>\s*([0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)\s*</i.exec(chunk);
        var duration = durM ? parseDuration(durM[1]) : 0;
        var prevM = /data-src="(https?:\/\/[^"]+\/preview\.mp4)"/i.exec(chunk);
        var badges = [];
        if (chunk.indexOf('chinese-subtitle') >= 0 || chunk.indexOf('中文字幕') >= 0) badges.push('中文字幕');
        if (chunk.indexOf('uncensored-leak') >= 0 || chunk.indexOf('无码流出') >= 0) badges.push('无码流出');
        var extra = { page_url: itemUrl(slug), duration_sec: duration, vid: slug, episode_id: slug };
        if (prevM) extra.preview = prevM[1];
        else extra.preview = 'https://d.surrit.com/' + encodeURIComponent(slug) + '/preview.mp4';
        var it = {
            source: SOURCE_ID, id: slug, item_id: slug, type: 'video',
            title: title, cover: cover, description: alt || '', episode_count: 1,
            badges: badges, tags: [], extra: extra
        };
        out.push(it);
    }
    return out;
}

function parseDuration(text) {
    var p = String(text || '').split(':'), n = 0, i;
    for (i = 0; i < p.length; i++) {
        var v = parseInt(p[i], 10);
        if (!isFinite(v) || v < 0) return 0;
        n = n * 60 + v;
    }
    return n;
}

function maxPage(html, current) {
    var re = /[?&]page=(\d+)/g, m, best = current, guard = 0;
    while ((m = re.exec(html)) && guard++ < 200) {
        var n = parseInt(m[1], 10);
        if (isFinite(n) && n > best && n < 100000) best = n;
    }
    return best;
}

function makeListPage(html, cursor) {
    var page = clampInt(cursor, 1, 100000, 1);
    var items = parseCards(html);
    var last = maxPage(html, page);
    var more = last > page && items.length > 0;
    var data = { items: items, has_more: more };
    if (more) {
        data.next_cursor = String(page + 1);
    }
    data.total = items.length;
    return data;
}

function listUrl(path, page) {
    var u = ORIGIN + path;
    if (page > 1) u += '?page=' + page;
    return u;
}

function listIssue(state) {
    return getStep(state, listUrl(state.path, state.page), headerMap());
}
function listResume(state, res) {
    if (res.status !== 200) return fail('upstream', 'ThisAV list HTTP ' + res.status);
    return ok(makeListPage(res.body, String(state.page)));
}
function startList(path, cursor) {
    var page = clampInt(cursor, 1, 100000, 1);
    return listIssue({ op: 'list', path: path, page: page, cursor: cursor });
}

/* ---------------------------------------------------------- detail parsing */

function metaContent(html, prop) {
    var re = new RegExp('<meta[^>]+property="' + prop.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '"[^>]+content="([^"]*)"', 'i');
    var m = re.exec(html);
    if (!m) {
        var re2 = new RegExp('<meta[^>]+content="([^"]*)"[^>]+property="' + prop.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '"', 'i');
        m = re2.exec(html);
    }
    return m ? decodeEntities(m[1]) : '';
}
function metaContents(html, prop) {
    var out = [], re = new RegExp('<meta[^>]+property="' + prop.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '"[^>]+content="([^"]*)"', 'gi'), m;
    while ((m = re.exec(html))) out.push(decodeEntities(m[1]));
    return out;
}
function infoSpan(html, label) {
    var re = new RegExp('<span>\\s*' + label + '\\s*:\\s*</span>([\\s\\S]*?)(?:</div>|</p>)', 'i');
    var m = re.exec(html);
    if (!m) return '';
    var m2 = /<span[^>]*class="font-medium"[^>]*>([\s\S]*?)<\/span>/i.exec(m[1]);
    return trim(m2 ? stripTags(m2[1]) : stripTags(m[1].replace(/<a\b[\s\S]*?<\/a>/ig, ' ')));
}
function infoLinks(html, label) {
    var out = [], re = new RegExp('<span>\\s*' + label + '\\s*:\\s*</span>([\\s\\S]*?)(?:</div>|</p>)', 'i');
    var m = re.exec(html);
    if (!m) return out;
    var part = m[1], re2 = /<a[^>]*href="([^"]+)"[^>]*>([\s\S]*?)<\/a>/ig, a;
    while ((a = re2.exec(part))) {
        var name = stripTags(a[2]);
        if (!name) continue;
        var href = decodeEntities(a[1]);
        if (href.indexOf('http') !== 0) href = ORIGIN + (href.charAt(0) === '/' ? '' : '/') + href;
        out.push({ name: name, url: href });
    }
    return out;
}

function parseDetail(html, slug, pageUrl) {
    var h1m = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(html);
    var h1 = h1m ? stripTags(h1m[1]) : '';
    var ogTitle = metaContent(html, 'og:title');
    var title = h1 || ogTitle || slug.toUpperCase();
    var cover = metaContent(html, 'og:image');
    if (!cover) {
        var cm = /<link[^>]+rel="preload"[^>]+as="image"[^>]+href="([^"]+)"/i.exec(html);
        if (cm) cover = decodeEntities(cm[1]);
    }
    if (!cover) cover = 'https://d.surrit.com/' + encodeURIComponent(slug) + '/cover-n.jpg';
    var jpTitle = infoSpan(html, '标题');
    var dvdId = infoSpan(html, '番号') || slug.toUpperCase();
    var release = metaContent(html, 'og:video:release_date') || infoSpan(html, '发行日期');
    var duration = parseInt(metaContent(html, 'og:video:duration'), 10);
    if (!isFinite(duration) || duration <= 0) duration = 0;
    var actresses = infoLinks(html, '女优');
    var genres = infoLinks(html, '类型');
    var tagNames = [], i;
    for (i = 0; i < genres.length; i++) {
        if (genres[i].name && tagNames.indexOf(genres[i].name) < 0) tagNames.push(genres[i].name);
    }
    var makerM = /<span>\s*发行商\s*:\s*<\/span>\s*<a[^>]*>([\s\S]*?)<\/a>/i.exec(html);
    var maker = makerM ? stripTags(makerM[1]) : '';
    var directorM = /<span>\s*导演\s*:\s*<\/span>\s*<a[^>]*>([\s\S]*?)<\/a>/i.exec(html);
    var director = directorM ? stripTags(directorM[1]) : '';
    var badges = [];
    if (html.indexOf('chinese-subtitle') >= 0 || html.indexOf('chinese-subtitle.vtt') >= 0) badges.push('中文字幕');
    if (html.indexOf('uncensored-leak') >= 0) badges.push('无码流出');
    var subtitle = '';
    var subM = /https?:\/\/[a-z0-9.-]*surrit\.com\/[a-z0-9-]+\/chinese-subtitle\.vtt/i.exec(html);
    if (subM) subtitle = subM[0];
    var preview = 'https://d.surrit.com/' + encodeURIComponent(slug) + '/preview.mp4';
    var actorNames = [], actorPaths = [];
    for (i = 0; i < actresses.length; i++) {
        actorNames.push(actresses[i].name);
        var pm = /\/actresses\/(.+)$/i.exec(actresses[i].url);
        if (pm) actorPaths.push({ name: actresses[i].name, path: '/actresses/' + pm[1], url: actresses[i].url });
    }
    if (!actorNames.length) {
        var oga = metaContents(html, 'og:video:actor');
        if (oga.length) {
            var parts = oga[0].split(/[,，]/);
            for (i = 0; i < parts.length; i++) if (trim(parts[i])) actorNames.push(trim(parts[i]));
        }
    }
    var previewUrl = 'https://d.surrit.com/' + encodeURIComponent(slug) + '/preview.mp4';
    var extra = {
        dvd_id: dvdId, release_date: release, duration_sec: duration,
        page_url: pageUrl || itemUrl(slug), cover_large: cover, backdrop: cover,
        preview: previewUrl, vid: slug, episode_id: slug,
        genres: tagNames, actors: actorNames,
        actresses: actorPaths, maker: maker, director: director
    };
    if (subtitle) extra.subtitle_url = subtitle;
    if (jpTitle) extra.original_title = jpTitle;
    return {
        source: SOURCE_ID, id: slug, item_id: slug, type: 'video',
        title: title, cover: cover, description: jpTitle || '', episode_count: 1,
        updated_at: release || '', badges: badges, tags: tagNames, extra: extra
    };
}

function parsePageInfoFields(html) {
    var dvdId = infoSpan(html, '番号');
    var duration = parseInt(metaContent(html, 'og:video:duration'), 10);
    if (!isFinite(duration) || duration <= 0) duration = 0;
    var release = metaContent(html, 'og:video:release_date');
    return { dvdId: dvdId, duration: duration, release: release };
}

function decodeQuotedArray(text, start, end) {
    var out = [], i = start;
    while (i < end) {
        var ch = text.charAt(i);
        if (ch !== '"') { i++; continue; }
        var j = i + 1, raw = '"';
        while (j < end) {
            var c = text.charAt(j);
            raw += c;
            if (c === '\\' && j + 1 < end) {
                raw += text.charAt(j + 1);
                j += 2;
                continue;
            }
            j++;
            if (c === '"') break;
        }
        try {
            var value = JSON.parse(raw);
            if (typeof value === 'string' && /^https:\/\//i.test(value)) out.push(value);
        } catch (e) {}
        i = j;
    }
    return out;
}

function parseThumbs(html, duration) {
    var idx = String(html || '').indexOf('thumbnail:');
    if (idx < 0) return null;
    var head = String(html).slice(idx, idx + 1200);
    var enabledM = /enabled:\s*(true|false)/i.exec(head);
    if (enabledM && enabledM[1].toLowerCase() === 'false') return null;
    var picM = /pic_num:\s*(\d+)/.exec(head);
    var wM = /\bwidth:\s*(\d+)/.exec(head);
    var hM = /\bheight:\s*(\d+)/.exec(head);
    var colM = /\bcol:\s*(\d+)/.exec(head);
    var rowM = /\brow:\s*(\d+)/.exec(head);
    var urlsIdx = String(html).indexOf('urls:', idx);
    if (urlsIdx < 0 || urlsIdx > idx + 400000) return null;
    var open = String(html).indexOf('[', urlsIdx);
    if (open < 0) return null;
    var close = String(html).indexOf(']', open);
    if (close < 0 || close - open > 400000) return null;
    var urls = decodeQuotedArray(html, open + 1, close);
    // Only keep the site's own seek sprite CDN sheets.
    var filtered = [], i;
    for (i = 0; i < urls.length && filtered.length < 512; i++) {
        if (/^https:\/\/[a-z0-9.-]*surrit\.com\/[a-z0-9-]+\/seek\/_[0-9]+\.jpg(\?|$)/i.test(urls[i])) filtered.push(urls[i]);
    }
    if (!filtered.length) return null;
    var cols = colM ? parseInt(colM[1], 10) : 6;
    var rows = rowM ? parseInt(rowM[1], 10) : 6;
    var tileW = wM ? parseInt(wM[1], 10) : 300;
    var tileH = hM ? parseInt(hM[1], 10) : 168;
    if (!(cols > 0 && cols <= 64)) cols = 6;
    if (!(rows > 0 && rows <= 64)) rows = 6;
    if (!(tileW > 0 && tileW <= 4096)) tileW = 300;
    if (!(tileH > 0 && tileH <= 4096)) tileH = 168;
    var perSheet = cols * rows;
    var picNum = picM ? parseInt(picM[1], 10) : 0;
    var total = picNum > 0 ? Math.min(picNum, perSheet * filtered.length) : perSheet * filtered.length;
    if (!(total > 0)) return null;
    var interval = duration > 0 ? duration / total : 2;
    if (!(interval > 0) || !isFinite(interval)) interval = 2;
    return {
        url: filtered[0], urls: filtered, cols: cols, rows: rows, count: total,
        tile_width: tileW, tile_height: tileH, interval_sec: interval
    };
}

/* ------------------------------------------------------- player source data */

function jsUnescapeString(s) {
    return String(s || '').replace(/\\(x[0-9a-fA-F]{2}|u[0-9a-fA-F]{4}|['"\\\/bfnrt])/g, function (m, c) {
        if (c.charAt(0) === 'x') return String.fromCharCode(parseInt(c.slice(1), 16));
        if (c.charAt(0) === 'u') return String.fromCharCode(parseInt(c.slice(1), 16));
        switch (c) {
            case 'n': return '\n';
            case 'r': return '\r';
            case 't': return '\t';
            case 'b': return '\b';
            case 'f': return '\f';
            default: return c;
        }
    });
}
function packerToken(n, base) {
    var digits = '0123456789abcdefghijklmnopqrstuvwxyz';
    if (n < base) return digits.charAt(n);
    return packerToken(Math.floor(n / base), base) + digits.charAt(n % base);
}
function unpackPacker(p, a, c, kText) {
    var k = jsUnescapeString(kText).split('|');
    p = jsUnescapeString(p);
    var map = {}, i;
    for (i = 0; i < c; i++) {
        var token = packerToken(i, a);
        map[token] = has(k, i) && k[i] ? k[i] : token;
    }
    var tokens = [];
    for (var t in map) if (has(map, t)) tokens.push(t);
    tokens.sort(function (x, y) { return y.length - x.length; });
    for (i = 0; i < tokens.length; i++) {
        var tok = tokens[i];
        if (!/^[0-9a-zA-Z]+$/.test(tok)) continue;
        p = p.replace(new RegExp('\\b' + tok + '\\b', 'g'), map[tok]);
    }
    return p;
}
function decodePackedSources(html) {
    var out = {}, h = String(html || '');
    var re = /eval\(function\(p,a,c,k,e,d\)\{[\s\S]*?\}\('((?:[^'\\]|\\.)*)',\s*(\d+),\s*(\d+),\s*'((?:[^'\\]|\\.)*)'\.split\('\|'\),\s*0,\s*\{\}\)\)/g;
    var m, guard = 0;
    while ((m = re.exec(h)) && guard++ < 8) {
        var decoded = '';
        try {
            decoded = unpackPacker(m[1], parseInt(m[2], 10) || 17, parseInt(m[3], 10) || 0, m[4]);
        } catch (e) {
            continue;
        }
        collectSourceVars(decoded, out);
    }
    // Some pages include the variables plainly next to a packed block.
    collectSourceVars(h, out);
    return out;
}
function collectSourceVars(text, out) {
    var re = /([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*'((?:[^'\\]|\\.)*)'/g, m, guard = 0;
    while ((m = re.exec(text)) && guard++ < 200) {
        var key = m[1], value = jsUnescapeString(m[2]);
        if (/^source/i.test(key) && /^https?:\/\//i.test(value) && /\.m3u8(\?|$)/i.test(value)) {
            out[key] = value;
        }
    }
    var re2 = /([A-Za-z_$][A-Za-z0-9_$]*)\s*=\s*"((?:[^"\\]|\\.)*)"/g;
    while ((m = re2.exec(text)) && guard++ < 200) {
        var key2 = m[1], value2 = jsUnescapeString(m[2]);
        if (/^source/i.test(key2) && /^https?:\/\//i.test(value2) && /\.m3u8(\?|$)/i.test(value2)) {
            out[key2] = value2;
        }
    }
}
function resolveUrl(base, rel) {
    if (/^https?:\/\//i.test(rel)) return rel;
    var m = /^(https?:\/\/[^/]+)(.*)$/i.exec(base);
    if (!m) return rel;
    if (rel.charAt(0) === '/') return m[1] + rel;
    var path = m[2].replace(/[?#].*$/, '');
    path = path.replace(/\/[^/]*$/, '/');
    return m[1] + path + rel;
}
function parseMasterPlaylist(body, masterUrl) {
    var lines = String(body || '').split(/\r?\n/), out = [], pending = null, i;
    for (i = 0; i < lines.length; i++) {
        var line = trim(lines[i]);
        if (!line) continue;
        if (line.indexOf('#EXT-X-STREAM-INF:') === 0) {
            var rm = /RESOLUTION=(\d+)x(\d+)/i.exec(line);
            var bm = /BANDWIDTH=(\d+)/i.exec(line);
            pending = {
                width: rm ? parseInt(rm[1], 10) : 0,
                height: rm ? parseInt(rm[2], 10) : 0,
                bandwidth: bm ? parseInt(bm[1], 10) : 0
            };
            continue;
        }
        if (line.charAt(0) === '#') continue;
        if (pending) {
            var url = resolveUrl(masterUrl, line);
            if (/^https?:\/\//i.test(url)) {
                var height = pending.height || 0;
                var quality = height > 0 ? (height + 'p') : 'auto';
                out.push({
                    quality: quality, url: url, width: pending.width || (height ? Math.round(height * 16 / 9) : 0),
                    height: height, bandwidth: pending.bandwidth || 0
                });
            }
            pending = null;
        }
    }
    return out;
}
function directStreams(sources) {
    var out = [], seen = {}, i;
    var keys = ['source1280', 'source842', 'source'];
    for (i = 0; i < keys.length; i++) {
        var k = keys[i], url = sources[k];
        if (!url || seen[url]) continue;
        seen[url] = 1;
        var qm = /\/(\d{3,4})p\//i.exec(url);
        var height = qm ? parseInt(qm[1], 10) : (k === 'source1280' ? 1080 : (k === 'source842' ? 720 : 0));
        var quality = height ? (height + 'p') : 'auto';
        out.push({
            quality: quality, url: url,
            width: height ? Math.round(height * 16 / 9) : 0, height: height, bandwidth: 0
        });
    }
    return out;
}
function masterUrlOf(sources) {
    var candidates = ['source', 'playlist'];
    for (var i = 0; i < candidates.length; i++) {
        var u = sources[candidates[i]];
        if (u && /\/playlist\.m3u8(\?|$)/i.test(u)) return u;
    }
    return '';
}

function buildPlayPlan(state, variants) {
    var streams = [], seen = {}, i;
    for (i = 0; i < variants.length; i++) {
        var v = variants[i];
        if (!v || !v.url || !/^https?:\/\//i.test(v.url)) continue;
        var height = parseInt(v.height, 10) || 0;
        var width = parseInt(v.width, 10) || (height ? Math.round(height * 16 / 9) : 0);
        var quality = txt(v.quality) || (height ? height + 'p' : 'auto');
        var id = 'hls-' + (height || quality);
        if (seen[id]) continue;
        seen[id] = 1;
        streams.push({
            id: id, protocol: 'hls', container: 'hls', codec: 'h264',
            mime_type: 'application/vnd.apple.mpegurl', url: v.url,
            quality: quality, width: width || 1280, height: height || 720,
            decryption: { location: 'none', scheme: 'none', required: false }
        });
    }
    streams.sort(function (a, b) { return b.height - a.height; });
    if (!streams.length) return fail('unsupported', 'ThisAV has no playable HLS stream');
    var duration = state.duration > 0 ? state.duration : 0;
    var plan = {
        source: SOURCE_ID, item_id: state.itemId, episode_id: state.itemId,
        expires_at: nowSec() + 6 * 3600,
        duration_ms: duration * 1000,
        decryption: { location: 'none', scheme: 'none', required: false },
        streams: streams, next_episode_id: ''
    };
    if (state.thumbs) plan.extra = { thumbs: state.thumbs };
    return ok(plan);
}

function playResume(state, res) {
    if (state.stage === 'detail') {
        if (res.status !== 200) return fail('not_found', 'ThisAV video HTTP ' + res.status);
        var html = res.body;
        var titleM = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(html);
        if (!titleM || html.indexOf('m3u8') < 0) {
            if (html.indexOf('m3u8') < 0 && html.indexOf('player') < 0) {
                return fail('not_found', 'ThisAV video page is invalid');
            }
        }
        var sources = decodePackedSources(html);
        state.sources = sources;
        var info = parsePageInfoFields(html);
        state.duration = info.duration;
        var thumbs = parseThumbs(html, info.duration);
        if (thumbs) state.thumbs = thumbs;
        var master = masterUrlOf(sources);
        if (master) {
            state.stage = 'master';
            state.masterUrl = master;
            return getStep(state, master, mediaHeaders());
        }
        state.stage = 'done';
        return buildPlayPlan(state, directStreams(sources));
    }
    if (state.stage === 'master') {
        if (res.status === 200 && res.body) {
            var variants = parseMasterPlaylist(res.body, state.masterUrl);
            if (variants.length) return buildPlayPlan(state, variants);
        }
        // Master unavailable: fall back to the per-quality URLs from the page.
        return buildPlayPlan(state, directStreams(state.sources || {}));
    }
    return fail('bad_request', 'invalid play state');
}

/* --------------------------------------------------------------- operations */

function startInner(operation, args) {
    if (!isObj(args)) return fail('bad_request', 'invalid operation arguments');
    if (operation === 'feed') {
        var channel = trim(txt(args.channel)).toLowerCase();
        var path = has(LISTS, channel) ? LISTS[channel] : LISTS[''];
        var cursor = trim(txt(args.cursor));
        return startList(path, cursor);
    }
    if (operation === 'new') {
        return startList(LISTS['new'], trim(txt(args.cursor)));
    }
    if (operation === 'category') {
        var params = isObj(args.params) ? args.params : {};
        var tag = trim(txt(args.tag) || txt(params.tag) || txt(params.tags) || txt(params.type)).toLowerCase();
        var cpath = has(LISTS, tag) ? LISTS[tag] : LISTS[''];
        return startList(cpath, trim(txt(args.cursor)));
    }
    if (operation === 'category_meta') {
        return ok({ groups: [] });
    }
    if (operation === 'rank_meta') {
        var groups = [{
            key: 'type', title: '榜单', multi: false, options: [
                { id: 'today', label: '今日热门' },
                { id: 'weekly', label: '本周热门' },
                { id: 'monthly', label: '本月热门' },
                { id: 'new', label: '最近更新' },
                { id: 'sub', label: '中文字幕' },
                { id: 'leak', label: '无码流出' }
            ]
        }];
        return ok({ groups: groups, defaults: { type: 'today' } });
    }
    if (operation === 'rank') {
        var rtype = trim(txt(args.type) || txt(args.sub) || 'today').toLowerCase();
        var rpath = has(LISTS, rtype) ? LISTS[rtype] : LISTS['today'];
        return startList(rpath, trim(txt(args.cursor)));
    }
    if (operation === 'search') {
        var q = trim(txt(args.q));
        if (!q) return fail('bad_request', 'search query is required');
        if (q.length > 200) q = q.slice(0, 200);
        var page = clampInt(args.cursor, 1, 100000, 1);
        var url = ORIGIN + '/cn/search/' + encodeURIComponent(q.replace(/\\/g, ''));
        if (page > 1) url += '?page=' + page;
        return getStep({ op: 'list', path: url, page: page, cursor: trim(txt(args.cursor)) }, url, headerMap());
    }
    if (operation === 'hero') {
        return getStep({ op: 'hero', path: LISTS[''], page: 1 }, listUrl(LISTS[''], 1), headerMap());
    }
    if (operation === 'detail') {
        var did = normalizeSlug(args.item_id || args.id);
        if (!did) return fail('bad_request', 'invalid item_id');
        return getStep({ op: 'detail', itemId: did }, itemUrl(did), headerMap());
    }
    if (operation === 'episodes') {
        var eid = normalizeSlug(args.item_id || args.id);
        if (!eid) return fail('bad_request', 'invalid item_id');
        var cached = cache.detail[eid];
        if (cached && cached.duration) {
            return ok(episodeResult(eid, cached.duration));
        }
        return getStep({ op: 'episodes', itemId: eid }, itemUrl(eid), headerMap());
    }
    if (operation === 'play') {
        var pid = normalizeSlug(args.item_id || args.id);
        if (!pid) return fail('bad_request', 'invalid item_id');
        var epid = normalizeSlug(args.episode_id) || pid;
        if (epid !== pid) epid = pid;
        if (args.preview) return ok(previewPlan(pid, epid));
        return getStep({
            op: 'play', stage: 'detail', itemId: pid, episodeId: epid,
            quality: trim(txt(args.quality)), maxHeight: clampInt(args.max_height, 0, 100000, 0)
        }, itemUrl(pid), headerMap());
    }
    return fail('unsupported', 'operation is not supported');
}

function previewPlan(itemId, episodeId) {
    var url = 'https://d.surrit.com/' + encodeURIComponent(itemId) + '/preview.mp4';
    return {
        source: SOURCE_ID, item_id: itemId, episode_id: episodeId,
        expires_at: nowSec() + 6 * 3600,
        duration_ms: 0,
        decryption: { location: 'none', scheme: 'none', required: false },
        streams: [{
            id: 'preview', protocol: 'http', container: 'mp4', codec: 'h264',
            mime_type: 'video/mp4', url: url, quality: 'preview',
            width: 320, height: 180,
            decryption: { location: 'none', scheme: 'none', required: false }
        }],
        next_episode_id: '',
        extra: { preview: true }
    };
}

function episodeResult(slug, duration) {
    return {
        item_id: slug, has_more: false,
        items: [{
            id: slug, episode_id: slug, index: 1, title: '正片',
            duration_sec: duration > 0 ? duration : 0
        }],
        total: 1
    };
}

function rememberDetail(slug, item) {
    if (!slug || !item) return;
    if (!cache.detail[slug]) {
        cache.order.push(slug);
        if (cache.order.length > MAX_CACHE) {
            var old = cache.order.shift();
            delete cache.detail[old];
        }
    }
    cache.detail[slug] = item;
}

function resumeInner(state, response) {
    if (!isObj(state) || !isObj(response)) return fail('bad_request', 'invalid step state');
    var res = response;
    var st = state;
    if (st.op === 'list') {
        if (res.status !== 200) return fail('upstream', 'ThisAV HTTP ' + res.status);
        return ok(makeListPage(res.body, String(st.page)));
    }
    if (st.op === 'hero') {
        if (res.status !== 200) return fail('upstream', 'ThisAV HTTP ' + res.status);
        var hitems = parseCards(res.body).slice(0, 10);
        return ok({ items: hitems, has_more: false, total: hitems.length });
    }
    if (st.op === 'detail') {
        if (res.status !== 200) return fail('not_found', 'ThisAV video HTTP ' + res.status);
        if (!/<h1[^>]*>[\s\S]*?<\/h1>/i.test(res.body)) return fail('not_found', 'ThisAV video not found');
        var item = parseDetail(res.body, st.itemId, itemUrl(st.itemId));
        rememberDetail(st.itemId, item);
        return ok(item);
    }
    if (st.op === 'episodes') {
        if (res.status !== 200) return fail('not_found', 'ThisAV video HTTP ' + res.status);
        var info = parsePageInfoFields(res.body);
        rememberDetail(st.itemId, { duration: info.duration });
        return ok(episodeResult(st.itemId, info.duration));
    }
    if (st.op === 'play') {
        return playResume(st, res);
    }
    return fail('bad_request', 'unknown operation state');
}

return {
    manifest: {
        id: SOURCE_ID, name: 'ThisAv2', protocol: '2', version: '1.0.0',
        ech: { enabled: true, domains: ['thisav2.com'] },
        ui: {
            default_page: 'home.feed',
            home_tabs: [
                { key: 'new', title: '最新', channel: '' },
                { key: 'today', title: '今日热门', channel: 'today' },
                { key: 'weekly', title: '本周热门', channel: 'weekly' },
                { key: 'monthly', title: '本月热门', channel: 'monthly' },
                { key: 'sub', title: '中文字幕', channel: 'sub' }
            ]
        },
        capabilities: [
            'feed', 'hero', 'search', 'detail', 'episodes', 'play',
            'rank', 'rank_meta', 'new', 'category', 'category_meta'
        ]
    },
    start: startInner,
    resume: resumeInner
};
}());
