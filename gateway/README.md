# SourceProtocol V2：红果单文件源

本目录只保留新版 V2 的交付物：

| 文件 | 说明 |
| --- | --- |
| `hongguo-v2.js` | 真实红果 V2 源，单文件 ES5，约 428 KB（1.0.4：首页 feed/hero 快速首屏、`related_works` 并行与缓存修复、全量清晰度保留、弹幕单窗游标与去重、meta/热搜账号隔离缓存、播放匿名化、源更新 sidecar 与审查修复） |
| `thisav2-v2.js` | ThisAV V2 源（源名 `ThisAv2`，插件 id `thisav2-v2`），manifest 声明 `ech`，封面横屏、动态预览视频、多张进度条雪碧图、HLS 播放计划；云端地址 `https://freeplayer.8a5.cn/sources/thisav2-v2.js`（同时部署 `.sha256`） |
| `thisav2-v2.js.sha256` | `thisav2-v2.js` 的 LF 归一化 SHA-256 sidecar |
| `README.md` | 接口、上游流程、宿主接入与边界 |

V2 的约定不变：源只分发 JavaScript，不附带 DLL、Go 网关或本地 HTTP 服务；目录和播放计划请求由宿主执行，媒体由播放组件直连 CDN。V1 HTTP 网关已废弃并删除，不作为 V2 失败后的回退。

## 插件接口

`hongguo-v2.js` 定义全局 `__FP_SOURCE_V2`：

| 成员 | 形状 |
| --- | --- |
| `manifest` | `{id: "hongguo-v2", name, protocol: "2", capabilities: [...]}`，见下方操作表 |
| `start(operation, args)` | 返回一个步骤 |
| `resume(state, response)` | 返回下一步骤；`response` 为 `{status, body}`，`body` 是 UTF-8 文本 |

步骤为 `{type:"http", request, state}`、`{type:"parallel", requests, state}`、`{type:"result", data}` 或 `{type:"error", code, message}`。`state` 只是本次操作的 JSON 数据，由宿主在执行 HTTP 后原样返还；插件不依赖全局变量、文件、监听端口或 `require`。宿主在 `args` 里携带 `__feed_fast: true` 时首页推荐先返回发现页基础卡片并把大体积 cell/change 续页留给下一次分页请求；携带 `__parallel: true` 表示支持并行步骤；`parallel` 步骤包含 1–8 个 HTTP 请求，宿主需并发执行（建议并发上限 6–8，仍受请求次数、请求/响应字节与总超时预算约束），并按原顺序通过 `{responses:[{status, body}, …]}` 回传给 `resume`。旧宿主不会收到并行步骤，插件自动退回串行链路。

### 操作

