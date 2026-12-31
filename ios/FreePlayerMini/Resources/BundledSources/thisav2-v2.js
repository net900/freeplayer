/* ThisAV SourceProtocol V2 source: catalog, JS-defined pages and HLS playback.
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
    'vr': '/dm2093/cn/genres/VR'
};
var RESERVED = {
    'actresses': 1, 'actors': 1, 'genres': 1, 'makers': 1, 'directors': 1, 'labels': 1,
    'saved': 1, 'playlists': 1, 'history': 1, 'search': 1, 'new': 1, 'release': 1,
    'today-hot': 1, 'weekly-hot': 1, 'monthly-hot': 1, 'chinese-subtitle': 1,
    'uncensored-leak': 1, 'klive': 1, 'clive': 1, 'ranking': 1, 'legacy': 1
};
var META_LABELS = {
    '发行日期': 1, '番号': 1, '标题': 1, '女优': 1, '男优': 1, '类型': 1,
    '系列': 1, '发行商': 1, '导演': 1, '标籤': 1, '标签': 1, '时长': 1, '片长': 1
};
var CARD_BADGES = {
    '中文字幕': { bg: '#b91c1c', fg: '#ffffff' },
    '英文字幕': { bg: '#a16207', fg: '#ffffff' },
    '无码影片': { bg: '#1d4ed8', fg: '#ffffff' },
    '无码流出': { bg: '#1d4ed8', fg: '#ffffff' }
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

/* ------------------------------------------------------- URL / page helpers */

function normalizeHref(raw) {
    var h = trim(decodeEntities(raw));
    if (!h) return '';
    if (h.indexOf(ORIGIN) === 0) h = h.slice(ORIGIN.length) || '/';
    else if (/^https?:\/\//i.test(h)) return '';
    if (h.charAt(0) !== '/') h = '/' + h;
    h = h.replace(/#.*$/, '');
    return h;
}
function appendPage(href, page) {
    var n = clampInt(page, 1, 100000, 1);
    if (n <= 1) return href;
    if (/[?&]page=\d+/.test(href)) {
        return href.replace(/([?&])page=\d+/, '$1page=' + n);
    }
    return href + (href.indexOf('?') >= 0 ? '&' : '?') + 'page=' + n;
}
function queryParam(href, name) {
    var m = new RegExp('[?&]' + name + '=([^&#]*)', 'i').exec(href || '');
    if (!m) return '';
    try { return decodeURIComponent(m[1].replace(/\+/g, ' ')); } catch (e) { return m[1]; }
}
function urlWithQuery(baseHref, page, sort, filter, filterSet, extras) {
    var qi = baseHref.indexOf('?');
    var path = qi >= 0 ? baseHref.slice(0, qi) : baseHref;
    var q = qi >= 0 ? baseHref.slice(qi + 1) : '';
    var parts = q ? q.split('&') : [];
    var out = [], i;
    var extraKeys = { height: 1, cup: 1, age: 1, debut: 1 };
    for (i = 0; i < parts.length; i++) {
        if (!parts[i]) continue;
        var key = parts[i].split('=')[0];
        if (key === 'page') continue;
        if (key === 'sort' && sort) continue;
        if (key === 'filters' && filterSet) continue;
        if (extraKeys[key]) continue;
        out.push(parts[i]);
    }
    if (sort) out.push('sort=' + encodeURIComponent(sort));
    if (filterSet && filter) out.push('filters=' + encodeURIComponent(filter));
    if (extras) {
        var ek = ['debut', 'age', 'height', 'cup'];
        for (i = 0; i < ek.length; i++) {
            var ev = trim(txt(extras[ek[i]]));
            if (ev) out.push(ek[i] + '=' + encodeURIComponent(ev));
        }
    }
    var n = clampInt(page, 1, 100000, 1);
    if (n > 1) out.push('page=' + n);
    return path + (out.length ? '?' + out.join('&') : '');
}
function totalPagesFromHtml(html, current) {
    var page = clampInt(current, 1, 100000, 1);
    var best = maxPage(html, page);
    var m = /name="page"[\s\S]{0,1200}?\/\s*(\d+)\s*<\//i.exec(html || '');
    if (m) {
        var n = parseInt(m[1], 10);
        if (isFinite(n) && n > best && n < 100000) best = n;
    }
    if (best < page) best = page;
    return best;
}
function labelFromSpan(html, label) {
    var re = new RegExp('<span>\\s*' + label + '\\s*[:：]\\s*([^<]+?)\\s*</span>', 'i');
    var m = re.exec(html || '');
    return m ? stripTags(m[1]) : '';
}
function parseSortFilterOptions(html) {
    var h = String(html || '');
    var idxF = h.indexOf('<span>过滤:');
    if (idxF < 0) idxF = h.indexOf('<span>过滤：');
    var idxS = h.indexOf('<span>排序:');
    if (idxS < 0) idxS = h.indexOf('<span>排序：');
    function collect(region, param) {
        var out = [], seen = {};
        var re = /<a\s[^>]*href="([^"]*)"[^>]*>([\s\S]*?)<\/a>/ig, m, guard = 0;
        while ((m = re.exec(region)) && guard++ < 1200) {
            var href = normalizeHref(m[1]);
            if (!href) continue;
            var value = queryParam(href, param);
            if (!value || seen[value]) continue;
            var name = stripTags(m[2]);
            if (!name || name.length > 30) continue;
            seen[value] = 1;
            out.push({ id: value, title: name });
        }
        return out;
    }
    var sorts = [], filters = [];
    if (idxS >= 0) {
        var endS = h.indexOf('<nav', idxS);
        if (endS < 0) endS = Math.min(h.length, idxS + 12000);
        sorts = collect(h.slice(idxS, endS), 'sort');
    }
    if (idxF >= 0) {
        var endF = (idxS > idxF) ? idxS : Math.min(h.length, idxF + 12000);
        filters = collect(h.slice(idxF, endF), 'filters');
    }
    if (filters.length && filters[0].id !== '') filters.unshift({ id: '', title: '所有' });
    return { sorts: sorts, filters: filters };
}
function pickOptionId(options, label) {
    if (!label) return '';
    for (var i = 0; i < options.length; i++) {
        if (options[i].title === label) return options[i].id;
    }
    return '';
}
function pageQueryState(args, params) {
    return {
        sortArg: trim(txt(args.sort) || txt(params.sort)),
        filterSet: has(args, 'filter') || has(args, 'filters') || has(params, 'filter') || has(params, 'filters'),
        filterArg: trim(txt(args.filter) || txt(args.filters) || txt(params.filter) || txt(params.filters))
    };
}
function pageFilterExtras(args, params) {
    var out = {}, keys = ['debut', 'age', 'height', 'cup'], i;
    for (i = 0; i < keys.length; i++) {
        var value = trim(txt(args[keys[i]]) || txt(params[keys[i]]));
        if (value) out[keys[i]] = value;
    }
    return out;
}
function parseActressFilterGroups(html, extras) {
    var selects = {};
    var re = /<select\s+x-model="([^"]+)"[\s\S]*?<\/select>/ig, m, guard = 0;
    while ((m = re.exec(html || '')) && guard++ < 12) {
        var key = trim(m[1]);
        var opts = [], ore = /<option\s+value="([^"]*)"[^>]*>([\s\S]*?)<\/option>/ig, o, og = 0;
        while ((o = ore.exec(m[0])) && og++ < 200) {
            var id = trim(decodeEntities(o[1]));
            var title = stripTags(o[2]);
            if (!id) title = '不限';
            if (title) opts.push({ id: id, title: title });
        }
        if (opts.length) selects[key] = opts;
    }
    var defs = [
        { key: 'debut', title: '出道年份' },
        { key: 'age', title: '年龄' },
        { key: 'height', title: '身高' },
        { key: 'cup', title: '罩杯' }
    ];
    var groups = [], i;
    for (i = 0; i < defs.length; i++) {
        var opts = selects[defs[i].key];
        if (!opts || !opts.length) continue;
        groups.push({
            key: defs[i].key,
            title: defs[i].title,
            active: trim(txt(extras ? extras[defs[i].key] : '')),
            options: opts
        });
    }
    return groups;
}
function uiPageStep(state, href, sortArg, filterArg, filterSet) {
    var url = ORIGIN + urlWithQuery(href, state.pageNum, sortArg, filterArg, filterSet, state.extras || {});
    return getStep(state, url, headerMap());
}
function uiPageFilterMeta(html, state, sf) {
    var activeSort = state.sortArg || pickOptionId(sf.sorts, labelFromSpan(html, '排序'));
    var activeFilter = state.filterSet ? state.filterArg : pickOptionId(sf.filters, labelFromSpan(html, '过滤'));
    return {
        sorts: sf.sorts,
        filters: sf.filters,
        active_sort: activeSort,
        active_filter: activeFilter
    };
}
function pageTitleFromH1(html, fallback) {
    var m = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(html || '');
    var t = m ? stripTags(m[1]) : '';
    return t || fallback || '';
}
function listTarget(href, title) {
    return { kind: 'page', page: 'list', args: { href: href, title: title || '' } };
}
function searchTarget(q, title) {
    return { kind: 'page', page: 'list', args: { href: '/cn/search/' + encodeURIComponent(q), title: title || q } };
}

