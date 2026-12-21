package com.simplechat.app.net

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * 回归护栏：自定义服务商可以填 `http://` 端点（GitHub issue #17）。
 *
 * 平台层的明文开关不在代码里，而在**两个文件**上，缺一不可：
 * 1. `app/src/main/AndroidManifest.xml` 的 `<application android:networkSecurityConfig>`
 *    必须指向下面的配置；
 * 2. 配置里的 `base-config` 必须 `cleartextTrafficPermitted="true"`。
 *
 * 少任何一个，OkHttp 都会在**建连之前**抛 `UnknownServiceException: CLEARTEXT
 * communication ... not permitted`，本机网关 / Ollama / 局域网的兼容服务全部连不上，
 * 而界面上只会显示"连接被中断" —— 用户看不出是地址 scheme 的问题。
 *
 * 这张测试直接读源文件而不是运行时查 `NetworkSecurityPolicy`：JVM 单测没有
 * Android 框架，而这个约束本来就写在资源与清单里，读它们才能钉住真正的回归点。
 */
class CleartextTrafficConfigTest {

    @Test
    fun `清单引用了网络安全配置`() {
        val module = if (com.simplechat.app.BuildConfig.RUST_ENABLED) "android-app" else "app"
        val manifest = parse("$module/src/main/AndroidManifest.xml")
        val application = manifest.getElementsByTagName("application").item(0) as? Element
            ?: error("AndroidManifest.xml 里没有 <application>")
        assertEquals(
            "@xml/network_security_config",
            application.getAttributeNS(ANDROID_NAMESPACE, "networkSecurityConfig"),
        )
    }

    @Test
    fun `base-config 放行明文流量`() {
        val config = parse("app/src/main/res/xml/network_security_config.xml")
        val base = config.getElementsByTagName("base-config").item(0) as? Element
            ?: error("network_security_config.xml 里没有 <base-config>")
        assertEquals("true", base.getAttribute("cleartextTrafficPermitted"))
        assertTrue(
            "只放行明文即可，不要把用户 CA / 信任链一起放宽",
            config.getElementsByTagName("trust-anchors").length == 0,
        )
    }

    private fun parse(relativePath: String) = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder()
        .parse(sourceFile(relativePath))

    /**
     * Gradle 单测的工作目录可能是模块目录（`app/`）也可能是仓库根目录，
     * 所以从当前目录逐级往上找，直到看见这个路径。
     */
    private fun sourceFile(relativePath: String): File {
        var dir = File("").absoluteFile
        while (true) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile ?: throw AssertionError(
                "找不到 $relativePath（工作目录：${File("").absolutePath}）",
            )
        }
    }

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
    }
}