| 操作 | 参数（主要） | 返回 | 上游 |
| --- | --- | --- | --- |
| `search` | `q`, `cursor`, `limit`, 可选 `filter` | `ItemPage` | `/reading/bookapi/search/tab/v`（`tab_type=11`；`filter` 映射为 `selected_items`：`short_play` / `comic` / `ai_comic` / `film`） |
| `detail` | `item_id` | `Item`（含 `extra.tags/actors/roles/related_novel` 等） | 主信息与系列封面来自 `video_tab/video_detail` GET（失败回退旧 GET），再用 V5 签名 POST `/novel/player/video_detail/v1/` 补全原著/标签/主演/计数；POST 封面与 GET 不一致时不覆盖 GET 的系列封面 |
| `episodes` | `item_id`, `cursor` | `EpisodePage` | 详情 `video_list` 按 `vid_index` 排序，最多 1000 条/页（一次快照返回） |
| `play` | `item_id`, `episode_id`, `quality`, `max_height`, `preview`, `skip_warm` | 播放计划 | 五条取流线路 + PUGC 1001 回退 + VVC OS-player/fallback_api 重试；支持 `key_seed` 0xa8 AES-CBC 密封地址、对象形式 `video_list`、`dynamic_video_list`/`dynamic_audio_list`（DASH 元数据在 `extra`） |
| `feed` / `hero` | `channel`, `cursor`, `limit`, `refresh` | `ItemPage` / `[]Item` | `bookmall/tab/v` + `cell/change/v` 续页 |
| `suggest` | `q` | `SuggestResult` | `/reading/bookapi/search/suggest/v1/` |
| `rank` / `rank_meta` | `type`, `sub`, `panel`, `cursor` | `ItemPage` / `RankMeta` | `bookmall/cell/change/v1/`（含演员榜 `ugc_user_data` 与筛选面板 `panel_*`；`rank_meta` 按请求的 `type`/`sub` 拉取并固定默认项；`panel` 编码进游标跨页保留，显式重传 `panel` 时优先生效） |
| `new` / `calendar` | `gender` 或 `date`, `cursor` | `ItemPage` / `CalendarResult` | `/reading/user/subscribe/list/v1/` |
| `category` / `category_meta` | `params`, `tag`, `cursor` | `ItemPage` / `FilterGroup[]` | `/reading/distribution/category/landpage/v1/` |
| `album` / `related` | `item_id` | `ItemPage` | `/reading/bookapi/plan/v1/`（`single_col_same_ip_series` / `select_panel_recommend`） |
| `related_works` | `item_id`, 可选 `title/cover/description/tags/category/content_type/related_novel` | `{novel, adaptations:[{item,kind,label,current}], comics, recommends}` | 聚合原著、同系列/同原著/同名改编：支持并行步骤时，系列/推荐/标题/漫剧搜索与漫剧频道在同一次并发批次（约 2 个网络往返），随后并行批量 `multi_video_detail` 补全候选与季信息，失败按主机并行重试；旧宿主自动退回串行链路。标题已提供时不再重复请求详情，原著可从补全候选中恢复；结果按账号+条目在脚本内缓存 5 分钟；匿名通用 cell 不作为相关推荐，去重并分组 |
| `favorites` | `cursor`, `limit` | `ItemPage` | 云端收藏：`bookshelf/video/list/v`（需 `__auth.user_id`）+ `distribution/book_pack_fields/v1/` 补全剧名/封面 |
| `history` | `cursor`, `limit` | `ItemPage` | 云端历史：聚合 `read_history/list/v` 的 `book_type=2/3/4`，同一剧集按更靠后的集数/进度及更新时间合并，游标 `h1.` 记录各类型 offset 与完成状态；附 `vid/vid_index/position_ms/duration_ms/read_timestamp_ms/book_type` 等 |
| `likes` | `cursor`, `limit` | `ItemPage` | 云端点赞：`ugc/action/mget/v`（`object_type_list=6,15,10`，按集返回点赞记录） |
| `follows` | `cursor`, `limit` | `ItemPage` | 追更列表：`novel/articleapi/relation/get_user_action/v1/`（`action_channel=9`） |
| `reservations` | `cursor`, `limit`, 可选 `online` | `ItemPage` | 预约列表：`reading/user/subscribe/list/v1/`；未传 `online` 时先待上线再以 `o:` 游标切到已上线 |
| `favorite` / `follow` / `reserve` / `reserve_delete` / `like` | `item_id`, 布尔开关 / `episode_id` / `item_ids`,`online` | `{...state}` | 账号写操作：legacy Medusa + gzip JSON 签名 POST（书架更新、`do_action`、预约、取消预约） |
| `progress` | `item_id`, `episode_id`, `episode_index`, `position_sec`, `duration_sec` | `{saved}` | 同时写 `read_progress/upload/v` 与 `read_history/update/v`，保持跨端历史/进度同步 |
| `share` | `item_id`, 可选 `episode_id` | `{link,target}` | `reading/user/share/short_url/`：按旧网关规则构造 `novelquickapp.com/hongguo/...` 落地页并换取短链 |
| `stats` | `ids` 或 `item_id`, 可选 `vid` | `{stats:{id:ItemStats}}` | 保留操作实现，但 manifest 不再声明该能力；详情/信息流已内联计数与点赞态，避免重复拉取整份详情 |
| `account` | 无（使用宿主传入 `__auth`） | `{logged_in,user_id,biz_user_id,user_name,avatar}` | 先用 `/passport/account/info/v2/` 校验会话（过期返回 `error_code=13`，不再把游客资料误判为已登录），再取 `/reading/user/info/v1/`（回退 `/v`）补全昵称/头像；缺少 `biz_user_id` 视为账号未初始化并返回明确提示 |
| `comments` / `comments_reply` | `item_id`, `episode_id`, `kind`, `comment_id`, `cursor`, `limit` | `CommentPage`（含 `score`、`score_count`、回复 `reply_to`/`is_reply`、`images:[{url,thumb_url,width,height}]`，允许纯图片评论） | 评论 API（自带 `fqArgus`/`fqLadon`/`fqGorgon`）+ `api5-normal-sinfonlineb.fqnovel.com`；剧评返回评分与每评分数；图片来自 `common.content.image_data_list.image_data` |
| `danmaku` | `item_id`, `episode_id`, `duration_sec`, `offset_sec`, `cursor` | `DanmakuPage` | 评论 API `comment_source=601` 分窗拉取；一次最多读取 20 窗，超限时返回 `m1.` 续页 `next/next_cursor` 与 `has_more`；宿主携带 `__danmaku_cursor: true` 时每次只拉 1 窗立即返回续页游标，便于首屏弹幕先显示、后台增量合并 |
| `comment_add` / `comment_reply` / `danmaku_send` | `item_id`, `episode_id`, `kind`, `text`, 可选 `offset_sec` / `comment_id` | `{id,text,kind,offset}` | 需登录；评论/剧评走 `comment/add` 或 `reply/add`，弹幕走 `comment/add`（`comment_type=20`、`offset` 毫秒、`comment-source=601`），评论 API 独立签名并携带账号 Cookie/`x-tt-token` |
| `comment_delete` / `comment_like` | `comment_id`, `kind` / `liked`, `item_id`, `episode_id` | `{ok}` / `{comment_id,liked}` | `comment/del/v1`、`comment/do_action/v1`（点赞/取消 8/9，object_type=2） |
| `report_comment` | `comment_id`, `kind`/`comment_type`, `reason_id`, `reason` | `{ok}` | `comment/report/v1/` 用户主动举报；沿用旧网关捕获路径，源站会对无效或自身评论返回参数错误 |
| `emoticons` | 可选 `search_type`（1 搜索/2 热门/4 我的）, `keyword`, `count`, `offset` | `{items:[{id,name,url}]}` | `/reading/ugc/comment/emoticon/v`（默认热门 50 条） |
| `emojis` | 无 | `{map:{"[微笑]":"https://…","[吃瓜]":"https://…"}}` | 内置 256 项短码→表情图片映射：214 个规范短码 + 42 个常用别名（如 `[吃瓜]`→`[吃瓜群众]`、`[爱慕]`→`[色]`、`[笑哭]`），图片为表情 CDN 的 WebP/PNG；Android/Windows 评论/回复/剧评/弹幕渲染图片并在未加载或失败时回退短码文本 |
| `upload_picture` | `filename`, `data_base64` | `{url,web_uri}` | `/reading/reader/upload/picture/` multipart 上传，返回签名图片 URL |
| `hot_search` | 无 | `{guesses:[{word,…}], boards:[{name,items:[…]}]}` | `plan/v1` `from=search_input_page`，解析 Lynx cell |
| `person` | `user_id` | `{user_id,name,avatar,description,tags,labels,followers,likes}` | `/reading/user/profile/get/v1/` |
| `person_works` | `user_id`, `cursor` | `ItemPage` | `/novel/commentapi/user/profile/<user_id>/v1`（先取“剧作” tab，再分页） |

