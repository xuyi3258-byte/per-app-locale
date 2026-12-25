package com.local.applocale

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-screen UI, native widgets only (no AppCompat / Material).
 *
 * Flow: start Shizuku (wireless debugging) -> connect + authorize here ->
 * pick an app (or type a package name) -> pick a language -> apply ->
 * disconnect, close wireless debugging, uninstall both apps.
 * The language choice itself is stored by Android and survives all that.
 */
class MainActivity : Activity() {

    private data class AppEntry(val label: String, val pkg: String, val system: Boolean)

    private lateinit var statusText: TextView
    private lateinit var searchInput: EditText
    private lateinit var appList: ListView
    private lateinit var pkgInput: EditText
    private lateinit var localeInput: EditText
    private lateinit var userInput: EditText
    private lateinit var applyButton: Button
    private lateinit var selectCountText: TextView
    private val selectedPkgs = LinkedHashSet<String>()

    private var allApps: List<AppEntry> = emptyList()
    private var shownApps: List<AppEntry> = emptyList()
    private lateinit var adapter: AppAdapter

    @Volatile
    private var localeService: ILocaleService? = null

    @Volatile
    private var isBinding = false
    private val isApplying = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(packageName, LocaleUserService::class.java.name)
        )
            .daemon(false) // die with this app; never linger privileged
            .processNameSuffix("locale_service")
            .debuggable(false)
            .version(1)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            localeService = ILocaleService.Stub.asInterface(binder)
            isBinding = false
            postUi { setStatus("已连接 Shizuku，可以选应用改语言了。") }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            localeService = null
            isBinding = false
            postUi { setStatus("Shizuku 连接已断开。需要时重新点「连接 Shizuku」。") }
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        postUi { refreshStatus() }
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        localeService = null
        isBinding = false
        postUi { setStatus("Shizuku 已停止。先在 Shizuku 里重新启动，再回来连接。") }
    }
    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE) {
                postUi {
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        bindService()
                    } else {
                        setStatus("没有授权。点「连接 Shizuku」可以再试一次。")
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        loadApps()

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        refreshStatus()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        disconnectService()
        executor.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val basePadding = dp(16)
        root.setPadding(basePadding, basePadding, basePadding, basePadding)
        // targetSdk 35 forces edge-to-edge; keep content clear of the
        // status bar, gesture bar and display cutout.
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            view.setPadding(
                basePadding + bars.left,
                basePadding + bars.top,
                basePadding + bars.right,
                basePadding + bars.bottom
            )
            insets
        }

        root.addView(TextView(this).apply {
            text = "分语 · 分应用语言"
            textSize = 20f
        })
        statusText = TextView(this).apply { textSize = 14f }
        root.addView(statusText)

        root.addView(Button(this).apply {
            text = "连接 Shizuku"
            setOnClickListener { onConnectClicked() }
        })

        searchInput = EditText(this).apply {
            hint = "搜索应用名或包名"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        root.addView(searchInput)

        val selectRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        selectRow.addView(Button(this).apply {
            text = "全选当前列表"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                shownApps.forEach { selectedPkgs.add(it.pkg) }
                adapter.notifyDataSetChanged()
                updateSelectionUi()
            }
        })
        selectRow.addView(Button(this).apply {
            text = "清空选择"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                selectedPkgs.clear()
                adapter.notifyDataSetChanged()
                updateSelectionUi()
            }
        })
        selectCountText = TextView(this).apply {
            text = "已选 0 个"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        selectRow.addView(selectCountText)
        root.addView(selectRow)

        adapter = AppAdapter()
        appList = ListView(this).apply {
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                shownApps.getOrNull(position)?.let { entry ->
                    if (!selectedPkgs.remove(entry.pkg)) selectedPkgs.add(entry.pkg)
                    pkgInput.setText(entry.pkg)
                    this@MainActivity.adapter.notifyDataSetChanged()
                    updateSelectionUi()
                }
            }
        }
        root.addView(
            appList,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        pkgInput = EditText(this).apply {
            hint = "包名，例如 com.example.app"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        root.addView(pkgInput)

        val languages = listOf(
            "英语 en-US" to "en-US",
            "简体中文 zh-CN" to "zh-CN",
            "繁体中文 zh-TW" to "zh-TW",
            "日语 ja-JP" to "ja-JP",
            "韩语 ko-KR" to "ko-KR",
            "法语 fr-FR" to "fr-FR",
            "德语 de-DE" to "de-DE",
            "西班牙语 es-ES" to "es-ES",
            "俄语 ru-RU" to "ru-RU",
            "跟随系统（清空）" to "",
            "自定义（填右边框）" to null
        )
        root.addView(Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                languages.map { it.first }
            )
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?, view: View?, position: Int, id: Long
                ) {
                    languages[position].second?.let { localeInput.setText(it) }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        })

        val localeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        localeInput = EditText(this).apply {
            hint = "语言，清空=跟随系统"
            setText("en-US")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        localeRow.addView(
            localeInput,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f)
        )
        userInput = EditText(this).apply {
            hint = "用户ID"
            setText("0")
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        localeRow.addView(
            userInput,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        root.addView(localeRow)

        applyButton = Button(this).apply {
            text = "应用语言"
            setOnClickListener { onApplyClicked(localeInput.text.toString().trim()) }
        }
        root.addView(applyButton)

        // One-tap restore: clears the per-app locale override for the
        // checked apps (or the manually typed package), back to
        // following the system language. Same batch path as apply.
        root.addView(Button(this).apply {
            text = "恢复跟随系统语言（已选应用）"
            setOnClickListener { onApplyClicked("") }
        })

        root.addView(Button(this).apply {
            text = "断开 Shizuku 服务"
            setOnClickListener {
                disconnectService()
                setStatus("已断开。改完记得关无线调试和开发者选项，再卸载本应用与 Shizuku。")
            }
        })

        root.addView(TextView(this).apply {
            text = "说明：列表是全部应用（含系统应用，标了「系统」二字），勾选多个可一次性批量改；" +
                "没勾选时按上面手动填的包名改一个。应用分身是另一个用户空间，" +
                "需要把用户ID改成分身的ID（主用户是0）。改完强停并重开目标应用确认。"
            textSize = 12f
        })

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filterApps(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        setContentView(root)
    }

    private fun loadApps() {
        // QUERY_ALL_PACKAGES (declared in the manifest at the user's
        // request) so the list really is every installed app, system
        // apps included. The list never leaves the phone: this app
        // has no INTERNET permission.
        @Suppress("DEPRECATION")
        val installed = packageManager.getInstalledApplications(0)
        allApps = installed
            .map { info ->
                AppEntry(
                    label = info.loadLabel(packageManager).toString(),
                    pkg = info.packageName,
                    system = info.flags and ApplicationInfo.FLAG_SYSTEM != 0
                )
            }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedWith(compareBy({ it.system }, { it.label.lowercase() }))
        filterApps("")
    }

    private fun filterApps(query: String) {
        val q = query.trim().lowercase()
        shownApps = if (q.isEmpty()) allApps else allApps.filter {
            it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q)
        }
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionUi() {
        selectCountText.text = "已选 ${selectedPkgs.size} 个"
        applyButton.text = if (selectedPkgs.isEmpty()) {
            "应用语言"
        } else {
            "批量应用语言（已选 ${selectedPkgs.size} 个）"
        }
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount(): Int = shownApps.size
        override fun getItem(position: Int): AppEntry = shownApps[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val entry = shownApps[position]
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(CheckBox(this@MainActivity))
                addView(TextView(this@MainActivity).apply { textSize = 14f })
            }
            val check = row.getChildAt(0) as CheckBox
            val text = row.getChildAt(1) as TextView
            text.text = "${entry.label}${if (entry.system) "（系统）" else ""}\n${entry.pkg}"
            check.setOnCheckedChangeListener(null)
            check.isChecked = entry.pkg in selectedPkgs
            check.setOnCheckedChangeListener { _, checked ->
                if (checked) selectedPkgs.add(entry.pkg) else selectedPkgs.remove(entry.pkg)
                updateSelectionUi()
            }
            return row
        }
    }

    // -------------------------------------------------------------- Shizuku

    private fun refreshStatus() {
        setStatus(
            when {
                localeService != null -> "已连接 Shizuku，可以选应用改语言了。"
                !isShizukuRunning() ->
                    "Shizuku 还没运行。先打开 Shizuku，用无线调试启动它，再回来点「连接 Shizuku」。"
                !hasShizukuPermission() -> "Shizuku 已运行，点「连接 Shizuku」授权。"
                else -> "Shizuku 已授权，点「连接 Shizuku」建立连接。"
            }
        )
    }

    private fun isShizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Exception) {
        false
    }

    private fun hasShizukuPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    private fun onConnectClicked() {
        when {
            localeService != null -> setStatus("已经连接好了，直接选应用改语言。")
            isBinding -> setStatus("正在连接，稍等一下。")
            !isShizukuRunning() ->
                setStatus("Shizuku 还没运行。先打开 Shizuku，用无线调试启动它，再回来连接。")
            !hasShizukuPermission() -> try {
                Shizuku.requestPermission(REQUEST_CODE)
            } catch (e: Throwable) {
                // Binder not received yet, or a linkage error: never
                // crash on connect, show what happened instead.
                setStatus("连接没成功（${e.javaClass.simpleName}）。确认 Shizuku 正在运行后重试。")
            }
            else -> bindService()
        }
    }

    private fun bindService() {
        if (localeService != null || isBinding) return
        isBinding = true
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
            setStatus("正在连接 Shizuku 服务…")
        } catch (e: Throwable) {
            isBinding = false
            setStatus("连接失败：${e.javaClass.simpleName}。确认 Shizuku 正在运行后重试。")
        }
    }

    private fun disconnectService() {
        try {
            // remove=true also calls destroy() in the privileged process.
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        } catch (e: Throwable) {
            // Already gone (Shizuku stopped / never bound): nothing to clean.
        }
        localeService = null
        isBinding = false
    }

    // ---------------------------------------------------------------- Apply

    private fun onApplyClicked(locale: String) {
        val userId = userInput.text.toString().trim().toIntOrNull()
        // Checked apps win; with nothing checked, apply to the
        // manually typed package name (single-app mode).
        val targets = if (selectedPkgs.isNotEmpty()) {
            selectedPkgs.toList()
        } else {
            val pkg = pkgInput.text.toString().trim()
            if (pkg.isEmpty()) {
                setStatus("先勾选应用，或手动填一个包名。")
                return
            }
            listOf(pkg)
        }
        if (userId == null || userId < 0) {
            setStatus("用户ID要填数字，主用户是 0。")
            return
        }
        val service = localeService
        if (service == null) {
            setStatus("还没连接 Shizuku。先点「连接 Shizuku」，连上后再应用。")
            return
        }
        if (!isApplying.compareAndSet(false, true)) {
            setStatus("正在应用，稍等一下。")
            return
        }
        applyButton.isEnabled = false
        setStatus("正在应用 0/${targets.size}…")

        executor.execute {
            var ok = 0
            val failures = mutableListOf<String>()
            targets.forEachIndexed { index, pkg ->
                postUi { setStatus("正在应用 ${index + 1}/${targets.size}：$pkg") }
                val code = try {
                    service.setAppLocale(pkg, locale, userId)
                } catch (e: RemoteException) {
                    ERR_REMOTE
                } catch (e: Throwable) {
                    LocaleUserService.ERR_EXCEPTION
                }
                if (code == 0) ok++ else failures.add("$pkg（$code）")
            }
            postUi {
                isApplying.set(false)
                applyButton.isEnabled = true
                val langText = if (locale.isEmpty()) "跟随系统" else locale
                setStatus(
                    if (failures.isEmpty()) {
                        "完成：${targets.size} 个应用已设为 $langText。强停并重开它们确认。"
                    } else {
                        "完成：成功 $ok/${targets.size} 个，设为 $langText。" +
                            "失败：${failures.joinToString("、")}。" +
                            "常见原因：应用不支持单独设语言。强停并重开成功的确认。"
                    }
                )
            }
        }
    }

    private fun describeResult(code: Int, pkg: String, locale: String): String =
        when (code) {
            0 -> if (locale.isEmpty()) {
                "已恢复 $pkg 跟随系统语言。强停并重开它确认。"
            } else {
                "已把 $pkg 设为 $locale。强停并重开它确认。"
            }
            LocaleUserService.ERR_BAD_PACKAGE -> "包名格式不对，检查一下再试。"
            LocaleUserService.ERR_BAD_LOCALE ->
                "语言格式不对。用 zh-CN、en-US 这种写法，清空表示跟随系统。"
            LocaleUserService.ERR_BAD_USER -> "用户ID不对，主用户是 0。"
            LocaleUserService.ERR_TIMEOUT -> "命令超时，已强行停止。确认 Shizuku 还在运行后重试。"
            ERR_REMOTE -> "连接断开了。重新点「连接 Shizuku」再试。"
            LocaleUserService.ERR_EXCEPTION -> "执行出错。确认 Shizuku 还在运行后重试。"
            else -> "系统命令返回 $code。常见原因：包名不存在、用户ID不对，" +
                "或这个应用不支持单独设语言。原设置没有被改动。"
        }

    // ----------------------------------------------------------------- Misc

    private fun setStatus(message: String) {
        statusText.text = message
    }

    /** Run on the UI thread, but never touch a finishing/destroyed screen. */
    private fun postUi(block: () -> Unit) {
        if (isFinishing || isDestroyed) return
        runOnUiThread {
            if (!isFinishing && !isDestroyed) block()
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_CODE = 1001
        private const val ERR_REMOTE = -98
    }
}