/* ----------------------------------------------------------- list parsing */

function cardBadges(chunk) {
    var out = [], seen = {}, i;
    var re = /<span[^>]*>\s*(中文字幕|英文字幕|无码影片|无码流出)\s*<\/span>/ig, m, guard = 0;
    while ((m = re.exec(chunk)) && guard++ < 20) {
        var label = m[1];
        if (!seen[label]) { seen[label] = 1; out.push(label); }
    }
    if (!seen['中文字幕'] && (chunk.indexOf('chinese-subtitle') >= 0 || chunk.indexOf('/dm278/') >= 0)) {
        seen['中文字幕'] = 1; out.push('中文字幕');
    }
    if (!seen['无码影片'] && !seen['无码流出'] &&
        (chunk.indexOf('uncensored-leak') >= 0 || chunk.indexOf('/dm817/') >= 0)) {
        seen['无码影片'] = 1; out.push('无码影片');
    }
    return out;
}

function parseCards(html) {
    var chunks = String(html || '').split('class="thumbnail group"');
    var out = [], seen = {}, i;
    for (i = 1; i < chunks.length; i++) {
        var chunk = chunks[i];
        if (chunk.length > 9000) chunk = chunk.slice(0, 9000);
        var m = /href="https:\/\/thisav2\.com\/(?:dm\d+\/)?cn\/([a-z0-9][a-z0-9_-]*)"[^>]*alt="\1"/i.exec(chunk);
        var slug = m ? m[1].toLowerCase() : '';
        if (!slug) {
            var cm0 = /data-src="https:\/\/[a-z0-9.-]*surrit\.com\/([a-z0-9][a-z0-9_-]*)\/cover-t\.jpg"/i.exec(chunk);
            if (cm0) slug = cm0[1].toLowerCase();
        }
        if (!slug || !validSlug(slug) || seen[slug]) continue;
        seen[slug] = 1;
        var coverT = 'https://d.surrit.com/' + encodeURIComponent(slug) + '/cover-t.jpg';
        var coverM = /data-src="(https?:\/\/[^"]+\/cover-t\.jpg)"/i.exec(chunk);
        if (coverM) coverT = coverM[1];
        var cover = coverT.replace(/\/cover-t\.jpg(\?|$)/i, '/cover-n.jpg$1');
        var titleM = /class="text-secondary group-hover:text-primary"[^>]*>\s*([\s\S]*?)<\/a>/i.exec(chunk);
        var title = titleM ? stripTags(titleM[1]) : '';
        var imgM = /<img[^>]*data-src="[^"]+"[^>]*>/i.exec(chunk);
        var alt = imgM ? attr(imgM[0], 'alt') : '';
        if (!title) title = alt || slug.toUpperCase();
        var durM = /bottom-1 right-1[^>]*>\s*([0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?)\s*</i.exec(chunk);
        if (!durM) durM = /([0-9]{1,2}:[0-9]{2}:[0-9]{2})/.exec(chunk);
        var duration = durM ? parseDuration(durM[1]) : 0;
        var prevM = /data-src="(https?:\/\/[^"]+\/preview\.mp4)"/i.exec(chunk);
        var badges = cardBadges(chunk);
        var extra = {
            page_url: itemUrl(slug), duration_sec: duration, vid: slug, episode_id: slug,
            cover_t: coverT
        };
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
    var re = /[?&](?:amp;)?page=(\d+)/g, m, best = current, guard = 0;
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
    if (more) data.next_cursor = String(page + 1);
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
function startList(path, cursor) {
    var page = clampInt(cursor, 1, 100000, 1);
    return listIssue({ op: 'list', path: path, page: page, cursor: cursor });
}