`search_filter` / `auth` 只是宿主可声明的能力标记；宿主用 `capabilities` 判断是否显示筛选控件和登录入口。manifest 的 `ui.home_tabs` 声明 `推荐/真人剧/漫剧/关注`。所有目录/详情/人物/评论接口都使用 V5 `X-Medusa` + `X-Helios` + `X-Gorgon`；`parseEnvelope` 会先给 19 位大整数 ID 加引号，避免 `JSON.parse` 丢精度。`args.__auth` 由宿主注入到读请求（Cookie + `x-tt-token`），`play` 始终使用匿名设备。读接口的 19 位 ID 只补齐 16 位以上数字，减少大响应上的无谓正则替换。云端列表在 JS 内按账号+查询键缓存 60 秒，写入操作（点赞/收藏/追更/预约/进度）立即失效对应缓存，切页与详情页状态探测不再重复打上游。

## 上游流程

| 阶段 | 请求 | 说明 |
| --- | --- | --- |
| 设备 | `POST https://log5-applog-lq.fqnovel.com/service/2/device_register/?req_id=…&tt_data=a` | 请求体是 TTEncrypt 二进制（magic + 32B key + AES-128-CBC），头里带 `X-SS-STUB`。响应取 `device_id_str` / `install_id_str`。 |
| 搜索 | `GET https://api5-normal-*.fqnovel.com/reading/bookapi/search/tab/v?…` | `tab_type=11`，`X-Helios`（73932 profile）+ `X-Medusa`；游标为 `offset\|search_id\|passback`。 |
| 详情/分集 | `GET …/reading/bookapi/video_tab/video_detail/v1/?video_series_id=…&vs_id_type=1` | 4 台读主机轮换；失败后回退旧 `/novel/player/video_detail/v1/?series_id=…`。分集按 `vid_index` 排序并按 100 条分页。 |
| 播放多集入口 | `GET …/reading/bookapi/video_tab/multi_video_model/v1/?<抓包顺序 query>&video_id=…&video_platform=1024&need_all_video_definition=1` | 线路 `video_tab_multi`：查询按客户端抓包顺序（不排序），UA 74532，`Accept-Encoding: gzip`，`X-Helios`（74332 profile）+ `X-Medusa` V3，匿名 guest Cookie。 |
| 播放单集入口 | `GET …/reading/bookapi/video_tab/video_model/v1/?<同一 query>` | 线路 `video_tab_single`：AB 开关的另一半；query/签名/头与 multi 相同，返回单个 `video_model.video_list`。 |
| player V5 入口 | `POST https://api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/player/v1` | 线路 `player_v5`：真实 V5 `X-Medusa`（SEAL、F13 变体、动态设备环境）+ `X-Helios` V5 + `X-Khronos`；body 为 gzip JSON，`X-SS-STUB`=MD5(gzip)，并带 V5 `X-Gorgon`。不发送 Argus/Ladon。 |
| player V5 模型入口 | `POST https://api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/v1/` | 线路 `player_v5_model`：签名/请求体与 `player_v5` 相同，换另一条 V5 播放路由。 |
| player legacy 兜底 | `POST https://api5-normal-sinfonlinea.fqnovel.com/novel/player/video_model/v1/` | 线路 `player_legacy`：V5 `X-Medusa` + 真实 Argus 551（Simon-64/128 + AES-CBC）与 Ladon（34 轮 ARX）+ V5 `X-Gorgon`；明文 JSON body，带 `X-SS-STUB`。 |
| VVC 兜底 | `GET <video_model.fallback_api>&codec_type=3` | 主模型只有 `bytevc2` 时，取模型里签名的 ByteDance VOD `fallback_api`，只把 `codec_type` 改为 3（bytevc1/HEVC），保留其余签名参数；返回 `video_info.data` 里的新 `video_model`。 |

