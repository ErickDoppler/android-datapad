package com.example.datapad

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.example.datapad.code.CodeEditor
import com.example.datapad.desk.Coolness
import com.example.datapad.ui.Looks
import com.example.datapad.files.FileBrowser
import com.example.datapad.runner.RunnerRequest
import com.example.datapad.runner.RunnerWindows
import com.example.datapad.saver.SaverConfig
import com.example.datapad.saver.SaverGate
import com.example.datapad.saver.SaverView
import com.example.datapad.security.AppWipe
import com.example.datapad.security.LockView
import com.example.datapad.security.LockWatch
import com.example.datapad.security.ShadowView
import com.example.datapad.security.SecretHash
import com.example.datapad.security.FolderWipe
import com.example.datapad.security.SecurityConfig
import com.example.datapad.security.SecurityHost
import com.example.datapad.security.ZzzTrigger
import com.example.datapad.security.ZzzView
import com.example.datapad.ui.SoftKeys
import android.os.SystemClock
import com.example.datapad.sensors.DisplayRotation
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.lang.ref.WeakReference

/**
 * The full-screen desktop. A plain Activity (no AppCompat): the shell is a
 * single self-drawn view, and everything that has to outlive the window lives
 * in [DatapadService].
 */
class DesktopActivity : Activity() {

