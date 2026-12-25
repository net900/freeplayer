var __FP_SOURCE = {
  api: 1,
  id: 'jiguang',
  name: '极光影视',
  version: '1.0.0',
  description: '极光影视，支持 1080P 直连播放',
  upstream: 'https://hellociqryx6e.com',
  direct_media: true,
  capabilities: ['feed', 'search', 'detail', 'episodes', 'play', 'category', 'rank', 'new', 'ui_manifest', 'download'],
  brand: { theme: { seed: '#7C4DFF', mode: 'auto' } },

  ui: {
    default_page: 'list.category',
    theme: { seed: '#7C4DFF', mode: 'auto' },
    new_gender_tabs: false,
    home_tabs: [
      { key: 'home', title: '推荐', channel: 'home' },
      { key: '1', title: '电影', channel: '1' },
      { key: '2', title: '剧集', channel: '2' },
      { key: '3', title: '综艺', channel: '3' },
      { key: '4', title: '动漫', channel: '4' },
      { key: '88', title: '短剧', channel: '88' }
    ],
    navigation: [
      {
        title: '内容',
        icon: 'home',
        items: [
          { title: '首页', icon: 'home', page: 'list.category' },
          { title: '搜索', icon: 'search', page: 'search' },
          { title: '榜单', icon: 'leaderboard', page: 'list.rank' },
          { title: '新上', icon: 'fiber_new', page: 'list.new' }
        ]
      },
      {
        title: '分类',
        icon: 'category',
        items: [
          { title: '电影', icon: 'movie', page: 'list.category', params: { tags: '1' } },
          { title: '剧集', icon: 'tv', page: 'list.category', params: { tags: '2' } },
          { title: '综艺', icon: 'mic', page: 'list.category', params: { tags: '3' } },
          { title: '动漫', icon: 'animation', page: 'list.category', params: { tags: '4' } },
          { title: '短剧', icon: 'bolt', page: 'list.category', params: { tags: '88' } }
        ]
      },
      {
        title: '片库',
        icon: 'video_library',
        items: [
          { title: '历史', icon: 'history', page: 'library.history' },
          { title: '收藏', icon: 'favorite', page: 'library.favorites' },
          { title: '下载', icon: 'download', page: 'library.downloads' }
        ]
      }
    ],
    labels: {
      play: '播放',
      'detail.tab.episodes': '选集',
      'detail.hot_label': '热度',
      'new.tab.recommend': '最新'
    }
  },

  urls: {
    feed: function (ctx) {
      ctx = ctx || {};
      var channel = ctx.channel ? String(ctx.channel) : '';
      var page = num(ctx.page, 1);
      var size = num(ctx.limit, 20);
      if (channel === '' || channel === 'home') {
        return api('/anonymous/v1/home/all/list', { clientType: '1', pageNum: page });
      }
      return api('/anonymous/video/list', {
        type1: channel,
        sort: '1',
        pageNum: page,
        pageSize: size
      });
    },
    search: function (ctx) {
      ctx = ctx || {};
      return api('/anonymous/video/searchByWordPageable', {
        keyword: ctx.q != null ? String(ctx.q) : '',
        pageNum: num(ctx.page, 1),
        pageSize: num(ctx.limit, 20)
      });
    },
    category: function (ctx) {
      ctx = ctx || {};
      var type = ctx.type ? String(ctx.type) : '';
      if (!type) {
        return api('/anonymous/v1/home/all/list', { clientType: '1', pageNum: 1 });
      }
      return api('/anonymous/video/list', {
        type1: type,
        v_class: ctx.genre ? String(ctx.genre) : '',
        area: ctx.area ? String(ctx.area) : '',
        year: ctx.year ? String(ctx.year) : '',
        lang: ctx.role ? String(ctx.role) : (ctx.lang ? String(ctx.lang) : ''),
        sort: sortValue(ctx.sort),
        pageNum: num(ctx.page, 1),
        pageSize: num(ctx.limit, 20)
      });
    },
    new: function (ctx) {
      ctx = ctx || {};
      var type = typeFromGender(ctx.gender);
      if (type === 'home') {
        return api('/anonymous/v1/home/all/list', { clientType: '1', pageNum: 1 });
      }
      return api('/anonymous/video/list', {
        type1: type,
        sort: '1',
        pageNum: num(ctx.page, 1),
        pageSize: num(ctx.limit, 20)
      });
    },
    rank: function (ctx) {
      ctx = ctx || {};
      return api('/anonymous/v1/rank/all', { clientType: '1' });
    },
    detail: function (ctx) {
      return api('/anonymous/video/detail', { id: ctx && ctx.id ? String(ctx.id) : '' });
    },
    play: function (ctx) {
      ctx = ctx || {};
      return api('/anonymous/v2/video/episode/url', {
        id: ctx.item_id ? String(ctx.item_id) : '',
        nid: ctx.nid ? String(ctx.nid) : ''
      });
    },
    suggest: function (ctx) {
      ctx = ctx || {};
      return api('/anonymous/video/associateByWord', {
        keyword: ctx.q != null ? String(ctx.q) : '',
        pageNum: 1,
        pageSize: num(ctx.limit, 10)
      });
    },
    hero: function (ctx) {
      return api('/anonymous/home/banner', { clientType: '1' });
    },
    categoryMeta: function (ctx) {
      ctx = ctx || {};
      return api('/anonymous/v1/get/filer/list', {
        type1: ctx.type ? String(ctx.type) : '1'
      });
    }
  },

  headers: function (ctx) {
    var url = ctx && ctx.url ? String(ctx.url) : '';
    var params = queryParams(url);
    var ts = String(Date.now());
    return {
      'User-Agent': UA,
      'Referer': BASE + '/',
      'Origin': BASE,
      'Accept': 'application/json, text/plain, */*',
      'client-type': '1',
      'authorization': '',
      'deviceId': DEVICE,
      't': ts,
      'sign': sign(params, ts)
    };
  },

  parseList: function (text, ctx) {
    ctx = ctx || {};
    var body = parseJson(text);
    var data = body && body.data ? body.data : null;
    if (!data) return { items: [], next: '', total: 0 };

    var channel = ctx.channel ? String(ctx.channel) : '';
    var page = num(ctx.page, 1);
    var size = num(ctx.limit, 20);
    var isHome = channel === 'home' || (channel === '' && !!data.homeNewMoviePageData);
    if (isHome && page > 1) {
      return { items: [], next: '', total: 0 };
    }

    var rows = [];
    var seen = {};
    if (isHome) {
      var sections = [
        'homeNewMoviePageData',
        'homeBroadcastPageData',
        'newestTvPageData',
        'newestVarietyPageData',
        'newestCartoonPageData',
        'newestShortTvPageData',
        'homeManagerPageData',
        'homeTrailerPageData'
      ];
      // 各版块轮流取值，首页与英雄卡片才不会全是同一类。
      var groups = [];
      var longest = 0;
      for (var i = 0; i < sections.length; i++) {
        var box = data[sections[i]];
        var list = box && box.list ? box.list : [];
        groups.push(list);
        if (list.length > longest) longest = list.length;
      }
      for (var row = 0; row < longest; row++) {
        for (var g = 0; g < groups.length; g++) {
          if (row >= groups[g].length) continue;
          var entry = groups[g][row];
          var id = String(entry.vodId);
          if (seen[id]) continue;
          seen[id] = true;
          rows.push(entry);
        }
      }
    } else {
      rows = data.list || [];
    }

    if (isHome) rows = rows.slice(0, size);
    var items = [];
    for (var k = 0; k < rows.length; k++) items.push(toItem(rows[k]));
    var total = num(data.totalCount, items.length);
    var done = isHome || total <= page * size;
    return { items: items, next: done ? '' : String(page + 1), total: total };
  },

  parseDetail: function (text, ctx) {
    var body = parseJson(text);
    var data = body && body.data ? body.data : null;
    if (!data) return null;
    var raw = data.episodeList || [];
    var ordered = [];
    for (var i = 0; i < raw.length; i++) {
      var nid = raw[i].nid;
      if (nid == null) continue;
      ordered.push({
        order: i,
        sort: raw[i].sort != null ? num(raw[i].sort, i + 1) : i + 1,
        nid: String(nid),
        title: raw[i].name ? String(raw[i].name) : ('第' + (i + 1) + '集')
      });
    }
    ordered.sort(function (a, b) {
      return a.sort - b.sort || a.order - b.order;
    });
    var episodes = [];
    for (var j = 0; j < ordered.length; j++) {
      episodes.push({
        nid: ordered[j].nid,
        index: ordered[j].sort,
        title: ordered[j].title
      });
    }
    var item = toItem(data);
    if (!item.episode_count) item.episode_count = episodes.length;
    return {
      item: item,
      lines: [{ sid: '1', name: '默认线路', episodes: episodes }]
    };
  },

  parsePlay: function (text, ctx) {
    var body = parseJson(text);
    var data = body && body.data ? body.data : null;
    var list = data && data.list ? data.list : [];
    var entries = [];
    var seen = {};
    for (var i = 0; i < list.length; i++) {
      var item = list[i];
      if (!item || !item.url) continue;
      var url = String(item.url);
      if (seen[url]) continue;
      seen[url] = true;
      var height = num(item.resolution, 0);
      var label = height > 0
        ? String(height) + 'P'
        : (item.resolutionName ? String(item.resolutionName) : '高清');
      entries.push({
        url: url,
        name: label,
        height: height,
        extra: { need_login: item.needLogin === true, flag: item.flag === true }
      });
    }
    if (!entries.length) return null;
    entries.sort(function (a, b) { return b.height - a.height; });
    return {
      url: entries[0].url,
      name: entries[0].name,
      streams: entries
    };
  },

  parseRank: function (text, ctx) {
    ctx = ctx || {};
    var body = parseJson(text);
    var data = body && body.data ? body.data : null;
    if (!data) return { items: [], next: '', total: 0 };
    var keys = {
      movie: 'movieRank',
      tv: 'tvRank',
      show: 'showRank',
      variety: 'showRank',
      anim: 'animRank',
      anime: 'animRank',
      playlet: 'playletRank',
      short: 'playletRank'
    };
    var type = ctx.type ? String(ctx.type) : 'movie';
    var rankKey = keys[type] || 'movieRank';
    var periods = data[rankKey] || {};
    var period = periodValue(ctx.time);
    var rows = periods[period] || periods['3'] || [];
    var items = [];
    for (var i = 0; i < rows.length; i++) {
      var item = toItem(rows[i]);
      item.extra.rank = i + 1;
      items.push(item);
    }
    return { items: items, next: '', total: items.length };
  },

  rankMeta: function () {
    return {
      groups: [
        {
          key: 'outer',
          title: '榜单',
          multi: false,
          options: [
            { id: 'movie', label: '电影' },
            { id: 'tv', label: '剧集' },
            { id: 'show', label: '综艺' },
            { id: 'anim', label: '动漫' },
            { id: 'playlet', label: '短剧' }
          ]
        },
        {
          key: 'sub',
          title: '时间',
          multi: false,
          options: [
            { id: '1', label: '日榜' },
            { id: '2', label: '周榜' },
            { id: '3', label: '月榜' }
          ]
        }
      ],
      defaults: { outer: 'movie', sub: '3' }
    };
  },

  parseSuggest: function (text) {
    var body = parseJson(text);
    var rows = body && body.data ? body.data : [];
    if (rows && rows.words) rows = rows.words;
    var words = [];
    for (var i = 0; rows && i < rows.length; i++) {
      var word = rows[i];
      if (typeof word === 'object' && word) word = word.word || word.name || '';
      word = word == null ? '' : String(word);
      if (word) words.push(word);
    }
    return { words: words };
  },

  parseHero: function (text) {
    var body = parseJson(text);
    var rows = body && body.data ? body.data : [];
    if (rows && rows.items) rows = rows.items;
    var items = [];
    for (var i = 0; i < rows.length; i++) {
      var row = rows[i] || {};
      var video = row.videoData || null;
      if (!video || video.vodId == null) continue;
      var item = toItem(video);
      item.extra.backdrop = row.img || row.imgDay || '';
      if (!item.title && row.name) item.title = String(row.name);
      items.push(item);
    }
    return { items: items };
  },

  parseCategoryMeta: function (text, ctx) {
    // 首页（没有分类 id）不显示筛选条；分类页按该分类返回筛选组。
    var type = ctx && ctx.type ? String(ctx.type) : '';
    if (!type) return { groups: [] };
    var body = parseJson(text);
    var data = body && body.data ? body.data : null;
    if (!data) return { groups: [] };
    var box = data[type] || data['1'] || {};

    var groups = [];
    var genre = filterOptions(box.plotList);
    if (genre.length) groups.push({ key: 'genre', title: '类型', multi: false, options: genre });
    var area = filterOptions(box.districtList);
    if (area.length) groups.push({ key: 'category_dim_theme', title: '地区', multi: false, options: area });
    var year = filterOptions(box.yearList);
    if (year.length) groups.push({ key: 'category_dim_epoch', title: '年份', multi: false, options: year });
    var lang = filterOptions(box.languageList);
    if (lang.length) groups.push({ key: 'category_dim_role', title: '语言', multi: false, options: lang });
    groups.push({
      key: 'sort',
      title: '排序',
      multi: false,
      options: [
        { id: '1', label: '最新' },
        { id: '3', label: '最热' },
        { id: '4', label: '评分' }
      ]
    });
    return { groups: groups };
  }
};