五条取播放模型线路按动态顺序尝试，每条线路使用该线路主域名；上次成功的线路优先；同一线路连续 2 次 `HTTP 200 + 空 body` 会冷却 45 s 并排到最后，但仍作为兜底重试；业务 code（如 101113）立即返回，不触发冷却。全部线路空包时最多换 2 台匿名设备再重试（设备注册 + 5 线路 × 3 台 = 17 次请求，完整落在 23 次请求预算内），仍失败返回 `not_found`（非法集号也是明确业务错误）。

`video_tab` GET 主线路接受 legacy Medusa V3；V5/legacy POST 线路使用内嵌的 `646637794` license、V5 SEAL、F13 变体 5/12、真实 Argus 551/Ladon，以及由设备档案动态生成的 V5 环境。`player_captured` 和宿主签名桥仍不在这个单文件里；签名桥也不参与线路健康度。`spade_a` 的 CENC 内容密钥在 JS 内用原 `ContentKey` 变换导出。

## 身份与登录

- 匿名设备：宿主未传 `args.__device` 时，`start` 才生成并注册一台新设备；Android/Windows 宿主会缓存并**持久化**匿名设备档案，跨操作、跨启动复用，避免每次冷启动先等设备注册。
- 账号：宿主完成官方 passport 扫码、官方 web passport 验证码或旧 `hglogin.8a5.cn` 浏览器登录后，把 `{cookie, token, user_id}` 通过 `args.__auth` 传入；读接口、云端资料库与 `account` 携带账号 Cookie / `x-tt-token` 并把 `user_is_login` 置为 1。播放保持匿名，只带 guest cookie。
- 云端资料库：登录后宿主读取 `favorites/history/likes/follows/reservations`，写入 `favorite/like/follow/reserve/reserve_delete`，播放器通过 `progress` 实时同步历史/进度（每 5 秒及切集/暂停/退出时刷新，同时刷新本地续播缓存）。Windows/Android 登录态直接以云端列表展示，预约拆分待上线/已上线，点赞按剧集分组展示，追更显示观看进度，详情页会后台合并云端历史以显示“继续观看”；未登录时回退本地资料库。分享短链、评论/弹幕发送、回复、删除、点赞、表情与举报均已接入；Windows/Android 下载可按 CENC 解密保存为本地 MP4 离线播放。

## 播放计划

```json
{
  "source": "hongguo-v2",
  "item_id": "7655313736701316120",
  "episode_id": "7655315657646427198",
  "expires_at": 1797692194,
  "duration_ms": 224584,
  "next_episode_id": "7655315709727099966",
  "streams": [
    {"id":"1080p","quality":"1080p","url":"https://v5-reading-video-a.qznovelvod.com/…","protocol":"http","container":"mp4","codec":"hevc","mime_type":"video/mp4","width":1080,"height":1920,
     "decryption":{"location":"client","scheme":"cenc-ctr","algorithm":"cenc-aes-ctr","required":true,"key_hex":"784f6aa875a51937cf126225d38901fe","iv_size":8}}
  ],
  "decryption": {
    "location": "client", "scheme": "cenc-ctr", "algorithm": "cenc-aes-ctr",
    "required": true, "key_hex": "784f6aa875a51937cf126225d38901fe", "iv_size": 8
  }
}
```

- 全部清晰度都返回；默认第一项不超过 1080p，`max_height` / `quality` 参与排序，高档位留在尾部供播放器切换。
- 宿主可传 `content_type`（详情/列表项的 `extra.content_type`）以跳过播放前重复的详情请求；信息流列表项会映射首集 `extra.vid`，预览无需再拉详情/分集。
- 当前样本集的 5 档都是 `hevc`（`bytevc1`）；代码保留 `bytevc2`、`h264` 的映射。
- 全片播放（`preview=false`）在存在非 VVC 流时优先过滤 `bytevc2`，避免桌面播放器无 VVC 解码器；信息流预览保留 VVC。
- 如果主模型只有 `bytevc2`，JS 会查询模型自带的签名 `fallback_api`（`codec_type=3`）拿 bytevc1/HEVC 流；这解决“没有 VVC 解码器”的问题，但不是 H.264 转码。
- 每个流对象都携带 `decryption`：加密流为 `location/scheme/algorithm/required/key_hex/iv_size`（可选 `kid_hex`），明文流为 `{"location":"none","scheme":"none","required":false}`；所有流密钥一致时同时提升为计划级 `decryption`，密钥不同时计划级保持明文而由逐流字段携带真实密钥，宿主按选中流解密；缺失 `spade_a`、格式非法或密钥不是 32 位十六进制的加密流会被跳过（若没有可用流则返回 `unsupported`）。客户端按 CENC-AES-CTR 解密字节。

## 宿主需要什么

宿主需要提供二进制请求体、gzip 解压、二进制/文本响应和 CENC/HEVC 播放能力。运行本文件至少需要以下由**宿主配置授予**的能力：