/* ------------------------------------------------------ data-grid parsing */

function parseTiles(html, segment) {
    var out = [], seen = {};
    var re = new RegExp('<a[^>]*href="([^"]*\\/' + segment + '\\/[^"]+)"[^>]*>\\s*([^<]{1,80}?)\\s*<\\/a>\\s*<p[^>]*>\\s*<a[^>]*>\\s*([0-9][0-9,]*)\\s*条影片\\s*<\\/a>', 'g');
    var m, guard = 0;
    while ((m = re.exec(html || '')) && guard++ < 2500) {
        var href = normalizeHref(m[1]);
        var name = decodeEntities(m[2]);
        name = trim(name.replace(/\s+/g, ' '));
        if (!href || !name || seen[href]) continue;
        seen[href] = 1;
        out.push({
            id: href, title: name,
            subtitle: m[3] + ' 条影片',
            target: listTarget(href, name)
        });
    }
    return out;
}
function parseGenreTiles(html) { return parseTiles(html, 'genres'); }
function parseMakerTiles(html) { return parseTiles(html, 'makers'); }

function parseActressTiles(html) {
    var chunks = String(html || '').split(/<li>/i);
    var out = [], seen = {}, i;
    for (i = 1; i < chunks.length; i++) {
        var chunk = chunks[i];
        if (chunk.length > 8000) chunk = chunk.slice(0, 8000);
        var hrefM = /href="([^"]*\/actresses\/[^"#?]+)"/i.exec(chunk);
        if (!hrefM) continue;
        var href = normalizeHref(hrefM[1]);
        if (!href || /\/actresses\/ranking/i.test(href) || seen[href]) continue;
        var nameM = /<h4[^>]*>([\s\S]*?)<\/h4>/i.exec(chunk);
        var altM = /<img[^>]*alt="([^"]*)"/i.exec(chunk);
        var name = nameM ? stripTags(nameM[1]) : (altM ? decodeEntities(altM[1]) : '');
        if (!name) continue;
        var imgM = /<img[^>]*src="([^"]+)"/i.exec(chunk);
        var image = imgM ? decodeEntities(imgM[1]) : '';
        var countM = /([0-9][0-9,]*)\s*条影片/.exec(chunk);
        var debutM = /([0-9]{4})\s*出道/.exec(chunk);
        var rankM = /第\s*([0-9]+)\s*名/.exec(chunk);
        var sub = [];
        if (countM) sub.push(countM[1] + ' 条影片');
        if (debutM) sub.push(debutM[1] + ' 出道');
        var item = {
            id: href, title: name, image: image,
            subtitle: sub.join(' · '),
            target: listTarget(href, name)
        };
        if (rankM) {
            item.badge = '第 ' + rankM[1] + ' 名';
            item.badge_color = rankM[1] === '1' ? '#ca8a04' : (rankM[1] === '2' ? '#64748b' : (rankM[1] === '3' ? '#b45309' : '#334155'));
        }
        seen[href] = 1;
        out.push(item);
    }
    return out;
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
        out.push({ name: name, url: normalizeHref(a[1]) ? ORIGIN + normalizeHref(a[1]) : decodeEntities(a[1]) });
    }
    return out;
}

