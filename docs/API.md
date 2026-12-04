# 豆包直播 App · 接口逻辑说明

原站 `www.doubaozhibo.com` 已 301 跳转到 **西西直播 `https://www.xixizb.com`**（2026-12 改版），App 已改为对接新站。新站前端同样是 Nuxt，以下接口均为其前端调用的公开 JSON 接口，**无需登录**。对应代码见 [`Api.kt`](../app/src/main/java/com/doubao/live/Api.kt)、[`PlayerActivity.kt`](../app/src/main/java/com/doubao/live/PlayerActivity.kt) 和 [`Updater.kt`](../app/src/main/java/com/doubao/live/Updater.kt)。

## 总体流程

```
直播页  ── GET /api/v1/matches/window?from=昨天&to=今天  → 过滤 status=live
赛程页  ── GET /api/v1/matches/window?from=..&to=..     → 每次 3 天，往后翻
                                                  ▼  得到比赛 id（如 860）
播放页  ── GET /api/v1/matches/{id}/page               比赛信息 + 直播信号列表
        ── WebView 打开 {playerOrigin}/play/line/{信号id}   网站官方播放器页面
                                                  ▼
我的页  ── GET api.github.com/repos/bidabrain/doubaozhibo/releases/latest
        ── 下载 Release 中的 APK → 调起系统安装器
```

与旧站最大的不同：
- 没有“直播间列表”接口了，一切以**比赛**为单位，每场比赛下挂若干直播信号。
- 接口**不再支持分类 / 搜索参数**，App 在本地按 `sport` / `isImportant` / 队名过滤。
- 直播流不能再由 App 直接拉取（CDN 对非官方播放器页面的请求返回 403），改为 WebView 加载网站自己的播放器页面，与网站 iframe 嵌入的方式一致。

## 通用约定

| 项目 | 说明 |
| --- | --- |
| 基础地址 | `https://www.xixizb.com` |
| 响应格式 | **直接返回 JSON**，没有旧站的 `{success, code, data}` 包装；接口不存在时为 HTTP 404 空响应 |
| 时间格式 | 比赛时间 `startsAt` 为 **UTC**，如 `2026-12-04T19:30:00Z`，App 转换为手机本地时区显示 |
| 日期参数 | `from` / `to` 按 **北京时间（Asia/Shanghai）** 划分日期！设备不在东八区时必须换算（`Times.day()`），否则会错开一天 |
| 图片地址 | 队徽、联赛 logo 为 `https://www.rtmpcdn.com/uploads/...` 完整地址 |

## 1. 比赛窗口（直播 + 赛程共用）

```
GET /api/v1/matches/window?from={yyyy-MM-dd}&to={yyyy-MM-dd}
```

`from` / `to` 均包含当天，北京时间日期。响应：

```json
{
  "items": [
    {
      "id": 860,
      "league": "德甲",
      "leagueLogoPath": "https://www.rtmpcdn.com/uploads/images/competition-logos/....png",
      "sport": "足球",
      "home": { "id": 49, "name": "拜仁", "logoPath": "https://www.rtmpcdn.com/uploads/images/team-logos/....png" },
      "away": { "id": 47, "name": "帕德博恩", "logoPath": "..." },
      "startsAt": "2026-12-04T19:30:00Z",
      "status": "live",
      "stage": "联赛", "round": "第12轮",
      "homeScore": 1, "awayScore": 0,
      "isImportant": true,
      "replayId": null,
      "progress": { "label": "上半场", "phase": "first_half", "period": 1 }
    }
  ],
  "hasMoreBefore": true,
  "hasMoreAfter": true
}
```

| `status` | 含义 | App 内部值 |
| --- | --- | --- |
| `upcoming` | 未开始 | 0 |
| `live` | 进行中 | 1 |
| `finished` | 已完赛 | 2 |

- `homeScore` / `awayScore` 未开赛时为 `null`。
- `sport` 为中文（`足球` / `篮球` / …）。分类映射：热门 = `isImportant`，足球 / 篮球按 `sport`，其他 = 其余运动。
- 直播页：取“昨天 ~ 今天”（跨零点的比赛可能记在昨天），筛出 `live`，热门优先。
- 赛程页：从今天起每次取 3 天；当前分类下条目太少时自动继续往后取，直到 `hasMoreAfter=false`。

## 2. 比赛详情 + 直播信号

```
GET /api/v1/matches/{id}/page
```

响应（节选）：