1. **请求头白名单**（按插件、按 origin）：`User-Agent`、`Cookie`、`Accept`、`Content-Type`、`Content-Encoding`、`Accept-Encoding`、`X-Helios`、`X-Medusa`、`X-Gorgon`、`X-Argus`、`X-Ladon`、`X-Khronos`、`X-SS-STUB`、`log-encode-type`、`sdk-version`、`passport-sdk-version`、`x-vc-bdturing-sdk-version`、`x-ss-dp`、`x-tt-token`。
2. **二进制请求体**：请求步骤接受 `body_base64`，宿主解码后按原始字节发送。设备注册必须用它。
3. **响应解压**：宿主自动处理 `Content-Encoding: gzip`，`resume` 只拿到 UTF-8 文本。
4. **预算**：每操作最多约 24 次请求（JS 自身在第 24 次尝试继续发请求时返回 `upstream` 预算错误）、总时长 45 s（Android 90 s）、单次响应 8 MiB（Android 24 MiB），单步输出 16 MiB。宿主必须放开这些上限，否则 `hero`/详情等大响应会被拒绝；评论/弹幕响应缺少列表字段时 JS 最多重发 2 次，不无限重试；播放失败重试按“每条线路主域名 + 最多 2 台设备轮换”控制在 17 次请求内。
5. **精确 HTTPS origin + 元数据后缀**：注册/读/播放共 8 个 origin；另需给 `fallback_api` 放行**元数据域名后缀** `snssdk.com`、`fqnovel.com`、`bytedance.com`、`bytevcloudapi.com`、`toutiaoapi.com`（仍是 HTTPS、公网 DNS、禁跳转）。origin：
   `log5-applog-lq.fqnovel.com`、`api5-normal-lq.fqnovel.com`、`api5-normal-lf.fqnovel.com`、`api5-normal-hl.fqnovel.com`、`api3-normal-lq.fqnovel.com`、`reading.snssdk.com`、`api5-normal-sinfonlinea.fqnovel.com`、`api5-normal-sinfonlineb.fqnovel.com`（评论/弹幕/部分云端资料库）、`api5-normal-sinfonlinec.fqnovel.com`。
6. **媒体域名后缀白名单**：红果 CDN 主机是动态的（`v5-reading-video-a.qznovelvod.com` 等），无法逐个 origin 固定。宿主配置允许后缀（如 `qznovelvod.com`），仍要求 HTTPS、公网 DNS、禁跳转。
7. **播放契约**：允许 `codec` 为 `h264|hevc|bytevc2`；允许逐流或计划级 `decryption.location = "client"`、`algorithm = "cenc-aes-ctr"`、`key_hex`（32 hex）、可选 `kid_hex`（32 hex）和 `iv_size = 8`，选中流优先使用自己的 `decryption`；把 key 交给客户端的 CENC 解密器，不能把加密 URL 直接交给普通播放器。
8. **Cookie 隔离**：宿主不得附加自己的 Cookie；插件只携带自己构造的 `install_id`，不读取其他源或账号的凭据。禁跳转、禁 URL 凭据、大小限制保持不变。

宿主配置示例（字段名可随实现调整，语义不变）：

```json
{
  "script": "hongguo-v2.js",
  "plugin_id": "hongguo-v2",
  "metadata_origins": [
    "https://log5-applog-lq.fqnovel.com",
    "https://api5-normal-lq.fqnovel.com",
    "https://api5-normal-lf.fqnovel.com",
    "https://api5-normal-hl.fqnovel.com",
    "https://api3-normal-lq.fqnovel.com",
    "https://reading.snssdk.com",
    "https://api5-normal-sinfonlinea.fqnovel.com",
    "https://api5-normal-sinfonlineb.fqnovel.com",
    "https://api5-normal-sinfonlinec.fqnovel.com"
  ],
  "media_domains": ["qznovelvod.com"],
  "metadata_domains": ["snssdk.com", "fqnovel.com", "bytedance.com", "bytevcloudapi.com", "toutiaoapi.com"],
  "request_headers": [
    "user-agent", "cookie", "accept", "accept-encoding", "content-type", "content-encoding",
    "x-helios", "x-medusa", "x-gorgon", "x-argus", "x-ladon", "x-khronos", "x-ss-stub",
    "log-encode-type", "sdk-version", "passport-sdk-version", "x-vc-bdturing-sdk-version",
    "x-ss-dp", "x-ss-req-ticket", "x-xs-from-web", "comment-source", "server-channel",
    "x-tt-token", "lc", "x-reading-request"
  ],
  "media_codecs": ["hevc", "h264", "bytevc2"],
  "request_body_base64": true
}
```

> 允许 Cookie/签名头只对**该插件配置的 origin**生效，不要做成全局任意头透传。媒体后缀只放行真实 CDN 的注册域。

## 云端分发与更新

客户端从本地缓存立即启动（Windows 启动不再等待云端下载，Android 启动不发起网络刷新）；显式更新/云端分发地址为 `https://freeplayer.8a5.cn/sources/hongguo-v2.js`。

更新检查采用双文件：脚本本体 `hongguo-v2.js` + 旁边的校验文件 `hongguo-v2.js.sha256`（内容为 64 位 SHA-256，兼容 `sha256sum` 的 `<hex>  hongguo-v2.js` 格式）。客户端先请求体积很小的 `.sha256`，与本地已安装脚本的 SHA-256 比较：相同则不发完整 JS 请求；不同才下载 `hongguo-v2.js` 并要求下载内容的 SHA-256 与校验文件一致。旧部署没有 `.sha256` 时客户端自动回退为原来的整文件下载比较。部署 `hongguo-v2.js` 时必须同时上传同目录的 `hongguo-v2.js.sha256`（极光 `jiguang.js` 同理可放 `jiguang.js.sha256`）。校验文件按 Git 仓库中的 LF 内容生成；若静态托管上传的是 Windows 工作区 CRLF 文件，请先转换为 LF，或按实际上传字节重新生成 `.sha256`。新版客户端的 sidecar/推荐源校验会同时接受原始字节与 CRLF↔LF 规范化后的哈希，避免仅因换行符不同导致启动或更新失败。源站、请求头和媒体后缀等权限仍由宿主内置配置授予，脚本不能扩大权限。

