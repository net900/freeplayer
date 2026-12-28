/* OnlyAV (only-av.com) SourceProtocol V2 source: catalog, JS pages and HLS playback.
 * The site is a Laravel/Inertia app; listing/detail data comes from the
 * `data-page` JSON attribute on each server-rendered page. Media (m3u8,
 * AES-128 TS segments, preview.mp4 and cover images) is served by the site's
 * Linode object-storage CDN. HLS uses standard AES-128 so the host player
 * handles key fetch/decryption from the playlist. */
var __FP_SOURCE_V2 = (function () {
'use strict';
var SOURCE_ID = 'onlyav-v2';
var ORIGIN = 'https://only-av.com';
var LOCALE = '/zh';
var MEDIA_BASE = 'https://video-la.us-lax-1.linodeobjects.com';
var IMAGE_PROXY = 'https://wsrv.nl/?url=';
var USE_IMAGE_PROXY = true;
var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
var MAX_CACHE = 24;
var cache = { detail: {}, order: [] };

var PLAIN_DECRYPTION = { location: 'none', scheme: 'none', required: false };
var CARD_BADGES = {
    '中文字幕': { bg: '#b91c1c', fg: '#ffffff' },
    '无码影片': { bg: '#1d4ed8', fg: '#ffffff' },
    '无码流出': { bg: '#1d4ed8', fg: '#ffffff' }
};
var SORT_LABELS = {
    relevance: '相关度',
    new: '最新',
    hot: '最热',
    long: '最长',
    popular: '人气',
    videos: '作品数',
    name: '名称'
};
var PERIOD_TABS = [
    { id: 'today', title: '今日热门' },
    { id: 'week', title: '本周热门' },
    { id: 'month', title: '本月热门' }
];
var LEN_LABELS = {
    '': '不限',
    under2h: '2 小时以内',
    '2h': '2–2.5 小时',
    '2h30': '2.5–3 小时',
    '3h': '3 小时以上'
};
var SINCE_LABELS = {
    '': '不限',
    '7': '一周内',
    '30': '一个月内',
    '90': '三个月内',
    '365': '一年内'
};

/* ------------------------------------------------------------------ helpers */

function txt(v) {
    if (typeof v === 'string') return v;
    if (typeof v === 'number' && isFinite(v)) return String(v);
    return '';
}
function firstText(v) {
    if (typeof v === 'string') return v;
    if (typeof v === 'number' && isFinite(v)) return String(v);
    if (v && typeof v.length === 'number' && v.length > 0) return firstText(v[0]);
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
        .replace(/&quot;/g, '"')
        .replace(/&lt;/g, '<')
        .replace(/&gt;/g, '>')
        .replace(/&#0?39;|&apos;/g, "'")
        .replace(/&amp;/g, '&');
}
function stripTags(s) {
    s = String(s || '').replace(/<script\b[\s\S]*?<\/script>/ig, ' ').replace(/<style\b[\s\S]*?<\/style>/ig, ' ');
    return trim(decodeEntities(s.replace(/<[^>]*>/g, ' ')).replace(/\s+/g, ' '));
}
function headerMap() {
    return {
        'User-Agent': UA,
        'Accept': 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
        'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.8'
    };
}
function mediaHeaders() {
    return {
        'User-Agent': UA,
        'Accept': '*/*',
        'Referer': ORIGIN + '/',
        'Origin': ORIGIN
    };
}
function parseInertia(html) {
    var m = /data-page="([^"]*)"/i.exec(String(html || ''));
    if (!m) return null;
    try {
        var page = JSON.parse(decodeEntities(m[1]));
        return isObj(page) && isObj(page.props) ? page : null;
    } catch (e) {
        return null;
    }
}

/* ------------------------------------------------------------- path helpers */

function encodePath(value) {
    var s = trim(txt(value)).replace(/^\/+|\/+$/g, '');
    if (!s) return '';
    var parts = s.split('/'), out = [], i;
    for (i = 0; i < parts.length; i++) {
        if (!parts[i]) continue;
        out.push(encodeURIComponent(parts[i]));
    }
    return out.join('/');
}
function newPath() { return LOCALE + '/new'; }
function hotPath() { return LOCALE + '/hot'; }
function categoriesPath() { return LOCALE + '/categories'; }
function actressesPath() { return LOCALE + '/actresses'; }
function searchPath(q) { return LOCALE + '/search/' + encodePath(q); }
function categoryPath(label) { return LOCALE + '/category/' + encodePath(label); }
function actressPath(name) { return LOCALE + '/actress/' + encodePath(name); }
function videoPath(slug) { return LOCALE + '/video/' + encodeURIComponent(slug); }
function validSlug(s) { return /^[a-z0-9][a-z0-9_-]{0,80}$/i.test(s); }
function proxiedImage(raw, width, quality) {
    var u = trim(txt(raw));
    if (!u || !USE_IMAGE_PROXY) return u;
    if (!/^https?:\/\//i.test(u)) return u;
    if (u.indexOf('wsrv.nl/') >= 0) return u;
    var out = IMAGE_PROXY + encodeURIComponent(u) + '&output=jpg&q=' + (quality || 72);
    if (width > 0) out += '&w=' + width;
    return out;
}
function normalizeSlug(raw) {
    var s = trim(txt(raw)).toLowerCase();
    if (!s) return '';
    s = s.replace(/^https?:\/\/[^/]+/i, '');
    s = s.replace(/[?#].*$/, '').replace(/\/+$/, '');
    var m = /\/video\/([^\/]+)$/i.exec(s);
    if (m) s = m[1];
    else s = s.replace(/^\/+/, '');
    return validSlug(s) ? s : '';
}
function listTarget(href, title) {
    return { kind: 'page', page: 'list', args: { href: href, title: title || '' } };
}
function searchTarget(q, title) {
    return { kind: 'page', page: 'search', args: { q: q, title: title || q } };
}

/* ------------------------------------------------------------ item mapping */

function durationText(sec) {
    sec = parseInt(sec, 10);
    if (!isFinite(sec) || sec <= 0) return '';
    var h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = Math.floor(sec % 60);
    if (h > 0) return h + ' 小时' + (m > 0 ? ' ' + m + ' 分' : '');
    if (m > 0) return m + ' 分' + (s > 0 ? ' ' + s + ' 秒' : '');
    return s + ' 秒';
}
function cardBadges(tags) {
    var out = [], i;
    for (i = 0; i < tags.length; i++) {
        var t = tags[i];
        if (t === '中文字幕' || t === '字幕' || /chinese.?subtitle/i.test(t)) {
            if (out.indexOf('中文字幕') < 0) out.push('中文字幕');
        }
        if (t === '无码' || t === '無碼' || /uncensored/i.test(t)) {
            if (out.indexOf('无码影片') < 0) out.push('无码影片');
        }
    }
    return out;
}
function cleanList(value, max) {
    var out = [], seen = {}, i, list;
    if (!value || typeof value.length !== 'number') return out;
    for (i = 0; i < value.length && out.length < max; i++) {
        var s = trim(txt(value[i]));
        if (!s || seen[s]) continue;
        seen[s] = 1;
        out.push(s);
    }
    return out;
}
function videoItem(v) {
    if (!isObj(v)) return null;
    var slug = trim(txt(v.v_id)).toLowerCase();
    if (!validSlug(slug)) return null;
    var name = trim(txt(v.Name)) || slug.toUpperCase();
    var coverRaw = trim(txt(v.cover_img)) || (MEDIA_BASE + '/' + encodeURIComponent(slug) + '/preview.jpg');
    var cover = proxiedImage(coverRaw, 480, 72);
    var coverLarge = proxiedImage(coverRaw, 640, 72);
    var preview = trim(txt(v.preview_video)) || (MEDIA_BASE + '/' + encodeURIComponent(slug) + '/preview.mp4');
    var dur = parseInt(v.duration, 10);
    if (!isFinite(dur) || dur < 0) dur = 0;
    var views = parseInt(v.views, 10);
    if (!isFinite(views) || views < 0) views = 0;
    var date = trim(txt(v.RealDate));
    if (!date && v.created_at) date = txt(v.created_at).slice(0, 10);
    var tags = cleanList(v.TagsShow, 24);
    var models = cleanList(v.ModelsShow, 12);
    var extra = {
        vid: slug, episode_id: slug, duration_sec: dur,
        page_url: ORIGIN + videoPath(slug),
        cover_large: coverLarge, backdrop: coverLarge, preview: preview,
        views: views, release_date: date, dvd_id: slug.toUpperCase()
    };
    if (tags.length) {
        extra.genres = tags;
        extra.tags = tags;
    }
    if (models.length) extra.models = models;
    return {
        source: SOURCE_ID, id: slug, item_id: slug, type: 'video',
        title: name, cover: cover, description: '',
        episode_count: 1, updated_at: date,
        badges: cardBadges(tags), tags: tags, extra: extra
    };
}
function videoList(rows, skipId) {
    var out = [], seen = {}, i;
    if (!rows || typeof rows.length !== 'number') return out;
    if (skipId) seen[skipId] = 1;
    for (i = 0; i < rows.length; i++) {
        var it = videoItem(rows[i]);
        if (!it || seen[it.id]) continue;
        seen[it.id] = 1;
        out.push(it);
    }
    return out;
}
function listResult(pg, page) {
    var rows = pg && pg.data && typeof pg.data.length === 'number' ? pg.data : [];
    var items = videoList(rows);
    var cur = parseInt(pg && pg.current_page, 10);
    if (!isFinite(cur) || cur < 1) cur = page;
    var last = parseInt(pg && pg.last_page, 10);
    if (!isFinite(last) || last < cur) last = cur;
    var total = parseInt(pg && pg.total, 10);
    if (!isFinite(total) || total < 0) total = items.length;
    var more = last > cur && items.length > 0;
    var out = { items: items, has_more: more, total: total, page: cur, total_pages: last };
    if (more) out.next_cursor = String(cur + 1);
    return out;
}

/* ------------------------------------------------------------- URL builders */

function buildUrl(href, page, sortArg, extras) {
    var h = trim(txt(href)) || '/';
    var qi = h.indexOf('?');
    var path = qi >= 0 ? h.slice(0, qi) : h;
    var old = qi >= 0 ? h.slice(qi + 1).split('&') : [];
    var out = [], i;
    var reserved = { page: 1, sort: 1, len: 1, since: 1, 'with': 1, 'with[]': 1, q: 1, period: 1 };
    for (i = 0; i < old.length; i++) {
        if (!old[i]) continue;
        var name = old[i].split('=')[0];
        var decoded = name;
        try { decoded = decodeURIComponent(name); } catch (e) {}
        if (reserved[name] || reserved[decoded]) continue;
        out.push(old[i]);
    }
    extras = isObj(extras) ? extras : {};
    if (trim(txt(extras.period))) out.push('period=' + encodeURIComponent(trim(txt(extras.period))));
    if (trim(txt(extras.q))) out.push('q=' + encodeURIComponent(trim(txt(extras.q))));
    if (trim(txt(sortArg))) out.push('sort=' + encodeURIComponent(trim(txt(sortArg))));
    if (trim(txt(extras.len))) out.push('len=' + encodeURIComponent(trim(txt(extras.len))));
    if (trim(txt(extras.since))) out.push('since=' + encodeURIComponent(trim(txt(extras.since))));
    if (trim(txt(extras.withId))) out.push('with=' + encodeURIComponent(trim(txt(extras.withId))));
    var n = clampInt(page, 1, 100000, 1);
    if (n > 1) out.push('page=' + n);
    return path + (out.length ? '?' + out.join('&') : '');
}
function readExtras(args, params) {
    var out = {};
    var len = trim(firstText(args.len) || firstText(params.len));
    if (len) out.len = len;
    var since = trim(firstText(args.since) || firstText(params.since));
    if (since) out.since = since;
    var w = trim(firstText(args.with) || firstText(params.with) ||
        firstText(args['with[]']) || firstText(params['with[]']) ||
        firstText(args.with_id) || firstText(params.with_id));
    if (w) out.withId = w;
    return out;
}
function uiStep(state) {
    var url = ORIGIN + buildUrl(state.hrefBase, state.pageNum, state.sortArg, state.extras || {});
    return getStep(state, url, headerMap());
}

/* --------------------------------------------------------------- UI parsers */

function mapSorts(raw) {
    var out = [], seen = {}, i;
    if (!raw || typeof raw.length !== 'number') return out;
    for (i = 0; i < raw.length; i++) {
        var id = trim(txt(raw[i]));
        if (!id || seen[id]) continue;
        seen[id] = 1;
        out.push({ id: id, title: SORT_LABELS[id] || id });
    }
    return out;
}
function buildFilterGroups(props) {
    var facets = isObj(props.facets) ? props.facets : null;
    if (!facets) return [];
    var ft = isObj(props.filterText) ? props.filterText : {};
    var filters = isObj(props.filters) ? props.filters : {};
    var groups = [], i;
    if (isObj(facets.len)) {
        var lenOpts = [{ id: '', title: trim(txt(ft.any)) || '不限' }];
        var lenOrder = ['under2h', '2h', '2h30', '3h'];
        for (i = 0; i < lenOrder.length; i++) {
            var lk = lenOrder[i];
            if (!has(facets.len, lk)) continue;
            lenOpts.push({ id: lk, title: trim(txt(ft['len_' + lk])) || LEN_LABELS[lk] || lk });
        }
        if (lenOpts.length > 1) {
            groups.push({
                key: 'len',
                title: trim(txt(ft.len)) || '片长',
                active: trim(txt(filters.len)),
                options: lenOpts
            });
        }
    }
    if (isObj(facets.since)) {
        var sinceOpts = [{ id: '', title: trim(txt(ft.any)) || '不限' }];
        var sinceOrder = ['7', '30', '90', '365'];
        for (i = 0; i < sinceOrder.length; i++) {
            var sk = sinceOrder[i];
            if (!has(facets.since, sk)) continue;
            sinceOpts.push({ id: sk, title: trim(txt(ft['since_' + sk])) || SINCE_LABELS[sk] || sk + ' 天内' });
        }
        if (sinceOpts.length > 1) {
            groups.push({
                key: 'since',
                title: trim(txt(ft.since)) || '上架时间',
                active: filters.since !== null && filters.since !== undefined ? trim(txt(filters.since)) : '',
                options: sinceOpts
            });
        }
    }
    if ((facets.with && typeof facets.with.length === 'number' && facets.with.length > 0) ||
        (facets.selected && typeof facets.selected.length === 'number' && facets.selected.length > 0)) {
        var withOpts = [{ id: '', title: trim(txt(ft.any)) || '不限' }];
        var withSeen = {};
        // Selected categories are removed from facets.with by the site; keep them
        // as an option so the active chip stays visible.
        var selected = facets.selected && typeof facets.selected.length === 'number' ? facets.selected : [];
        for (i = 0; i < selected.length && withOpts.length < 25; i++) {
            var sf = selected[i];
            if (!isObj(sf)) continue;
            var sid = trim(txt(sf.id));
            var slabel = trim(txt(sf.label));
            if (!sid || !slabel || withSeen[sid]) continue;
            withSeen[sid] = 1;
            withOpts.push({ id: sid, title: slabel });
        }
        var withList = facets.with && typeof facets.with.length === 'number' ? facets.with : [];
        for (i = 0; i < withList.length && withOpts.length < 25; i++) {
            var f = withList[i];
            if (!isObj(f)) continue;
            var id = trim(txt(f.id));
            var label = trim(txt(f.label));
            if (!id || !label || withSeen[id]) continue;
            withSeen[id] = 1;
            var count = parseInt(f.count, 10);
            withOpts.push({
                id: id,
                title: label + (isFinite(count) && count > 0 ? ' (' + count + ')' : '')
            });
        }
        if (withOpts.length > 1) {
            var activeWith = '';
            if (filters.with && typeof filters.with.length === 'number' && filters.with.length > 0) {
                activeWith = trim(txt(filters.with[0]));
            }
            groups.push({
                key: 'with',
                title: trim(txt(ft.with)) || '再加分类',
                active: activeWith,
                options: withOpts
            });
        }
    }
    return groups;
}
function emptyGrid(title, emptyText) {
    return {
        title: title || 'OnlyAV', layout: 'grid', items: [],
        tabs: [], active_tab: '', page: 1, total_pages: 1,
        has_more: false, total: 0, empty_text: emptyText || '暂无内容'
    };
}
function uiGridResult(state, props, pageNum) {
    var lr = listResult(props.videos, pageNum);
    var out = {
        title: state.title || trim(txt(props.keyword)) || 'OnlyAV',
        layout: 'grid',
        items: lr.items,
        tabs: state.tabs || [],
        active_tab: state.active_tab || '',
        page: lr.page,
        total_pages: lr.total_pages,
        has_more: lr.has_more,
        total: lr.total
    };
    if (lr.next_cursor) out.next_cursor = lr.next_cursor;
    var sorts = mapSorts(props.sorts);
    if (sorts.length) {
        out.sorts = sorts;
        out.active_sort = trim(txt(props.sort)) || state.sortArg || sorts[0].id;
    }
    var groups = buildFilterGroups(props);
    if (groups.length) out.filter_groups = groups;
    if (!lr.items.length) out.empty_text = '暂无内容';
    return out;
}
function uiCategoriesResult(state, props) {
    var rows = props.categories, items = [], seen = {}, i;
    for (i = 0; i < rows.length; i++) {
        if (!isObj(rows[i])) continue;
        var label = trim(txt(rows[i].label));
        if (!label || seen[label]) continue;
        seen[label] = 1;
        var count = parseInt(rows[i].videos, 10);
        var v30 = parseInt(rows[i].views_30d, 10);
        var sub = [];
        if (isFinite(count) && count > 0) sub.push(count + ' 部影片');
        if (isFinite(v30) && v30 > 0) sub.push('近30天 ' + v30);
        items.push({
            id: label,
            title: label,
            image: trim(txt(rows[i].cover)),
            subtitle: sub.join(' · '),
            target: listTarget(categoryPath(label), label)
        });
    }
    return {
        title: state.title || '分类总览', layout: 'data', items: items,
        tabs: state.tabs || [], active_tab: state.active_tab || '',
        page: 1, total_pages: 1, has_more: false, total: items.length,
        empty_text: items.length ? '' : '暂无分类'
    };
}
function uiActressesResult(state, props, pageNum) {
    var pg = props.actresses;
    var rows = pg && pg.data && typeof pg.data.length === 'number' ? pg.data : [];
    var items = [], seen = {}, i;
    for (i = 0; i < rows.length; i++) {
        if (!isObj(rows[i])) continue;
        var name = trim(txt(rows[i].name));
        if (!name || seen[name]) continue;
        seen[name] = 1;
        var count = parseInt(rows[i].videos, 10);
        var latest = trim(txt(rows[i].latest));
        var sub = [];
        if (isFinite(count) && count > 0) sub.push(count + ' 部影片');
        if (latest) sub.push('最近 ' + latest.slice(0, 10));
        items.push({
            id: name,
            title: name,
            image: trim(txt(rows[i].cover)),
            subtitle: sub.join(' · '),
            target: listTarget(actressPath(name), name)
        });
    }
    var cur = parseInt(pg && pg.current_page, 10);
    if (!isFinite(cur) || cur < 1) cur = pageNum;
    var last = parseInt(pg && pg.last_page, 10);
    if (!isFinite(last) || last < cur) last = cur;
    var total = parseInt(pg && pg.total, 10);
    if (!isFinite(total) || total < 0) total = items.length;
    var more = last > cur && items.length > 0;
    var out = {
        title: state.title || '女优', layout: 'data', items: items,
        tabs: state.tabs || [], active_tab: state.active_tab || '',
        page: cur, total_pages: last, has_more: more, total: total,
        empty_text: items.length ? '' : '暂无女优'
    };
    if (more) out.next_cursor = String(cur + 1);
    var sorts = mapSorts(props.sorts);
    if (sorts.length) {
        out.sorts = sorts;
        out.active_sort = trim(txt(props.sort)) || state.sortArg || sorts[0].id;
    }
    return out;
}

/* ------------------------------------------------------------ detail & play */

function metaValue(text, target) {
    var v = { text: text };
    if (target) v.target = target;
    return v;
}
function detailItem(props, expectedSlug) {
    var v = props.video;
    var slug = trim(txt(v.v_id)).toLowerCase();
    if (!validSlug(slug)) slug = expectedSlug;
    if (!validSlug(slug)) return null;
    var item = videoItem(v);
    if (!item) {
        item = {
            source: SOURCE_ID, id: slug, item_id: slug, type: 'video',
            title: slug.toUpperCase(), cover: MEDIA_BASE + '/' + encodeURIComponent(slug) + '/preview.jpg',
            description: '', episode_count: 1, updated_at: '',
            badges: [], tags: [], extra: {}
        };
    }
    var name = trim(txt(v.Name)) || slug.toUpperCase();
    var tags = cleanList(v.TagsShow, 24);
    var models = cleanList(v.ModelsShow, 12);
    var dur = parseInt(v.duration, 10);
    if (!isFinite(dur) || dur < 0) dur = 0;
    var views = parseInt(v.views, 10);
    if (!isFinite(views) || views < 0) views = 0;
    var date = trim(txt(v.RealDate));
    if (!date && v.created_at) date = txt(v.created_at).slice(0, 10);
    var hls = trim(txt(props.hlsUrl)) || (MEDIA_BASE + '/' + encodeURIComponent(slug) + '/video.m3u8');
    var detailCoverRaw = trim(txt(v.cover_img)) || (MEDIA_BASE + '/' + encodeURIComponent(slug) + '/preview.jpg');
    var detailCover = proxiedImage(detailCoverRaw, 480, 72);
    var detailCoverLarge = proxiedImage(detailCoverRaw, 640, 72);
    item.id = slug;
    item.item_id = slug;
    item.title = name;
    item.description = trim(txt(props.description)) || name;
    item.cover = detailCover;
    item.updated_at = date;
    item.tags = tags;
    item.badges = cardBadges(tags);
    var extra = item.extra || {};
    extra.vid = slug;
    extra.episode_id = slug;
    extra.dvd_id = slug.toUpperCase();
    extra.release_date = date;
    extra.duration_sec = dur;
    extra.page_url = ORIGIN + videoPath(slug);
    extra.cover_large = detailCoverLarge;
    extra.backdrop = detailCoverLarge;
    extra.preview = trim(txt(v.preview_video)) || (MEDIA_BASE + '/' + encodeURIComponent(slug) + '/preview.mp4');
    extra.views = views;
    extra.hls_url = hls;
    extra.genres = tags;
    extra.actors = models;
    extra.male_actors = [];
    var actresses = [], i;
    for (i = 0; i < models.length; i++) {
        var path = actressPath(models[i]);
        actresses.push({ name: models[i], path: path, url: ORIGIN + path });
    }
    extra.actresses = actresses;

    var fields = [];
    fields.push({ label: '番号', values: [metaValue(slug.toUpperCase(), { kind: 'search', q: slug.toUpperCase() })] });
    if (date) fields.push({ label: '发行日期', values: [metaValue(date)] });
    if (name) fields.push({ label: '标题', values: [metaValue(name)] });
    if (models.length) {
        var actorVals = [];
        for (i = 0; i < models.length; i++) {
            actorVals.push(metaValue(models[i], listTarget(actressPath(models[i]), models[i])));
        }
        fields.push({ label: '女优', values: actorVals });
    }
    if (tags.length) {
        var tagVals = [];
        for (i = 0; i < tags.length; i++) {
            tagVals.push(metaValue(tags[i], listTarget(categoryPath(tags[i]), tags[i])));
        }
        fields.push({ label: '类型', values: tagVals });
    }
    if (dur > 0) fields.push({ label: '时长', values: [metaValue(durationText(dur))] });
    if (views > 0) fields.push({ label: '观看', values: [metaValue(String(views) + ' 次')] });
    extra.meta_fields = fields;

    // Similar / discover groups are already embedded in the video page props.
    var relatedGroups = [], related = [], seen = {};
    seen[slug] = 1;
    function addGroup(rows, title, limit) {
        if (!rows || typeof rows.length !== 'number') return;
        var groupItems = [], i2;
        for (i2 = 0; i2 < rows.length && groupItems.length < limit; i2++) {
            var it = videoItem(rows[i2]);
            if (!it || seen[it.id]) continue;
            seen[it.id] = 1;
            groupItems.push(it);
        }
        if (!groupItems.length) return;
        relatedGroups.push({ title: title, items: groupItems });
        for (i2 = 0; i2 < groupItems.length; i2++) related.push(groupItems[i2]);
    }
    addGroup(props.similar_group, '相似影片', 12);
    addGroup(props.discover_group, '更多探索', 12);
    if (relatedGroups.length) {
        extra.related_groups = relatedGroups;
        extra.related = related;
        extra.recommendations = related;
    }
    item.extra = extra;
    return item;
}
function formatThumbs(hlsUrl, duration) {
    if (!(duration > 0)) return null;
    var base = String(hlsUrl || '').replace(/[?#].*$/, '').replace(/\/[^\/]*$/, '');
    if (!/^https:\/\//i.test(base)) return null;
    var count = Math.floor(duration / 60) + 1;
    if (count < 1) count = 1;
    var cols = 10;
    var rows = Math.ceil(count / cols);
    if (rows < 1) rows = 1;
    return {
        url: proxiedImage(base + '/thumb.ts', 1600, 65),
        cols: cols, rows: rows, count: count,
        tile_width: 160, tile_height: 90,
        interval_sec: 60
    };
}
function buildHlsPlan(slug, episodeId, hlsUrl, duration, maxHeight) {
    var streams = [{
        id: 'hls-720', protocol: 'hls', container: 'hls', codec: 'h264',
        mime_type: 'application/vnd.apple.mpegurl', url: hlsUrl,
        quality: '720p', width: 1280, height: 720,
        decryption: PLAIN_DECRYPTION
    }];
    var plan = {
        source: SOURCE_ID, item_id: slug, episode_id: episodeId,
        expires_at: nowSec() + 6 * 3600,
        duration_ms: duration > 0 ? duration * 1000 : 0,
        decryption: PLAIN_DECRYPTION,
        streams: streams, next_episode_id: ''
    };
    var thumbs = formatThumbs(hlsUrl, duration);
    if (thumbs) plan.extra = { thumbs: thumbs };
    return plan;
}
function previewPlan(itemId, episodeId) {
    var cached = cache.detail[itemId];
    var url = cached && cached.extra && cached.extra.preview
        ? cached.extra.preview
        : (MEDIA_BASE + '/' + encodeURIComponent(itemId) + '/preview.mp4');
    return {
        source: SOURCE_ID, item_id: itemId, episode_id: episodeId,
        expires_at: nowSec() + 6 * 3600, duration_ms: 0,
        decryption: PLAIN_DECRYPTION,
        streams: [{
            id: 'preview', protocol: 'http', container: 'mp4', codec: 'h264',
            mime_type: 'video/mp4', url: url, quality: 'preview',
            width: 640, height: 360,
            decryption: PLAIN_DECRYPTION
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

/* ----------------------------------------------------------------- ui_page */

function uiPageStart(args) {
    var params = isObj(args.params) ? args.params : {};
    var pageName = trim(txt(args.page) || txt(args.id) || txt(params.page)).toLowerCase();
    var tab = trim(txt(args.tab) || txt(params.tab)).toLowerCase();
    var cursor = clampInt(args.cursor, 1, 100000, 1);
    var sortArg = trim(txt(args.sort) || txt(params.sort));
    var q = trim(firstText(args.q) || firstText(params.q));
    var extras = readExtras(args, params);
    var argTitle = trim(txt(args.title) || txt(params.title));
    if (!pageName) return fail('bad_request', 'page is required');

    if (pageName === 'search') {
        if (!q) return ok(emptyGrid('搜索', '请输入关键词搜索'));
        if (q.length > 100) q = q.slice(0, 100);
        return uiStep({
            op: 'ui_page', kind: 'grid', sub: 'search', pageNum: cursor,
            hrefBase: searchPath(q), title: '搜索：' + q,
            sortArg: sortArg, extras: {}, tabs: [], active_tab: ''
        });
    }
    if (pageName === 'hot' || pageName === 'ranking') {
        var activeTab = 'week';
        if (tab === 'today' || tab === 'week' || tab === 'month') activeTab = tab;
        var tabs = [], i;
        for (i = 0; i < PERIOD_TABS.length; i++) tabs.push({ id: PERIOD_TABS[i].id, title: PERIOD_TABS[i].title });
        return uiStep({
            op: 'ui_page', kind: 'grid', sub: 'hot', pageNum: cursor,
            hrefBase: hotPath(), title: argTitle || '热门排行',
            sortArg: sortArg, extras: { period: activeTab },
            tabs: tabs, active_tab: activeTab
        });
    }
    if (pageName === 'categories') {
        return getStep({
            op: 'ui_page', kind: 'data', sub: 'categories', pageNum: 1,
            title: argTitle || '分类总览'
        }, ORIGIN + categoriesPath(), headerMap());
    }
    if (pageName === 'actresses') {
        var axtras = {};
        if (q) axtras.q = q;
        return uiStep({
            op: 'ui_page', kind: 'data', sub: 'actresses', pageNum: cursor,
            hrefBase: actressesPath(), title: argTitle || '女优总览',
            sortArg: sortArg, extras: axtras, tabs: [], active_tab: ''
        });
    }
    if (pageName === 'category') {
        var label = trim(firstText(args.keyword) || firstText(args.label) || firstText(args.tag) ||
            firstText(args.name) || firstText(params.keyword) || firstText(params.label) ||
            firstText(params.tag) || firstText(params.name));
        if (!label) return fail('bad_request', 'category is required');
        return uiStep({
            op: 'ui_page', kind: 'grid', sub: 'category', pageNum: cursor,
            hrefBase: categoryPath(label), title: argTitle || ('分类：' + label),
            sortArg: sortArg, extras: extras, tabs: [], active_tab: ''
        });
    }
    if (pageName === 'actress') {
        var aname = trim(firstText(args.name) || firstText(args.keyword) || firstText(args.actress) ||
            firstText(params.name) || firstText(params.keyword) || firstText(params.actress));
        if (!aname) return fail('bad_request', 'actress is required');
        return uiStep({
            op: 'ui_page', kind: 'grid', sub: 'actress', pageNum: cursor,
            hrefBase: actressPath(aname), title: argTitle || ('女优：' + aname),
            sortArg: sortArg, extras: {}, tabs: [], active_tab: ''
        });
    }
    if (pageName === 'list' || pageName === 'new') {
        var href = trim(firstText(args.href) || firstText(args.path) || firstText(params.href) || firstText(params.path));
        if (!href && pageName === 'new') href = newPath();
        if (!href) return fail('bad_request', 'href is required');
        if (href.indexOf(ORIGIN) === 0) href = href.slice(ORIGIN.length) || '/';
        else if (/^https?:\/\//i.test(href)) return fail('bad_request', 'unsupported href');
        href = href.replace(/#.*$/, '');
        if (href.charAt(0) !== '/') href = '/' + href;
        return uiStep({
            op: 'ui_page', kind: 'grid', sub: 'list', pageNum: cursor,
            hrefBase: href, title: argTitle,
            sortArg: sortArg, extras: extras, tabs: [], active_tab: ''
        });
    }
    return fail('unsupported', 'unknown page: ' + pageName);
}

function uiPageResume(state, res) {
    if (res.status !== 200) return fail('upstream', 'OnlyAV page HTTP ' + res.status);
    var page = parseInertia(res.body);
    if (!page) return fail('upstream', 'OnlyAV page parse failed');
    var props = page.props;
    var num = clampInt(state.pageNum, 1, 100000, 1);
    if (isObj(props.videos)) return ok(uiGridResult(state, props, num));
    if (props.categories && typeof props.categories.length === 'number') return ok(uiCategoriesResult(state, props));
    if (isObj(props.actresses)) return ok(uiActressesResult(state, props, num));
    return ok(emptyGrid(state.title || 'OnlyAV', '暂无内容'));
}

/* -------------------------------------------------------------- operations */

function startInner(operation, args) {
    if (!isObj(args)) return fail('bad_request', 'invalid operation arguments');
    if (operation === 'feed') {
        var channel = trim(txt(args.channel)).toLowerCase();
        var fpage = clampInt(args.cursor, 1, 100000, 1);
        var fpath = newPath();
        var fextras = null;
        if (channel === 'today' || channel === 'week' || channel === 'month') {
            fpath = hotPath();
            fextras = { period: channel };
        } else if (channel === 'hot') {
            fpath = hotPath();
            fextras = { period: 'week' };
        }
        var furl = ORIGIN + buildUrl(fpath, fpage, '', fextras);
        return getStep({ op: 'feed', page: fpage }, furl, headerMap());
    }
    if (operation === 'new') {
        var npage = clampInt(args.cursor, 1, 100000, 1);
        var nurl = ORIGIN + buildUrl(newPath(), npage, '', null);
        return getStep({ op: 'new', page: npage }, nurl, headerMap());
    }
    if (operation === 'rank_meta') {
        var groups = [{
            key: 'type', title: '榜单', multi: false, options: [
                { id: 'today', label: '今日热门' },
                { id: 'week', label: '本周热门' },
                { id: 'month', label: '本月热门' },
                { id: 'new', label: '最新更新' }
            ]
        }];
        return ok({ groups: groups, defaults: { type: 'week' } });
    }
    if (operation === 'rank') {
        var rtype = trim(txt(args.type) || txt(args.sub) || 'week').toLowerCase();
        var rpage = clampInt(args.cursor, 1, 100000, 1);
        var rpath = newPath();
        var rextras = null;
        if (rtype === 'today' || rtype === 'month') {
            rpath = hotPath();
            rextras = { period: rtype };
        } else if (rtype === 'new') {
            rpath = newPath();
        } else {
            rpath = hotPath();
            rextras = { period: 'week' };
        }
        var rurl = ORIGIN + buildUrl(rpath, rpage, '', rextras);
        return getStep({ op: 'rank', page: rpage }, rurl, headerMap());
    }
    if (operation === 'category') {
        var params = isObj(args.params) ? args.params : {};
        var tag = trim(firstText(args.tag) || firstText(params.tag) || firstText(args.tags) ||
            firstText(params.tags) || firstText(args.type) || firstText(params.type) ||
            firstText(args.category) || firstText(params.category));
        if (!tag) return fail('bad_request', 'category tag is required');
        var cpage = clampInt(args.cursor, 1, 100000, 1);
        var cextras = readExtras(args, params);
        var curl = ORIGIN + buildUrl(categoryPath(tag), cpage, trim(txt(args.sort)), cextras);
        return getStep({ op: 'category', page: cpage }, curl, headerMap());
    }
    if (operation === 'category_meta') {
        return ok({ groups: [] });
    }
    if (operation === 'search') {
        var q = trim(txt(args.q));
        if (!q) return fail('bad_request', 'search query is required');
        if (q.length > 100) q = q.slice(0, 100);
        var spage = clampInt(args.cursor, 1, 100000, 1);
        var surl = ORIGIN + buildUrl(searchPath(q), spage, trim(txt(args.sort)), null);
        return getStep({ op: 'search', page: spage }, surl, headerMap());
    }
    if (operation === 'hero') {
        return getStep({ op: 'hero', page: 1 }, ORIGIN + newPath(), headerMap());
    }
    if (operation === 'detail') {
        var did = normalizeSlug(args.item_id || args.id);
        if (!did) return fail('bad_request', 'invalid item_id');
        return getStep({ op: 'detail', itemId: did }, ORIGIN + videoPath(did), headerMap());
    }
    if (operation === 'episodes') {
        var eid = normalizeSlug(args.item_id || args.id);
        if (!eid) return fail('bad_request', 'invalid item_id');
        var cached = cache.detail[eid];
        if (cached) {
            var cachedDur = cached.extra && cached.extra.duration_sec ? cached.extra.duration_sec : 0;
            return ok(episodeResult(eid, cachedDur));
        }
        return getStep({ op: 'episodes', itemId: eid }, ORIGIN + videoPath(eid), headerMap());
    }
    if (operation === 'play') {
        var pid = normalizeSlug(args.item_id || args.id);
        if (!pid) return fail('bad_request', 'invalid item_id');
        var epid = normalizeSlug(args.episode_id) || pid;
        if (epid !== pid) epid = pid;
        if (args.preview) return ok(previewPlan(pid, epid));
        var pcd = cache.detail[pid];
        if (pcd && pcd.extra && /^https:\/\//i.test(pcd.extra.hls_url || '')) {
            return ok(buildHlsPlan(pid, epid, pcd.extra.hls_url,
                parseInt(pcd.extra.duration_sec, 10) || 0,
                clampInt(args.max_height, 0, 100000, 0)));
        }
        return getStep({
            op: 'play', itemId: pid, episodeId: epid,
            maxHeight: clampInt(args.max_height, 0, 100000, 0)
        }, ORIGIN + videoPath(pid), headerMap());
    }
    if (operation === 'ui_page') {
        return uiPageStart(args);
    }
    return fail('unsupported', 'operation is not supported');
}

function playResume(st, res) {
    if (res.status === 404) return fail('not_found', 'OnlyAV 影片不存在');
    if (res.status !== 200) return fail('upstream', 'OnlyAV HTTP ' + res.status);
    var page = parseInertia(res.body);
    if (!page) return fail('upstream', 'OnlyAV 播放页面解析失败');
    var props = page.props;
    var v = isObj(props.video) ? props.video : {};
    var dur = parseInt(v.duration, 10);
    if (!isFinite(dur) || dur < 0) dur = 0;
    var hls = trim(txt(props.hlsUrl));
    if (!hls) hls = MEDIA_BASE + '/' + encodeURIComponent(st.itemId) + '/video.m3u8';
    if (!/^https:\/\//i.test(hls)) return fail('unsupported', 'OnlyAV 无可用播放地址');
    if (!cache.detail[st.itemId]) {
        var pCoverRaw = trim(txt(v.cover_img)) || (MEDIA_BASE + '/' + encodeURIComponent(st.itemId) + '/preview.jpg');
        rememberDetail(st.itemId, {
            id: st.itemId, item_id: st.itemId, type: 'video',
            title: trim(txt(v.Name)) || st.itemId.toUpperCase(),
            cover: proxiedImage(pCoverRaw, 480, 72),
            extra: {
                vid: st.itemId, episode_id: st.itemId,
                duration_sec: dur, hls_url: hls,
                preview: trim(txt(v.preview_video)) || (MEDIA_BASE + '/' + encodeURIComponent(st.itemId) + '/preview.mp4')
            }
        });
    }
    return ok(buildHlsPlan(st.itemId, st.episodeId || st.itemId, hls, dur, st.maxHeight));
}

function resumeInner(state, response) {
    if (!isObj(state) || !isObj(response)) return fail('bad_request', 'invalid step state');
    var res = response;
    var st = state;
    if (st.op === 'feed' || st.op === 'new' || st.op === 'category' || st.op === 'search' || st.op === 'rank') {
        if (res.status !== 200) return fail('upstream', 'OnlyAV HTTP ' + res.status);
        var lp = parseInertia(res.body);
        if (!lp || !isObj(lp.props.videos)) return fail('upstream', 'OnlyAV 列表解析失败');
        return ok(listResult(lp.props.videos, clampInt(st.page, 1, 100000, 1)));
    }
    if (st.op === 'hero') {
        if (res.status !== 200) return fail('upstream', 'OnlyAV HTTP ' + res.status);
        var hp = parseInertia(res.body);
        if (!hp || !isObj(hp.props.videos)) return fail('upstream', 'OnlyAV 列表解析失败');
        var hl = listResult(hp.props.videos, 1);
        var hitems = hl.items.slice(0, 10);
        return ok({ items: hitems, has_more: false, total: hitems.length });
    }
    if (st.op === 'detail') {
        if (res.status === 404) return fail('not_found', 'OnlyAV 影片不存在');
        if (res.status !== 200) return fail('upstream', 'OnlyAV HTTP ' + res.status);
        var dp = parseInertia(res.body);
        if (!dp || !isObj(dp.props.video)) return fail('not_found', 'OnlyAV 影片不存在');
        var item = detailItem(dp.props, st.itemId);
        if (!item) return fail('not_found', 'OnlyAV 影片不存在');
        rememberDetail(st.itemId, item);
        return ok(item);
    }
    if (st.op === 'episodes') {
        if (res.status === 404) return fail('not_found', 'OnlyAV 影片不存在');
        if (res.status !== 200) return fail('upstream', 'OnlyAV HTTP ' + res.status);
        var ep = parseInertia(res.body);
        if (!ep || !isObj(ep.props.video)) return fail('not_found', 'OnlyAV 影片不存在');
        var edur = parseInt(ep.props.video.duration, 10);
        if (!isFinite(edur) || edur < 0) edur = 0;
        return ok(episodeResult(st.itemId, edur));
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
        id: SOURCE_ID, name: 'OnlyAV', protocol: '2', version: '1.0.1',
        policy: {
            origins: ['https://only-av.com'],
            headers: ['user-agent', 'accept', 'accept-language', 'referer', 'origin', 'content-type', 'accept-encoding'],
            media_domains: ['linodeobjects.com', 'wsrv.nl'],
            metadata_domains: ['linodeobjects.com', 'wsrv.nl'],
            media_headers: {
                'Referer': 'https://only-av.com/',
                'Origin': 'https://only-av.com',
                'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
            }
        },
        ui: {
            default_page: 'home.feed',
            home_tabs: [
                { key: 'new', title: '最新', channel: 'new' },
                { key: 'today', title: '今日热门', channel: 'today' },
                { key: 'week', title: '本周热门', channel: 'week' },
                { key: 'month', title: '本月热门', channel: 'month' }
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
                        { title: '最新更新', icon: 'new', page: 'page', params: { page: 'list', href: LOCALE + '/new', title: '最新更新' } },
                        { title: '热门排行', icon: 'leaderboard', page: 'page', params: { page: 'hot' } },
                        { title: '中文字幕', icon: 'subtitle', page: 'page', params: { page: 'list', href: categoryPath('中文字幕'), title: '中文字幕' } },
                        { title: '分类总览', icon: 'category', page: 'page', params: { page: 'categories' } },
                        { title: '女优总览', icon: 'person', page: 'page', params: { page: 'actresses' } }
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