var BASE = __FP_SOURCE.upstream;
var API = '/api/mw-movie';
var KEY = 'cb808529bae6b6be45ecfab29a4889bc';
var DEVICE = '9b2f4c61-7a3d-4e8b-9c15-2f6d8a0e5b73';
var UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

function filterOptions(rows) {
  var out = [];
  for (var i = 0; rows && i < rows.length; i++) {
    var text = rows[i].itemText ? String(rows[i].itemText) : '';
    if (!text) continue;
    out.push({ id: text, label: text });
  }
  return out;
}

function stripTags(value) {
  return String(value)
    .replace(/<[^>]*>/g, ' ')
    .replace(/&nbsp;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/g, "'")
    .replace(/\s+/g, ' ')
    .trim();
}

function num(value, fallback) {
  var n = parseInt(value, 10);
  return isNaN(n) ? fallback : n;
}

function api(path, params) {
  var parts = [];
  var keys = Object.keys(params || {});
  for (var i = 0; i < keys.length; i++) {
    var value = params[keys[i]];
    if (value === '' || value == null) continue;
    parts.push(encodeURIComponent(keys[i]) + '=' + encodeURIComponent(String(value)));
  }
  return API + path + (parts.length ? '?' + parts.join('&') : '');
}

function sortValue(sort) {
  var s = sort == null ? '' : String(sort);
  if (!s || s === 'default') return '';
  if (s === '1' || s === '2' || s === '3' || s === '4') return s;
  if (s === 'time' || s === 'new' || s === '最新') return '1';
  if (s === 'hits' || s === 'hot' || s === '最热') return '3';
  if (s === 'score' || s === '评分') return '4';
  return '';
}