## 真实登录账号验证（2026-12-20）

使用宿主保存的真实红果登录会话，通过最终同步版本 `hongguo-v2.js` 联网验证：

- 账号：`/passport/account/info/v2/` + `/reading/user/info/v1/` 正确返回登录用户。
- 云端列表：历史/收藏/点赞/追更/预约均返回真实数据；读取耗时约 350–460 ms，JS 60 秒列表缓存二次读取为 0 请求。
- 播放进度：连续两次 `progress`（间隔 5 秒）均收到 `read_progress/upload/v` 与 `read_history/update/v` 的 `code=0`，云端历史回读位置/时间戳更新；随后恢复原进度。
- 写操作：收藏、点赞（按集）、追更、预约/取消预约均完成真实写入→云端回读→恢复原状态。
- 评论/弹幕：真实发送评论、回复、点赞、发送弹幕、删除与图片上传均成功并返回上游 ID；表情接口 `search_type=2` 返回热门表情列表；举报接口用无效评论验证进入源站参数校验（`103001`），源站拒绝举报自身/无效评论；真实评论图片解析返回 `images`（HEIC `url`/`thumb_url` 与宽高）。
- 目录：榜单面板 `rank_meta` 返回 `panel_*` 分组，按面板筛选与 `next_cursor` 翻页正常且跨页无重叠；收藏分页实测 50+42 条无重叠；评论空包重试会递增 `httpCount` 并在重试耗尽后返回空页而不是无限循环。

## 已验证

本机联网连续播放同一部剧均为 `result`，并分别强制只走 `video_tab_multi`、`player_v5`、`player_v5_model`、`player_legacy` 四条线路验证：四条都返回 HEVC 流与 CENC key。V5 SEAL 对 8 条 SDK 金标向量逐字节一致；Argus 551 与 Ladon 对固定 nonce 的 Go 向量逐字节一致。另验证了非法集号立即返回 `not_found`（业务 code，不触发线路冷却），以及强制 multi 空包后切换线路、再换设备重试的顺序。CENC key 为 `784f6aa875a51937cf126225d38901fe`。这是匿名只读验证，不涉及账号；媒体字节未下载。

## 已知边界

- **匿名设备缓存**：宿主不传 `args.__device` 时，插件才注册新设备；一次播放全部线路空包时仍会临时换 2 台设备重试。Android/Windows 已持久化匿名设备并在启动时复用；长期高频调用仍可能触发上游限流。
- **账号与写入边界**：宿主已接入扫码、官方验证码与浏览器登录，读接口/`account` 使用账号态、播放保持匿名；`account` 用 passport 校验后再取资料，过期会话会被明确判为未登录。历史、收藏、点赞、追更、预约、播放进度、分享、评论/弹幕/举报与 CENC 本地下载均已接入；Android 直连/CENC 下载任务持久化、并发 2、暂停/失败/重启后从 `.part` 续传；仍不提供本地网关/转码。
- **评论图片边界**：评论/回复读取并展示上游 `image_data_list` 图片；红果评论发布接口没有可用的图片附件字段（真实账号实测猜测字段被上游忽略），因此评论发布只发文本，不编造上传参数。
- **无网关转码**：V2 不启动本地网关，因此无法把 bytevc2 全片转成 H.264。JS 会返回真实 codec；VVC-only 时走 `fallback_api` 换 HEVC；仍不能解的客户端由宿主显式报不支持。需要“全片默认 H.264”的验收项必须另配转码器/网关，单文件本身做不到。
- **player_captured / 签名桥**：player_captured 需要宿主抓包回放，签名桥需要宿主提供 HTTP 端点；V2 插件没有宿主配置通道，因此两者仍只保留为文档线路。V5 SEAL、F13、Argus 551/Ladon 已内嵌，不依赖这些线路。
- **纯 JS 直连**：依赖客户端 CENC 能力和 HEVC 解码；不支持 CENC 或 HEVC 的宿主会显式失败，不会回退代理。
- **封面**：沿用旧版 Go `JPEGCover` 规则，把签名 `/novel-pic/` 封面（含 `.heic/.heif`）改写为 `https://p3-novel.byteimg.com/...~tplv-shrink:640:0.image` 的 JPEG 地址（绝对 URL 也正确解析路径，不再因判断相对路径失败而返回 HEIC）；其他签名路径不能改模板（会 403），保留原 URL 并由宿主解码（Android Coil；Windows WIC，缺失 HEIF 扩展时跳过该封面/预览，不再依赖 FFmpeg）。
- **详情 ID**：真实 `video_detail` 的 `series_id` 是 19 位数字，`JSON.parse` 会丢精度；插件用请求里的 `item_id` 作为详情/分集身份。
- **单文件维护**：`hongguo-v2.js` 是唯一脚本交付物（另配同内容 SHA-256 的 `hongguo-v2.js.sha256` 校验文件供更新检查）；修改时直接改脚本，不要再拆出 `require` 或外部表文件。签名表已以十六进制字符串内嵌。