function parseMetaFields(html) {
    var rows = [], seenRows = {};
    var re = /<div class="text-secondary[^"]*">\s*<span>\s*([^<]+?)\s*[:：]\s*<\/span>([\s\S]*?)<\/div>/ig, m, guard = 0;
    while ((m = re.exec(html || '')) && guard++ < 80) {
        var label = stripTags(m[1]);
        if (!label || !META_LABELS[label]) continue;
        var content = m[2] || '';
        var values = [], a, are = /<a[^>]*href="([^"]+)"[^>]*>([\s\S]*?)<\/a>/ig, ag = 0;
        while ((a = are.exec(content)) && ag++ < 80) {
            var text = stripTags(a[2]);
            if (!text) continue;
            var href = normalizeHref(a[1]);
            if (href) {
                values.push({ text: text, target: listTarget(href, text) });
            } else {
                values.push({ text: text });
            }
        }
        var plainText = '';
        if (!values.length) {
            var timeM = /<time[^>]*>([\s\S]*?)<\/time>/i.exec(content);
            var spanM = /<span[^>]*class="font-medium"[^>]*>([\s\S]*?)<\/span>/i.exec(content);
            plainText = timeM ? stripTags(timeM[1]) : (spanM ? stripTags(spanM[1]) : stripTags(content));
            if (!plainText) continue;
            var target = null;
            if (label === '发行日期') {
                target = listTarget('/dm635/cn/release?sort=released_at', '发行日期 ' + plainText);
            } else if (label === '番号') {
                target = searchTarget(plainText, plainText);
            } else if (label === '标题') {
                var shortTitle = plainText.length > 40 ? plainText.slice(0, 40) : plainText;
                target = searchTarget(shortTitle, shortTitle);
            }
            if (target) values.push({ text: plainText, target: target });
            else values.push({ text: plainText });
        }
        if (!values.length) continue;
        var key = label + '|' + values[0].text;
        if (seenRows[key]) continue;
        seenRows[key] = 1;
        rows.push({ label: label, values: values });
    }
    return rows;
}

