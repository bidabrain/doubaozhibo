package com.doubao.live

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 一场比赛 —— 对应 /api/v1/matches/window 的 items[] 和 /api/v1/matches/{id}/page 的 match */
data class Match(
    val id: Int,
    val league: String,
    /** 足球 / 篮球 / … */
    val sport: String,
    val important: Boolean,
    /** UTC，如 2026-12-04T19:30:00Z */
    val matchTime: String,
    val home: String,
    val away: String,
    val homeLogo: String,
    val awayLogo: String,
    val homeScore: Int?,
    val awayScore: Int?,
    /** 0 未开始 / 1 进行中 / 2 已完赛 */
    val status: Int,
    /** 进行中的阶段，如“上半场”“第3节”，可能为空 */
    val progress: String,
) {
    val title get() = "$league $home vs $away"
    val scoreText get() = if (homeScore != null && awayScore != null) "$homeScore - $awayScore" else "VS"
}

/** 一路直播信号，播放页为 {playerOrigin}/play/line/{id} */
data class SignalLine(val id: Int, val name: String)

data class MatchPage(val match: Match, val lines: List<SignalLine>, val playerOrigin: String)

/** /api/v1/matches/window 的结果 */
data class MatchWindow(val items: List<Match>, val hasMoreAfter: Boolean)

class ApiException(msg: String) : IOException(msg)

object Api {
    const val BASE = "https://www.xixizb.com"
    /** 网站在 playbackSettings.playerOrigin 中下发播放器域名，取不到时用这个 */
    private const val DEFAULT_PLAYER_ORIGIN = "https://www.kanqiuge.com"
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
        }
        .build()

    fun abs(path: String): String = when {
        path.isEmpty() || path == "null" -> ""
        path.startsWith("http") -> path
        path.startsWith("//") -> "https:$path"
        else -> BASE + (if (path.startsWith("/")) path else "/$path")
    }

    fun playerUrl(origin: String, lineId: Int) = "${origin.trimEnd('/')}/play/line/$lineId"

    /** 新站接口直接返回 JSON，没有 success/data 包装 */
    private suspend fun getJson(path: String): JSONObject = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(BASE + path).header("Accept", "application/json").build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 404) throw ApiException("接口不存在 (404)，网站可能已改版")
            if (!resp.isSuccessful) throw ApiException("服务器返回异常 (HTTP ${resp.code})")
            try {
                JSONObject(resp.body?.string().orEmpty())
            } catch (e: JSONException) {
                throw ApiException("数据解析失败")
            }
        }
    }

    /** 赛程窗口：from / to 为本地日期 yyyy-MM-dd（含两端） */
    suspend fun matches(from: String, to: String): MatchWindow {
        val d = getJson("/api/v1/matches/window?from=$from&to=$to")
        val arr = d.optJSONArray("items") ?: JSONArray()
        val list = (0 until arr.length()).map { parseMatch(arr.getJSONObject(it)) }
        return MatchWindow(list, d.optBoolean("hasMoreAfter"))
    }

    /** 比赛详情 + 直播信号列表 */
    suspend fun matchPage(id: Int): MatchPage {
        val d = getJson("/api/v1/matches/$id/page")
        val m = d.optJSONObject("match") ?: throw ApiException("比赛不存在")
        val arr = d.optJSONArray("signals") ?: JSONArray()
        val lines = (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            SignalLine(o.optInt("id"), o.optString("name"))
        }.filter { it.id > 0 }
        val origin = d.optJSONObject("playbackSettings")?.optString("playerOrigin")
            ?.takeIf { it.startsWith("http") } ?: DEFAULT_PLAYER_ORIGIN
        return MatchPage(parseMatch(m), lines, origin)
    }

    private fun parseMatch(o: JSONObject): Match {
        val home = o.optJSONObject("home")
        val away = o.optJSONObject("away")
        fun score(key: String) = if (o.isNull(key)) null else o.optInt(key)
        return Match(
            id = o.optInt("id"),
            league = o.optString("league"),
            sport = o.optString("sport"),
            important = o.optBoolean("isImportant"),
            matchTime = o.optString("startsAt"),
            home = home?.optString("name").orEmpty(),
            away = away?.optString("name").orEmpty(),
            homeLogo = abs(home?.optString("logoPath").orEmpty()),
            awayLogo = abs(away?.optString("logoPath").orEmpty()),
            homeScore = score("homeScore"),
            awayScore = score("awayScore"),
            status = when (o.optString("status")) {
                "live" -> 1
                "finished" -> 2
                else -> 0
            },
            progress = o.optJSONObject("progress")?.optString("label").orEmpty(),
        )
    }
}

/** 分类筛选（新站接口不再支持服务端分类，在本地过滤） */
fun Match.inCategory(category: String) = when (category) {
    "important" -> important
    "football" -> sport == "足球"
    "basketball" -> sport == "篮球"
    "other" -> sport != "足球" && sport != "篮球"
    else -> true
}