function typeFromGender(gender) {
  var value = gender == null ? '' : String(gender);
  if (value === '' || value === '2' || value === 'all') return 'home';
  if (value === '1' || value === 'male') return '1';
  if (value === '0' || value === 'female') return '2';
  if (value === 'tv') return '2';
  if (value === '3' || value === 'variety') return '3';
  if (value === '4' || value === 'anime') return '4';
  if (value === '88' || value === 'short') return '88';
  return '1';
}

function periodValue(time) {
  var t = time == null ? '' : String(time);
  if (t === '1' || t === '2' || t === '3') return t;
  if (t === 'day' || t === '日') return '1';
  if (t === 'week' || t === '周') return '2';
  return '3';
}

function parseJson(text) {
  if (!text) return null;
  try {
    return JSON.parse(text);
  } catch (e) {
    return null;
  }
}

function toItem(row) {
  row = row || {};
  var id = row.vodId != null ? String(row.vodId) : '';
  var tags = [];
  if (row.vodClass) {
    var parts = String(row.vodClass).split(',');
    for (var i = 0; i < parts.length; i++) {
      if (parts[i]) tags.push(parts[i]);
    }
  }
  if (row.type && tags.indexOf(String(row.type)) < 0) tags.push(String(row.type));
  var badges = [];
  if (row.vodRemarks) badges.push(String(row.vodRemarks));
  return {
    source: 'jiguang',
    id: id,
    item_id: id,
    type: 'series',
    title: row.vodName ? String(row.vodName) : '',
    cover: row.vodPic ? String(row.vodPic) : '',
    description: stripTags(row.vodBlurb || row.vodContent || ''),
    episode_count: num(row.vodTotal, 0),
    tags: tags,
    badges: badges,
    updated_at: row.vodPubdate ? String(row.vodPubdate) : '',
    extra: {
      score: row.vodScore != null ? row.vodScore : 0,
      year: row.vodYear ? String(row.vodYear) : '',
      area: row.vodArea ? String(row.vodArea) : '',
      remarks: row.vodRemarks ? String(row.vodRemarks) : ''
    }
  };
}

