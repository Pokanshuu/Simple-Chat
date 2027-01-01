package com.simplechat.app

import android.app.Application
import android.content.Context
import android.content.ComponentCallbacks2
import com.simplechat.app.ui.theme.WallpaperImageCache
import com.simplechat.app.data.ChatRepository
import com.simplechat.app.data.LocaleHelper
import com.simplechat.app.data.Res
import com.simplechat.app.data.SettingsStore
import com.simplechat.app.db.AppDatabase
import com.simplechat.app.net.ChatApi
import com.simplechat.app.net.SseClient
import com.simplechat.app.net.anthropic.AnthropicApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

class App : Application() {

    lateinit var container: AppContainer
        private set

    override fun attachBaseContext(newBase: Context) {
        // 先按语言设置包一层：数据层 / ViewModel 取词（Res）都走这条路。
        // wrapAppBase 会把**未包装**的 base 记给 LocaleHelper —— 换语言后 Res 要从它现算。
        super.attachBaseContext(LocaleHelper.wrapAppBase(newBase))
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) WallpaperImageCache.clear()
    }

    override fun onCreate() {
        super.onCreate()
        com.simplechat.app.data.CrashDiagnostics.install(this)
        Res.init(this)
        container = AppContainer(this)
        // 「后台继续生成」的前台服务需要 application context（见 BackgroundGeneration）
        com.simplechat.app.data.BackgroundGeneration.install(this)

        // 把 v1.7 之前留在 DataStore 里的**明文** API Key 就地加密。
        // 一次性动作，放在进程启动时做，不与任何界面竞争。
        CoroutineScope(Dispatchers.IO).launch {
            // 这两个迁移都会走到 UniFFI 设置核心（首次访问会加载 8.6MB
            // 原生库并校验全部绑定）。让首帧先画出来，别让冷启动为一次性
            // 数据迁移买单；延迟到 Splash 淡出之后再跑。
            kotlinx.coroutines.delay(1500)
            runCatching {
                container.settingsStore.migrateLegacyApiKey()
                container.settingsStore.migrateApiProfiles()
            }.onFailure { android.util.Log.w("SimpleChat/Settings", "Configuration migration failed: ${it.javaClass.simpleName}") }
        }
    }
}

/**
 * 手写依赖容器。不引入 Hilt / Koin —— 依赖少到这程度，框架是负担。
 * 各 Store 与 Repository 随里程碑逐步填充。
 */
class AppContainer(private val app: Application) {

    val json: Json by lazy { ChatApi.defaultJson() }

    val httpClient: OkHttpClient by lazy { ChatApi.defaultClient() }

    /*
     * 请求体只序列化一次：落成缓存目录里的临时文件，length 与写 socket 共用同一份字节。
     * 见 StreamingRequestBody —— 大历史 + 图片时这是首 token 前最大的一段本地耗时。
     */
    private val sseClient: SseClient by lazy { SseClient(httpClient, json, app.cacheDir) }

    private val anthropicApi: AnthropicApi by lazy { AnthropicApi(httpClient, json, app.cacheDir) }

    val chatApi: ChatApi by lazy { ChatApi(httpClient, sseClient, anthropicApi, json) }

    val settingsStore: SettingsStore by lazy { SettingsStore(app) }

    val database: AppDatabase by lazy { AppDatabase.build(app) }

    val chatRepository: ChatRepository by lazy { ChatRepository(database, app) }

    /** 云同步协调器（docs/40）：网络/编排/数据三层分开，这里只做装配。 */
    val syncCoordinator: com.simplechat.app.data.sync.SyncCoordinator by lazy {
        com.simplechat.app.data.sync.SyncCoordinator(app, chatRepository, settingsStore)
    }

    /**
     * OpenCode Go 的路由标识（`x-opencode-session`），安装级稳定即可。
     * 后续会持久化到 DataStore，避免每次启动变化。
     */
    val openCodeSessionId: String by lazy { java.util.UUID.randomUUID().toString() }
}
