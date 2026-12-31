package app.boxadb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbBoxTest {

    @Test
    fun validIpv4() {
        assertTrue(AdbBox.isValidIpv4("192.168.1.100"))
        assertTrue(AdbBox.isValidIpv4("10.0.0.1"))
        assertTrue(AdbBox.isValidIpv4(" 172.16.0.255 "))
    }

    @Test
    fun invalidIpv4() {
        assertFalse(AdbBox.isValidIpv4(""))
        assertFalse(AdbBox.isValidIpv4("192.168.1"))
        assertFalse(AdbBox.isValidIpv4("192.168.1.256"))
        assertFalse(AdbBox.isValidIpv4("192.168.1.a"))
        assertFalse(AdbBox.isValidIpv4("192.168.1.1.1"))
    }

    @Test
    fun progressFormatEscapesPercent() {
        // 回归：v0.1.0 推送进度文字里 % 未转义，Formatter 抛
        // UnknownFormatConversionException 导致真机闪退
        val percent = 42
        val text = "推送中 $percent%%（%.1f / %.1f MB，%.1f MB/s）"
            .format(10.5, 25.0, 3.2)
        assertTrue(text.startsWith("推送中 42%（10.5 / 25.0 MB"))
    }

    @Test
    fun explainFailureTranslatesCommonErrors() {
        assertTrue(
            AdbBox.explainFailure("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]")
                .contains("降级")
        )
        assertTrue(
            AdbBox.explainFailure("Failure [INSTALL_FAILED_NO_MATCHING_ABIS: ...]")
                .contains("arm64")
        )
        assertTrue(
            AdbBox.explainFailure(
                "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match]"
            ).contains("签名")
        )
    }

    @Test
    fun dangerousCommandsNeedConfirmation() {
        assertNotNull(AdbBox.dangerousCommandReason("pm uninstall com.example.app"))
        assertNotNull(AdbBox.dangerousCommandReason("pm clear com.example.app"))
        assertNotNull(AdbBox.dangerousCommandReason("reboot"))
        assertNotNull(AdbBox.dangerousCommandReason("pm disable com.example.app"))
        assertNotNull(AdbBox.dangerousCommandReason("rm -rf /sdcard/foo"))
        assertNull(AdbBox.dangerousCommandReason("pm list packages -3"))
        assertNull(AdbBox.dangerousCommandReason("getprop ro.product.model"))
        assertNull(AdbBox.dangerousCommandReason("df -h /data"))
        assertNull(AdbBox.dangerousCommandReason("pm trim-caches 999999999999"))
    }

    @Test
    fun parsePackageListExtractsAndSorts() {
        val output = """
            package:com.zeta.app
            package:com.alpha.app
            garbage line
            package:
        """.trimIndent()
        assertEquals(
            listOf("com.alpha.app", "com.zeta.app"),
            AdbBox.parsePackageList(output)
        )
        assertEquals(emptyList<String>(), AdbBox.parsePackageList(""))
    }

    @Test
    fun remoteAndAppActionCommands() {
        assertEquals("input keyevent 23", AdbBox.keyEventCommand(23))
        assertEquals("input text 'hello%sworld'", AdbBox.inputTextCommand("hello world"))
        assertEquals("am force-stop com.example.app", AdbBox.appActionCommand("force-stop", "com.example.app"))
        assertEquals("pm clear com.example.app", AdbBox.appActionCommand("clear", "com.example.app"))
        assertEquals(
            "pm disable-user --user 0 com.example.app",
            AdbBox.appActionCommand("disable", "com.example.app")
        )
        // 禁用/清数据/卸载都应触发确认弹窗
        assertNotNull(AdbBox.dangerousCommandReason(AdbBox.appActionCommand("disable", "com.example.app")))
        assertNotNull(AdbBox.dangerousCommandReason(AdbBox.appActionCommand("clear", "com.example.app")))
    }

    @Test
    fun favoriteDevicesRoundTrip() {
        val devices = listOf(
            AdbBox.FavoriteDevice("客厅盒子", "192.168.1.100", 5555),
            AdbBox.FavoriteDevice("卧室", "192.168.1.101", 5555)
        )
        assertEquals(devices, AdbBox.parseDevices(AdbBox.serializeDevices(devices)))
        assertEquals(emptyList<AdbBox.FavoriteDevice>(), AdbBox.parseDevices(null))
        assertEquals(emptyList<AdbBox.FavoriteDevice>(), AdbBox.parseDevices("bad line"))
        assertEquals(
            listOf(AdbBox.FavoriteDevice("192.168.1.5", "192.168.1.5", 5555)),
            AdbBox.parseDevices("|192.168.1.5|5555")
        )
    }

    @Test
    fun compareVersionsAndSplitDetect() {
        assertTrue(AdbBox.compareVersions("v0.1.6", "0.1.5") > 0)
        assertTrue(AdbBox.compareVersions("0.2.0", "0.1.9") > 0)
        assertEquals(0, AdbBox.compareVersions("v0.1.6", "0.1.6"))
        assertTrue(AdbBox.compareVersions("0.1.5", "v0.1.6") < 0)
        assertTrue(AdbBox.isSplitPackage("game.apks"))
        assertTrue(AdbBox.isSplitPackage("game.XAPK"))
        assertFalse(AdbBox.isSplitPackage("app.apk"))
    }

    @Test
    fun commandHistoryDedupesAndCaps() {
        var history = listOf("pm list packages -3", "df -h /data")
        history = AdbBox.addToHistory(history, "df -h /data")
        assertEquals(listOf("df -h /data", "pm list packages -3"), history)
        history = AdbBox.addToHistory(history, "  reboot  ")
        assertEquals("reboot", history.first())
        assertEquals(history, AdbBox.addToHistory(history, ""))
        val capped = AdbBox.addToHistory((1..25).map { "cmd$it" }, "new", max = 20)
        assertEquals(20, capped.size)
        assertEquals("new", capped.first())
    }

    @Test
    fun parseInstalledAppsWithPathsAndVersions() {
        val output = """
            package:/data/app/~~abc/com.example.app-xyz/base.apk=com.example.app versionCode:42
            package:/data/app/com.other/base.apk=com.other versionCode:7
            garbage
        """.trimIndent()
        val apps = AdbBox.parseInstalledApps(output)
        assertEquals(2, apps.size)
        assertEquals("com.example.app", apps[0].packageName)
        assertEquals("/data/app/~~abc/com.example.app-xyz/base.apk", apps[0].apkPath)
        assertEquals(42L, apps[0].versionCode)
    }

    @Test
    fun textToKeyCommandsSimulatesKeyboard() {
        assertEquals(
            listOf("input keyevent 36", "input keyevent 37"),
            AdbBox.textToKeyCommands("hi")
        )
        assertEquals(
            listOf("input keycombination 59 36", "input keyevent 62", "input keyevent 16"),
            AdbBox.textToKeyCommands("H 9")
        )
        assertEquals(emptyList<String>(), AdbBox.textToKeyCommands("中文"))
    }
}