function queryParams(url) {
  var result = {};
  var mark = url.indexOf('?');
  if (mark < 0) return result;
  var query = url.slice(mark + 1);
  var hash = query.indexOf('#');
  if (hash >= 0) query = query.slice(0, hash);
  var pairs = query.split('&');
  for (var i = 0; i < pairs.length; i++) {
    var pair = pairs[i];
    if (!pair) continue;
    var eq = pair.indexOf('=');
    var key = eq < 0 ? pair : pair.slice(0, eq);
    var value = eq < 0 ? '' : pair.slice(eq + 1);
    key = decodePart(key);
    value = decodePart(value);
    if (value === '' || value === 'undefined' || value === 'null') continue;
    result[key] = value;
  }
  return result;
}

function decodePart(value) {
  try {
    return decodeURIComponent(value.replace(/\+/g, ' '));
  } catch (e) {
    return value;
  }
}

function sign(params, ts) {
  var keys = Object.keys(params || {}).sort();
  var parts = [];
  for (var i = 0; i < keys.length; i++) {
    var value = params[keys[i]];
    if (value === '' || value == null) continue;
    parts.push(keys[i] + '=' + value);
  }
  var head = parts.length ? parts.join('&') + '&' : '';
  var raw = head + 'key=' + KEY + '&t=' + ts;
  return sha1(md5(raw));
}