## 通用 V2 扩展：ECH、动态预览与多图雪碧图（其他源可复用）

以下字段属于 SourceProtocol V2 的通用约定，任何单文件 V2 源都可以声明；宿主默认关闭，只有源声明且宿主策略放行时才生效。

### 1. 源级 ECH（`manifest.ech`）

```js
manifest: {
  id: 'thisav2-v2', name: 'ThisAv2', protocol: '2', version: '1.0.0',
  ech: { enabled: true, domains: ['thisav2.com'] },
  capabilities: ['feed', 'hero', 'search', 'detail', 'episodes', 'play', ...]
}
```

- 默认关闭：未声明 `ech`（或 `enabled:false`）的源完全不使用 ECH；宿主不会因为其他源/全局开关自动开启。
- 源内声明后，宿主仅对列出的 **域名**（当前源自身允许的 origin/域名后缀内）启用 DoH + ECH 直连；脚本不能借此扩大 origins 或 headers 权限。
- 每个域名只能在其宿主授予的 origin/请求域名范围内声明，越权声明会被宿主拒绝（manifest 无效）。
- 传输流程：AliDNS DoH 查 `cloudflare-ech.com` 的 HTTPS(65) 记录取 `ech="..."` → base64 解码 ECHConfigList（TTL 缓存）→ DNSPod DoH 解析目标 A 记录 + Cloudflare Anycast 兜底 → TLS 1.3 + ECH 握手，必须 `ECHAccepted=true`，拒绝/失败时用 DoH 刷新配置重试，不降级为明文 SNI。
- 宿主实现：Windows 使用 rustls ECH（`fp-local-js` 的 `V2ReqwestTransport`），Android 使用 Conscrypt 2.8.0 ECH（`OkHttpLocalJsV2Transport`）。`manifest.ech` 由宿主在 V2 加载时校验，仅对该源请求生效。

### 2. 封面、动态预览视频与进度条雪碧图

- **横屏封面**：`Item.cover` 可由源返回任意宽高比（ThisAV 为 16:9/3:2 横图）；详情/播放可选提供 `extra.backdrop` / `extra.cover_large`。
- **动态预览**：列表项 `extra.preview` 可带短预览视频 URL（ThisAV 为 `https://d.surrit.com/<id>/preview.mp4`，短 H.264 MP4）。宿主在列表/信息流预览时会以 `play` 操作携带 `args.preview=true` 请求播放计划；源可直接返回一个短时长明文 MP4 计划（`streams[0]` 为 `protocol:"http", container:"mp4", mime_type:"video/mp4"` 的 preview 流），无需再请求完整页面。列表项建议同时带 `extra.vid` / `extra.episode_id` 指向首集，省去 `episodes` 预请求。
- **多图进度条雪碧图**：播放计划 `extra.thumbs` 支持单图或多图：

```json
{
  "url": "https://c.surrit.com/<uuid>/seek/_0.jpg",
  "urls": ["https://.../seek/_0.jpg", "https://.../seek/_1.jpg"],
  "cols": 6, "rows": 6,
  "count": 5259,
  "tile_width": 300, "tile_height": 168,
  "interval_sec": 2.0
}
```

  - `urls` 为可选数组（没有时回退单 `url`）；每张图切成 `cols × rows` 个小图；
  - `count` 为所有图片合计的小图数量（ThisAV 等于 `pic_num`），宿主按全局序号 `index` 取 `sheet = index / (cols*rows)`、`tile = index % (cols*rows)`，再定位 `col/row`；
  - `interval_sec > 0` 时按时间取帧，否则按进度比例取 `count` 内序号；
  - Windows 与 Android 均按需加载当前 sheet（Android 悬停/拖动时异步加载对应 sheet 并缓存；Windows 端在进度条悬停时加载当前 sheet）。

### 3. HLS 播放计划与宿主媒体头

V2 播放计划在原有「直连 MP4 + 明文/CENC」契约上增加 HLS 分支：

```json
streams: [{
  "id": "hls-1080", "protocol": "hls", "container": "hls", "codec": "h264",
  "mime_type": "application/vnd.apple.mpegurl",
  "url": "https://c.surrit.com/<uuid>/1080p/video.m3u8",
  "quality": "1080p", "width": 1920, "height": 1080,
  "decryption": {"location": "none", "scheme": "none", "required": false}
}]
```

- 所有流需同为 HLS（`protocol="hls"`、`container="hls"`、`mime_type="application/vnd.apple.mpegurl"`），`codec` 允许 `h264`/`hevc`；计划级与流级 `decryption` 必须为明文（`required:false`）。HLS 与 MP4 流不能混在同一个计划中。
- 媒体 URL 必须落在宿主授予的 media origin/域名后缀白名单内（ThisAv2 为 `surrit.com`）；脚本**不能**自带媒体请求头，CDN 所需 `Referer`/`Origin`/`User-Agent` 由宿主插件配置（`media_headers`）固定注入：
  - Windows：V2 HLS 计划通过本地 loopback HLS 代理（fp-hls）改写播放列表并注入宿主媒体头，播放器只访问 `127.0.0.1`；
  - Android：Media3 `HlsMediaSource` + `DefaultHttpDataSource`，宿主媒体头作为默认请求头应用到播放列表与全部分段；`extra.thumbs` 多图寻址、`extra.subtitle_url` 等既有扩展保持兼容。