function metaValues(rows, label) {
    var out = [], i, j;
    for (i = 0; i < rows.length; i++) {
        if (rows[i].label !== label) continue;
        for (j = 0; j < rows[i].values.length; j++) out.push(rows[i].values[j]);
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
    if (/\/cover-t\.jpg/i.test(cover)) cover = cover.replace(/\/cover-t\.jpg/i, '/cover-n.jpg');
    var metaFields = parseMetaFields(html);
    var releaseVals = metaValues(metaFields, '发行日期');
    var dvdVals = metaValues(metaFields, '番号');
    var titleVals = metaValues(metaFields, '标题');
    var release = metaContent(html, 'og:video:release_date') || (releaseVals[0] ? releaseVals[0].text : '') || infoSpan(html, '发行日期');
    var dvdId = (dvdVals[0] ? dvdVals[0].text : '') || infoSpan(html, '番号') || slug.toUpperCase();
    var jpTitle = (titleVals[0] ? titleVals[0].text : '') || infoSpan(html, '标题');
    var duration = parseInt(metaContent(html, 'og:video:duration'), 10);
    if (!isFinite(duration) || duration <= 0) duration = 0;

    var i;
    var actVals = metaValues(metaFields, '女优');
    var actorNames = [], actorPaths = [];
    for (i = 0; i < actVals.length; i++) {
        actorNames.push(actVals[i].text);
        var href = actVals[i].target && actVals[i].target.args ? actVals[i].target.args.href : '';
        if (href) actorPaths.push({ name: actVals[i].text, path: href, url: ORIGIN + href });
    }
    var maleVals = metaValues(metaFields, '男优');
    var maleNames = [];
    for (i = 0; i < maleVals.length; i++) maleNames.push(maleVals[i].text);

    var genreVals = metaValues(metaFields, '类型');
    var tagNames = [];
    for (i = 0; i < genreVals.length; i++) {
        if (genreVals[i].text && tagNames.indexOf(genreVals[i].text) < 0) tagNames.push(genreVals[i].text);
    }
    var makerVals = metaValues(metaFields, '发行商');
    var directorVals = metaValues(metaFields, '导演');
    var labelVals = metaValues(metaFields, '标籤');
    var labVals = metaValues(metaFields, '标签');
    if (!labelVals.length) labelVals = labVals;
    var seriesVals = metaValues(metaFields, '系列');
    var maker = makerVals.length ? makerVals[0].text : '';
    var director = directorVals.length ? directorVals[0].text : '';
    var label = labelVals.length ? labelVals[0].text : '';
    var series = seriesVals.length ? seriesVals[0].text : '';
    if (!maker) {
        var makerM = /<span>\s*发行商\s*:\s*<\/span>\s*<a[^>]*>([\s\S]*?)<\/a>/i.exec(html);
        if (makerM) maker = stripTags(makerM[1]);
    }
    if (!director) {
        var directorM = /<span>\s*导演\s*:\s*<\/span>\s*<a[^>]*>([\s\S]*?)<\/a>/i.exec(html);
        if (directorM) director = stripTags(directorM[1]);
    }

    var badges = [];
    if (html.indexOf('chinese-subtitle') >= 0 || html.indexOf('chinese-subtitle.vtt') >= 0 ||
        tagNames.indexOf('中文字幕') >= 0) badges.push('中文字幕');
    if (html.indexOf('uncensored-leak') >= 0 || html.indexOf('无码影片') >= 0) badges.push('无码影片');
    else if (html.indexOf('无码流出') >= 0) badges.push('无码流出');
    var subtitle = '';
    var subM = /https?:\/\/[a-z0-9.-]*surrit\.com\/[a-z0-9-]+\/chinese-subtitle\.vtt/i.exec(html);
    if (subM) subtitle = subM[0];
    var previewUrl = 'https://d.surrit.com/' + encodeURIComponent(slug) + '/preview.mp4';
    if (!actorNames.length) {
        var oga = metaContents(html, 'og:video:actor');
        if (oga.length) {
            var parts = oga[0].split(/[,，]/);
            for (i = 0; i < parts.length; i++) if (trim(parts[i])) actorNames.push(trim(parts[i]));
        }
    }
    var extra = {
        dvd_id: dvdId, release_date: release, duration_sec: duration,
        page_url: pageUrl || itemUrl(slug), cover_large: cover, backdrop: cover,
        preview: previewUrl, vid: slug, episode_id: slug,
        genres: tagNames, actors: actorNames, actresses: actorPaths,
        male_actors: maleNames, maker: maker, director: director,
        label: label, series: series, meta_fields: metaFields
    };
    if (subtitle) extra.subtitle_url = subtitle;
    if (jpTitle) extra.original_title = jpTitle;
    return {
        source: SOURCE_ID, id: slug, item_id: slug, type: 'video',
        title: title, cover: cover, description: jpTitle || '', episode_count: 1,
        updated_at: release || '', badges: badges, tags: tagNames, extra: extra
    };
}

function relatedSeeds(item) {
    var rows = item && item.extra && item.extra.meta_fields ? item.extra.meta_fields : [];
    var out = [], seen = {};
    function addValues(vals, title, limit) {
        var added = 0;
        for (var k = 0; k < vals.length && added < limit; k++) {
            var v = vals[k];
            if (v.text === '中文字幕' || v.text === '高清' || v.text === '4K') continue;
            var href = v.target && v.target.args ? v.target.args.href : '';
            if (!href || seen[href]) continue;
            seen[href] = 1;
            out.push({ href: href, title: title });
            added++;
        }
    }
    addValues(metaValues(rows, '女优'), '同女优推荐', 1);
    addValues(metaValues(rows, '类型'), '同类型推荐', 2);
    if (!seen['/dm540/cn/new']) out.push({ href: '/dm540/cn/new', title: '其他推荐' });
    return out;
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

/* --------------------------------------------------------------- ui pages */

var NEW_TABS = [
    { id: 'release', title: '新作上市', href: '/dm635/cn/release' },
    { id: 'new', title: '最近更新', href: '/dm540/cn/new' }
];
var CATEGORY_TABS = [
    { id: 'genres', title: '类型', href: '/cn/genres' },
    { id: 'actresses', title: '女优', href: '/cn/actresses' }
];
var ASIA_TABS = [
    { id: 'madou', title: '麻豆传媒', href: '/dm63/cn/madou' },
    { id: 'twav', title: 'TWAV', href: '/dm31/cn/twav' },
    { id: 'furuke', title: 'Furuke', href: '/dm15/cn/furuke' },
    { id: 'klive', title: '韩国直播', href: '/cn/klive' },
    { id: 'clive', title: '中国直播', href: '/cn/clive' }
];
var AMATEUR_TABS = [
    { id: 'siro', title: 'SIRO', href: '/dm36/cn/siro' },
    { id: 'luxu', title: 'LUXU', href: '/dm34/cn/luxu' },
    { id: 'gana', title: 'GANA', href: '/dm35/cn/gana' },
    { id: 'maan', title: 'PRESTIGE PREMIUM', href: '/dm1004/cn/maan' },
    { id: 'scute', title: 'S-CUTE', href: '/dm38/cn/scute' },
    { id: 'ara', title: 'ARA', href: '/dm34/cn/ara' }
];
var UNCENSORED_TABS = [
    { id: 'fc2', title: 'FC2', href: '/dm622/cn/fc2' },
    { id: 'heyzo', title: 'HEYZO', href: '/dm2020563/cn/heyzo' },
    { id: 'tokyohot', title: '东京热', href: '/dm42/cn/tokyohot' },
    { id: '1pondo', title: '一本道', href: '/dm4551182/cn/1pondo' },
    { id: 'caribbeancom', title: 'Caribbeancom', href: '/dm6840813/cn/caribbeancom' },
    { id: 'caribbeancompr', title: 'Caribbeancompr', href: '/dm78420/cn/caribbeancompr' },
    { id: '10musume', title: '10musume', href: '/dm6238706/cn/10musume' },
    { id: 'pacopacomama', title: 'pacopacomama', href: '/dm3240472/cn/pacopacomama' },
    { id: 'gachinco', title: 'Gachinco', href: '/dm150/cn/gachinco' },
    { id: 'xxxav', title: 'XXX-AV', href: '/dm42/cn/xxxav' },
    { id: 'marriedslash', title: '人妻斩', href: '/dm37/cn/marriedslash' },
    { id: 'naughty4610', title: '顽皮 4610', href: '/dm33/cn/naughty4610' },
    { id: 'naughty0930', title: '顽皮 0930', href: '/dm37/cn/naughty0930' }
];

function publicTabs(tabs) {
    var out = [], i;
    for (i = 0; i < tabs.length; i++) out.push({ id: tabs[i].id, title: tabs[i].title });
    return out;
}
function findTab(tabs, id) {
    for (var i = 0; i < tabs.length; i++) if (tabs[i].id === id) return tabs[i];
    return tabs[0];
}
function uiPageStart(args) {
    var params = isObj(args.params) ? args.params : {};
    var page = trim(txt(args.page) || txt(args.id) || txt(params.page)).toLowerCase();
    var tab = trim(txt(args.tab) || txt(params.tab)).toLowerCase();
    var cursor = clampInt(args.cursor, 1, 100000, 1);
    var qs = pageQueryState(args, params);
    if (!page) return fail('bad_request', 'page is required');
    if (page === 'ranking') {
        return getStep({
            op: 'ui_page', kind: 'data', sub: 'ranking', pageNum: 1,
            title: '女优排行榜', sortArg: '', filterArg: '', filterSet: true
        }, ORIGIN + '/cn/actresses/ranking', headerMap());
    }
    if (page === 'new') {
        var nt = findTab(NEW_TABS, tab || 'release');
        var ns = {
            op: 'ui_page', kind: 'grid', sub: 'new', pageNum: cursor,
            hrefBase: nt.href, title: '新剧',
            tabs: publicTabs(NEW_TABS), active_tab: nt.id,
            sortArg: qs.sortArg, filterArg: qs.filterArg, filterSet: qs.filterSet
        };
        return uiPageStep(ns, nt.href, qs.sortArg, qs.filterArg, qs.filterSet);
    }
    if (page === 'categories') {
        var ct = findTab(CATEGORY_TABS, tab || 'genres');
        var cs = {
            op: 'ui_page', kind: 'data', sub: ct.id, pageNum: cursor,
            hrefBase: ct.href, title: '分类',
            tabs: publicTabs(CATEGORY_TABS), active_tab: ct.id,
            sortArg: qs.sortArg, filterArg: qs.filterArg, filterSet: qs.filterSet,
            extras: ct.id === 'actresses' ? pageFilterExtras(args, params) : {}
        };
        return uiPageStep(cs, ct.href, qs.sortArg, qs.filterArg, qs.filterSet);
    }
    var studioTabs = null;
    if (page === 'asia') studioTabs = ASIA_TABS;
    else if (page === 'amateur') studioTabs = AMATEUR_TABS;
    else if (page === 'uncensored') studioTabs = UNCENSORED_TABS;
    if (studioTabs) {
        var at = findTab(studioTabs, tab || studioTabs[0].id);
        var as = {
            op: 'ui_page', kind: 'grid', sub: page, pageNum: cursor,
            hrefBase: at.href, title: at.title,
            tabs: publicTabs(studioTabs), active_tab: at.id,
            sortArg: qs.sortArg, filterArg: qs.filterArg, filterSet: qs.filterSet
        };
        return uiPageStep(as, at.href, qs.sortArg, qs.filterArg, qs.filterSet);
    }
    if (page === 'search') {
        var q = trim(txt(args.q) || txt(params.q));
        if (!q) {
            return ok({
                title: '搜索', layout: 'grid', items: [],
                page: 1, total_pages: 1, has_more: false, total: 0,
                empty_text: '请输入关键词搜索'
            });
        }
        if (q.length > 200) q = q.slice(0, 200);
        var searchHref = '/cn/search/' + encodeURIComponent(q.replace(/\\/g, ''));
        var ss = {
            op: 'ui_page', kind: 'grid', sub: 'search', pageNum: cursor,
            hrefBase: searchHref, title: '搜索：' + q,
            sortArg: qs.sortArg, filterArg: qs.filterArg, filterSet: qs.filterSet
        };
        return uiPageStep(ss, searchHref, qs.sortArg, qs.filterArg, qs.filterSet);
    }
    if (page === 'list') {
        var href = normalizeHref(txt(args.href) || txt(params.href));
        if (!href) return fail('bad_request', 'href is required');
        var title = trim(txt(args.title) || txt(params.title));
        var ls = {
            op: 'ui_page', kind: 'grid', sub: 'list', pageNum: cursor,
            hrefBase: href, title: title,
            sortArg: qs.sortArg, filterArg: qs.filterArg, filterSet: qs.filterSet
        };
        return uiPageStep(ls, href, qs.sortArg, qs.filterArg, qs.filterSet);
    }
    return fail('unsupported', 'unknown page: ' + page);
}

function uiPageResume(state, res) {
    if (res.status !== 200) return fail('upstream', 'ThisAV page HTTP ' + res.status);
    var html = res.body || '';
    var page = clampInt(state.pageNum, 1, 100000, 1);
    var sf = parseSortFilterOptions(html);
    var meta = uiPageFilterMeta(html, state, sf);
    if (state.kind === 'data') {
        var dataItems, title = state.title;
        var total = 1;
        if (state.sub === 'ranking') {
            dataItems = parseActressTiles(html);
            var h1 = pageTitleFromH1(html, '');
            if (h1) title = h1;
            meta = { sorts: [], filters: [], active_sort: '', active_filter: '' };
        } else if (state.sub === 'genres') {
            dataItems = parseGenreTiles(html);
            total = totalPagesFromHtml(html, page);
        } else if (state.sub === 'actresses') {
            dataItems = parseActressTiles(html);
            total = totalPagesFromHtml(html, page);
        } else if (state.sub === 'makers') {
            dataItems = parseMakerTiles(html);
            total = totalPagesFromHtml(html, page);
        } else {
            dataItems = [];
        }
        var hasMore = state.sub !== 'ranking' && total > page && dataItems.length > 0;
        var resp = {
            title: title, layout: 'data', items: dataItems,
            tabs: state.tabs || [], active_tab: state.active_tab || '',
            page: state.sub === 'ranking' ? 1 : page,
            total_pages: state.sub === 'ranking' ? 1 : total,
            has_more: hasMore, total: dataItems.length
        };
        if (hasMore) resp.next_cursor = String(page + 1);
        if (meta.sorts && meta.sorts.length) resp.sorts = meta.sorts;
        if (meta.filters && meta.filters.length) resp.filters = meta.filters;
        if (meta.active_sort) resp.active_sort = meta.active_sort;
        resp.active_filter = meta.active_filter || '';
        if (state.tabs && state.tabs.length) {
            var tabTitle = '';
            for (var ti = 0; ti < state.tabs.length; ti++) {
                if (state.tabs[ti].id === state.active_tab) tabTitle = state.tabs[ti].title;
            }
            if (tabTitle && state.sub !== 'ranking') resp.subtitle = tabTitle;
        }
        if (state.sub === 'actresses') {
            var groups = parseActressFilterGroups(html, state.extras || {});
            if (groups.length) resp.filter_groups = groups;
        }
        if (!dataItems.length) resp.empty_text = state.sub === 'klive' || state.sub === 'clive' ? '该页面暂无可播放内容' : '暂无数据';
        return ok(resp);
    }
    var items = parseCards(html);
    var totalPages = totalPagesFromHtml(html, page);
    var more = totalPages > page && items.length > 0 && state.sub !== 'ranking';
    var out = {
        title: state.title || pageTitleFromH1(html, ''),
        layout: 'grid', items: items,
        tabs: state.tabs || [], active_tab: state.active_tab || '',
        page: page, total_pages: totalPages,
        has_more: more, total: items.length
    };
    if (meta.sorts && meta.sorts.length) out.sorts = meta.sorts;
    if (meta.filters && meta.filters.length) out.filters = meta.filters;
    if (meta.active_sort) out.active_sort = meta.active_sort;
    out.active_filter = meta.active_filter || '';
    if (more) out.next_cursor = String(page + 1);
    if (state.sub === 'list' && !out.title) out.title = pageTitleFromH1(html, '');
    if (!out.title) out.title = pageTitleFromH1(html, '');
    if (state.sub === 'klive' || state.sub === 'clive') out.empty_text = '该页面暂无可播放内容';
    else if (!items.length) out.empty_text = '暂无内容';
    return ok(out);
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
        return getStep({ op: 'detail', stage: 'video', itemId: did, parallel: !!args.__parallel }, itemUrl(did), headerMap());
    }
    if (operation === 'episodes') {
        var eid = normalizeSlug(args.item_id || args.id);
        if (!eid) return fail('bad_request', 'invalid item_id');
        var cached = cache.detail[eid];
        var cachedDuration = cached ? (cached.duration || (cached.extra && cached.extra.duration_sec) || 0) : 0;
        if (cached && cachedDuration) {
            return ok(episodeResult(eid, cachedDuration));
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
    if (operation === 'ui_page') {
        return uiPageStart(args);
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
        if (st.stage === 'related_parallel') {
            var pitem = st.item;
            var responses = isObj(res) && res.responses && typeof res.responses.length === 'number' ? res.responses : [];
            var pgroups = [], prelated = [], pseen = {};
            pseen[st.itemId] = 1;
            for (var pk = 0; pk < (st.seeds || []).length; pk++) {
                var pseed = st.seeds[pk];
                var pres = responses[pk] || {};
                if (pres.status !== 200 || !pres.body) continue;
                var pcards = parseCards(pres.body), pitems = [], pc;
                for (pc = 0; pc < pcards.length && pitems.length < 12 && prelated.length < 36; pc++) {
                    var pcit = pcards[pc];
                    if (pseen[pcit.id]) continue;
                    pseen[pcit.id] = 1;
                    pitems.push(pcit);
                    prelated.push(pcit);
                }
                if (!pitems.length) continue;
                var pexisting = null;
                for (var pg = 0; pg < pgroups.length; pg++) {
                    if (pgroups[pg].title === pseed.title) { pexisting = pgroups[pg]; break; }
                }
                if (pexisting) {
                    for (var pq = 0; pq < pitems.length; pq++) pexisting.items.push(pitems[pq]);
                } else {
                    pgroups.push({ title: pseed.title, items: pitems });
                }
            }
            if (pitem && pitem.extra) {
                pitem.extra.related_groups = pgroups;
                pitem.extra.related = prelated;
                pitem.extra.recommendations = prelated;
            }
            if (pitem) rememberDetail(st.itemId, pitem);
            return ok(pitem);
        }
        if (st.stage === 'related') {
            var item = st.item;
            var seed = st.seeds && st.seeds[st.seedIndex] ? st.seeds[st.seedIndex] : null;
            if (!st.related) st.related = [];
            if (!st.relatedGroups) st.relatedGroups = [];
            if (!st.seenIds) st.seenIds = {};
            st.seenIds[st.itemId] = 1;
            for (var si = 0; si < st.related.length; si++) st.seenIds[st.related[si].id] = 1;
            if (res.status === 200 && res.body && seed) {
                var rel = parseCards(res.body), group = null, gi;
                for (gi = 0; gi < st.relatedGroups.length; gi++) {
                    if (st.relatedGroups[gi].title === seed.title) { group = st.relatedGroups[gi]; break; }
                }
                if (!group) {
                    group = { title: seed.title, items: [] };
                    st.relatedGroups.push(group);
                }
                var groupAdded = 0;
                for (var i = 0; i < rel.length && groupAdded < 12 && st.related.length < 36; i++) {
                    if (st.seenIds[rel[i].id]) continue;
                    st.seenIds[rel[i].id] = 1;
                    group.items.push(rel[i]);
                    st.related.push(rel[i]);
                    groupAdded++;
                }
            }
            st.seedIndex = (st.seedIndex || 0) + 1;
            var seeds = st.seeds || [];
            if (st.seedIndex < seeds.length && st.related.length < 36) {
                st.stage = 'related';
                return getStep(st, ORIGIN + seeds[st.seedIndex].href, headerMap());
            }
            if (item && item.extra) {
                var groups = [];
                for (var gj = 0; gj < st.relatedGroups.length; gj++) {
                    var g = st.relatedGroups[gj];
                    if (g.items && g.items.length) groups.push({ title: g.title, items: g.items });
                }
                item.extra.related_groups = groups;
                item.extra.related = st.related || [];
                item.extra.recommendations = st.related || [];
            }
            if (item && item.extra) delete item.extra.related_seed;
            if (item) rememberDetail(st.itemId, item);
            return ok(item);
        }
        if (res.status !== 200) return fail('not_found', 'ThisAV video HTTP ' + res.status);
        if (!/<h1[^>]*>[\s\S]*?<\/h1>/i.test(res.body)) return fail('not_found', 'ThisAV video not found');
        var parsed = parseDetail(res.body, st.itemId, itemUrl(st.itemId));
        rememberDetail(st.itemId, parsed);
        var seeds = relatedSeeds(parsed);
        if (seeds.length && parsed.extra) {
            var useParallel = !!st.parallel;
            if (useParallel) {
                var preqs = [];
                for (var pi = 0; pi < seeds.length && pi < 8; pi++) {
                    preqs.push({ method: 'GET', url: ORIGIN + seeds[pi].href, headers: headerMap() });
                }
                return {
                    type: 'parallel', requests: preqs,
                    state: {
                        op: 'detail', stage: 'related_parallel', itemId: st.itemId,
                        item: parsed, seeds: seeds.slice(0, preqs.length)
                    }
                };
            }
            var next = {
                op: 'detail', stage: 'related', itemId: st.itemId,
                item: parsed, seeds: seeds, seedIndex: 0, related: [], seenIds: {}
            };
            return getStep(next, ORIGIN + seeds[0].href, headerMap());
        }
        return ok(parsed);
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
    if (st.op === 'ui_page') {
        return uiPageResume(st, res);
    }
    return fail('bad_request', 'unknown operation state');
}

return {
    manifest: {
        id: SOURCE_ID, name: 'ThisAv2', protocol: '2', version: '1.0.2',
        policy: {
            origins: ['https://thisav2.com'],
            headers: ['user-agent', 'accept', 'accept-language', 'referer', 'origin', 'content-type', 'accept-encoding'],
            media_domains: ['surrit.com'],
            metadata_domains: ['surrit.com'],
            media_headers: {
                'Referer': 'https://thisav2.com/',
                'Origin': 'https://thisav2.com',
                'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
            }
        },
        // Prefer ECH, but let the host fall back to direct HTTPS if the ECH
        // gateway/config is unavailable on the current network.
        ech: { enabled: true, domains: ['thisav2.com'], fallback: true },
        ui: {
            default_page: 'home.feed',
            home_tabs: [
                { key: 'new', title: '最新', channel: '' },
                { key: 'today', title: '今日热门', channel: 'today' },
                { key: 'weekly', title: '本周热门', channel: 'weekly' },
                { key: 'monthly', title: '本月热门', channel: 'monthly' },
                { key: 'sub', title: '中文字幕', channel: 'sub' }
            ],
            navigation: [
                {
                    title: '', items: [
                        { title: '推荐', icon: 'home', page: 'home.feed' },
                        { title: '搜索', icon: 'search', page: 'page', params: { page: 'search' } }
                    ]
                },
                {
                    title: '类型', items: [
                        { title: '排行榜', icon: 'leaderboard', page: 'page', params: { page: 'ranking' } },
                        { title: '新剧', icon: 'new', page: 'page', params: { page: 'new' } },
                        { title: '分类', icon: 'category', page: 'page', params: { page: 'categories' } },
                        { title: '中文字幕', icon: 'subtitle', page: 'page', params: { page: 'list', href: '/dm278/cn/chinese-subtitle', title: '中文字幕' } },
                        { title: '无码流出', icon: 'uncensored', page: 'page', params: { page: 'list', href: '/dm817/cn/uncensored-leak', title: '无码流出' } },
                        { title: '亚洲AV', icon: 'asia', page: 'page', params: { page: 'asia' } },
                        { title: '素人', icon: 'amateur', page: 'page', params: { page: 'amateur' } },
                        { title: '无码影片', icon: 'uncensored', page: 'page', params: { page: 'uncensored' } }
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
                cover_aspect: 'landscape',
                paging: 'pages',
                hover_preview: true,
                preview_muted: true,
                show_badges: true,
                show_duration: true,
                badge_styles: CARD_BADGES
            }
        },
        capabilities: [
            'feed', 'hero', 'search', 'detail', 'episodes', 'play', 'download',
            'rank', 'rank_meta', 'new', 'category', 'category_meta', 'ui_page'
        ]
    },
    start: startInner,
    resume: resumeInner
};
}());