    private lateinit var desktop: DesktopView
    private lateinit var browser: FileBrowser
    private lateinit var editor: CodeEditor
    private lateinit var runnerWindows: RunnerWindows
    /** The desktop and what opens over it: hidden together behind the lock and the screensaver. */
    private lateinit var workspace: android.widget.FrameLayout
    private lateinit var videoScreen: com.example.datapad.ui.VideoScreen

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)

        val prefs = Prefs(this)
        requestedOrientation = TURNS[prefs.screenTurn]
        DisplayRotation.start(this)

        val app = application as DatapadApp
        app.runtime.askPermissions = { perms ->
            requestPermissions(perms, REQ_TOOL)
            true
        }
        desktop = DesktopView(this, application as DatapadApp)
        browser = FileBrowser(this)
        editor = CodeEditor(this)
        runnerWindows = RunnerWindows(this)
        val videos = com.example.datapad.ui.VideoLayer(this)
        desktop.videos = videos
        workspace = android.widget.FrameLayout(this).apply {
            addView(desktop)
            addView(videos)
            addView(runnerWindows)
            addView(browser)
            addView(editor)
        }
        videoScreen = com.example.datapad.ui.VideoScreen(this, com.example.datapad.ui.Look(resources).also { it.apply(app.desktop.theme) })
        videoScreen.onActivity = { poke() }
        saverView = SaverView(this)
        seenSaver = app.desktop.saver
        saverView.controls = object : SaverView.Controls {
            override fun playing() = (application as DatapadApp).runtime.playingPlayer() != null
            override fun toggle() {
                // The player that was playing when the screensaver came up, whether it is playing now or not.
                saverPlayer?.toggleFromSaver()
            }
            override fun volume(up: Boolean) {
                getSystemService(AudioManager::class.java).adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI,
                )
            }
        }
        lockView = LockView(this)
        zzzView = ZzzView(this)
        shadowView = ShadowView(this)
        // Bottom to top: the desktop (with the file browser and code editor), the lock, the screensaver, shadow mode, the ZZZ confirm.
        setContentView(android.widget.FrameLayout(this).apply {
            addView(workspace)
            addView(videoScreen)
            addView(lockView)
            addView(saverView)
            addView(shadowView)
            addView(zzzView)
        })
        app.runtime.openFiles = {
            desktop.releaseKeyboard()
            browser.post { browser.open() }
            true
        }
        app.runtime.openVideo = { tracks, index ->
            desktop.releaseKeyboard()
            videoScreen.post { videoScreen.open(tracks, index) }
            true
        }
        app.runtime.openCode = {
            desktop.releaseKeyboard()
            editor.post { editor.open() }
            true
        }
        app.runtime.openWindow = { request ->
            if (request is RunnerRequest) {
                desktop.releaseKeyboard()
                runnerWindows.post { runnerRequest(request) }
                true
            } else false
        }
        runnerWindows.onActivity = { poke() }
        browser.onEdit = { path, refused ->
            browser.releaseKeyboard()
            editor.openPath(path, refused)
        }
        editor.onActivity = { poke() }
        editor.onLongHold = { held -> zzz(trigger.onLongPress(held, SystemClock.uptimeMillis())) }
        editor.onClosed = { browser.refresh(); browser.takeFocus() }
        browser.onActivity = { poke() }
        browser.onLongHold = { held -> zzz(trigger.onLongPress(held, SystemClock.uptimeMillis())) }
        desktop.onPreviewSaver = { showSaver(it, fromIdle = false) }
        desktop.choosePicture = { choosePicture() }
        desktop.onUserActivity = { poke() }
        desktop.security = securityHost
        desktop.onLongPress = { held -> zzz(trigger.onLongPress(held, SystemClock.uptimeMillis())) }
        lockView.onSubmit = { entered(it) }
        lockView.onCancel = { endFlow() }
        lockView.onLongPress = { held -> zzz(trigger.onLongPress(held, SystemClock.uptimeMillis())) }
        zzzView.onConfirm = { AppWipe.run(this) }
        zzzView.onCancel = { zzzCancelled() }
        shadowView.onKnock = { leaveShadow() }
        shadowView.onLongPress = { held -> zzz(trigger.onLongPress(held, SystemClock.uptimeMillis())) }
        lockView.applyTheme(app.desktop.theme)
        app.desktop.addListener(saverChanged)
        app.security.addListener(securityChanged)
        if (app.security.shadowed) showShadow() else if (app.locked) showLock()
        // A fresh launch shows what every gesture and button does, unless the user turned it off.
        if (savedInstanceState == null && prefs.showSplash && !app.security.shadowed) desktop.showSplash()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        enterImmersive()

        // Opening the datapad is consent to run it again.
        prefs.userQuit = false
        DatapadService.start(this)

        askNotificationPermission()
        askBatteryExemptionOnce(prefs)
        Log.i(TAG, "desktop up")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Dialogs and the notification shade bring the bars back; hide them again.
        if (hasFocus) enterImmersive()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // A real keyboard just arrived: the one on screen goes.
        if (SoftKeys.hardware(this)) SoftKeys.hide(window.decorView)
    }

    override fun onResume() {
        super.onResume()
        // A permission may have been granted or revoked in Settings meanwhile.
        (application as DatapadApp).runtime.permissionsChanged()
        browser.refresh()
        // BATTERY_CHANGED is sticky: registering hands back the current state at once.
        registerReceiver(powerReceiver, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { readPlugged(it) }
        resumed = true
        applyKeepOn()
        poke()
        rewatch()
    }

    override fun onPause() {
        resumed = false
        lockWatch.watch(null)
        editor.sync()
        handler.removeCallbacks(idle)
        handler.removeCallbacks(idleLock)
        try { unregisterReceiver(powerReceiver) } catch (_: Exception) {}
        super.onPause()
    }

    override fun onStop() {
        videoScreen.close()
        // Leaving (screen off, Home, another app): lock, if the user asked for it.
        // A half-typed new PIN is dropped, never kept for the way back.
        val app = application as DatapadApp
        if (flow != Flow.UNLOCK && lockView.showing) endFlow()
        if (!isChangingConfigurations && app.security.secret != null && app.security.config.lockOnLeave && !app.locked) {
            app.locked = true
            showLock()
        }
        super.onStop()
    }

    // ------------------------------------------------------------ screensaver
    //
    // The idle timer restarts on every touch and key the activity sees, and on
    // soft-keyboard typing (which the desktop reports). While the screensaver
    // shows, the desktop is INVISIBLE, so tool redraws cost nothing, and the
    // touch or key that ends it is swallowed whole: it does nothing else.

    private lateinit var saverView: SaverView
    private var resumed = false
    private var plugged = false
    private var swallowTouch = false
    private val swallowKeys = HashSet<Int>()

    private val idle: Runnable = Runnable {
        val app = application as DatapadApp
        val c = app.desktop.saver
        if (!resumed) return@Runnable
        if (browser.watching || videoScreen.showing) { poke(); return@Runnable }
        if (c.kind == SaverConfig.Kind.OFF || zzzView.showing || shadowView.showing || saverView.showing) return@Runnable
        val rt = app.runtime
        when (SaverGate.decide(plugged, app.sensors.sdr.power, rt.anyRunning(SaverGate.MAPS), rt.anyRunning(SaverGate.INSTRUMENTS))) {
            // In use: the wait is over, so look again soon rather than waiting it all out a second time.
            SaverGate.Decision.LATER -> handler.postDelayed(idle, SaverGate.RECHECK_MS)
            SaverGate.Decision.BLANK -> showSaver(c.kind, fromIdle = true, blank = true)
            SaverGate.Decision.SHOW -> showSaver(c.kind, fromIdle = true)
        }
    }

    /** The saver settings as last seen: any other change to the desktop must not restart the wait. */
    private var seenSaver: SaverConfig? = null

    private val saverChanged: () -> Unit = {
        applyKeepOn()
        lockView.applyTheme((application as DatapadApp).desktop.theme)
        val now = (application as DatapadApp).desktop.saver
        if (now != seenSaver) {
            seenSaver = now
            if (!saverView.showing) poke()
        }
    }

    private val powerReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            readPlugged(i)
            applyKeepOn()
        }
    }

    private fun readPlugged(i: Intent) {
        plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private fun applyKeepOn() {
        val on = (application as DatapadApp).desktop.saver.keepScreenOn(plugged)
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** The user did something: start the waits (screensaver, idle lock) again. */
    private fun poke() {
        val app = application as DatapadApp
        handler.removeCallbacks(idle)
        val c = app.desktop.saver
        if (resumed && c.kind != SaverConfig.Kind.OFF && !saverView.showing) handler.postDelayed(idle, c.waitMs)
        handler.removeCallbacks(idleLock)
        val sc = app.security.config
        if (resumed && app.security.secret != null && sc.idleLockMin > 0 && !app.locked) handler.postDelayed(idleLock, sc.idleLockMs)
    }

    private var saverPlayer: com.example.datapad.tools.PlayerTool? = null

    private fun showSaver(kind: SaverConfig.Kind, fromIdle: Boolean, blank: Boolean = false) {
        val app = application as DatapadApp
        saverPlayer = app.runtime.playingPlayer()
        handler.removeCallbacks(idle)
        // The screensaver is the desktop going to sleep: with a secret set, it comes back locked.
        // A preview from SETTINGS does not lock: you are looking at it on purpose.
        if (fromIdle && app.desktop.saver.lock && app.security.secret != null) app.locked = true
        if (blank) {
            saverView.startBlank()
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF }
        } else {
            saverView.start(kind, app.desktop.saver)
        }
        if (saverView.showing) workspace.visibility = View.INVISIBLE
        Log.i(TAG, if (blank) "screen blanked (on battery)" else "screensaver ${kind.id}")
    }

    private fun hideSaver() {
        saverView.stop()
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        if ((application as DatapadApp).locked && !lockView.showing) showLock()
        workspace.visibility = if (lockView.showing || (application as DatapadApp).locked) View.INVISIBLE else View.VISIBLE
        poke()
    }

    // ------------------------------------------------------------ lock and ZZZ
    //
    // The lock is a layer like the screensaver: the desktop goes INVISIBLE and
    // drops the keyboard, the tools keep running. The same screen sets and
    // checks the secret for SETTINGS > SECURITY. ZZZ triggers are watched here,
    // on every touch and key, locked or not; a completed one only opens the
    // confirm screen.

    private lateinit var lockView: LockView
    private lateinit var zzzView: ZzzView
    private val trigger by lazy { ZzzTrigger((application as DatapadApp).security.config) }

    private enum class Flow { UNLOCK, VERIFY_TO_SET, VERIFY_TO_REMOVE, NEW, REPEAT, ZZZ_KEYS }

    private var flow = Flow.UNLOCK
    private var flowKind = SecretHash.Kind.PIN
    private var firstEntry: CharArray? = null

    /**
     * PBKDF2 takes about a second on the Note 3, so checking and hashing run
     * here, never on the main thread. [flowGen] goes up whenever the lock
     * screen moves on, and a result for an older screen is dropped.
     */
    private val hasher = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var flowGen = 0

    private fun <T> offMain(work: () -> T, then: (T) -> Unit) {
        val gen = flowGen
        lockView.busy = true
        hasher.execute {
            val r = work()
            runOnUiThread {
                if (gen != flowGen || isDestroyed || !lockView.showing) return@runOnUiThread
                lockView.busy = false
                then(r)
            }
        }
    }

    private val securityChanged: () -> Unit = {
        trigger.config = (application as DatapadApp).security.config
        poke()
        rewatch()
    }

    // ------------------------------------------------------ shadow and conditions
    //
    // Shadow mode covers everything with a black or dead-looking screen; the
    // tools keep running, as behind the lock. It is left by tapping the four
    // corners, and then the lock asks as usual. The lock conditions are watched
    // only while the datapad is on screen and unlocked.

    private lateinit var shadowView: ShadowView
    private val lockWatch by lazy {
        LockWatch((application as DatapadApp).sensors) { why -> conditionMet(why) }
    }
    private val quiet by lazy {
        android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setOnAudioFocusChangeListener {}.build()
    }

    /** Starts or stops the watching to fit the state of things. */
    private fun rewatch() {
        val app = application as DatapadApp
        val cfg = app.security.config
        val armed = resumed && !app.locked && !shadowView.showing && cfg.watches &&
            (cfg.conditionShadows || app.security.secret != null)
        lockWatch.watch(if (armed) cfg else null)
    }

    private fun conditionMet(why: String) {
        val app = application as DatapadApp
        Log.i(TAG, "lock condition: $why")
        if (app.security.config.conditionShadows) securityHost.shadowNow() else securityHost.lockNow()
    }

    private fun showShadow() {
        val app = application as DatapadApp
        flowGen++
        desktop.releaseKeyboard()
        browser.releaseKeyboard()
        editor.releaseKeyboard()
        runnerWindows.releaseKeyboard()
        if (saverView.showing) saverView.stop()
        lockView.hide()
        workspace.visibility = View.INVISIBLE
        shadowView.show(app.security.config.shadow)
        dim(true)
        // A dead device makes no sound: whatever honours audio focus pauses.
        getSystemService(AudioManager::class.java).requestAudioFocus(quiet)
        rewatch()
    }

    /** The backlight as low as it goes behind the black shadow screen, else the system's own. */
    private fun dim(on: Boolean) {
        val dark = on && (application as DatapadApp).security.config.shadow == SecurityConfig.Shadow.BLACK
        window.attributes = window.attributes.apply {
            screenBrightness = if (dark) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    private fun leaveShadow() {
        val app = application as DatapadApp
        app.security.shadowed = false
        shadowView.hide()
        dim(false)
        getSystemService(AudioManager::class.java).abandonAudioFocusRequest(quiet)
        if (app.locked) showLock() else workspace.visibility = View.VISIBLE
        poke()
        rewatch()
        Log.i(TAG, "shadow left")
    }

    private fun zzzCancelled() {
        // Behind shadow mode nothing is said: back to dark.
        if (shadowView.showing) dim(true) else hint("ZZZ CANCELLED")
    }

    private val idleLock = Runnable {
        val app = application as DatapadApp
        if (app.security.secret != null && !app.locked) {
            app.locked = true
            showLock()
        }
    }

    private val securityHost = object : SecurityHost {
        override val store get() = (application as DatapadApp).security

        override fun setSecret(kind: SecretHash.Kind) {
            flowKind = kind
            val current = store.secret
            if (current == null) askNew() else {
                flow = Flow.VERIFY_TO_SET
                openLockLayer(current.kind, "ENTER THE CURRENT ${current.kind.label}", true)
            }
        }

        override fun removeSecret() {
            val current = store.secret ?: return
            flow = Flow.VERIFY_TO_REMOVE
            openLockLayer(current.kind, "ENTER THE ${current.kind.label} TO REMOVE IT", true)
        }

        override fun setZzzKeys() {
            flow = Flow.ZZZ_KEYS
            openLockLayer(SecretHash.Kind.PASSWORD, "TYPE THE ZZZ KEYS", true, masked = false)
            lockView.say("${SecurityConfig.KEYS_MIN} TO ${SecurityConfig.KEYS_MAX} LETTERS OR DIGITS")
        }

        override fun chooseZzzFolder() {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            try {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(flags), REQ_FOLDER)
            } catch (e: android.content.ActivityNotFoundException) {
                desktop.flash("NO FOLDER PICKER ON THIS DEVICE")
            }
        }

        override fun removeZzzFolder() {
            releaseFolder(store.config.zzzFolder)
            store.config = store.config.copy(zzzFolder = "")
        }

        // Asked at every draw of the settings: looked up again only now and then.
        private var there = false
        private var lookedAt = 0L

        override fun documentsThere(): Boolean {
            val now = SystemClock.uptimeMillis()
            if (now - lookedAt > 2000) {
                lookedAt = now
                there = com.example.datapad.security.SecureFolder.docs(this@DesktopActivity) != null
            }
            return there
        }

        override fun lockNow() {
            val app = application as DatapadApp
            if (store.secret == null) return
            app.locked = true
            showLock()
        }

        override fun shadowNow() {
            val app = application as DatapadApp
            store.shadowed = true
            if (store.secret != null) app.locked = true
            showShadow()
        }

        override fun setPlaceHere() {
            val gps = (application as DatapadApp).sensors.gps
            if (!gps.permitted) return askFor(Manifest.permission.ACCESS_FINE_LOCATION)
            desktop.flash("WAITING FOR THE GPS...")
            lockWatch.here { at ->
                if (at == null) desktop.flash("NO GPS FIX: PLACE NOT SET") else {
                    store.config = store.config.copy(placeLat = at.first, placeLon = at.second, placeSet = true)
                    desktop.flash("PLACE SET")
                    desktop.invalidate()
                }
            }
        }

        override fun askFor(permission: String) {
            if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return
            // Android 12 wants the coarse location asked for along with the fine one.
            val perms = if (permission == Manifest.permission.ACCESS_FINE_LOCATION)
                arrayOf(permission, Manifest.permission.ACCESS_COARSE_LOCATION) else arrayOf(permission)
            requestPermissions(perms, REQ_TOOL)
        }

        override fun runZzz() {
            showZzz()
        }
    }

    private fun showZzz() {
        val folder = (application as DatapadApp).security.config.zzzFolder
        dim(false)
        zzzView.show(folder.takeIf { it.isNotEmpty() }?.let { FolderWipe.name(it) })
    }

    private fun releaseFolder(uri: String) {
        if (uri.isEmpty()) return
        try {
            contentResolver.releasePersistableUriPermission(
                android.net.Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: SecurityException) {} // already gone
    }

    /** ADD COOLNESS: a picture for behind the tools, from the system's picker. */
    private fun choosePicture() {
        try {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQ_PICTURE)
        } catch (e: android.content.ActivityNotFoundException) {
            desktop.flash("NO PICTURE PICKER ON THIS DEVICE")
        }
    }

    /** Copies the picture into the datapad's own storage: no lasting permission, and ZZZ wipes it. */
    private fun takePicture(uri: Uri) {
        val app = application as DatapadApp
        Thread {
            val file = Looks.pictureFile(this)
            val part = java.io.File(file.path + ".part")
            val ok = try {
                contentResolver.openInputStream(uri)!!.use { from -> part.outputStream().use { from.copyTo(it) } }
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(part.path, bounds)
                bounds.outWidth > 0 && part.renameTo(file)
            } catch (e: Exception) {
                Log.w(TAG, "picture not copied: $e")
                false
            }
            part.delete()
            runOnUiThread {
                if (!ok) desktop.flash("THAT PICTURE CANNOT BE READ")
                else app.desktop.setCool(app.desktop.cool.copy(picture = app.desktop.cool.picture + 1)) // the backdrop was chosen before asking
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_PICTURE && resultCode == RESULT_OK && uri != null) takePicture(uri)
        if (requestCode != REQ_FOLDER || resultCode != RESULT_OK || uri == null) return
        val store = (application as DatapadApp).security
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "folder not granted for writing: $e")
            hint("THAT FOLDER CANNOT BE ERASED")
            return
        }
        if (store.config.zzzFolder != uri.toString()) releaseFolder(store.config.zzzFolder)
        store.config = store.config.copy(zzzFolder = uri.toString())
        desktop.invalidate()
    }

    private fun showLock() {
        val s = (application as DatapadApp).security
        val secret = s.secret ?: return
        flow = Flow.UNLOCK
        // Behind shadow mode nothing of the lock may show, not even its keyboard.
        if (shadowView.showing) return
        openLockLayer(secret.kind, "LOCKED", false)
        lockView.refuseUntil(s.lockedOutUntil)
        rewatch()
        Log.i(TAG, "locked")
    }

    private fun openLockLayer(kind: SecretHash.Kind, title: String, cancellable: Boolean, masked: Boolean = true) {
        flowGen++
        desktop.releaseKeyboard()
        browser.releaseKeyboard()
        editor.releaseKeyboard()
        runnerWindows.releaseKeyboard()
        workspace.visibility = View.INVISIBLE
        lockView.ask(kind, title, cancellable, masked)
    }

    /** Leaves a settings flow (set, change, remove); back to the lock if locked. */
    private fun endFlow() {
        flowGen++
        firstEntry?.fill(' ')
        firstEntry = null
        if ((application as DatapadApp).locked) {
            showLock()
            return
        }
        flow = Flow.UNLOCK
        lockView.hide()
        workspace.visibility = if (saverView.showing) View.INVISIBLE else View.VISIBLE
        poke()
        rewatch()
    }

    private fun askNew() {
        flow = Flow.NEW
        openLockLayer(flowKind, "NEW ${flowKind.label}", true)
    }

    /** What was typed on the lock screen, by what the screen was asking for. Blanked after. */
    private fun entered(chars: CharArray) {
        val app = application as DatapadApp
        val s = app.security
        val now = System.currentTimeMillis()
        val async = flow == Flow.UNLOCK || flow == Flow.VERIFY_TO_SET || flow == Flow.VERIFY_TO_REMOVE
        // check() blanks the attempt itself, on the worker.
        val checked: () -> Boolean = { s.check(chars, now) }
        when (flow) {
            Flow.UNLOCK -> offMain(checked) { ok ->
                if (ok) {
                    app.locked = false
                    endFlow()
                    Log.i(TAG, "unlocked")
                } else wrong()
            }
            Flow.VERIFY_TO_SET -> offMain(checked) { ok -> if (ok) askNew() else wrong() }
            Flow.VERIFY_TO_REMOVE -> offMain(checked) { ok ->
                if (ok) {
                    s.setSecret(null)
                    endFlow()
                    desktop.flash("LOCK REMOVED")
                } else wrong()
            }
            Flow.ZZZ_KEYS -> {
                val keys = SecurityConfig.keys(String(chars))
                if (keys == null) {
                    lockView.say("${SecurityConfig.KEYS_MIN} TO ${SecurityConfig.KEYS_MAX} LATIN LETTERS OR DIGITS", true)
                } else {
                    s.config = s.config.copy(zzzKeys = keys)
                    endFlow()
                    desktop.flash("ZZZ KEYS SET")
                }
            }
            Flow.NEW -> {
                val problem = SecretHash.problem(flowKind, chars)
                if (problem != null) {
                    lockView.say(problem, true)
                } else {
                    firstEntry = chars.copyOf()
                    flow = Flow.REPEAT
                    lockView.ask(flowKind, "REPEAT THE NEW ${flowKind.label}", true)
                }
            }
            Flow.REPEAT -> {
                val first = firstEntry
                if (first != null && first.contentEquals(chars)) {
                    val kind = flowKind
                    offMain({ SecretHash.create(kind, chars).also { chars.fill(' ') } }) { hash ->
                        s.setSecret(hash)
                        endFlow()
                        desktop.flash("${kind.label} SET")
                    }
                    return
                } else {
                    firstEntry?.fill(' ')
                    firstEntry = null
                    flow = Flow.NEW
                    lockView.ask(flowKind, "NEW ${flowKind.label}", true)
                    lockView.say("THEY DID NOT MATCH - START AGAIN", true)
                }
            }
        }
        if (!async) chars.fill(' ')
    }

    private fun wrong() {
        val s = (application as DatapadApp).security
        lockView.say("WRONG", true)
        lockView.refuseUntil(s.lockedOutUntil)
        Log.i(TAG, "wrong entry, ${s.fails} in a row")
    }

    /** A ZZZ trigger step's outcome. */
    private fun zzz(r: ZzzTrigger.Result): Boolean = when (r) {
        is ZzzTrigger.Result.Fire -> {
            if (saverView.showing) hideSaver()
            showZzz()
            Log.i(TAG, "ZZZ armed")
            true
        }
        is ZzzTrigger.Result.Progress -> { hint(r.text); false }
        else -> false
    }

    private fun hint(text: String) {
        if (shadowView.showing) return
        if (lockView.showing) lockView.say(text) else desktop.flash(text)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (zzzView.showing) return super.dispatchTouchEvent(ev)
        if (saverView.showing && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // A button over the saver (stop, volume) works without waking the desktop.
            if (saverView.pressControl(ev.x, ev.y)) swallowTouch = true else {
                hideSaver()
                swallowTouch = true
            }
        }
        if (swallowTouch) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swallowTouch = false
            return true
        }
        poke()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (zzzView.wiping) return true
        if (code == KeyEvent.KEYCODE_BACK && (browser.showing || editor.showing) && event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) return true
        if (zzzView.showing) {
            // Any key is a no.
            if (event.action == KeyEvent.ACTION_DOWN) { zzzView.hide(); zzzCancelled(); swallowKeys += code }
            return true
        }
        // ZZZ steps count everywhere, before anything else sees the key.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val now = SystemClock.uptimeMillis()
            val cfg = trigger.config
            if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (code == KeyEvent.KEYCODE_VOLUME_DOWN && cfg.zzz && cfg.zzzVolumePairs > 0) {
                    // An up-down run is ZZZ, not a double click: no screen turn.
                    handler.removeCallbacks(volUpSettle)
                    volUpClicks = 0
                }
                if (zzz(trigger.onVolume(code == KeyEvent.KEYCODE_VOLUME_UP, now))) { swallowKeys += code; return true }
            } else if (cfg.zzzMods.held(event.isCtrlPressed, event.isAltPressed, event.isShiftPressed)) {
                val key = when (code) {
                    in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> 'A' + (code - KeyEvent.KEYCODE_A)
                    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (code - KeyEvent.KEYCODE_0)
                    else -> null
                }
                val r = if (key == null) ZzzTrigger.Result.None else trigger.onKey(key, now)
                zzz(r)
                if (r != ZzzTrigger.Result.None) { swallowKeys += code; return true }
            }
        }
        // In shadow mode no key does anything but count towards ZZZ.
        if (shadowView.showing) return true
        if (saverView.showing) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                hideSaver()
                swallowKeys += code
            }
            return true
        }
        if (code in swallowKeys) {
            if (event.action == KeyEvent.ACTION_UP) swallowKeys -= code
            return true
        }
        poke()
        if (lockView.showing && code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
            // Everything but the volume keys goes to the lock screen, never to the desktop behind it.
            if (code == KeyEvent.KEYCODE_BACK) return true
            lockView.key(event)
            return true
        }
        // Keys meant for the editor must not land on what is behind it.
        if (editor.showing && !lockView.showing && !editor.hasFocus()) editor.requestFocus()
        return super.dispatchKeyEvent(event)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_TOOL) {
            (application as DatapadApp).runtime.permissionsChanged()
            lockWatch.restart()
        }
    }

    override fun onDestroy() {
        val app = application as DatapadApp
        app.desktop.removeListener(saverChanged)
        app.security.removeListener(securityChanged)
        handler.removeCallbacks(idle)
        handler.removeCallbacks(idleLock)
        hasher.shutdown()
        if (current?.get() === this) {
            current = null
            app.runtime.askPermissions = null
            app.runtime.openFiles = null
            app.runtime.openVideo = null
            app.runtime.openCode = null
            app.runtime.openWindow = null
        }
        super.onDestroy()
    }


    @SuppressLint("MissingSuperCall")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Back closes the menu or leaves Draw Split. The desktop is the bottom
        // of the stack, so with nothing open Back does nothing.
        when {
            shadowView.showing -> {}
            videoScreen.showing -> videoScreen.close()
            editor.showing -> editor.back()
            browser.showing -> browser.back()
            runnerWindows.showing -> runnerWindows.back()
            else -> desktop.onBack()
        }
    }

    private fun runnerRequest(request: RunnerRequest) {
        when (request) {
            is RunnerRequest.Open -> runnerWindows.open(request.picked)
            is RunnerRequest.Dump -> runnerWindows.dump(request.sandbox) { desktop.flash(it) }
            is RunnerRequest.Browse -> browser.openDrive(request.drive)
            is RunnerRequest.Edit -> editor.openPath(request.path) { desktop.flash("THE EDITOR CANNOT OPEN IT") }
        }
    }

    // ------------------------------------------------------------ volume up
    //
    // Clicks are counted on key UP and settle after 600 ms (yacht-compass's
    // timing): one click raises the volume as usual, two rotate the screen.
    // Holding the key raises the volume continuously and is never a click.
    // Volume Down is left to the system.

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var volUpClicks = 0
    private var volUpHeld = false
    private val volUpSettle = Runnable {
        val n = volUpClicks
        volUpClicks = 0
        when {
            n == 1 -> raiseVolume()
            n >= 2 -> turnScreen()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.repeatCount == 0) {
                volUpHeld = false
            } else {
                // Held: behave like a volume key, and cancel any pending clicks.
                volUpHeld = true
                handler.removeCallbacks(volUpSettle)
                volUpClicks = 0
                raiseVolume()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (!volUpHeld) {
                volUpClicks++
                handler.removeCallbacks(volUpSettle)
                handler.postDelayed(volUpSettle, VOL_SETTLE_MS)
            }
            volUpHeld = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun raiseVolume() {
        getSystemService(AudioManager::class.java).adjustSuggestedStreamVolume(
            AudioManager.ADJUST_RAISE, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI
        )
    }

    /** Next of the four fixed orientations, a quarter turn each time. */
    private fun turnScreen() {
        if (desktop.isEditing) {
            desktop.flash("FINISH FIRST - THEN ROTATE")
            return
        }
        val prefs = Prefs(this)
        val next = (prefs.screenTurn + 1) and 3
        prefs.screenTurn = next
        requestedOrientation = TURNS[next]
        Log.i(TAG, "screen turn $next")
    }

    private fun enterImmersive() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun askNotificationPermission() {
        // Android 13+: without it the keep-alive notification is hidden, though
        // the service still runs.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
        }
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemptionOnce(prefs: Prefs) {
        if (prefs.askedBatteryExemption) return
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        prefs.askedBatteryExemption = true
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            Log.w(TAG, "no battery-optimisation screen: $e")
        }
    }

    companion object {
        private const val TAG = "DesktopActivity"
        private const val REQ_NOTIFY = 1
        private const val REQ_TOOL = 2
        private const val REQ_FOLDER = 3
        private const val REQ_PICTURE = 4
        private const val VOL_SETTLE_MS = 600L

        /**
         * The cycle double Volume Up steps through: display rotation 90, 0,
         * 270, 180, so every step is the same quarter turn. Landscape first.
         */
        private val TURNS = intArrayOf(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
        )

        private var current: WeakReference<DesktopActivity>? = null

        /** Quit from the notification closes the window too. Main thread only. */
        fun finishIfOpen() {
            current?.get()?.finishAndRemoveTask()
        }
    }
}