```json
{
  "match": { ...同上... },
  "signals": [
    { "id": 3090, "name": "咪咕超清1", "url": "https://www.rtmpcdn.com/live/migu1.m3u8" },
    { "id": 3222, "name": "高清直播1", "url": "https://www.rtmpcdn.com/live/8bc9....m3u8" }
  ],
  "playbackSettings": { "playerOrigin": "https://www.kanqiuge.com", ... },
  "homeHistory": [...], "awayHistory": [...], "headToHead": [...], "standing": {...}
}
```

- `signals` 为空：比赛还没有直播信号（未开赛时常见）。
- 网页上可能多显示一路“1080P直播”，那一路需要官方 App，接口不返回。
- `GET /api/v1/matches/{id}` 只返回 `match` 本身，不含信号。

## 3. 播放

```
WebView 加载 {playerOrigin}/play/line/{signal.id}
例：https://www.kanqiuge.com/play/line/3222
```

- 这是网站自己用 iframe 嵌入的播放器页面（ArtPlayer + hls.js），页面只有视频本身。
- `signals[].url` 虽然是 m3u8，但 CDN 只接受来自官方播放器页面的请求，App 直接请求会得到 403，所以不用 ExoPlayer 直接播放。
- WebView 使用**自带 UA**：伪造与实际内核版本不一致的 UA 会被 CDN 拒绝。
- 只允许在 `playerOrigin` 域名内导航，页面里的外链（广告等）不跳转。
- 播放器的全屏按钮通过 `WebChromeClient.onShowCustomView` 接管。电视 / 横屏设备默认全屏，遥控器 ↑↓ / 频道键切换信号，菜单键选择线路，确认 / 播放键通过 JS 切换暂停。
- Debug 包开启了 WebView 远程调试并把页面 console 输出到 logcat（tag `PlayerWeb`），排查播放问题时可用 `adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>` 接入 DevTools。

> ⚠️ 已知：部分设备 / 网络环境下 CDN 会对播放请求返回 403（表现为播放器提示“视频播放失败”，console 中为 CORS 错误），此时同一设备上的 Chrome 也无法播放，属于服务端限制，App 侧无法处理。

## 4. 应用内更新（GitHub Releases）

```
GET https://api.github.com/repos/bidabrain/doubaozhibo/releases/latest
Accept: application/vnd.github+json
```

| 字段 | 用途 |
| --- | --- |
| `tag_name` | 形如 `v1.0.12`，取最后一段数字作为远端 versionCode |
| `body` | 更新说明，显示在弹窗中 |
| `assets[].name / browser_download_url / size` | 找到第一个 `.apk` 文件用于下载，`size` 用于校验完整性 |
| `html_url` | 下载失败时让用户在浏览器打开 |

版本比较：CI 中 `versionCode = GitHub run_number`，tag 为 `v1.0.<run_number>`，因此 `tag 末尾数字 > BuildConfig.VERSION_CODE` 即为有新版本。

下载与安装：
1. 下载到 `cache/updates/`（先写 `.part`，校验大小后重命名），弹窗显示百分比进度，可取消。
2. 通过 `FileProvider`（authority：`com.doubao.live.files`）生成 `content://` 地址，`ACTION_VIEW` + `application/vnd.android.package-archive` 调起系统安装器。
3. Android 8+ 需“允许安装未知应用”权限：未授权时跳转系统设置页，返回后自动继续安装；部分电视盒子没有该设置页，则直接尝试安装。
4. 所有 Release 都用同一把签名（本机 `~/.android/debug.keystore`，CI 从 secret `DEBUG_KEYSTORE_BASE64` 还原），因此可以直接覆盖安装。

> ⚠️ 前提：该接口匿名访问，**仓库必须是公开的**，否则返回 404。匿名请求有 GitHub 速率限制（每 IP 每小时 60 次）。

App 启动时会静默检查一次，有新版本时在“我的”标签上显示红点。

## 未使用 / 已知的其他接口

| 接口 | 说明 |
| --- | --- |
| `GET /api/v1/matches/live-scores?ids=1,2,3` | 批量实时比分（网站列表页轮询用） |
| `POST /api/v1/live-rooms/hub/negotiate` | SignalR 实时推送（WebSocket） |
| `POST /api/v1/audience/join`、`/heartbeat` | 观看人数统计 |
| `GET /api/v1/members/auth/me` | 当前登录用户（未登录返回 401） |

## 风险提示

- 以上均为网站前端内部接口，没有公开文档，网站改版时可能变化。若 App 出现“接口不存在 (404)”或解析失败，在浏览器开发者工具中重新抓包对照即可。
- 直播画面中的广告是直播源本身压制在画面里的，App 无法去除。