function utf8Bytes(text) {
  var bytes = [];
  for (var i = 0; i < text.length; i++) {
    var code = text.charCodeAt(i);
    if (code < 0x80) {
      bytes.push(code);
    } else if (code < 0x800) {
      bytes.push(0xc0 | (code >> 6), 0x80 | (code & 0x3f));
    } else if (code >= 0xd800 && code <= 0xdbff && i + 1 < text.length) {
      var low = text.charCodeAt(i + 1);
      if (low >= 0xdc00 && low <= 0xdfff) {
        var pair = 0x10000 + ((code - 0xd800) << 10) + (low - 0xdc00);
        i++;
        bytes.push(
          0xf0 | (pair >> 18),
          0x80 | ((pair >> 12) & 0x3f),
          0x80 | ((pair >> 6) & 0x3f),
          0x80 | (pair & 0x3f)
        );
        continue;
      }
      bytes.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f));
    } else {
      bytes.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f));
    }
  }
  return bytes;
}

function hexLE(value) {
  var out = '';
  for (var i = 0; i < 4; i++) {
    var byte = (value >>> (i * 8)) & 0xff;
    out += (byte < 16 ? '0' : '') + byte.toString(16);
  }
  return out;
}

function hexBE(value) {
  var out = '';
  for (var i = 3; i >= 0; i--) {
    var byte = (value >>> (i * 8)) & 0xff;
    out += (byte < 16 ? '0' : '') + byte.toString(16);
  }
  return out;
}

