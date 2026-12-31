package app.boxadb

import android.content.Context
import dadb.AdbKeyPair
import dadb.Dadb
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.source
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * 无线 ADB 的核心逻辑：连接盒子、查设备信息、推送 APK 并安装、局域网搜索。
 *
 * 原理很简单：小米盒子打开「ADB 调试」后，会在局域网 5555 端口监听。
 * 本 App 用 dadb 库直接跟这个端口说 ADB 协议（和电脑上 `adb connect` 一样），
 * 不需要电脑、不需要数据线。第一次连接时电视会弹「允许 USB 调试吗」，
 * 用遥控器点允许（勾上「一律允许」以后就不用再点了）。
 */
object AdbBox {

    const val DEFAULT_PORT = 5555

    /** 本机 ADB 密钥：第一次用时生成，之后一直用同一把，电视只认这一次。 */
    fun keyPair(context: Context): AdbKeyPair {
        val priv = File(context.filesDir, "adbkey")
        val pub = File(context.filesDir, "adbkey.pub")
        if (!priv.exists() || !pub.exists()) {
            AdbKeyPair.generate(priv, pub)
        }
        return AdbKeyPair.read(priv, pub)
    }

    /**
     * 连接盒子。第一次连接会阻塞等电视上点「允许」，所以 socketTimeout 给 0（不超时），
     * 调用前要在界面上提醒用户看电视。connectTimeout 只管 TCP 握手，8 秒足够。
     */
    fun connect(context: Context, ip: String, port: Int, socketTimeoutMs: Int = 0): Dadb {
        // 先快速探一下端口开没开，给出人话错误，而不是干等
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, port), 4000)
            }
        } catch (e: Exception) {
            throw IOException(
                "连不上 $ip:$port。检查：1) 手机和盒子在同一个 Wi-Fi；" +
                    "2) 盒子已打开 ADB 调试；3) IP 没填错。(${e.message})"
            )
        }
        return Dadb.create(
            host = ip,
            port = port,
            keyPair = keyPair(context),
            connectTimeout = 8000,
            socketTimeout = socketTimeoutMs
        )
    }

    data class DeviceInfo(val model: String, val androidVersion: String, val abi: String) {
        override fun toString(): String =
            listOf(model, "Android $androidVersion", abi)
                .filter { it.isNotBlank() && it != "Android " }
                .joinToString(" · ")
    }

    fun deviceInfo(dadb: Dadb): DeviceInfo {
        val out = dadb.shell(
            "getprop ro.product.model; getprop ro.build.version.release; getprop ro.product.cpu.abi"
        ).allOutput
        val lines = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return DeviceInfo(
            model = lines.getOrElse(0) { "" },
            androidVersion = lines.getOrElse(1) { "" },
            abi = lines.getOrElse(2) { "" }
        )
    }

    /**
     * 把 APK 推到盒子并安装。
     * @param onProgress 推送进度回调：已传字节、总字节（在后台线程调用）
     * @return 安装结果的原始输出（Success / Failure [...]）
     */
    fun installApk(
        dadb: Dadb,
        apk: File,
        replace: Boolean,
        downgrade: Boolean,
        onProgress: (sent: Long, total: Long) -> Unit
    ): String {
        val remote = "/data/local/tmp/boxadb-install.apk"
        val counting = CountingSource(apk.source(), apk.length(), onProgress)
        dadb.push(counting, remote, 420 /* 0644 */, apk.lastModified())
        try {
            val options = buildString {
                if (replace) append(" -r")
                if (downgrade) append(" -d")
                append(" -g") // 一并授予运行时权限，装完直接能用
            }
            val resp = dadb.shell("pm install$options $remote")
            return resp.allOutput.trim()
        } finally {
            runCatching { dadb.shell("rm -f $remote") }
        }
    }

    /** 安装成功后在盒子上打开这个应用（电视桌面入口优先）。尽力而为，失败不报错。 */
    fun launchApp(dadb: Dadb, packageName: String): Boolean {
        return try {
            val resolved = dadb.shell(
                "cmd package resolve-activity --brief " +
                    "-a android.intent.action.MAIN " +
                    "-c android.intent.category.LEANBACK_LAUNCHER $packageName"
            ).allOutput.lines().map { it.trim() }.lastOrNull { it.contains("/") }
            if (resolved != null) {
                dadb.shell("am start -n $resolved")
            } else {
                dadb.shell(
                    "monkey -p $packageName -c android.intent.category.LAUNCHER 1"
                )
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 在盒子上执行一条 shell 命令，返回全部输出（已去掉首尾空白）。 */
    fun runCommand(dadb: Dadb, command: String): String =
        dadb.shell(command).allOutput.trim()

    /**
     * 判断命令是不是「动真格」的：卸载、清数据、重启、删文件、禁用应用等。
     * 是的话返回一句人话提醒，界面先弹窗确认再执行；不是返回 null 直接执行。
     */
    fun dangerousCommandReason(command: String): String? {
        val cmd = command.trim().lowercase()
        return when {
            cmd.startsWith("pm uninstall") || cmd.startsWith("pm uninstall ") ->
                "这会把应用从盒子上卸载掉，应用数据也会一起删除。"
            cmd.startsWith("pm clear") ->
                "这会清空应用的全部数据（登录状态、设置、存档），相当于刚装好。"
            cmd == "reboot" || cmd.startsWith("reboot ") || cmd.startsWith("svc power reboot") ->
                "盒子会立刻重启，正在播放的内容会中断。"
            cmd.startsWith("pm disable") ->
                "这会禁用应用，被禁用的应用在盒子上打不开。"
            cmd.startsWith("rm ") || cmd.startsWith("rmdir") ->
                "这会删除盒子上的文件，删掉就找不回来了。"
            cmd.startsWith("pm trim-caches") -> null // 清缓存无害
            else -> null
        }
    }

    data class InstalledApp(
        val packageName: String,
        val apkPath: String,
        val versionCode: Long
    )

    /**
     * 解析 `pm list packages -3 -f --show-versioncode` 输出：
     * package:/data/app/.../base.apk=com.example.app versionCode:123
     */
    fun parseInstalledApps(output: String): List<InstalledApp> =
        output.lines().mapNotNull { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("package:")) return@mapNotNull null
            val rest = trimmed.removePrefix("package:")
            val versionMarker = " versionCode:"
            val versionIdx = rest.lastIndexOf(versionMarker)
            val versionCode = if (versionIdx >= 0) {
                rest.substring(versionIdx + versionMarker.length).trim().toLongOrNull() ?: 0L
            } else 0L
            val pathAndPkg = if (versionIdx >= 0) rest.substring(0, versionIdx) else rest
            val eqIdx = pathAndPkg.lastIndexOf('=')
            if (eqIdx <= 0) return@mapNotNull null
            val path = pathAndPkg.substring(0, eqIdx).trim()
            val pkg = pathAndPkg.substring(eqIdx + 1).trim()
            if (pkg.isEmpty() || path.isEmpty()) null
            else InstalledApp(pkg, path, versionCode)
        }.sortedBy { it.packageName }

    /**
     * 把文字转成模拟物理键盘的按键命令序列。
     * adb input text 在电视搜索框等界面经常没效果，逐字 keyevent 更可靠，
     * Compose/原生输入框都能收到。支持英文、数字、常用符号和空格。
     */
    fun textToKeyCommands(text: String): List<String> {
        val commands = mutableListOf<String>()
        for (ch in text) {
            val (code, shift) = charToKeyCode(ch) ?: continue
            commands.add(
                if (shift) "input keycombination 59 $code"
                else "input keyevent $code"
            )
        }
        return commands
    }

    /** 字符 -> (KeyEvent 代码, 是否需要 Shift)。不支持的字符返回 null。 */
    fun charToKeyCode(ch: Char): Pair<Int, Boolean>? = when (ch) {
        in 'a'..'z' -> (29 + (ch - 'a')) to false
        in 'A'..'Z' -> (29 + (ch - 'A')) to true
        in '1'..'9' -> (8 + (ch - '1')) to false
        '0' -> 7 to false
        ' ' -> 62 to false
        '\n' -> 66 to false
        '-' -> 69 to false
        '_' -> 69 to true
        '=' -> 70 to false
        '+' -> 70 to true
        '[' -> 71 to false
        '{' -> 71 to true
        ']' -> 72 to false
        '}' -> 72 to true
        '\\' -> 73 to false
        '|' -> 73 to true
        ';' -> 74 to false
        ':' -> 74 to true
        '\'' -> 75 to false
        '"' -> 75 to true
        '/' -> 76 to false
        '?' -> 76 to true
        '@' -> 77 to false
        '#' -> 18 to true
        '$' -> 11 to true
        '%' -> 12 to true
        '^' -> 13 to true
        '&' -> 14 to true
        '*' -> 17 to true
        '(' -> 16 to true
        ')' -> 7 to true
        '!' -> 8 to true
        ',' -> 55 to false
        '<' -> 55 to true
        '.' -> 56 to false
        '>' -> 56 to true
        '`' -> 68 to false
        '~' -> 68 to true
        else -> null
    }

    /** 命令历史：新命令放最前，去重，最多保留 max 条。 */
    fun addToHistory(history: List<String>, command: String, max: Int = 20): List<String> {
        val cmd = command.trim()
        if (cmd.isEmpty()) return history
        return (listOf(cmd) + history.filterNot { it == cmd }).take(max)
    }

    /** 比较版本号：a 比 b 新返回正数，相同 0，更旧负数。支持 v 前缀。 */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V")
            .split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val diff = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }

    /** 是不是分包格式（.apks / .xapk，本质是装着多个 APK 的 zip）。 */
    fun isSplitPackage(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.endsWith(".apks") || lower.endsWith(".xapk")
    }

    /**
     * 安装分包：把 base + 各 split APK 推到盒子，用 pm install-multiple 一起装。
     * @return 安装结果原始输出
     */
    fun installMultipleApks(
        dadb: Dadb,
        apks: List<File>,
        replace: Boolean,
        downgrade: Boolean,
        onProgress: (sent: Long, total: Long) -> Unit
    ): String {
        val total = apks.sumOf { it.length() }
        var sentBase = 0L
        val remotePaths = mutableListOf<String>()
        try {
            apks.forEachIndexed { index, apk ->
                val remote = "/data/local/tmp/boxadb-split-$index.apk"
                val base = sentBase
                val counting = CountingSource(apk.source(), apk.length()) { sent, _ ->
                    onProgress(base + sent, total)
                }
                dadb.push(counting, remote, 420, apk.lastModified())
                remotePaths.add(remote)
                sentBase += apk.length()
            }
            val options = buildString {
                if (replace) append(" -r")
                if (downgrade) append(" -d")
                append(" -g")
            }
            val resp = dadb.shell(
                "pm install-multiple$options ${remotePaths.joinToString(" ")}"
            )
            return resp.allOutput.trim()
        } finally {
            remotePaths.forEach { remote ->
                runCatching { dadb.shell("rm -f $remote") }
            }
        }
    }

    /** 截取盒子当前画面到本地文件（PNG）。 */
    fun screenshot(dadb: Dadb, dest: File) {
        val remote = "/data/local/tmp/boxadb-shot.png"
        dadb.shell("screencap -p $remote")
        try {
            dadb.pull(dest, remote)
        } finally {
            runCatching { dadb.shell("rm -f $remote") }
        }
        if (!dest.exists() || dest.length() == 0L) {
            throw IOException("截图失败：盒子没生成图片（有些画面受版权保护不让截）")
        }
    }

    data class FavoriteDevice(val name: String, val ip: String, val port: Int)

    /** 收藏设备序列化：一行一台，名字|IP|端口。 */
    fun serializeDevices(devices: List<FavoriteDevice>): String =
        devices.joinToString("\n") { "${it.name.replace("|", " ")}|${it.ip}|${it.port}" }

    fun parseDevices(text: String?): List<FavoriteDevice> {
        if (text.isNullOrBlank()) return emptyList()
        return text.lines().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size != 3) return@mapNotNull null
            val port = parts[2].trim().toIntOrNull() ?: return@mapNotNull null
            val ip = parts[1].trim()
            if (!isValidIpv4(ip)) return@mapNotNull null
            FavoriteDevice(parts[0].trim().ifEmpty { ip }, ip, port)
        }
    }

    /** 遥控器按键命令（Android KeyEvent 代码：3 主页、4 返回、19-22 方向、23 确认等）。 */
    fun keyEventCommand(keyCode: Int): String = "input keyevent $keyCode"

    /**
     * 把文字发到盒子当前输入框。adb input text 的规矩：空格写成 %s，
     * 特殊字符要用单引号包住。中文等非 ASCII 字符 input text 不支持，
     * 盒子若装了 ADBKeyboard 输入法可走广播，这里先只保证英文/数字/符号。
     */
    fun inputTextCommand(text: String): String {
        val escaped = text.replace(" ", "%s").replace("'", "'\\''")
        return "input text '$escaped'"
    }

    /** 应用管理动作对应的命令。action: force-stop / clear / uninstall / disable / enable */
    fun appActionCommand(action: String, packageName: String): String = when (action) {
        "force-stop" -> "am force-stop $packageName"
        "clear" -> "pm clear $packageName"
        "uninstall" -> "pm uninstall $packageName"
        "disable" -> "pm disable-user --user 0 $packageName"
        "enable" -> "pm enable $packageName"
        else -> throw IllegalArgumentException("未知动作：$action")
    }

    /** 解析 `pm list packages` 的输出，取出包名列表（已排序）。 */
    fun parsePackageList(output: String): List<String> =
        output.lines()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() }
            .sorted()

    /** 把 pm install 的英文失败原因翻成人话。 */
    fun explainFailure(output: String): String {
        val code = Regex("""INSTALL_[A-Z_]+|INSTALL_PARSE_FAILED[A-Z_]*""")
            .find(output)?.value ?: return output
        val hint = when {
            code.contains("VERSION_DOWNGRADE") ->
                "盒子上的版本比这个新。勾上「允许降级安装」再试，或先卸载旧版。"
            code.contains("UPDATE_INCOMPATIBLE") || output.contains("signatures do not match") ->
                "签名不一致：盒子上已装的同名应用是别的签名。先在盒子上卸载旧版，再装这个。"
            code.contains("NO_MATCHING_ABIS") ->
                "架构不对：这个 APK 不是盒子能跑的架构。小米盒子要用 arm64-v8a（或 armeabi-v7a / universal）包。"
            code.contains("INSUFFICIENT_STORAGE") ->
                "盒子存储空间不足，先删掉一些不用的应用或文件。"
            code.contains("PARSE_FAILED") ->
                "APK 解析失败：文件可能损坏或没下完整，重新下载一份再试。"
            code.contains("ALREADY_EXISTS") ->
                "已经装过了。勾上「覆盖安装」再试。"
            code.contains("USER_RESTRICTED") || code.contains("INSTALL_FAILED_ABORTED") ->
                "被盒子拦截了：看电视上有没有弹出安装确认，用遥控器点允许；" +
                    "并确认盒子设置里已允许安装未知来源应用。"
            else -> "安装失败（$code）。"
        }
        return "$hint\n原始输出：$output"
    }

    /** 本机局域网 IPv4（优先 192.168 / 10 / 172.16 段）。 */
    fun localIpv4(): String? {
        val candidates = mutableListOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    val ip = addr.hostAddress ?: continue
                    if (addr.isSiteLocalAddress && ip.count { it == '.' } == 3) {
                        candidates.add(ip)
                    }
                }
            }
        } catch (e: Exception) {
            // 拿不到就返回 null，界面上提示手动填 IP
        }
        return candidates.firstOrNull { it.startsWith("192.168.") }
            ?: candidates.firstOrNull()
    }

    /**
     * 扫描本机所在 /24 网段里开了 ADB 端口的设备（大概率就是盒子）。
     * @return 找到的 IP 列表（已排序）
     */
    fun scanLan(port: Int): List<String> {
        val myIp = localIpv4() ?: throw IOException("拿不到手机的局域网 IP，请确认已连 Wi-Fi")
        val prefix = myIp.substringBeforeLast(".")
        val pool = Executors.newFixedThreadPool(48)
        try {
            val tasks = (1..254).map { host ->
                Callable {
                    val ip = "$prefix.$host"
                    if (ip == myIp) return@Callable null
                    try {
                        Socket().use { s ->
                            s.connect(InetSocketAddress(ip, port), 350)
                        }
                        ip
                    } catch (e: Exception) {
                        null
                    }
                }
            }
            return pool.invokeAll(tasks).mapNotNull { it.get() }
                .sortedBy { it.substringAfterLast(".").toIntOrNull() ?: 0 }
        } finally {
            pool.shutdown()
        }
    }

    fun isValidIpv4(text: String): Boolean {
        val parts = text.trim().split(".")
        if (parts.size != 4) return false
        return parts.all { p ->
            p.isNotEmpty() && p.all { it.isDigit() } &&
                (p.toIntOrNull() ?: -1) in 0..255
        }
    }

    /** 边读边数已传字节数，给界面报进度。 */
    private class CountingSource(
        private val delegate: Source,
        private val total: Long,
        private val onProgress: (sent: Long, total: Long) -> Unit
    ) : Source {
        private var sent = 0L
        private var lastReport = 0L

        override fun read(sink: Buffer, byteCount: Long): Long {
            val read = delegate.read(sink, byteCount)
            if (read > 0) {
                sent += read
                val now = System.currentTimeMillis()
                if (now - lastReport >= 200 || sent >= total) {
                    lastReport = now
                    onProgress(sent, total)
                }
            }
            return read
        }

        override fun timeout(): Timeout = delegate.timeout()

        override fun close() = delegate.close()
    }
}
