package app.boxadb

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dadb.Dadb
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 盒子装机助手：手机上选 APK，一键通过无线 ADB 装到小米盒子。
 * 界面用原生 View 代码搭建，不依赖任何 UI 框架，包小、启动快。
 */
class MainActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var ipInput: EditText
    private lateinit var portInput: EditText
    private lateinit var statusText: TextView
    private lateinit var foundContainer: LinearLayout
    private lateinit var favoritesContainer: LinearLayout
    private lateinit var screenshotView: ImageView
    private var lastScreenshot: File? = null
    private lateinit var apkInfoText: TextView
    private lateinit var replaceCheck: CheckBox
    private lateinit var downgradeCheck: CheckBox
    private lateinit var launchCheck: CheckBox
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var commandInput: EditText
    private lateinit var historyContainer: LinearLayout
    private lateinit var batchContainer: LinearLayout
    private lateinit var transferContainer: LinearLayout
    private var batchFiles: List<File> = emptyList()
    private lateinit var remoteTextInput: EditText
    private lateinit var packagesContainer: LinearLayout
    private val pages = mutableListOf<LinearLayout>()
    private val navButtons = mutableListOf<Button>()
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private val actionButtons = mutableListOf<Button>()
    private lateinit var cancelButton: Button

    private var selectedApk: File? = null
    private var selectedSplits: List<File> = emptyList()
    private var selectedObbs: List<File> = emptyList()
    private var selectedPackage: String? = null
    private var selectedLabel: String? = null

    @Volatile
    private var currentDadb: Dadb? = null

    /** 遥控器专用长连接：按键要快，不能每次都重新连接。 */
    @Volatile
    private var remoteDadb: Dadb? = null

    @Volatile
    private var remoteTarget: String? = null

    @Volatile
    private var cancelled = false

    private val prefs by lazy { getSharedPreferences("boxadb", Context.MODE_PRIVATE) }

    /** 界面语言：中文 / English，设置里切换，重启界面生效。 */
    private val isEnglish: Boolean
        get() = prefs.getBoolean("english", false)

    private fun t(zh: String, en: String): String = if (isEnglish) en else zh

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        buildUi()
        restoreInputs()
        log("准备好了。先在盒子上打开 ADB 调试（见下方说明），手机和盒子连同一个 Wi-Fi。")
        showPreviousCrash()
        handleIncomingApk(intent)
        checkUpdate(manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingApk(intent)
    }

    override fun onDestroy() {
        runCatching { currentDadb?.close() }
        runCatching { remoteDadb?.close() }
        executor.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 界面

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(14).toFloat()
        }
        elevation = dp(2).toFloat()
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 17f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(21, 101, 192))
        setPadding(0, 0, 0, dp(8))
    }

    private fun bodyText(text: String, size: Float = 14f): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(Color.rgb(55, 65, 81))
        setLineSpacing(0f, 1.25f)
    }

    private fun primaryButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 16f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.rgb(21, 101, 192))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { onClick() }
            actionButtons.add(this)
        }

    private fun secondaryButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.rgb(21, 101, 192))
            background = GradientDrawable().apply {
                setColor(Color.rgb(227, 238, 250))
                cornerRadius = dp(10).toFloat()
            }
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { onClick() }
            actionButtons.add(this)
        }

    private fun rowParams(weight: Float = 1f, endMarginDp: Int = 0) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight)
            .apply { if (endMarginDp > 0) marginEnd = dp(endMarginDp) }

    private fun buildUi() {
        // 四个页面：安装 / 应用 / 遥控 / 命令，底部导航切换，顶部常驻连接状态
        fun makePage(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        val pageInstall = makePage()
        val pageApps = makePage()
        val pageRemote = makePage()
        val pageCommand = makePage()
        pages.clear()
        pages.addAll(listOf(pageInstall, pageApps, pageRemote, pageCommand))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(40), dp(16), dp(4))
        }
        header.addView(TextView(this).apply {
            text = t("盒子装机助手", "BoxAdbInstaller")
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(17, 24, 39))
        })
        statusText = bodyText(t("还没连接。", "Not connected yet."), 13.5f)
            .apply { setPadding(0, dp(2), 0, 0) }
        header.addView(statusText)

        // ---- 连接盒子 ----
        val connectCard = card()
        connectCard.addView(sectionTitle(t("1 · 连接盒子", "1 · Connect to box")))
        val ipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ipInput = EditText(this).apply {
            hint = t("盒子 IP，如 192.168.1.100", "Box IP, e.g. 192.168.1.100")
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 16f
            setSingleLine()
        }
        portInput = EditText(this).apply {
            hint = t("端口", "Port")
            inputType = InputType.TYPE_CLASS_NUMBER
            textSize = 16f
            setSingleLine()
            setText(AdbBox.DEFAULT_PORT.toString())
        }
        ipRow.addView(ipInput, rowParams(3f, 10))
        ipRow.addView(portInput, rowParams(1f))
        connectCard.addView(ipRow)

        val connectButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        connectButtons.addView(
            secondaryButton(t("自动搜索盒子", "Scan LAN")) { scanLan() },
            rowParams(1f, 10)
        )
        connectButtons.addView(
            secondaryButton(t("测试连接", "Test connection")) { testConnect() },
            rowParams(1f)
        )
        connectCard.addView(connectButtons)

        foundContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        connectCard.addView(foundContainer)

        favoritesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        connectCard.addView(favoritesContainer)
        connectCard.addView(secondaryButton(t("⭐ 收藏当前盒子", "⭐ Save this box")) { addFavorite() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })

        pageInstall.addView(connectCard)

        // ---- 选择 APK ----
        val apkCard = card()
        apkCard.addView(sectionTitle(t("2 · 选择要装的应用", "2 · Pick an app to install")))
        apkCard.addView(bodyText(t(
            "支持普通 APK，也支持分包 .apks / .xapk（自动解包一起装，obb 数据包也会推过去）。",
            "Supports APK and split packages (.apks / .xapk, obb included)."
        )))
        apkCard.addView(primaryButton(t("选择应用文件（APK / 分包）", "Choose APK / split package")) { pickApk() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        apkCard.addView(secondaryButton(t("📦 批量安装：一次选多个 APK", "📦 Batch install: pick multiple APKs")) { pickBatch() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        batchContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        apkCard.addView(batchContainer)
        apkInfoText = bodyText(t("还没选文件。也可以在文件管理器里点 APK，选「盒子装机助手」打开。", "No file yet. You can also open an APK from your file manager with this app."))
            .apply { setPadding(0, dp(10), 0, 0) }
        apkCard.addView(apkInfoText)

        replaceCheck = CheckBox(this).apply {
            text = t("覆盖安装（保留原应用数据）", "Replace existing (keep data)")
            isChecked = true
        }
        downgradeCheck = CheckBox(this).apply {
            text = t("允许降级安装（装旧版本覆盖新版本）", "Allow downgrade")
        }
        launchCheck = CheckBox(this).apply {
            text = t("安装后在盒子上打开这个应用", "Launch app on box after install")
        }
        apkCard.addView(replaceCheck)
        apkCard.addView(downgradeCheck)
        apkCard.addView(launchCheck)
        pageInstall.addView(apkCard)

        // ---- 安装 ----
        val installCard = card()
        installCard.addView(sectionTitle(t("3 · 安装", "3 · Install")))
        installCard.addView(primaryButton(t("安装到盒子", "Install to box")) { install() }.apply {
            textSize = 18f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        cancelButton = Button(this).apply {
            text = t("取消", "Cancel")
            textSize = 15f
            visibility = View.GONE
            setOnClickListener { cancelCurrent() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        installCard.addView(cancelButton)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        installCard.addView(progressBar)
        progressText = bodyText("").apply { setPadding(0, dp(6), 0, 0) }
        installCard.addView(progressText)
        pageInstall.addView(installCard)

        // ---- 应用页 ----
        val appsCard = card()
        appsCard.addView(sectionTitle(t("盒子上的应用", "Apps on box")))
        appsCard.addView(bodyText(t("点「刷新列表」读取盒子上自己装的应用，点包名打开管理菜单：打开、强行停止、清除数据、卸载、禁用、启用。", "Tap refresh to list sideloaded apps. Tap a package for actions: launch, force-stop, clear data, uninstall, disable, enable.")))
        appsCard.addView(primaryButton(t("刷新列表", "Refresh list")) { listPackages() }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        packagesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        appsCard.addView(packagesContainer)
        pageApps.addView(appsCard)

        // ---- ADB 命令 ----
        val commandCard = card()
        commandCard.addView(sectionTitle(t("ADB 命令", "ADB commands")))
        commandCard.addView(bodyText("常用操作点按钮就行；也可以自己输入命令执行，结果显示在下面日志里。卸载、清数据、重启这类会先弹窗确认。"))

        // 常用命令按钮（两列）
        val quickCommands = listOf(
            t("已安装应用", "Installed apps") to { switchPage(1); listPackages() },
            t("盒子信息", "Box info") to {
                runCommand(
                    "getprop ro.product.model; getprop ro.build.version.release; " +
                        "getprop ro.product.cpu.abi; getprop ro.build.display.id"
                )
            },
            t("存储空间", "Storage") to { runCommand("df -h /data") },
            t("清理缓存", "Clear caches") to { runCommand("pm trim-caches 999999999999") },
            t("当前应用", "Foreground app") to {
                runCommand("dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity'")
            },
            t("盒子截图", "Screenshot") to { takeScreenshot() },
            t("永久开启ADB", "Keep ADB on") to { keepAdbOnBox() },
            t("重启盒子", "Reboot box") to { runCommand("reboot") }
        )
        quickCommands.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            pair.forEachIndexed { index, (label, action) ->
                row.addView(
                    secondaryButton(label) { action() },
                    rowParams(1f, if (index == 0 && pair.size == 2) 10 else 0)
                )
            }
            if (pair.size == 1) {
                row.addView(View(this), rowParams(1f))
            }
            commandCard.addView(row)
        }

        screenshotView = ImageView(this).apply {
            visibility = View.GONE
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setOnClickListener { saveScreenshot() }
        }
        commandCard.addView(screenshotView)

        commandInput = EditText(this).apply {
            hint = t("输入命令，如 pm list packages -3", "Command, e.g. pm list packages -3")
            typeface = Typeface.MONOSPACE
            textSize = 14f
            setSingleLine()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        commandCard.addView(commandInput)
        val commandButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        commandButtons.addView(primaryButton(t("执行命令", "Run")) {
            val command = commandInput.text.toString().trim()
            if (command.isEmpty()) {
                toast(t("先输入一条命令", "Enter a command first"))
            } else {
                prefs.edit().putString("lastCommand", command).apply()
                runCommand(command)
            }
        }, rowParams(1f, 10))
        commandButtons.addView(secondaryButton(t("⭐ 收藏命令", "⭐ Save")) {
            val command = commandInput.text.toString().trim()
            if (command.isEmpty()) {
                toast(t("先输入一条命令", "Enter a command first"))
            } else {
                val favorites = commandFavorites()
                if (command !in favorites) {
                    favorites.add(0, command)
                    prefs.edit()
                        .putString("commandFavorites", favorites.joinToString("\n"))
                        .apply()
                    refreshCommandHistory()
                }
                toast(t("已收藏命令", "Command saved"))
            }
        }, rowParams(1f))
        commandCard.addView(commandButtons)

        historyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        commandCard.addView(historyContainer)
        pageCommand.addView(commandCard)

        // ---- 遥控器 ----
        val remoteCard = card()
        remoteCard.addView(sectionTitle(t("遥控器", "Remote")))
        remoteCard.addView(bodyText("手机当遥控器用：方向、确认、返回、主页、音量。盒子上搜索打字时，在下面输入文字发送过去（英文/数字/符号）。"))

        fun remoteRow(vararg keys: Pair<String, Int>) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            keys.forEachIndexed { index, (label, code) ->
                row.addView(
                    secondaryButton(label) { sendKey(code, label) },
                    rowParams(1f, if (index < keys.size - 1) 8 else 0)
                )
            }
            remoteCard.addView(row)
        }
        // KeyEvent 代码：19 上 20 下 21 左 22 右 23 确认 4 返回 3 主页 82 菜单
        // 24 音量+ 25 音量- 164 静音 26 电源 85 播放/暂停
        fun dpadButton(label: String, code: Int, primary: Boolean = false): Button {
            val button = if (primary) {
                primaryButton(label) { sendKey(code, label) }
            } else {
                secondaryButton(label) { sendKey(code, label) }
            }
            return button.apply {
                textSize = if (primary) 17f else 22f
                layoutParams = LinearLayout.LayoutParams(dp(84), dp(64)).apply {
                    marginStart = dp(6)
                    marginEnd = dp(6)
                }
            }
        }
        fun dpadRow(vararg buttons: Button) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            }
            buttons.forEach { row.addView(it) }
            remoteCard.addView(row)
        }
        dpadRow(dpadButton("↑", 19))
        dpadRow(dpadButton("←", 21), dpadButton(t("确认", "OK"), 23, primary = true), dpadButton("→", 22))
        dpadRow(dpadButton("↓", 20))
        remoteRow(t("返回", "Back") to 4, t("主页", "Home") to 3, t("菜单", "Menu") to 82)
        remoteRow(t("音量-", "Vol-") to 25, t("静音", "Mute") to 164, t("音量+", "Vol+") to 24)
        remoteRow(t("播放/暂停", "Play/Pause") to 85, t("电源", "Power") to 26)

        val textRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        remoteTextInput = EditText(this).apply {
            hint = t("要发到盒子的文字", "Text to send to box")
            textSize = 15f
            setSingleLine()
        }
        textRow.addView(remoteTextInput, rowParams(3f, 10))
        textRow.addView(primaryButton(t("发送", "Send")) { sendText() }, rowParams(1f))
        remoteCard.addView(textRow)
        pageRemote.addView(remoteCard)

        // ---- 日志 ----
        val logCard = card()
        logCard.addView(sectionTitle(t("日志", "Log")))
        logText = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(55, 65, 81))
            setLineSpacing(0f, 1.2f)
        }
        logScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(180)
            )
            addView(logText)
        }
        logCard.addView(logScroll)
        val logButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        logButtons.addView(secondaryButton(t("复制日志", "Copy log")) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("boxadb-log", logText.text))
            toast("日志已复制")
        }, rowParams(1f, 10))
        logButtons.addView(secondaryButton(t("清空", "Clear")) { logText.text = "" }, rowParams(1f))
        logCard.addView(logButtons)
        pageCommand.addView(logCard)

        // ---- 文件互传 ----
        val transferCard = card()
        transferCard.addView(sectionTitle(t("文件互传", "File transfer")))
        transferCard.addView(bodyText(t(
            "手机文件发到盒子的 Download 文件夹；也可以把盒子 Download 里的文件取回手机。",
            "Send phone files to the box Download folder, or fetch files back."
        )))
        val transferButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        transferButtons.addView(
            primaryButton(t("📤 发文件到盒子", "📤 Send to box")) { pickTransferFile() },
            rowParams(1f, 10)
        )
        transferButtons.addView(
            secondaryButton(t("📥 盒子文件列表", "📥 Box files")) { listBoxFiles() },
            rowParams(1f)
        )
        transferCard.addView(transferButtons)
        transferContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        transferCard.addView(transferContainer)
        pageCommand.addView(transferCard)

        // ---- 说明 ----
        val helpCard = card()
        helpCard.addView(sectionTitle("盒子上要先打开 ADB 调试（只做一次）"))
        helpCard.addView(
            bodyText(
                "1. 小米盒子：设置 → 账号与安全 → ADB 调试，打开。\n" +
                    "   （有的系统在 设置 → 关于 → 连点「版本号」7 次，\n" +
                    "    再到 设置 → 开发者选项 里打开 ADB/网络调试。）\n" +
                    "2. 同一页把「允许安装未知来源应用」也打开。\n" +
                    "3. 盒子 IP 在 设置 → 网络 里能看到；\n" +
                    "   也可以点上面「自动搜索盒子」让 App 自己找。\n" +
                    "4. 第一次连接时电视会弹「允许 USB 调试吗」，\n" +
                    "   勾上「一律允许使用这台计算机进行调试」，点允许。\n" +
                    "5. 安装时电视若弹安装确认，用遥控器点允许即可。"
            )
        )
        helpCard.addView(secondaryButton(t("检查更新", "Check for updates")) { checkUpdate(manual = true) }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        helpCard.addView(secondaryButton(
            if (isEnglish) "切换到中文" else "Switch to English"
        ) {
            prefs.edit().putBoolean("english", !isEnglish).apply()
            recreate()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        })
        pageInstall.addView(helpCard)

        pageInstall.addView(TextView(this).apply {
            text = t("盒子装机助手 v0.2.1 · 原生 Kotlin · ADB 协议直连，不经过任何服务器", "BoxAdbInstaller v0.2.1 · Native Kotlin · Direct ADB, no servers")
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(156, 163, 175))
        })

        // 页面容器 + 底部导航
        val pageHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        pages.forEach { pageHolder.addView(it) }
        val navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(10))
            background = GradientDrawable().apply { setColor(Color.WHITE) }
            elevation = dp(8).toFloat()
        }
        val navLabels = listOf(
            t("📦 安装", "📦 Install"),
            t("📱 应用", "📱 Apps"),
            t("🎮 遥控", "🎮 Remote"),
            t("⌨️ 命令", "⌨️ Commands")
        )
        navButtons.clear()
        navLabels.forEachIndexed { index, label ->
            val button = Button(this).apply {
                text = label
                textSize = 15f
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener { switchPage(index) }
            }
            navButtons.add(button)
            navBar.addView(button, rowParams(1f, if (index < 3) 6 else 0))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(header)
        root.addView(
            ScrollView(this).apply { addView(pageHolder) },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        root.addView(navBar)
        setContentView(root)
        switchPage(0)
    }

    /** 切换底部导航页面，高亮当前页。 */
    private fun switchPage(index: Int) {
        pages.forEachIndexed { i, page ->
            page.visibility = if (i == index) View.VISIBLE else View.GONE
        }
        navButtons.forEachIndexed { i, button ->
            val selected = i == index
            button.setTextColor(
                if (selected) Color.WHITE else Color.rgb(21, 101, 192)
            )
            button.background = GradientDrawable().apply {
                setColor(
                    if (selected) Color.rgb(21, 101, 192)
                    else Color.rgb(227, 238, 250)
                )
                cornerRadius = dp(10).toFloat()
            }
            button.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    // ------------------------------------------------------------------ 状态

    private fun restoreInputs() {
        prefs.getString("ip", null)?.let { ipInput.setText(it) }
        prefs.getString("port", null)?.let { portInput.setText(it) }
        replaceCheck.isChecked = prefs.getBoolean("replace", true)
        downgradeCheck.isChecked = prefs.getBoolean("downgrade", false)
        launchCheck.isChecked = prefs.getBoolean("launch", false)
        prefs.getString("lastCommand", null)?.let { commandInput.setText(it) }
        refreshFavorites()
        refreshCommandHistory()
    }

    private fun commandHistory(): MutableList<String> =
        prefs.getString("commandHistory", null)
            ?.lines()?.filter { it.isNotBlank() }?.toMutableList() ?: mutableListOf()

    private fun commandFavorites(): MutableList<String> =
        prefs.getString("commandFavorites", null)
            ?.lines()?.filter { it.isNotBlank() }?.toMutableList() ?: mutableListOf()

    /** 收藏命令 + 历史命令列表：点一下填入并执行，长按删除。 */
    private fun refreshCommandHistory() {
        if (!::historyContainer.isInitialized) return
        historyContainer.removeAllViews()
        val favorites = commandFavorites()
        val history = commandHistory()
        if (favorites.isEmpty() && history.isEmpty()) return

        fun addSection(title: String, commands: List<String>, isFavorite: Boolean) {
            if (commands.isEmpty()) return
            historyContainer.addView(
                bodyText(title, 13f).apply { setPadding(0, dp(10), 0, 0) }
            )
            commands.forEach { cmd ->
                historyContainer.addView(
                    secondaryButton((if (isFavorite) "⭐ " else "") + cmd) {
                        commandInput.setText(cmd)
                        runCommand(cmd)
                    }.apply {
                        textSize = 12.5f
                        typeface = Typeface.MONOSPACE
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(6) }
                        setOnLongClickListener {
                            val key = if (isFavorite) "commandFavorites" else "commandHistory"
                            val updated = (if (isFavorite) commandFavorites() else commandHistory())
                                .filterNot { it == cmd }
                            prefs.edit().putString(key, updated.joinToString("\n")).apply()
                            refreshCommandHistory()
                            toast(t("已删除", "Deleted"))
                            true
                        }
                    }
                )
            }
        }
        addSection(t("收藏命令（点执行，长按删除）：", "Saved commands (tap to run, long-press to delete):"), favorites, true)
        addSection(t("历史命令（点执行，长按删除）：", "History (tap to run, long-press to delete):"), history.take(10), false)
    }

    private fun favoriteDevices(): MutableList<AdbBox.FavoriteDevice> =
        AdbBox.parseDevices(prefs.getString("devices", null)).toMutableList()

    private fun refreshFavorites() {
        favoritesContainer.removeAllViews()
        val devices = favoriteDevices()
        if (devices.isEmpty()) return
        favoritesContainer.addView(
            bodyText("收藏的盒子（点一下切换，长按删除）：", 13f)
                .apply { setPadding(0, dp(10), 0, 0) }
        )
        devices.forEach { device ->
            favoritesContainer.addView(
                secondaryButton("📺 ${device.name}（${device.ip}）") {
                    ipInput.setText(device.ip)
                    portInput.setText(device.port.toString())
                    saveInputs()
                    testConnect()
                }.apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(6) }
                    setOnLongClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("删除收藏？")
                            .setMessage("删除「${device.name}（${device.ip}）」")
                            .setPositiveButton("删除") { _, _ ->
                                val updated = favoriteDevices()
                                    .filterNot { it.ip == device.ip && it.port == device.port }
                                prefs.edit()
                                    .putString("devices", AdbBox.serializeDevices(updated))
                                    .apply()
                                refreshFavorites()
                            }
                            .setNegativeButton("取消", null)
                            .show()
                        true
                    }
                }
            )
        }
    }

    private fun addFavorite() {
        val (ip, port) = readTarget() ?: return
        val nameInput = EditText(this).apply {
            hint = "给盒子起个名字，如 客厅盒子"
            setText(ip)
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("收藏盒子")
            .setView(nameInput)
            .setPositiveButton("收藏") { _, _ ->
                val name = nameInput.text.toString().trim().ifEmpty { ip }
                val devices = favoriteDevices()
                    .filterNot { it.ip == ip && it.port == port }
                    .toMutableList()
                devices.add(AdbBox.FavoriteDevice(name, ip, port))
                prefs.edit()
                    .putString("devices", AdbBox.serializeDevices(devices))
                    .apply()
                refreshFavorites()
                toast("已收藏「$name」")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun takeScreenshot() {
        val (ip, port) = readTarget() ?: return
        setBusy(true)
        cancelled = false
        setStatus("正在截取盒子画面…")
        log("截取盒子画面…")
        executor.execute {
            var dadb: Dadb? = null
            try {
                dadb = AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000)
                currentDadb = dadb
                val dest = File(cacheDir, "box-screenshot.png")
                AdbBox.screenshot(dadb, dest)
                val bitmap = BitmapFactory.decodeFile(dest.absolutePath)
                    ?: throw IllegalStateException("截图文件读不出来")
                mainHandler.post {
                    lastScreenshot = dest
                    screenshotView.setImageBitmap(bitmap)
                    screenshotView.visibility = View.VISIBLE
                }
                setStatus("✅ 截图好了，在命令页。点图片保存到相册。")
                toast("✅ 截图好了，在命令页")
                log("截图完成（${dest.length() / 1024} KB），点图片保存到相册。")
            } catch (e: Throwable) {
                setStatus("❌ 截图失败：${e.message}")
                log("截图失败：${e.javaClass.simpleName}: ${e.message}")
            } finally {
                runCatching { dadb?.close() }
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    private fun saveScreenshot() {
        val file = lastScreenshot ?: return
        executor.execute {
            try {
                val name = "boxadb-" +
                    SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date()) + ".png"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/BoxAdbInstaller")
                }
                val uri = contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                ) ?: throw IllegalStateException("相册不让写")
                contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
                toast("截图已保存到相册 Pictures/BoxAdbInstaller")
                log("截图已保存到相册：$name")
            } catch (e: Throwable) {
                toast("保存失败：${e.message}")
                log("保存截图失败：${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun saveInputs() {
        prefs.edit()
            .putString("ip", ipInput.text.toString().trim())
            .putString("port", portInput.text.toString().trim())
            .putBoolean("replace", replaceCheck.isChecked)
            .putBoolean("downgrade", downgradeCheck.isChecked)
            .putBoolean("launch", launchCheck.isChecked)
            .apply()
    }

    private fun setBusy(busy: Boolean) {
        actionButtons.forEach { it.isEnabled = !busy }
        cancelButton.visibility = if (busy) View.VISIBLE else View.GONE
        if (busy) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            progressBar.visibility = View.GONE
        }
    }

    private fun setStatus(text: String) {
        mainHandler.post { statusText.text = text }
    }

    private fun log(message: String) {
        mainHandler.post {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            logText.append("[$time] $message\n")
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun toast(message: String) {
        mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    private fun cancelCurrent() {
        cancelled = true
        log("正在取消…（如果电视上正弹着允许调试的窗口，点拒绝或允许都能让它结束）")
        runCatching { currentDadb?.close() }
    }

    /** 校验并取出 IP/端口，填错时提示并返回 null。 */
    private fun readTarget(): Pair<String, Int>? {
        val ip = ipInput.text.toString().trim()
        val port = portInput.text.toString().trim().toIntOrNull()
        if (!AdbBox.isValidIpv4(ip)) {
            toast("IP 填得不对，应该是像 192.168.1.100 这样四段数字")
            ipInput.requestFocus()
            return null
        }
        if (port == null || port !in 1..65535) {
            toast("端口不对，小米盒子一般是 5555")
            portInput.requestFocus()
            return null
        }
        saveInputs()
        return ip to port
    }

    // ------------------------------------------------------------------ 搜索 / 测试

    private fun scanLan() {
        val port = portInput.text.toString().trim().toIntOrNull() ?: AdbBox.DEFAULT_PORT
        setBusy(true)
        cancelled = false
        foundContainer.removeAllViews()
        setStatus("正在搜索局域网里开了 ADB 的设备…")
        log("开始搜索局域网（端口 $port）…")
        executor.execute {
            try {
                val found = AdbBox.scanLan(port)
                mainHandler.post {
                    setBusy(false)
                    if (found.isEmpty()) {
                        setStatus("没搜到。确认盒子已打开 ADB 调试，且和手机在同一个 Wi-Fi（不要开访客网络/AP 隔离）。")
                        log("搜索完成：没找到开了 $port 端口的设备。")
                    } else {
                        setStatus("搜到 ${found.size} 台，点一下就填好并测试连接：")
                        log("搜索完成：${found.joinToString("、")}")
                        found.forEach { ip ->
                            foundContainer.addView(
                                secondaryButton("📺  $ip") {
                                    ipInput.setText(ip)
                                    saveInputs()
                                    testConnect()
                                }.apply {
                                    layoutParams = LinearLayout.LayoutParams(
                                        LinearLayout.LayoutParams.MATCH_PARENT,
                                        LinearLayout.LayoutParams.WRAP_CONTENT
                                    ).apply { topMargin = dp(8) }
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                }
                            )
                        }
                    }
                }
            } catch (e: Throwable) {
                mainHandler.post { setBusy(false) }
                setStatus("搜索失败：${e.message}")
                log("搜索失败：${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun testConnect() {
        val (ip, port) = readTarget() ?: return
        setBusy(true)
        cancelled = false
        setStatus("连接 $ip:$port 中…第一次连接请看电视，点「允许」。")
        log("测试连接 $ip:$port …")
        executor.execute {
            var dadb: Dadb? = null
            try {
                dadb = AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000)
                currentDadb = dadb
                val info = AdbBox.deviceInfo(dadb)
                setStatus("✅ 已连上：$info（$ip:$port）")
                log("连接成功：$info")
                toast("✅ 已连上 $info")
            } catch (e: Throwable) {
                if (cancelled) {
                    setStatus("已取消。")
                    log("测试连接已取消。")
                } else {
                    setStatus("❌ 连接失败：${e.message}")
                    log("连接失败：${e.javaClass.simpleName}: ${e.message}")
                    toast("❌ 连接失败，看顶部状态")
                }
            } finally {
                runCatching { dadb?.close() }
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    // ------------------------------------------------------------------ 选 APK

    private fun pickApk() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("application/vnd.android.package-archive", "application/octet-stream")
            )
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_PICK_APK)
        } catch (e: Throwable) {
            toast("打不开文件选择器：${e.message}")
        }
    }

    private fun pickBatch() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("application/vnd.android.package-archive", "application/octet-stream")
            )
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_PICK_BATCH)
        } catch (e: Throwable) {
            toast("打不开文件选择器：${e.message}")
        }
    }

    private fun pickTransferFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_PICK_TRANSFER)
        } catch (e: Throwable) {
            toast("打不开文件选择器：${e.message}")
        }
    }

    @Deprecated("原生 Activity 的文件选择回调")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_PICK_APK -> data?.data?.let { importApk(it) }
            REQUEST_PICK_BATCH -> {
                val uris = mutableListOf<Uri>()
                data?.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
                }
                if (uris.isEmpty()) data?.data?.let { uris.add(it) }
                if (uris.isNotEmpty()) importBatch(uris)
            }
            REQUEST_PICK_TRANSFER -> data?.data?.let { sendFileToBox(it) }
        }
    }

    /** 从其他 App 打开/分享过来的 APK。 */
    private fun handleIncomingApk(intent: Intent?) {
        if (intent == null) return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
            }
            else -> null
        }
        if (uri != null) importApk(uri)
    }

    /** 把选中的 APK 复制到 App 缓存里（ADB 推送需要一个真实文件），并解析包信息。 */
    private fun importApk(uri: Uri) {
        setBusy(true)
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressText.text = "正在读取 APK…"
        executor.execute {
            try {
                var displayName = "selected.apk"
                var declaredSize = -1L
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) {
                            cursor.getString(nameIdx)?.let { displayName = it }
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            declaredSize = cursor.getLong(sizeIdx)
                        }
                    }
                }
                val dest = File(cacheDir, "selected.apk")
                val input = contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("读不到这个文件")
                input.use { ins ->
                    dest.outputStream().use { out ->
                        val buffer = ByteArray(256 * 1024)
                        var copied = 0L
                        while (true) {
                            val read = ins.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            copied += read
                            val mb = copied / 1024.0 / 1024.0
                            mainHandler.post {
                                progressText.text =
                                    "正在读取 APK…已读 %.1f MB".format(mb)
                            }
                        }
                    }
                }
                if (dest.length() == 0L) throw IllegalStateException("文件是空的")

                // 分包格式 .apks/.xapk：解压出里面的多个 APK（和可能的 obb 数据包）
                var splitFiles: List<File> = emptyList()
                var obbFiles: List<File> = emptyList()
                var parseTarget = dest
                if (AdbBox.isSplitPackage(displayName)) {
                    val splitDir = File(cacheDir, "splits").apply {
                        deleteRecursively(); mkdirs()
                    }
                    val obbDir = File(cacheDir, "obb").apply {
                        deleteRecursively(); mkdirs()
                    }
                    java.util.zip.ZipInputStream(dest.inputStream().buffered()).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null) {
                            val entryName = entry.name.substringAfterLast("/")
                            val targetDir = when {
                                entryName.endsWith(".apk", true) -> splitDir
                                entryName.endsWith(".obb", true) -> obbDir
                                else -> null
                            }
                            if (targetDir != null && entryName.isNotEmpty()) {
                                File(targetDir, entryName).outputStream().use { out ->
                                    zip.copyTo(out)
                                }
                            }
                            entry = zip.nextEntry
                        }
                    }
                    splitFiles = splitDir.listFiles()?.filter { it.length() > 0 }
                        ?.sortedByDescending { it.length() } ?: emptyList()
                    obbFiles = obbDir.listFiles()?.filter { it.length() > 0 } ?: emptyList()
                    if (splitFiles.isEmpty()) {
                        throw IllegalStateException("分包里没找到 APK 文件")
                    }
                    parseTarget = splitFiles.firstOrNull { it.name == "base.apk" }
                        ?: splitFiles.first()
                    log("分包解压完成：${splitFiles.size} 个 APK" +
                        if (obbFiles.isNotEmpty()) "，${obbFiles.size} 个 obb 数据包" else "")
                }

                // 解析包名/版本，顺便验证它真的是 APK
                val info = packageManager.getPackageArchiveInfo(parseTarget.absolutePath, 0)
                val label: String?
                val pkg: String?
                val version: String?
                if (info != null) {
                    info.applicationInfo?.let { appInfo ->
                        appInfo.sourceDir = parseTarget.absolutePath
                        appInfo.publicSourceDir = parseTarget.absolutePath
                    }
                    label = info.applicationInfo?.loadLabel(packageManager)?.toString()
                    pkg = info.packageName
                    version = info.versionName
                } else {
                    label = null; pkg = null; version = null
                }

                mainHandler.post {
                    selectedApk = if (splitFiles.isEmpty()) dest else null
                    selectedSplits = splitFiles
                    selectedObbs = obbFiles
                    selectedPackage = pkg
                    selectedLabel = label
                    val sizeMb = dest.length() / 1024.0 / 1024.0
                    apkInfoText.text = buildString {
                        append("📦 ").append(label ?: displayName)
                        if (version != null) append("  v").append(version)
                        append("\n文件：").append(displayName)
                        append("\n大小：%.1f MB".format(sizeMb))
                        if (splitFiles.isNotEmpty()) {
                            append("\n分包：${splitFiles.size} 个 APK")
                            if (obbFiles.isNotEmpty()) append(" + ${obbFiles.size} 个 obb 数据包")
                        }
                        if (pkg != null) append("\n包名：").append(pkg)
                        if (info == null) append("\n⚠️ 没解析出包信息，可能不是完整 APK，安装时盒子会报错。")
                    }
                    progressText.text = ""
                    setBusy(false)
                }
                log(
                    "已选 APK：$displayName（%.1f MB）".format(dest.length() / 1024.0 / 1024.0) +
                        (pkg?.let { "，包名 $it" } ?: "")
                )
                if (declaredSize > 0 && declaredSize != dest.length()) {
                    log("提醒：文件声明大小和实际读取不一致，可能没下完整。")
                }
            } catch (e: Throwable) {
                mainHandler.post {
                    progressText.text = ""
                    setBusy(false)
                }
                toast("读取 APK 失败：${e.message}")
                log("读取 APK 失败：${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    // ------------------------------------------------------------------ 安装

    private fun install() {
        val (ip, port) = readTarget() ?: return
        val apk = selectedApk
        val splits = selectedSplits
        val obbs = selectedObbs
        if ((apk == null || !apk.exists()) && splits.isEmpty()) {
            toast("先选一个 APK 文件")
            return
        }
        val replace = replaceCheck.isChecked
        val downgrade = downgradeCheck.isChecked
        val launchAfter = launchCheck.isChecked
        val pkg = selectedPackage
        val label = selectedLabel ?: apk?.name ?: "分包应用"

        setBusy(true)
        cancelled = false
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressText.text = "连接盒子中…第一次连接请看电视，点「允许」。"
        log("开始安装「$label」到 $ip:$port …")

        executor.execute {
            try {
                // 第一条连接带超时，专门完成授权（电视弹窗）并确认设备；
                // 第二条连接不设超时，专心推送+安装，大包也不会被超时打断。
                AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000).use { dadb ->
                    currentDadb = dadb
                    val info = AdbBox.deviceInfo(dadb)
                    setStatus("✅ 已连上：$info（$ip:$port）")
                    log("已连上 $info，开始推送…")
                }
                if (cancelled) throw InterruptedException("cancelled")

                AdbBox.connect(this, ip, port, socketTimeoutMs = 0).use { dadb ->
                    currentDadb = dadb
                    val startAt = System.currentTimeMillis()
                    mainHandler.post {
                        progressBar.isIndeterminate = false
                        progressBar.progress = 0
                    }
                    val onProgress: (Long, Long) -> Unit = { sent, total ->
                        val percent = if (total > 0) (sent * 100 / total).toInt() else 0
                        val elapsedSec = (System.currentTimeMillis() - startAt) / 1000.0
                        val speedMb = if (elapsedSec > 0.2) {
                            sent / 1024.0 / 1024.0 / elapsedSec
                        } else 0.0
                        mainHandler.post {
                            progressBar.progress = percent
                            // 注意：百分号要写 %% 转义，否则 Formatter 会把 %（ 当格式符崩掉
                            progressText.text =
                                "推送中 $percent%%（%.1f / %.1f MB，%.1f MB/s）".format(
                                    sent / 1024.0 / 1024.0,
                                    total / 1024.0 / 1024.0,
                                    speedMb
                                )
                        }
                    }
                    val output = if (splits.isNotEmpty()) {
                        AdbBox.installMultipleApks(dadb, splits, replace, downgrade, onProgress)
                    } else {
                        AdbBox.installApk(dadb, apk!!, replace, downgrade, onProgress)
                    }
                    mainHandler.post {
                        progressBar.progress = 100
                        progressText.text = "盒子正在安装…电视若弹确认，请用遥控器点允许。"
                    }
                    log("安装输出：$output")
                    if (output.contains("Success")) {
                        setStatus("🎉 安装成功：「$label」已经装到盒子上了。")
                        log("安装成功 🎉")
                        toast("安装成功")
                        if (obbs.isNotEmpty() && pkg != null) {
                            log("正在把 obb 数据包推到盒子…")
                            val obbDir = "/sdcard/Android/obb/$pkg"
                            dadb.shell("mkdir -p $obbDir")
                            obbs.forEach { obb ->
                                dadb.push(obb, "$obbDir/${obb.name}", 420, obb.lastModified())
                                log("obb 已推送：${obb.name}")
                            }
                        }
                        if (launchAfter && pkg != null) {
                            val opened = AdbBox.launchApp(dadb, pkg)
                            log(if (opened) "已在盒子上打开「$label」。" else "没能自动打开，去盒子桌面找它吧。")
                        }
                    } else {
                        val explained = AdbBox.explainFailure(output)
                        setStatus("❌ 安装失败。$explained")
                        log("安装失败：$explained")
                        toast("安装失败，看日志")
                    }
                }
            } catch (e: Throwable) {
                if (cancelled || e is InterruptedException) {
                    setStatus("已取消。")
                    log("安装已取消。")
                } else {
                    setStatus("❌ 出错：${e.message}")
                    log("出错：${e.javaClass.simpleName}: ${e.message}\n" + e.stackTraceToString().lines().take(8).joinToString("\n"))
                }
            } finally {
                currentDadb = null
                mainHandler.post {
                    progressText.text = ""
                    setBusy(false)
                }
            }
        }
    }

    // ------------------------------------------------------------------ ADB 命令

    /** 执行一条命令：危险命令先弹窗确认，结果写进日志。 */
    private fun runCommand(command: String) {
        val reason = AdbBox.dangerousCommandReason(command)
        if (reason != null) {
            AlertDialog.Builder(this)
                .setTitle("确认执行？")
                .setMessage("$command\n\n$reason")
                .setPositiveButton("执行") { _, _ -> executeCommand(command) }
                .setNegativeButton("取消", null)
                .show()
        } else {
            executeCommand(command)
        }
    }

    private fun executeCommand(command: String) {
        val (ip, port) = readTarget() ?: return
        prefs.edit()
            .putString(
                "commandHistory",
                AdbBox.addToHistory(commandHistory(), command).joinToString("\n")
            )
            .apply()
        refreshCommandHistory()
        setBusy(true)
        cancelled = false
        setStatus("在盒子上执行命令中…")
        log("$ $command")
        executor.execute {
            var dadb: Dadb? = null
            try {
                dadb = AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000)
                currentDadb = dadb
                val output = AdbBox.runCommand(dadb, command)
                if (output.isEmpty()) {
                    log("（没有输出，命令已执行）")
                } else {
                    log(output.take(8000))
                    if (output.length > 8000) log("（输出太长，只显示前 8000 字）")
                }
                setStatus("✅ 命令执行完了，结果在命令页日志里。")
                toast(
                    if (output.isEmpty()) "✅ 命令执行完了"
                    else "✅ " + output.lines().first().take(60)
                )
            } catch (e: Throwable) {
                if (cancelled) {
                    setStatus("已取消。")
                    log("命令已取消。")
                } else {
                    setStatus("❌ 命令执行失败：${e.message}")
                    toast("❌ 命令执行失败")
                    log("命令失败：${e.javaClass.simpleName}: ${e.message}")
                }
            } finally {
                runCatching { dadb?.close() }
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    /** 列出盒子上自己装的应用，点一个就卸载它（先确认）。 */
    private fun listPackages() {
        val (ip, port) = readTarget() ?: return
        setBusy(true)
        cancelled = false
        setStatus(t("正在读取盒子上的应用列表…", "Loading apps from box…"))
        log("$ pm list packages -3 -f --show-versioncode")
        executor.execute {
            var dadb: Dadb? = null
            try {
                dadb = AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000)
                currentDadb = dadb
                val apps = AdbBox.parseInstalledApps(
                    AdbBox.runCommand(dadb, "pm list packages -3 -f --show-versioncode")
                )
                // 解析应用名：先查缓存，没有的把 APK 拉回来解析（只拉一次，之后走缓存）
                val labels = mutableMapOf<String, String>()
                apps.forEachIndexed { index, app ->
                    if (cancelled) throw InterruptedException("cancelled")
                    val cacheKey = "label:${app.packageName}:${app.versionCode}"
                    val cached = prefs.getString(cacheKey, null)
                    if (cached != null) {
                        labels[app.packageName] = cached
                    } else {
                        setStatus(
                            t(
                                "正在读取应用名 ${index + 1}/${apps.size}：${app.packageName}",
                                "Reading app names ${index + 1}/${apps.size}…"
                            )
                        )
                        val label = runCatching {
                            val tmp = File(cacheDir, "label-parse.apk")
                            dadb.pull(tmp, app.apkPath)
                            val info = packageManager.getPackageArchiveInfo(tmp.absolutePath, 0)
                            info?.applicationInfo?.let { appInfo ->
                                appInfo.sourceDir = tmp.absolutePath
                                appInfo.publicSourceDir = tmp.absolutePath
                            }
                            val name = info?.applicationInfo
                                ?.loadLabel(packageManager)?.toString()
                            tmp.delete()
                            name
                        }.getOrNull()
                        if (!label.isNullOrBlank() && label != app.packageName) {
                            labels[app.packageName] = label
                            prefs.edit().putString(cacheKey, label).apply()
                        }
                    }
                }
                mainHandler.post {
                    packagesContainer.removeAllViews()
                    if (apps.isEmpty()) {
                        setStatus(t("盒子上没找到自己安装的应用。", "No sideloaded apps found."))
                        log("应用列表为空。")
                        toast(t("盒子上没有自己装的应用", "No sideloaded apps"))
                    } else {
                        setStatus(
                            t(
                                "盒子上有 ${apps.size} 个自己装的应用，点应用管理它：",
                                "${apps.size} sideloaded apps. Tap one to manage."
                            )
                        )
                        log("共 ${apps.size} 个应用，点下面的应用打开管理菜单。")
                        toast(t("✅ 共 ${apps.size} 个应用", "✅ ${apps.size} apps"))
                        packagesContainer.addView(
                            bodyText(
                                t(
                                    "点应用管理（打开/强停/清数据/卸载/禁用）：",
                                    "Tap an app to manage:"
                                ), 13f
                            ).apply { setPadding(0, dp(10), 0, 0) }
                        )
                        apps.forEach { app ->
                            val label = labels[app.packageName]
                            val buttonText = if (label != null) {
                                "$label\n${app.packageName}"
                            } else app.packageName
                            packagesContainer.addView(
                                secondaryButton(buttonText) { showAppMenu(app.packageName) }.apply {
                                    textSize = 14f
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                    layoutParams = LinearLayout.LayoutParams(
                                        LinearLayout.LayoutParams.MATCH_PARENT,
                                        LinearLayout.LayoutParams.WRAP_CONTENT
                                    ).apply { topMargin = dp(6) }
                                }
                            )
                        }
                    }
                }
            } catch (e: Throwable) {
                if (cancelled || e is InterruptedException) {
                    setStatus(t("已取消。", "Cancelled."))
                    log("读取应用列表已取消。")
                } else {
                    setStatus("❌ " + t("读取应用列表失败", "Failed to load apps") + "：${e.message}")
                    log("读取失败：${e.javaClass.simpleName}: ${e.message}")
                    toast("❌ " + t("读取应用列表失败", "Failed to load apps"))
                }
            } finally {
                runCatching { dadb?.close() }
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    /** 点应用包名弹管理菜单：打开 / 强行停止 / 清除数据 / 卸载 / 禁用 / 启用。 */
    private fun showAppMenu(pkg: String) {
        val actions = arrayOf(
            "打开应用", "强行停止", "清除数据", "卸载", "禁用", "启用"
        )
        AlertDialog.Builder(this)
            .setTitle(pkg)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        val (ip, port) = readTarget() ?: return@setItems
                        setBusy(true)
                        log("在盒子上打开 $pkg …")
                        executor.execute {
                            var dadb: Dadb? = null
                            try {
                                dadb = AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000)
                                currentDadb = dadb
                                val opened = AdbBox.launchApp(dadb, pkg)
                                log(if (opened) "已打开 $pkg" else "没能打开 $pkg，去盒子桌面找它吧。")
                                setStatus(if (opened) "✅ 已在盒子上打开应用。" else "❌ 没能打开，看日志。")
                            } catch (e: Throwable) {
                                setStatus("❌ 打开失败：${e.message}")
                                log("打开失败：${e.javaClass.simpleName}: ${e.message}")
                            } finally {
                                runCatching { dadb?.close() }
                                currentDadb = null
                                mainHandler.post { setBusy(false) }
                            }
                        }
                    }
                    1 -> runCommand(AdbBox.appActionCommand("force-stop", pkg))
                    2 -> runCommand(AdbBox.appActionCommand("clear", pkg))
                    3 -> runCommand(AdbBox.appActionCommand("uninstall", pkg))
                    4 -> runCommand(AdbBox.appActionCommand("disable", pkg))
                    5 -> runCommand(AdbBox.appActionCommand("enable", pkg))
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 遥控器按键：复用长连接，断了自动重连一次。电源键先确认。 */
    private fun sendKey(keyCode: Int, label: String) {
        if (keyCode == 26) {
            AlertDialog.Builder(this)
                .setTitle("确认按电源键？")
                .setMessage("盒子会待机或唤醒。待机后 ADB 调试可能被关掉，再连不上时去盒子设置里重新打开。")
                .setPositiveButton("按电源") { _, _ -> doSendKey(keyCode, label) }
                .setNegativeButton("取消", null)
                .show()
        } else {
            doSendKey(keyCode, label)
        }
    }

    private fun doSendKey(keyCode: Int, label: String) {
        val (ip, port) = readTarget() ?: return
        executor.execute {
            try {
                val dadb = remoteConnection(ip, port)
                AdbBox.runCommand(dadb, AdbBox.keyEventCommand(keyCode))
                setStatus("🎮 已发送按键：$label")
            } catch (e: Throwable) {
                runCatching { remoteDadb?.close() }
                remoteDadb = null
                remoteTarget = null
                setStatus("❌ 按键发送失败：${e.message}")
                log("遥控器按键失败：${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun sendText() {
        val text = remoteTextInput.text.toString()
        if (text.isEmpty()) {
            toast("先输入要发送的文字")
            return
        }
        val (ip, port) = readTarget() ?: return
        executor.execute {
            try {
                val dadb = remoteConnection(ip, port)
                val keyCommands = AdbBox.textToKeyCommands(text)
                if (keyCommands.isEmpty()) {
                    // 中文等字符没法模拟键盘，退回 input text 试一次
                    AdbBox.runCommand(dadb, AdbBox.inputTextCommand(text))
                    setStatus("⚠️ 中文可能发不过去，盒子搜索建议用拼音/英文。")
                    toast("⚠️ 中文可能没发过去，建议用拼音")
                } else {
                    keyCommands.forEach { AdbBox.runCommand(dadb, it) }
                    setStatus("✅ 文字已发送到盒子。")
                    toast("✅ 文字已发送")
                }
                log("已发送文字：$text")
                mainHandler.post { remoteTextInput.setText("") }
            } catch (e: Throwable) {
                runCatching { remoteDadb?.close() }
                remoteDadb = null
                remoteTarget = null
                setStatus("❌ 文字发送失败：${e.message}")
                log("发送文字失败：${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /** 遥控器长连接：目标没变就复用，变了就重连。 */
    private fun remoteConnection(ip: String, port: Int): Dadb {
        val target = "$ip:$port"
        val existing = remoteDadb
        if (existing != null && remoteTarget == target) return existing
        runCatching { existing?.close() }
        val dadb = AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000)
        remoteDadb = dadb
        remoteTarget = target
        return dadb
    }

    // ------------------------------------------------------------------ 自动更新

    /** 查 GitHub 最新 Release，有新版弹窗下载安装。启动时静默查，手动点才报结果。 */
    private fun checkUpdate(manual: Boolean) {
        executor.execute {
            try {
                val current = packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
                val conn = java.net.URL(
                    "https://api.github.com/repos/sungamma/BoxAdbInstaller/releases/latest"
                ).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                val json = org.json.JSONObject(
                    conn.inputStream.bufferedReader().use { it.readText() }
                )
                val tag = json.optString("tag_name")
                val body = json.optString("body")
                var apkUrl: String? = null
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        if (asset.optString("name").endsWith(".apk")) {
                            apkUrl = asset.optString("browser_download_url")
                        }
                    }
                }
                if (tag.isNotEmpty() && apkUrl != null &&
                    AdbBox.compareVersions(tag, current) > 0
                ) {
                    mainHandler.post {
                        AlertDialog.Builder(this)
                            .setTitle("有新版本 $tag")
                            .setMessage(
                                "当前版本 v$current。\n\n" + body.take(600)
                            )
                            .setPositiveButton("立即更新") { _, _ ->
                                downloadAndInstall(apkUrl, tag)
                            }
                            .setNegativeButton("以后再说", null)
                            .show()
                    }
                    log("发现新版本 $tag（当前 v$current）")
                } else if (manual) {
                    toast("已经是最新版本 v$current")
                    log("检查更新：已是最新 v$current")
                }
            } catch (e: Throwable) {
                if (manual) {
                    toast("检查更新失败：${e.message}")
                }
                log("检查更新失败：${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /** 下载新版 APK 到下载目录，然后拉起系统安装器覆盖安装。 */
    private fun downloadAndInstall(url: String, tag: String) {
        setBusy(true)
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        progressText.text = "正在下载 $tag …"
        log("下载新版 $tag …")
        executor.execute {
            try {
                if (android.os.Build.VERSION.SDK_INT < 29) {
                    throw IllegalStateException("系统版本太旧，请去 GitHub 手动下载")
                }
                val fileName = "BoxAdbInstaller-$tag.apk"
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(
                        MediaStore.Downloads.MIME_TYPE,
                        "application/vnd.android.package-archive"
                    )
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/BoxAdbInstaller")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: throw IllegalStateException("下载目录不让写")
                val conn = java.net.URL(url).openConnection()
                    as java.net.HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 30000
                conn.instanceFollowRedirects = true
                val total = conn.contentLengthLong
                var downloaded = 0L
                conn.inputStream.use { input ->
                    contentResolver.openOutputStream(uri)?.use { out ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val percent = (downloaded * 100 / total).toInt()
                                mainHandler.post {
                                    progressBar.progress = percent
                                    progressText.text = "下载中 $percent%"
                                }
                            }
                        }
                    } ?: throw IllegalStateException("写不了下载文件")
                }
                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                contentResolver.update(uri, done, null, null)
                log("下载完成，拉起安装器…")
                mainHandler.post {
                    progressText.text = ""
                    setBusy(false)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
            } catch (e: Throwable) {
                mainHandler.post {
                    progressText.text = ""
                    setBusy(false)
                }
                toast("更新下载失败：${e.message}")
                log("更新失败：${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    // ------------------------------------------------------------------ 批量安装 / 文件互传

    /** 把 Uri 文件复制到目标文件，返回显示名。 */
    private fun copyUriToFile(uri: Uri, dest: File): String {
        var displayName = dest.name
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIdx >= 0) cursor.getString(nameIdx)?.let { displayName = it }
            }
        }
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("读不到这个文件")
        input.use { ins -> dest.outputStream().use { out -> ins.copyTo(out) } }
        return displayName
    }

    private fun importBatch(uris: List<Uri>) {
        setBusy(true)
        setStatus(t("正在读取 ${uris.size} 个文件…", "Reading ${uris.size} files…"))
        executor.execute {
            try {
                val dir = File(cacheDir, "batch").apply { deleteRecursively(); mkdirs() }
                val files = uris.mapIndexed { index, uri ->
                    val tmp = File(dir, "batch-$index.tmp")
                    val name = copyUriToFile(uri, tmp)
                    val dest = File(dir, name.replace("/", "_"))
                    if (dest.exists()) dest.delete()
                    tmp.renameTo(dest)
                    dest
                }.filter { it.length() > 0 }
                batchFiles = files
                mainHandler.post {
                    batchContainer.removeAllViews()
                    batchContainer.addView(
                        bodyText(
                            t(
                                "已选 ${files.size} 个，点下面批量安装到盒子：",
                                "${files.size} selected. Tap below to batch install:"
                            ), 13.5f
                        ).apply { setPadding(0, dp(10), 0, 0) }
                    )
                    files.forEach { file ->
                        batchContainer.addView(
                            bodyText(
                                "• ${file.name}（%.1f MB）".format(file.length() / 1024.0 / 1024.0),
                                13f
                            )
                        )
                    }
                    batchContainer.addView(
                        primaryButton(
                            t("批量安装 ${files.size} 个到盒子", "Batch install ${files.size} apps")
                        ) { batchInstall() }.apply {
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = dp(10) }
                        }
                    )
                    setStatus(t("已选 ${files.size} 个应用", "${files.size} apps selected"))
                    toast(t("已选 ${files.size} 个应用", "${files.size} apps selected"))
                }
            } catch (e: Throwable) {
                setStatus("❌ " + t("读取文件失败", "Failed to read files") + "：${e.message}")
                log("批量读取失败：${e.message}")
            } finally {
                mainHandler.post { setBusy(false) }
            }
        }
    }

    private fun batchInstall() {
        val (ip, port) = readTarget() ?: return
        val files = batchFiles
        if (files.isEmpty()) {
            toast(t("先选要批量安装的 APK", "Pick APKs first"))
            return
        }
        val replace = replaceCheck.isChecked
        val downgrade = downgradeCheck.isChecked
        setBusy(true)
        cancelled = false
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        executor.execute {
            var success = 0
            val failures = mutableListOf<String>()
            try {
                AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000).use { dadb ->
                    currentDadb = dadb
                    setStatus("✅ 已连上：" + AdbBox.deviceInfo(dadb))
                }
                AdbBox.connect(this, ip, port, socketTimeoutMs = 0).use { dadb ->
                    currentDadb = dadb
                    files.forEachIndexed { index, file ->
                        if (cancelled) throw InterruptedException("cancelled")
                        setStatus(
                            t(
                                "批量安装 ${index + 1}/${files.size}：${file.name}",
                                "Batch ${index + 1}/${files.size}: ${file.name}"
                            )
                        )
                        log("批量安装 ${index + 1}/${files.size}：${file.name}")
                        mainHandler.post {
                            progressBar.progress = index * 100 / files.size
                            progressText.text = "正在装 ${index + 1}/${files.size}：${file.name}"
                        }
                        val output = runCatching {
                            if (AdbBox.isSplitPackage(file.name)) {
                                val splitDir = File(cacheDir, "batch-splits").apply {
                                    deleteRecursively(); mkdirs()
                                }
                                java.util.zip.ZipInputStream(
                                    file.inputStream().buffered()
                                ).use { zip ->
                                    var entry = zip.nextEntry
                                    while (entry != null) {
                                        val entryName = entry.name.substringAfterLast("/")
                                        if (entryName.endsWith(".apk", true)) {
                                            File(splitDir, entryName).outputStream()
                                                .use { out -> zip.copyTo(out) }
                                        }
                                        entry = zip.nextEntry
                                    }
                                }
                                val splits = splitDir.listFiles()?.toList().orEmpty()
                                AdbBox.installMultipleApks(
                                    dadb, splits, replace, downgrade
                                ) { _, _ -> }
                            } else {
                                AdbBox.installApk(dadb, file, replace, downgrade) { _, _ -> }
                            }
                        }.getOrElse { "Error: ${it.message}" }
                        if (output.contains("Success")) {
                            success++
                            log("✅ ${file.name} 安装成功")
                        } else {
                            failures.add(file.name)
                            log("❌ ${file.name} 失败：${AdbBox.explainFailure(output)}")
                        }
                    }
                }
                mainHandler.post { progressBar.progress = 100 }
                val summary = t(
                    "批量安装完成：成功 $success/${files.size}" +
                        if (failures.isEmpty()) " 🎉" else "，失败 ${failures.size} 个（看日志）",
                    "Batch done: $success/${files.size} succeeded"
                )
                setStatus(summary)
                log(summary)
                toast(summary)
            } catch (e: Throwable) {
                if (cancelled || e is InterruptedException) {
                    setStatus(t("已取消。", "Cancelled."))
                } else {
                    setStatus("❌ " + t("批量安装出错", "Batch install error") + "：${e.message}")
                    log("批量安装出错：${e.message}")
                    toast("❌ " + t("批量安装出错", "Batch install error"))
                }
            } finally {
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    private fun sendFileToBox(uri: Uri) {
        val (ip, port) = readTarget() ?: return
        setBusy(true)
        cancelled = false
        executor.execute {
            try {
                val tmp = File(cacheDir, "transfer-send.tmp")
                val name = copyUriToFile(uri, tmp)
                val safeName = name.replace("/", "_").replace("'", "")
                setStatus(t("正在发送 $safeName 到盒子…", "Sending $safeName to box…"))
                AdbBox.connect(this, ip, port, socketTimeoutMs = 0).use { dadb ->
                    currentDadb = dadb
                    dadb.shell("mkdir -p /sdcard/Download")
                    dadb.push(tmp, "/sdcard/Download/$safeName", 420, tmp.lastModified())
                }
                setStatus("✅ " + t("已发送到盒子 Download/$safeName", "Sent to box Download/$safeName"))
                log("文件已发送：/sdcard/Download/$safeName")
                toast("✅ " + t("文件已发到盒子", "File sent to box"))
            } catch (e: Throwable) {
                setStatus("❌ " + t("发送失败", "Send failed") + "：${e.message}")
                log("发送文件失败：${e.message}")
                toast("❌ " + t("发送失败", "Send failed"))
            } finally {
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    private fun listBoxFiles() {
        val (ip, port) = readTarget() ?: return
        setBusy(true)
        cancelled = false
        setStatus(t("正在读取盒子 Download 文件列表…", "Loading box Download files…"))
        executor.execute {
            try {
                val names = AdbBox.connect(this, ip, port, socketTimeoutMs = 45_000).use { dadb ->
                    currentDadb = dadb
                    AdbBox.runCommand(dadb, "ls -1 /sdcard/Download")
                        .lines().map { it.trim() }.filter { it.isNotEmpty() }
                }
                mainHandler.post {
                    transferContainer.removeAllViews()
                    if (names.isEmpty()) {
                        transferContainer.addView(
                            bodyText(t("盒子 Download 是空的。", "Box Download is empty."))
                                .apply { setPadding(0, dp(10), 0, 0) }
                        )
                        toast(t("盒子 Download 是空的", "Box Download is empty"))
                    } else {
                        transferContainer.addView(
                            bodyText(
                                t("点文件名取回手机（存到 Download/BoxAdbInstaller）：", "Tap a file to fetch it:"),
                                13f
                            ).apply { setPadding(0, dp(10), 0, 0) }
                        )
                        names.forEach { name ->
                            transferContainer.addView(
                                secondaryButton("📄 $name") { downloadBoxFile(name) }.apply {
                                    textSize = 13.5f
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                    layoutParams = LinearLayout.LayoutParams(
                                        LinearLayout.LayoutParams.MATCH_PARENT,
                                        LinearLayout.LayoutParams.WRAP_CONTENT
                                    ).apply { topMargin = dp(6) }
                                }
                            )
                        }
                        toast(t("✅ 盒子上有 ${names.size} 个文件", "✅ ${names.size} files on box"))
                    }
                    setStatus(t("盒子 Download 共 ${names.size} 个文件", "${names.size} files in box Download"))
                }
            } catch (e: Throwable) {
                setStatus("❌ " + t("读取失败", "Failed") + "：${e.message}")
                log("读取盒子文件失败：${e.message}")
                toast("❌ " + t("读取失败", "Failed"))
            } finally {
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    private fun downloadBoxFile(name: String) {
        val (ip, port) = readTarget() ?: return
        setBusy(true)
        cancelled = false
        setStatus(t("正在取回 $name…", "Fetching $name…"))
        executor.execute {
            try {
                val tmp = File(cacheDir, "transfer-recv.tmp")
                AdbBox.connect(this, ip, port, socketTimeoutMs = 0).use { dadb ->
                    currentDadb = dadb
                    dadb.pull(tmp, "/sdcard/Download/$name")
                }
                // 存到手机 Download/BoxAdbInstaller
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
                    put(
                        android.provider.MediaStore.Downloads.RELATIVE_PATH,
                        "Download/BoxAdbInstaller"
                    )
                    put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: throw IllegalStateException("存不到手机 Download")
                contentResolver.openOutputStream(uri)?.use { out ->
                    tmp.inputStream().use { it.copyTo(out) }
                }
                values.clear()
                values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                setStatus("✅ " + t("已取回手机 Download/BoxAdbInstaller/$name", "Saved to phone Download/BoxAdbInstaller/$name"))
                log("文件已取回：$name")
                toast("✅ " + t("已取回手机", "Saved to phone"))
            } catch (e: Throwable) {
                setStatus("❌ " + t("取回失败", "Fetch failed") + "：${e.message}")
                log("取回文件失败：${e.message}")
                toast("❌ " + t("取回失败", "Fetch failed"))
            } finally {
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    /**
     * 永久开启 ADB：小米固件重启/待机会清掉 ADB 开关，命令写设置保不住。
     * 把本 App 自己装到盒子上并授予 WRITE_SECURE_SETTINGS，
     * 盒子端开机后自动把 ADB 开关写回去（AdbKeepReceiver）。
     */
    private fun keepAdbOnBox() {
        val (ip, port) = readTarget() ?: return
        setBusy(true)
        cancelled = false
        setStatus(t("正在把 ADB 保活装到盒子上…", "Installing ADB keep-alive on box…"))
        executor.execute {
            try {
                val ownApk = File(applicationInfo.sourceDir)
                AdbBox.connect(this, ip, port, socketTimeoutMs = 0).use { dadb ->
                    currentDadb = dadb
                    val output = AdbBox.installApk(dadb, ownApk, true, false) { _, _ -> }
                    log("保活助手安装输出：$output")
                    if (!output.contains("Success")) {
                        throw IllegalStateException(AdbBox.explainFailure(output))
                    }
                    val grant = AdbBox.runCommand(
                        dadb,
                        "pm grant app.boxadb android.permission.WRITE_SECURE_SETTINGS"
                    )
                    log("授权输出：$grant")
                    AdbBox.runCommand(
                        dadb,
                        "am broadcast -a app.boxadb.KEEP_ADB_ON -n app.boxadb/.AdbKeepReceiver"
                    )
                    val verify = AdbBox.runCommand(
                        dadb, "settings get global adb_enabled"
                    ).trim()
                    log("adb_enabled = $verify")
                }
                setStatus(
                    "✅ " + t(
                        "ADB 保活已装到盒子，重启后会自动恢复 ADB（开机后等十几秒再连）",
                        "ADB keep-alive installed; ADB restores after reboot"
                    )
                )
                toast("✅ " + t("ADB 保活已开启", "ADB keep-alive on"))
            } catch (e: Throwable) {
                setStatus("❌ " + t("保活部署失败", "Keep-alive setup failed") + "：${e.message}")
                log("保活部署失败：${e.message}")
                toast("❌ " + t("保活部署失败，看日志", "Keep-alive failed"))
            } finally {
                currentDadb = null
                mainHandler.post { setBusy(false) }
            }
        }
    }

    // ------------------------------------------------------------------ 其他

    /** 上次如果崩溃过，把崩溃记录显示到日志区，方便复制发出来排查。 */
    private fun showPreviousCrash() {
        val file = File(filesDir, "crash-latest.txt")
        if (!file.exists()) return
        val text = runCatching { file.readText() }.getOrNull() ?: return
        if (text.isBlank()) return
        log("⚠️ 上次崩溃记录（点「复制日志」发给我）：\n" + text.take(3000))
        file.delete()
    }

    /** 崩溃时把日志写到文件，方便排查（文件在 App 私有目录 crash-latest.txt）。 */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                File(filesDir, "crash-latest.txt").writeText(
                    "${Date()}\nthread=${thread.name}\n" +
                        error.stackTraceToString()
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    companion object {
        private const val REQUEST_PICK_APK = 1001
        private const val REQUEST_PICK_BATCH = 1002
        private const val REQUEST_PICK_TRANSFER = 1003
    }
}