function md5(text) {
  var msg = utf8Bytes(text);
  var n = msg.length;
  var words = [];
  for (var i = 0; i < n; i++) {
    words[i >> 2] = (words[i >> 2] || 0) | (msg[i] << ((i % 4) * 8));
  }
  words[n >> 2] = (words[n >> 2] || 0) | (0x80 << ((n % 4) * 8));
  var length = (((n + 8) >> 6) + 1) * 16;
  while (words.length < length) words.push(0);
  words[length - 2] = (n * 8) | 0;
  words[length - 1] = Math.floor(n / 536870912);

  var a0 = 0x67452301;
  var b0 = 0xefcdab89 | 0;
  var c0 = 0x98badcfe | 0;
  var d0 = 0x10325476;
  var shifts = [
    7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
    5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
    4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
    6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21
  ];
  var chips = [];
  for (var j = 0; j < 64; j++) {
    chips[j] = Math.floor(Math.abs(Math.sin(j + 1)) * 4294967296) | 0;
  }

  for (var offset = 0; offset < words.length; offset += 16) {
    var a = a0;
    var b = b0;
    var c = c0;
    var d = d0;
    for (var round = 0; round < 64; round++) {
      var f;
      var g;
      if (round < 16) {
        f = (b & c) | (~b & d);
        g = round;
      } else if (round < 32) {
        f = (d & b) | (~d & c);
        g = (5 * round + 1) % 16;
      } else if (round < 48) {
        f = b ^ c ^ d;
        g = (3 * round + 5) % 16;
      } else {
        f = c ^ (b | ~d);
        g = (7 * round) % 16;
      }
      var sum = (a + f + chips[round] + words[offset + g]) | 0;
      var shift = shifts[round];
      var next = (b + ((sum << shift) | (sum >>> (32 - shift)))) | 0;
      a = d;
      d = c;
      c = b;
      b = next;
    }
    a0 = (a0 + a) | 0;
    b0 = (b0 + b) | 0;
    c0 = (c0 + c) | 0;
    d0 = (d0 + d) | 0;
  }
  return hexLE(a0) + hexLE(b0) + hexLE(c0) + hexLE(d0);
}

function sha1(text) {
  var msg = utf8Bytes(text);
  var bits = msg.length * 8;
  msg.push(0x80);
  while (msg.length % 64 !== 56) msg.push(0);
  var high = Math.floor(bits / 4294967296);
  msg.push((high >>> 24) & 0xff, (high >>> 16) & 0xff, (high >>> 8) & 0xff, high & 0xff);
  msg.push((bits >>> 24) & 0xff, (bits >>> 16) & 0xff, (bits >>> 8) & 0xff, bits & 0xff);

  var h0 = 0x67452301;
  var h1 = 0xefcdab89 | 0;
  var h2 = 0x98badcfe | 0;
  var h3 = 0x10325476;
  var h4 = 0xc3d2e1f0 | 0;
  var w = new Array(80);

  for (var i = 0; i < msg.length; i += 64) {
    var j;
    for (j = 0; j < 16; j++) {
      w[j] = ((msg[i + j * 4] << 24) |
        (msg[i + j * 4 + 1] << 16) |
        (msg[i + j * 4 + 2] << 8) |
        msg[i + j * 4 + 3]) | 0;
    }
    for (j = 16; j < 80; j++) {
      var xor = w[j - 3] ^ w[j - 8] ^ w[j - 14] ^ w[j - 16];
      w[j] = (xor << 1) | (xor >>> 31);
    }
    var a = h0;
    var b = h1;
    var c = h2;
    var d = h3;
    var e = h4;
    for (j = 0; j < 80; j++) {
      var f;
      var k;
      if (j < 20) {
        f = (b & c) | (~b & d);
        k = 0x5a827999;
      } else if (j < 40) {
        f = b ^ c ^ d;
        k = 0x6ed9eba1;
      } else if (j < 60) {
        f = (b & c) | (b & d) | (c & d);
        k = 0x8f1bbcdc;
      } else {
        f = b ^ c ^ d;
        k = 0xca62c1d6;
      }
      var temp = (((a << 5) | (a >>> 27)) + f + e + k + w[j]) | 0;
      e = d;
      d = c;
      c = (b << 30) | (b >>> 2);
      b = a;
      a = temp;
    }
    h0 = (h0 + a) | 0;
    h1 = (h1 + b) | 0;
    h2 = (h2 + c) | 0;
    h3 = (h3 + d) | 0;
    h4 = (h4 + e) | 0;
  }
  return hexBE(h0) + hexBE(h1) + hexBE(h2) + hexBE(h3) + hexBE(h4);
}
