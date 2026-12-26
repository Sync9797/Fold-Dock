package app.folddock

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import kotlin.concurrent.thread

/**
 * Saves a backup every so often into a folder the user chose. It runs when the home screen or the taskbar is used,
 * so nothing has to wake the phone for it.
 */
object AutoBackup {
    private const val HOUR = 3600_000L
    private const val KEEP = 5
    private val ours = Regex("folddock-auto-\\d{4}-\\d{2}-\\d{2}\\.json")
    /** Which folder belongs to this phone, so it stays out of the backups themselves. */
    private fun own(c: Context) = c.getSharedPreferences("autobackup", Context.MODE_PRIVATE)
    private var busy = false

    /** Days between backups, or 0 for off. */
    fun every(c: Context) = Prefs.of(c).getInt("auto_backup", 0)
    fun folder(c: Context): Uri? = own(c).getString("folder", null)?.let { Uri.parse(it) }
    fun last(c: Context) = own(c).getLong("at", 0)
    fun failed(c: Context) = own(c).getBoolean("failed", false)
    /** On, but with nowhere to save or unable to. */
    fun stuck(c: Context) = every(c) > 0 && (folder(c) == null || failed(c))
    fun folderName(c: Context) = folder(c)?.let { runCatching { DocumentsContract.getTreeDocumentId(it).substringAfterLast(':').ifEmpty { "Phone storage" } }.getOrNull() }

    fun choose(a: Activity, req: Int) = @Suppress("DEPRECATION") a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), req)
    fun chosen(c: Context, tree: Uri) {
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val r = c.contentResolver
        r.takePersistableUriPermission(tree, both)
        folder(c)?.takeIf { it != tree }?.let { old -> runCatching { r.releasePersistableUriPermission(old, both) } }
        own(c).edit().putString("folder", tree.toString()).putBoolean("failed", false).apply()
    }

    fun maybe(c: Context) {
        val days = every(c); if (days == 0 || folder(c) == null) return
        val now = System.currentTimeMillis(); val p = own(c)
        // An hour's grace, so a daily one doesn't drift later each day. After a failure it tries again in a few hours.
        if (now - p.getLong("at", 0) in 0 until days * 24 * HOUR - HOUR || now - p.getLong("tried", 0) in 0 until 6 * HOUR) return
        run(c) {}
    }

    /** Saves one now, away from the screen's thread. [done] hears whether it worked. */
    fun run(c: Context, done: (Boolean) -> Unit) {
        val tree = folder(c); if (tree == null || busy) return
        busy = true
        val app = c.applicationContext
        own(app).edit().putLong("tried", System.currentTimeMillis()).apply()
        thread {
            val ok = runCatching { save(app, tree) }.isSuccess
            own(app).edit().putBoolean("failed", !ok).apply { if (ok) putLong("at", System.currentTimeMillis()) }.apply()
            Handler(Looper.getMainLooper()).post { busy = false; done(ok) }
        }
    }

    private fun save(c: Context, tree: Uri) {
        val r = c.contentResolver
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = "folddock-auto-${java.time.LocalDate.now()}.json"
        val there = list(c, tree)
        val same = there.firstOrNull { it.first == name }?.second
        val to = same ?: DocumentsContract.createDocument(r, dir, "application/json", name) ?: error("can't create")
        try { Backup.write(c, to) } catch (e: Exception) {
            // Half a file would look like a backup.
            if (same == null) runCatching { DocumentsContract.deleteDocument(r, to) }
            throw e
        }
        // Only files this made, and only once the new one is safely there.
        list(c, tree).filter { ours.matches(it.first) }.sortedByDescending { it.first }.drop(KEEP).forEach { runCatching { DocumentsContract.deleteDocument(r, it.second) } }
    }

    private fun list(c: Context, tree: Uri): List<Pair<String, Uri>> {
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<Pair<String, Uri>>()
        c.contentResolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { while (it.moveToNext()) out += (it.getString(1) ?: "") to DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)) } ?: error("can't list")
        return out
    }
}
