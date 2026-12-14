package ir.tavalodyad.app

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.net.Uri
import com.farsitel.bazaar.IUpdateCheckService
import androidx.activity.OnBackPressedCallback
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import ir.tavalodyad.app.data.AppDatabase
import ir.tavalodyad.app.data.Person
import ir.tavalodyad.app.data.Categories
import androidx.core.widget.doAfterTextChanged
import ir.tavalodyad.app.databinding.ActivityMainBinding
import ir.tavalodyad.app.ui.AddEditPersonDialogFragment
import ir.tavalodyad.app.ui.PersonAdapter
import ir.tavalodyad.app.util.GreetingMessages
import ir.tavalodyad.app.util.PersianCalendarUtils
import ir.tavalodyad.app.util.sortPeopleByBirthday
import ir.tavalodyad.app.reminders.BirthdayReminderWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val dao by lazy { AppDatabase.getInstance(this).personDao() }
    private lateinit var adapter: PersonAdapter
    private var cachedPeople: List<Person> = emptyList()
    private var greetingPeople: List<Person> = emptyList()
    private var lastBackPressTime = 0L
    private var selectedCategory = Categories.ALL
    private var selectedOccasion: String? = null
    private var anniversariesOnly = false

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) BirthdayReminderWorker.checkNow(this)
    }

    private val backupLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) lifecycleScope.launch { writeBackup(uri) }
    }
    private val restoreLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmRestore(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        delegate.localNightMode = androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
        super.onCreate(savedInstanceState)
        BirthdayReminderWorker.schedule(this)
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            BirthdayReminderWorker.checkNow(this)
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = getString(ir.tavalodyad.app.R.string.app_name)
        supportFragmentManager.setFragmentResultListener(AddEditPersonDialogFragment.RESULT_KEY, this) { _, result ->
            val edited = Person(
                id = result.getLong("id"), name = result.getString("name").orEmpty(),
                jYear = result.getInt("year"), jMonth = result.getInt("month"), jDay = result.getInt("day"),
                note = result.getString("note"), category = result.getString("category", "سایر"),
                occasion = result.getString("occasion", "تولد")
            )
            lifecycleScope.launch(Dispatchers.IO) { if (edited.id == 0L) dao.insert(edited) else dao.update(edited) }
        }
        adapter = PersonAdapter(::showEditor, ::confirmDelete)
        binding.peopleList.layoutManager = LinearLayoutManager(this)
        binding.peopleList.adapter = adapter
        binding.addButton.setOnClickListener { showEditor(null) }
        binding.emptyAdd.setOnClickListener { showEditor(null) }
        selectedCategory = savedInstanceState?.getString("filter_category") ?: Categories.ALL
        selectedOccasion = savedInstanceState?.getString("filter_occasion")
        anniversariesOnly = savedInstanceState?.getBoolean("filter_anniversaries") ?: false
        setupHomeFilters()
        binding.searchPeople.doAfterTextChanged { renderList() }
        val t = PersianCalendarUtils.getTodayJalali()
        val dow = arrayOf("دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه", "شنبه", "یکشنبه")[java.time.LocalDate.now().dayOfWeek.value - 1]
        supportActionBar?.subtitle = "امروز: $dow ${PersianCalendarUtils.formatJalali(t.first, t.second, t.third)}"
        setupGreeting()
        val restoredTab = savedInstanceState?.getInt("selected_tab", R.id.nav_birthdays) ?: R.id.nav_birthdays
        binding.bottomNav.selectedItemId = restoredTab
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.bottomNav.selectedItemId != R.id.nav_birthdays) {
                    binding.bottomNav.selectedItemId = R.id.nav_birthdays
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressTime < 2000) {
                    finish()
                } else {
                    lastBackPressTime = now
                    Toast.makeText(this@MainActivity, "برای خروج، یک بار دیگر دکمه بازگشت را بزنید", Toast.LENGTH_SHORT).show()
                }
            }
        })
        lifecycleScope.launch {
            dao.getAllFlow().collectLatest { people ->
                cachedPeople = people
                render(people)
                BirthdayReminderWorker.checkNow(this@MainActivity)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("selected_tab", binding.bottomNav.selectedItemId)
        outState.putString("filter_category", selectedCategory)
        outState.putString("filter_occasion", selectedOccasion)
        outState.putBoolean("filter_anniversaries", anniversariesOnly)
        super.onSaveInstanceState(outState)
    }

    private val bazaarPackage = "com.farsitel.bazaar"
    private val storeAppId = "ir.tavalodyad.app"
    private var updateConnection: ServiceConnection? = null
    private var updateChecked = false
    private var updateDialog: AlertDialog? = null
    private val storeUrl get() = "https://cafebazaar.ir/app/$storeAppId"

    override fun onResume() {
        super.onResume()
        if (updateChecked || packageName != storeAppId) return
        updateChecked = true
        val connection = object : ServiceConnection {
            override fun onServiceDisconnected(name: ComponentName) {
                if (updateConnection === this) releaseUpdateService()
            }
            override fun onNullBinding(name: ComponentName) {
                if (updateConnection === this) releaseUpdateService()
            }
            override fun onBindingDied(name: ComponentName) {
                if (updateConnection === this) releaseUpdateService()
            }
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val current = this
                lifecycleScope.launch {
                    val latest = withContext(Dispatchers.IO) {
                        try { IUpdateCheckService.Stub.asInterface(binder).getVersionCode(storeAppId) }
                        catch (_: android.os.RemoteException) { -1L }
                        catch (_: SecurityException) { -1L }
                        catch (_: RuntimeException) { -1L }
                    }
                    if (updateConnection !== current) return@launch
                    releaseUpdateService()
                    if (!isFinishing && !isDestroyed && latest > BuildConfig.VERSION_CODE && updateDialog?.isShowing != true) {
                        updateDialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity)
                            .setTitle("روزیاد تازه‌تر شده!")
                            .setIcon(R.drawable.ic_update)
                            .setMessage("نسخهٔ جدید روزیاد منتشر شده است. برای دریافت امکانات و بهبودهای تازه، برنامه را به‌روزرسانی کنید.")
                            .setPositiveButton("به‌روزرسانی") { _, _ -> openBazaar() }
                            .setNegativeButton("بعداً", null)
                            .show()
                    }
                }
            }
        }
        val intent = Intent("com.farsitel.bazaar.service.UpdateCheckService.BIND").setPackage(bazaarPackage)
        try { if (bindService(intent, connection, BIND_AUTO_CREATE)) updateConnection = connection }
        catch (_: RuntimeException) { /* Store unavailable; offline features remain local. */ }
    }

    private fun releaseUpdateService() {
        val connection = updateConnection ?: return
        updateConnection = null
        try { unbindService(connection) } catch (_: IllegalArgumentException) { }
    }

    override fun onStop() {
        releaseUpdateService()
        updateDialog?.dismiss()
        updateDialog = null
        updateChecked = false
        super.onStop()
    }

    private fun openBazaar() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("bazaar://details?id=$storeAppId")).setPackage(bazaarPackage))
            return
        } catch (_: android.content.ActivityNotFoundException) {
        } catch (_: SecurityException) { }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(storeUrl)))
        } catch (_: android.content.ActivityNotFoundException) {
            toast("بازار یا مرورگر در دسترس نیست.")
        } catch (_: SecurityException) {
            toast("باز کردن صفحهٔ بازار امکان‌پذیر نیست.")
        }
    }

    private fun shareApp() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "روزیاد")
            putExtra(Intent.EXTRA_TEXT, "با روزیاد، روزهای مهم زندگی عزیزانت را فراموش نکن!\n$storeUrl")
        }
        try {
            startActivity(Intent.createChooser(intent, "اشتراک‌گذاری روزیاد"))
        } catch (_: android.content.ActivityNotFoundException) {
            toast("برنامه‌ای برای اشتراک‌گذاری در دسترس نیست.")
        }
    }

    private fun performSettingsAction(action: Int): Boolean = when (action) {
        1 -> { backupLauncher.launch("tavalodyad-backup.json"); true }
        3 -> {
            AlertDialog.Builder(this)
                .setTitle("پشتیبان در Google Drive")
                .setMessage("در پنجرهٔ بعد ممکن است ابتدا فایل‌های گوشی نمایش داده شوند. روی منوی سه‌خط بالای پنجره بزنید، Google Drive و حساب موردنظر را انتخاب کنید و سپس فایل را ذخیره کنید. اگر Drive نمایش داده نمی‌شود، برنامهٔ Google Drive را نصب کنید و وارد حساب شوید. پس از ذخیره، همگام‌سازی فایل را در Drive بررسی کنید.")
                .setNegativeButton("انصراف", null)
                .setPositiveButton("انتخاب محل ذخیره") { _, _ -> backupLauncher.launch("tavalodyad-backup.json") }
                .show()
            true
        }
        2 -> { restoreLauncher.launch(arrayOf("application/json", "text/*")); true }
        6 -> { openBazaar(); true }
        5 -> { showReminderSettings(); true }
        4 -> {
            AlertDialog.Builder(this)
                .setTitle("بازیابی از Google Drive")
                .setMessage("در پنجرهٔ بعد ممکن است ابتدا فایل‌های گوشی نمایش داده شوند. روی منوی سه‌خط بالای پنجره بزنید، Google Drive و حساب موردنظر را انتخاب کنید و فایل پشتیبان JSON را باز کنید. اگر Drive نمایش داده نمی‌شود، برنامهٔ Google Drive را نصب کنید و وارد حساب شوید. پس از انتخاب فایل، می‌توانید اطلاعات را اضافه یا جایگزین کنید.")
                .setNegativeButton("انصراف", null)
                .setPositiveButton("انتخاب فایل پشتیبان") { _, _ -> restoreLauncher.launch(arrayOf("application/json", "text/*")) }
                .show()
            true
        }
        else -> false
    }

    private fun showReminderSettings() {
        val settings = getSharedPreferences("reminder_settings", MODE_PRIVATE)
        val density = resources.displayMetrics.density
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val padding = (24 * density).toInt()
            setPadding(padding, 0, padding, 0)
        }
        val enabled = android.widget.Switch(this).apply {
            text = "فعال‌سازی یادآوری‌ها"
            isChecked = settings.getBoolean("enabled", true)
        }
        val birthday = android.widget.CheckBox(this).apply {
            text = "یادآوری در روز مناسبت"
            isChecked = settings.getBoolean("birthday_enabled", true)
        }
        val label = android.widget.TextView(this).apply { text = "تعداد روز پیش از مناسبت" }
        val days = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, (1..30).map { "${PersianCalendarUtils.toPersianDigits(it)} روز قبل" })
            setSelection(settings.getInt("advance_days", 1).coerceIn(1, 30) - 1)
        }
        var hour = settings.getInt("hour", 9)
        var minute = settings.getInt("minute", 0)
        val time = android.widget.Button(this)
        fun updateTime() { time.text = "ساعت یادآوری: ${String.format(java.util.Locale.US, "%02d:%02d", hour, minute)}" }
        updateTime()
        time.setOnClickListener {
            android.app.TimePickerDialog(this, { _, selectedHour, selectedMinute ->
                hour = selectedHour
                minute = selectedMinute
                updateTime()
            }, hour, minute, true).show()
        }
        listOf(enabled, birthday, label, days, time).forEach { container.addView(it) }
        val hint = android.widget.TextView(this).apply { text = "یادآوری بدون اینترنت کار می‌کند؛ زمان نمایش ممکن است به‌دلیل محدودیت باتری گوشی با تأخیر باشد." }
        container.addView(hint)
        AlertDialog.Builder(this).setTitle("تنظیمات یادآوری")
            .setView(container)
            .setNegativeButton("انصراف", null)
            .setPositiveButton("ذخیره") { _, _ ->
                settings.edit().putBoolean("enabled", enabled.isChecked)
                    .putBoolean("birthday_enabled", birthday.isChecked)
                    .putInt("advance_days", days.selectedItemPosition + 1)
                    .putInt("hour", hour).putInt("minute", minute).apply()
                BirthdayReminderWorker.schedule(this)
                BirthdayReminderWorker.checkNow(this)
                if (enabled.isChecked && android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }.show()
    }

    private fun setupGreeting() {
        binding.bottomNav.inflateMenu(R.menu.bottom_nav)
        binding.bottomNav.setOnItemSelectedListener { item ->
            val greet = item.itemId == R.id.nav_greet
            val home = item.itemId == R.id.nav_birthdays
            val settings = item.itemId == R.id.nav_settings
            binding.greetPage.visibility = if (greet) android.view.View.VISIBLE else android.view.View.GONE
            binding.birthdaysPage.visibility = if (home) android.view.View.VISIBLE else android.view.View.GONE
            binding.settingsPage.visibility = if (settings) android.view.View.VISIBLE else android.view.View.GONE
            binding.addButton.visibility = if (home) android.view.View.VISIBLE else android.view.View.GONE
            supportActionBar?.title = when {
                greet -> "پیام مناسبت"
                settings -> "امکانات روزیاد"
                else -> getString(R.string.app_name)
            }
            true
        }
        binding.settingsReminder.setOnClickListener { performSettingsAction(5) }
        binding.settingsBackup.setOnClickListener { performSettingsAction(1) }
        binding.settingsBackupDrive.setOnClickListener { performSettingsAction(3) }
        binding.settingsRestore.setOnClickListener { performSettingsAction(2) }
        binding.settingsRestoreDrive.setOnClickListener { performSettingsAction(4) }
        binding.settingsStore.setOnClickListener { openBazaar() }
        binding.settingsShare.setOnClickListener { shareApp() }
        binding.settingsVersion.text = "نسخهٔ ${BuildConfig.VERSION_NAME}"
        binding.greetPerson.setOnClickListener { chooseGreetingPerson() }
        binding.greetTemplate.setOnClickListener { chooseGreetingTemplate() }
        binding.greetPreview.doAfterTextChanged {
            binding.greetLength.text = "${PersianCalendarUtils.toPersianDigits(it?.length ?: 0)} نویسه"
            updateGreetingActions()
        }
        binding.btnCopy.setOnClickListener {
            if (currentMessage().isBlank()) return@setOnClickListener
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("greeting", currentMessage()))
            toast("پیام کپی شد")
        }
        binding.btnShareGreeting.setOnClickListener { sendTo(null) }
        binding.btnWhatsapp.setOnClickListener { sendTo("com.whatsapp") }
        binding.btnTelegram.setOnClickListener { sendTo("org.telegram.messenger") }
        refreshGreeting()
    }

    private var greetingPersonId: Long? = null
    private var greetingTemplateIndex = 0
    private var lastKey = ""
    private fun currentMessage(): String = binding.greetPreview.text?.toString().orEmpty()
    private fun selectedGreetingPerson(): Person? = greetingPeople.firstOrNull { it.id == greetingPersonId }
    private fun updateGreetingActions() {
        val enabled = selectedGreetingPerson() != null && currentMessage().isNotBlank()
        listOf(binding.btnCopy, binding.btnShareGreeting, binding.btnWhatsapp, binding.btnTelegram).forEach { it.isEnabled = enabled }
    }

    private data class GreetingChoice(val title: String, val detail: String)
    private fun showGreetingChoices(title: String, rows: List<GreetingChoice>, selected: Int, onChoose: (Int) -> Unit) {
        fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
        val list = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            layoutDirection = android.view.View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        val scroll = android.widget.ScrollView(this).apply {
            addView(list)
            isFillViewport = false
        }
        val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(title).setView(scroll).setNegativeButton("انصراف", null).create()
        rows.forEachIndexed { index, choice ->
            val checked = index == selected
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(12), dp(12))
                minimumHeight = dp(70)
                setBackgroundResource(if (checked) R.drawable.bg_greet_selector else R.drawable.bg_search)
                isClickable = true
                isFocusable = true
                isSelected = checked
                contentDescription = choice.title + "، " + choice.detail + if (checked) "، انتخاب شده" else ""
            }
            val texts = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            texts.addView(android.widget.TextView(this).apply {
                text = choice.title; textSize = 16f
                setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            texts.addView(android.widget.TextView(this).apply {
                text = choice.detail; textSize = 14f
                setPadding(0, dp(5), 0, 0)
                setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary))
            })
            row.addView(texts, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            if (checked) row.addView(android.widget.ImageView(this).apply {
                setImageResource(R.drawable.ic_check)
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, android.widget.LinearLayout.LayoutParams(dp(24), dp(24)))
            list.addView(row, android.widget.LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            row.setOnClickListener { dialog.dismiss(); onChoose(index) }
        }
        dialog.show()
    }

    private fun chooseGreetingPerson() {
        if (greetingPeople.isEmpty()) return
        val people = greetingPeople.toList()
        showGreetingChoices("انتخاب گیرنده", people.map { GreetingChoice(it.name, "${it.occasion} · ${it.category}") },
            people.indexOfFirst { it.id == greetingPersonId }) { index ->
            val chosen = people[index]
            if (greetingPersonId != chosen.id) {
                greetingPersonId = chosen.id
                greetingTemplateIndex = 0
                refreshGreeting()
            }
        }
    }

    private fun greetingChoices(p: Person): List<GreetingChoice> {
        return when (p.occasion) {
            "تولد" -> GreetingMessages.templates.mapIndexed { index, message ->
                GreetingChoice(listOf("صمیمی و گرم", "شاد و دوستانه", "احساسی", "کوتاه و دلنشین", "رسمی و محترمانه", "خودمانی")[index], message)
            }
            "سالگرد درگذشت" -> listOf(
                GreetingChoice("گرامیداشت", "در سالگرد درگذشت {name}، یادش را گرامی می‌داریم."),
                GreetingChoice("یاد و خاطره", "یاد و خاطرهٔ {name} همیشه با ماست."),
                GreetingChoice("همدلی", "در این روز، با مهر به یاد {name} هستیم و برای عزیزانش آرامش آرزو می‌کنیم."))
            "سالگرد ازدواج", "سالگرد نامزدی", "سالگرد عقد" -> listOf(
                GreetingChoice("صمیمی", "{name} عزیز، ${p.occasion} مبارک!"),
                GreetingChoice("عاشقانه", "{name} جان، به مناسبت ${p.occasion} برایتان روزهایی سرشار از عشق و خوشبختی آرزو می‌کنم."),
                GreetingChoice("رسمی", "${p.occasion} را به {name} گرامی تبریک می‌گویم و برایتان آرامش و شادی آرزو دارم."))
            else -> listOf(
                GreetingChoice("کوتاه", "به یاد ${p.occasion} · {name}"),
                GreetingChoice("صمیمی", "{name} عزیز، امروز به مناسبت ${p.occasion} به یادت هستم."))
        }.map { it.copy(detail = it.detail.replace("{name}", p.name)) }
    }

    private fun chooseGreetingTemplate() {
        val person = selectedGreetingPerson() ?: return
        val options = greetingChoices(person)
        showGreetingChoices("انتخاب سبک پیام", options, greetingTemplateIndex) { index ->
            if (selectedGreetingPerson()?.id == person.id && index != greetingTemplateIndex) {
                greetingTemplateIndex = index
                refreshGreeting()
            }
        }
    }

    private fun refreshGreeting() {
        val person = selectedGreetingPerson()
        val enabled = person != null
        listOf(binding.greetPerson, binding.greetTemplate, binding.greetPreview).forEach { it.isEnabled = enabled }
        binding.greetPersonTitle.text = person?.name ?: "هنوز گیرنده‌ای ندارید"
        binding.greetPersonDetail.text = person?.let { "${it.occasion} · ${it.category}" } ?: "ابتدا یک مناسبت ثبت کنید"
        if (person == null) {
            lastKey = ""
            binding.greetTemplateTitle.text = "انتخاب سبک پیام"
            binding.greetTemplateDetail.text = "پس از انتخاب گیرنده"
            binding.greetPreview.setText("")
            updateGreetingActions()
            return
        }
        val choices = greetingChoices(person)
        greetingTemplateIndex = greetingTemplateIndex.coerceIn(choices.indices)
        val choice = choices[greetingTemplateIndex]
        binding.greetTemplateTitle.text = choice.title
        binding.greetTemplateDetail.text = "${PersianCalendarUtils.toPersianDigits(choices.size)} سبک پیام آماده"
        val key = "${person.id}|${person.name}|${person.occasion}|$greetingTemplateIndex"
        if (key != lastKey) {
            lastKey = key
            binding.greetPreview.setText(choice.detail)
        }
        updateGreetingActions()
    }

    private fun sendTo(pkg: String?) {
        if (selectedGreetingPerson() == null || currentMessage().isBlank()) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, currentMessage())
        }
        val chooser = Intent.createChooser(intent, "اشتراک‌گذاری پیام")
        if (pkg == null) {
            startActivity(chooser)
        } else {
            try { startActivity(Intent(intent).setPackage(pkg)) }
            catch (_: android.content.ActivityNotFoundException) { startActivity(chooser) }
        }
    }

    private fun render(people: List<Person>) {
        val today = PersianCalendarUtils.getTodayJalali()
        val sorted = sortPeopleByBirthday(people, today)
        greetingPeople = sorted.map { it.person }
        if (selectedGreetingPerson() == null) {
            greetingPersonId = greetingPeople.firstOrNull()?.id
            greetingTemplateIndex = 0
        }
        cachedPeople = sorted.map { it.person }
        renderList()
        refreshGreeting()
    }

    private fun normalizeFilter(value: String): String =
        value.replace('ي', 'ی').replace('ك', 'ک').replace("\u200c", "").trim()

    private fun isAnniversary(value: String): Boolean = normalizeFilter(value).contains("سالگرد")

    private fun setupHomeFilters() {
        binding.filterCategory.setOnClickListener {
            val categories = (Categories.values + cachedPeople.map { it.category }).distinct()
            val values = listOf(Categories.ALL) + categories.filter { it != Categories.ALL }
            val choices = values.map { if (it == Categories.ALL) "همه دسته‌بندی‌ها" else it }.toTypedArray()
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("فیلتر دسته‌بندی")
                .setSingleChoiceItems(choices, values.indexOf(selectedCategory)) { dialog, index ->
                    selectedCategory = values[index]
                    dialog.dismiss()
                    renderList()
                    binding.peopleList.scrollToPosition(0)
                }
                .setNegativeButton("انصراف", null)
                .show()
        }
        binding.filterOccasion.setOnClickListener {
            // Derive exact choices from stored records, including user-defined occasions.
            val types = cachedPeople.map { it.occasion }.filter { it.isNotBlank() }.distinct().sortedWith(
                java.text.Collator.getInstance(java.util.Locale.forLanguageTag("fa"))
            )
            val labels = listOf("همه مناسبت‌ها", "همه سالگردها") + types
            val checked = when {
                anniversariesOnly -> 1
                selectedOccasion == null -> 0
                else -> types.indexOf(selectedOccasion).let { if (it >= 0) it + 2 else -1 }
            }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("فیلتر نوع مناسبت")
                .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, index ->
                    anniversariesOnly = index == 1
                    selectedOccasion = if (index >= 2) types[index - 2] else null
                    dialog.dismiss()
                    renderList()
                    binding.peopleList.scrollToPosition(0)
                }
                .setNegativeButton("انصراف", null)
                .show()
        }
        updateHomeFilterLabels()
    }

    private fun updateHomeFilterLabels() {
        val category = if (selectedCategory == Categories.ALL) "همه" else selectedCategory
        val occasion = if (anniversariesOnly) "همه سالگردها" else selectedOccasion ?: "همه"
        binding.filterCategoryValue.text = category
        binding.filterOccasionValue.text = occasion
        binding.filterCategory.contentDescription = "فیلتر دسته‌بندی: $category"
        binding.filterOccasion.contentDescription = "فیلتر نوع مناسبت: $occasion"
        binding.filterCategory.isSelected = selectedCategory != Categories.ALL
        binding.filterOccasion.isSelected = anniversariesOnly || selectedOccasion != null
    }

    private fun renderList() {
        val query = normalizeFilter(binding.searchPeople.text?.toString().orEmpty())
        val filtered = cachedPeople.filter { person ->
            normalizeFilter(person.name).contains(query, ignoreCase = true) &&
                (selectedCategory == Categories.ALL || person.category == selectedCategory) &&
                when {
                    anniversariesOnly -> isAnniversary(person.occasion)
                    selectedOccasion != null -> person.occasion == selectedOccasion
                    else -> true
                }
        }
        updateHomeFilterLabels()
        val sorted = sortPeopleByBirthday(filtered, PersianCalendarUtils.getTodayJalali())
        val next = sorted.firstOrNull()
        if (next == null) {
            binding.nearestName.text = if (cachedPeople.isEmpty()) "هنوز مناسبتی ثبت نشده" else "مناسبتی پیدا نشد"
            binding.nearestDetails.text = if (cachedPeople.isEmpty()) "با دکمهٔ + اولین مناسبت را اضافه کنید" else "جست‌وجو یا فیلتر را تغییر دهید"
        } else {
            binding.nearestName.text = next.person.name
            val countdown = if (next.daysLeft == 0L) "امروز: ${next.person.occasion}" else "${PersianCalendarUtils.toPersianDigits(next.daysLeft)} روز تا ${next.person.occasion}"
            binding.nearestDetails.text = "${PersianCalendarUtils.formatJalali(next.person.jYear, next.person.jMonth, next.person.jDay)}  •  $countdown"
        }
        binding.emptyPanel.visibility = if (filtered.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        binding.emptyArtwork.setImageResource(if (cachedPeople.isEmpty()) R.drawable.art_first_memory else R.drawable.art_no_results)
        binding.emptyTitle.text = if (cachedPeople.isEmpty()) "روزهای قشنگ از اینجا شروع می‌شوند" else "مناسبتی پیدا نشد"
        binding.emptyAdd.visibility = if (cachedPeople.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        binding.peopleList.visibility = if (filtered.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        binding.emptyState.text = if (cachedPeople.isEmpty()) "اولین مناسبت را ثبت کنید تا هیچ روز مهمی از یاد نرود." else "عبارت جست‌وجو یا فیلترها را تغییر دهید."
        adapter.submitList(sorted)
    }

    private fun showEditor(person: Person?) {
        if (supportFragmentManager.findFragmentByTag("person-editor") == null)
            AddEditPersonDialogFragment.newInstance(person, cachedPeople.map { it.occasion }.distinct())
                .show(supportFragmentManager, "person-editor")
    }
    private fun confirmDelete(person: Person) {
        AlertDialog.Builder(this).setMessage("«${person.name}» حذف شود؟")
            .setNegativeButton("انصراف", null).setPositiveButton("حذف") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) { dao.delete(person) }
            }.show()
    }

    private suspend fun writeBackup(uri: Uri) {
        try {
            val json = JSONArray()
            val people = withContext(Dispatchers.IO) { dao.getAll() }
            people.forEach { p -> json.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("jYear", p.jYear); put("jMonth", p.jMonth); put("jDay", p.jDay)
                put("category", p.category); put("occasion", p.occasion)
                if (p.note != null) put("note", p.note)
            }) }
            withContext(Dispatchers.IO) { contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(json.toString(2)) } ?: error("فایل برای نوشتن باز نشد") }
            toast("فایل پشتیبان به محل انتخاب‌شده تحویل داده شد")
        } catch (e: Exception) { toast("ذخیرهٔ پشتیبان ناموفق بود: ${e.localizedMessage}") }
    }

    private fun confirmRestore(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: error("فایل خوانده نشد")
                val rows = JSONArray(raw)
                val people = buildList {
                    for (i in 0 until rows.length()) {
                        val obj = rows.getJSONObject(i)
                        val year = obj.getInt("jYear"); val month = obj.getInt("jMonth"); val day = obj.getInt("jDay")
                        val currentJalaliYear = PersianCalendarUtils.getTodayJalali().first
                        require(year in (currentJalaliYear - 120)..currentJalaliYear) { "سال تولد نامعتبر در فایل پشتیبان" }
                        require(month in 1..12 && day in 1..PersianCalendarUtils.jalaliMonthLength(year, month)) { "تاریخ نامعتبر در فایل پشتیبان" }
                        val category = obj.optString("category", "سایر").takeIf { it in Categories.values } ?: "سایر"
                        add(Person(name = obj.getString("name"), jYear = year, jMonth = month, jDay = day, note = obj.optString("note").takeIf { it.isNotBlank() }, category = category, occasion = obj.optString("occasion", "تولد").trim().ifEmpty { "تولد" }))
                    }
                }
                withContext(Dispatchers.Main) {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("بازیابی اطلاعات")
                        .setMessage("جایگزینی لیست فعلی یا افزودن به آن؟")
                        .setNegativeButton("انصراف", null)
                        .setNeutralButton("افزودن") { _, _ -> lifecycleScope.launch(Dispatchers.IO) { people.forEach { dao.insert(it) }; toast("بازیابی انجام شد") } }
                        .setPositiveButton("جایگزینی") { _, _ -> lifecycleScope.launch(Dispatchers.IO) { dao.replaceAll(people); toast("لیست جایگزین شد") } }
                        .show()
                }
            } catch (e: Exception) { withContext(Dispatchers.Main) { toast("فایل پشتیبان معتبر نیست: ${e.localizedMessage}") } }
        }
    }
    private fun toast(message: String) = runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
}