- 这些字段均为可选扩展，不改变已有 MP4/CENC 源的行为；其他源可以按同样契约接入横屏封面、预览视频、雪碧图和 HLS。

## ThisAv2 源（`thisav2-v2.js`）

- 目标：`https://thisav2.com/`（Cloudflare 站点，域名 SNI/系统 DNS 被污染）；manifest：`id: "thisav2-v2"`, `name: "ThisAv2"`, `ech: {enabled:true, domains:["thisav2.com"]}`。
- 能力：`feed` / `hero`（最新、今日/本周/本月热门、中文字幕等频道）、`search`、`detail`、`episodes`（单片一集）、`play`（HLS 多清晰度 360p/480p/720p/1080p + `preview:true` 短预览 MP4）、`rank` / `rank_meta`、`new`、`category` / `category_meta`。
- 宿主必须内置插件策略（脚本不能扩大权限）：
  - `allowed_origins`: `https://thisav2.com`
  - `allowed_headers`: `user-agent`, `accept`, `accept-language`, `referer`, `origin`, `content-type`, `accept-encoding`
  - `media_domains` / `request_domains`: `surrit.com`（`c.surrit.com` 播放列表与分段、`d.surrit.com` 封面/预览/VTT）
  - `media_headers`: `Referer: https://thisav2.com/`, `Origin: https://thisav2.com`, 浏览器 `User-Agent`
  - ECH 由 manifest 声明、宿主校验域名后仅对该源启用；宿主策略中必须已授予 `thisav2.com`。
- 部署：`https://freeplayer.8a5.cn/sources/thisav2-v2.js` 与 `thisav2-v2.js.sha256` 同目录部署；推荐源列表条目 `{id:"src_thisav2", kind:"local-js", name:"ThisAv2", source_id:"thisav2-v2", package_url:"https://freeplayer.8a5.cn/sources/thisav2-v2.js", package_sha256:"<sidecar>", package_size:<bytes>, package_version:"1.0.0", ...}`。
- 已知边界：仅匿名访问，无账号/收藏/评论/下载能力；播放依赖宿主允许 HLS 流（Media3 HlsMediaSource / fp-hls 代理）与宿主注入的 Referer；封面为横屏图，列表/详情按源返回比例展示；`surrit.com` 使用 HTTP/2 或规范头大小写访问（c.surrit.com 对 HTTP/1.1 小写头会返回 403）。

### 4. Cloudflare 人机验证（ECH 挑战）

- 触发：ECH 请求收到 `cf-mitigated: challenge` 或 403/429/503 的 `Just a moment...` / `Attention Required! | Cloudflare` 页面（含 `challenges.cloudflare.com`、`/cdn-cgi/challenge-platform/`、`cf-chl` 等标记）。
- Windows：宿主识别挑战后打开一个独立 Edge/Chrome 验证窗口（使用固定浏览器 UA、独立临时 profile 与 `--proxy-server=http://127.0.0.1:<port>`、`--ignore-certificate-errors`）；本地代理对目标域名做 TLS 终结并把所有 HTTP 请求经 ECH 直连转发，其他域名（如 `challenges.cloudflare.com`）直接隧道。Cloudflare 自动 JS 校验通过后自动关闭窗口并继续原请求；若出现交互式 Turnstile/验证码，由用户在窗口内人工完成，完成后同样自动继续。
- Android：宿主启动 `EchVerifyActivity`（WebView，`androidx.webkit.ProxyController` 仅对 WebView 设置本地代理；本地代理仅对目标域名 MITM 并经 Conscrypt ECH 转发，`onReceivedSslError` 仅放行内嵌校验证书），同样支持自动 JS 挑战和人工 Turnstile；完成后关闭页面并重试原请求。
- 验证凭据：代理捕获 `Set-Cookie` 中的 `cf_clearance`、`__cf_bm`、`cf_chl_*` 等并持久化（Windows `%APPDATA%/FreePlayer2/ech_cookies.json`，Android `filesDir/thisav2_ech_cookies.json`），后续 ECH 请求自动附带 `Cookie` 且 UA 与验证窗口一致；再次遇到挑战会先清理旧 Cloudflare cookie 再重新验证。
- 失败/超时：用户取消或 180 秒内未完成时返回明确的“需要人工安全验证”错误，不降级为明文 SNI。
- 源脚本无需处理验证页面；只按普通 V2 请求获得正常内容或错误即可。

### 5. 程序内版本更新测速

宿主更新安装包前会并发对以下候选地址做一次有上限的 Range 测速（256 KB，5–7 秒超时），按实测吞吐从快到慢排序后下载，失败自动回退下一个候选：

- `https://wget.la/https://github.com/...`
- `https://v4.gh-proxy.org/https://github.com/...`
- `https://gh-proxy.org/https://github.com/...`
- `https://github.com/...`（原生）

Windows 与 Android 均已实现；版本检查（API / version.txt / sha256.txt）仍保持多上游兜底。
