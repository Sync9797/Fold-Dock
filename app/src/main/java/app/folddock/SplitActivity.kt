package app.folddock

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Invisible stepping stones into split screen. FLAG_ACTIVITY_LAUNCH_ADJACENT only works from an
 * activity, and once split is active new launches land in the caller's own half. So one copy of this
 * opens in each half, each opens an app on top of itself, and both finish.
 */
class SplitActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (b != null) { finish(); return }
        if (!intent.getBooleanExtra(SECOND, false)) {
            first = this
            // Wait out our own opening transition, or the system won't pull this task into the split.
            main.postDelayed({ runCatching {
                // Samsung's system reads which side to split on from here. Other phones ignore it and choose for themselves.
                val side = intent.getIntExtra(SIDE, 0)
                val opts = if (side == 0) null else ActivityOptions.makeBasic().toBundle().apply { putInt("android:activity.enterSplitSideWithAdjacentFlag", side) }
                startActivity(Intent(this, SplitActivity::class.java).putExtras(intent).putExtra(SECOND, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT), opts)
            } }, 450)
        } else main.postDelayed({ fill(12) }, 200)
        // Never linger: an invisible activity would swallow touches.
        main.postDelayed({ finish() }, 4000)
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
        } else {
            // The maker decides which half is which, so check where each copy really landed.
            val a = other.windowManager.currentWindowMetrics.bounds; val b = windowManager.currentWindowMetrics.bounds
            val (one, two) = if (a.left + a.top <= b.left + b.top) other to this else this to other
            Apps[intent.getStringExtra(CURRENT)]?.let { one.openHere(it) }
            two.openHere(beside)
        }
        val over = intent.getStringArrayExtra(OVER).orEmpty().mapNotNull { Apps[it] }
        val at = Pairs.places("", over.size + 2, intent.getBooleanExtra(INNER, false)).drop(2)
        // Not from here, or they would join this half.
        over.forEachIndexed { n, a -> main.postDelayed({ Apps.popup(applicationContext, a, Pairs.bounds(this, at[n])) }, 600 + n * 350L) }
        main.postDelayed({ other?.finish(); finish() }, 700 + over.size * 350L)
    }

    private fun openHere(a: AppInfo) {
        runCatching {
            startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(a.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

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
