package app.folddock

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * Stepping stones into split screen. FLAG_ACTIVITY_LAUNCH_ADJACENT only works from an activity, and once
 * split is active new launches land in the caller's own half. So one copy of this opens in each half and
 * each opens an app on top of itself.
 *
 * A half with nothing in it closes the split. So a copy only goes once its app has covered it, however
 * long that takes, and opens the app again if it went missing on the way.
 */
class SplitActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var app: AppInfo? = null
    private var tries = 0
    /** Runs once the app is here, or is not going to be. */
    private var then: (() -> Unit)? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (b != null) { finish(); return }
        val second = intent.getBooleanExtra(SECOND, false)
        face(Apps[intent.getStringExtra(if (second) BESIDE else CURRENT)])
        if (!second) {
            first = this
            // Wait out our own opening transition, or the system won't pull this task into the split.
            main.postDelayed({ runCatching {
                // Samsung's system reads which side to split on from here. Other phones ignore it and choose for themselves.
                val side = intent.getIntExtra(SIDE, 0)
                val opts = if (side == 0) null else ActivityOptions.makeBasic().toBundle().apply { putInt("android:activity.enterSplitSideWithAdjacentFlag", side) }
                startActivity(Intent(this, SplitActivity::class.java).putExtras(intent).putExtra(SECOND, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT), opts)
            } }, 450)
        } else main.postDelayed({ fill(20) }, 200)
        // Never linger, whatever happens.
        main.postDelayed({ finish() }, 15_000)
    }

    /** The app's icon on a plain page, for the moment before the app is there. */
    private fun face(a: AppInfo?) {
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Palette(this@SplitActivity).surface)
            if (a != null) addView(ImageView(context).apply { setImageBitmap(a.icon) }, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        })
    }

    /** Runs in the second half. */
    private fun fill(tries: Int) {
        val other = first
        val ready = isInMultiWindowMode && other?.isInMultiWindowMode == true
        Log.d("FoldDock", "split ready=$ready here=$isInMultiWindowMode other=${other?.isInMultiWindowMode} tries=$tries")
        if (!ready && other != null && tries > 0) { main.postDelayed({ fill(tries - 1) }, 100); return }
        val beside = Apps[intent.getStringExtra(BESIDE)]
        if (other == null || beside == null || !ready) {
            // No split available here, so just open the app.
            beside?.let { Apps.launch(this, it) }
            main.postDelayed({ other?.finish(); finish() }, 700)
            return
        }
        // The maker decides which half is which, so check where each copy really landed.
        val a = other.windowManager.currentWindowMetrics.bounds; val b = windowManager.currentWindowMetrics.bounds
        val (one, two) = if (a.left + a.top <= b.left + b.top) other to this else this to other
        val current = Apps[intent.getStringExtra(CURRENT)]
        one.face(current); two.face(beside)
        val ctx = applicationContext
        val over = intent.getStringArrayExtra(OVER).orEmpty().mapNotNull { Apps[it] }
        val inner = intent.getBooleanExtra(INNER, false)
        // One after the other. Two arriving together can push each other out.
        one.host(current) { two.host(beside) {
            val at = Pairs.places("", over.size + 2, inner).drop(2)
            // Not from here, or they would join this half.
            if (over.isNotEmpty()) Apps.launchPopups(ctx, over, at)
        } }
    }

    private fun host(a: AppInfo?, done: () -> Unit) {
        if (a == null || isFinishing || isDestroyed) { finish(); done(); return }
        app = a; then = done
        open()
    }

    private fun open() {
        val a = app ?: return
        tries++
        runCatching {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(a.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Log.w("FoldDock", "split ${a.pkg}", it) }
        main.removeCallbacks(check); main.postDelayed(check, 1500)
    }

    private var stopped = false
    private var paused = false
    /** Still in front, so the app isn't here. While it is only paused the app is on its way. */
    private val check: Runnable = Runnable {
        Log.d("FoldDock", "split waiting for ${app?.pkg} paused=$paused stopped=$stopped tries=$tries")
        when {
            stopped -> arrived()
            !paused && tries < 4 -> open()
            !paused -> { val t = then; then = null; t?.invoke(); finish() }
            else -> {
                // Slow to start, or see-through and never covers this. Either way the other half needn't wait for it.
                if (++waits == 3) { val t = then; then = {}; t?.invoke() }
                main.postDelayed(check, 500)
            }
        }
    }
    private var waits = 0

    /** Covered. It has to stay that way for a moment, as an app can come up and be moved off again. */
    private fun arrived() {
        val t = then ?: return
        then = null; main.removeCallbacks(check)
        t()
        main.removeCallbacks(leave); main.postDelayed(leave, 1200)
    }
    private val leave: Runnable = Runnable {
        if (stopped) finish()
        else { Log.d("FoldDock", "split lost ${app?.pkg}"); then = {}; if (tries < 4) open() else finish() }
    }

    override fun onStart() { super.onStart(); stopped = false }
    override fun onResume() { super.onResume(); paused = false }
    override fun onPause() { super.onPause(); paused = true }
    override fun onStop() { super.onStop(); stopped = true; if (then != null) arrived() }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        if (first === this) first = null
        super.onDestroy()
    }

    companion object {
        const val BESIDE = "beside"; const val CURRENT = "current"; const val SIDE = "side"; const val OVER = "over"; const val INNER = "inner"
        const val BOTTOM = 2; const val RIGHT = 4
        private const val SECOND = "second"
        private var first: SplitActivity? = null
    }
}
