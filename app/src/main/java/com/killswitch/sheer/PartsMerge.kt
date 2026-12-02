package com.killswitch.sheer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.Choice
import com.killswitch.sheer.ui.PageAsks
import com.killswitch.sheer.ui.sizeLabel
import java.io.IOException

/**
 * Joins numbered parts (name.zip.001, .002 ...) back into the one file, onto a USB drive or anywhere else the person points at.
 * Folders are reached through Android's folder picker, which is the only way an app gets at a USB drive. The joining itself,
 * with its checks, is [Merger].
 */
object PartsMerge {
    private class Doc(val id: String, val name: String, val size: Long)

    private val main = Handler(Looper.getMainLooper())

    private fun ui(block: () -> Unit) { main.post(block) }

    fun begin(browser: Browser, app: Context) {
        val pick = browser.folderPicker
        if (pick == null) {
            browser.toast("This screen cannot pick a folder")
            return
        }
        browser.toast("Pick the folder that holds the parts")
        pick { tree -> if (tree != null) Thread { scan(browser, app, tree) }.start() }
    }

    private fun children(res: ContentResolver, tree: Uri): List<Doc> {
        val parent = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<Doc>()
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        res.query(parent, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                out.add(Doc(c.getString(0), c.getString(1) ?: "", c.getLong(2)))
            }
        }
        return out
    }

    private fun uriOf(tree: Uri, id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun scan(browser: Browser, app: Context, tree: Uri) {
        val docs = try {
            children(app.contentResolver, tree)
        } catch (e: Exception) {
            browser.toast("Could not read that folder")
            return
        }
        val groups = docs.mapNotNull { d -> PartPlan.split(d.name)?.let { (base, n) -> Triple(base, n, d) } }.groupBy { it.first }
        when {
            groups.isEmpty() -> browser.toast("No parts in that folder. They are the files that end in .001, .002 and so on")
            groups.size == 1 -> inspect(browser, app, tree, docs, groups.keys.first())
            else -> ui {
                PageAsks.show(
                    Ask("Which file?", "That folder holds parts of more than one file.", no = "Cancel", choices = groups.keys.sorted().map { Choice(it, it) }) { yes, _, picked ->
                        val base = picked.firstOrNull()
                        if (yes && base != null) Thread { inspect(browser, app, tree, docs, base) }.start()
                    },
                )
            }
        }
    }

    /** Reads the checklist, lines the parts up and says what is wrong before anything is written. */
    private fun inspect(browser: Browser, app: Context, tree: Uri, docs: List<Doc>, base: String) {
        val res = app.contentResolver
        val files = docs.mapNotNull { d -> PartPlan.split(d.name)?.takeIf { it.first == base }?.let { (_, n) -> d to n } }
            .sortedBy { it.second }
            .map { (d, n) ->
                val u = uriOf(tree, d.id)
                PartFile(
                    d.name, n, d.size,
                    { res.openInputStream(u) ?: throw IOException("Could not open ${d.name}") },
                    { runCatching { DocumentsContract.deleteDocument(res, u) } },
                )
            }
        val m = docs.firstOrNull { it.name == PartsManifest.fileName(base) }?.let { d ->
            val text = try {
                res.openInputStream(uriOf(tree, d.id))?.use { it.reader().readText() }
            } catch (e: Exception) {
                null
            }
            text?.let { PartsManifest.parse(it) }
        }
        Merger.problem(files, m, Long.MAX_VALUE)?.let {
            browser.toast(it)
            return
        }
        val total = m?.total ?: files.sumOf { it.size }
        val note = if (m != null) "Every part is checked against the checklist." else "No checklist next to the parts, so they cannot be checked."
        ui {
            PageAsks.show(
                Ask(
                    "Join into one file?", "$base\n${files.size} parts, ${sizeLabel(total)}\n$note", no = "Cancel",
                    choices = listOf(Choice("same", "Put it in this same folder"), Choice("other", "Put it in another folder (your USB drive)")),
                ) { yes, _, picked ->
                    when {
                        !yes -> {}
                        picked.firstOrNull() == "same" -> askDelete(browser, app, tree, tree, base, files, m, total)
                        else -> browser.folderPicker?.invoke { out -> if (out != null) askDelete(browser, app, tree, out, base, files, m, total) }
                    }
                },
            )
        }
    }

    private fun askDelete(browser: Browser, app: Context, tree: Uri, out: Uri, base: String, files: List<PartFile>, m: PartsManifest?, total: Long) {
        if (m == null) {
            Thread { run(browser, app, out, base, files, null, false, total) }.start()
            return
        }
        PageAsks.show(
            Ask(
                "Delete the parts as they join?", "Keeps the drive from needing room for two copies. Each part is checked first, and nothing is deleted until the joined file is past 4 GB.",
                no = "Cancel",
                choices = listOf(Choice("keep", "Keep the parts"), Choice("delete", "Delete each part once it is joined")),
            ) { yes, _, picked ->
                if (yes) Thread { run(browser, app, out, base, files, m, picked.firstOrNull() == "delete", total) }.start()
            },
        )
    }

    private fun run(browser: Browser, app: Context, outTree: Uri, base: String, files: List<PartFile>, m: PartsManifest?, delete: Boolean, total: Long) {
        val res = app.contentResolver
        val joinedBefore = if (m != null) (files.first().number - 1) * m.partSize else 0L
        val t = Transfers.start("Joining $base", "", total)
        val outName = m?.name ?: base
        var created: Uri? = null
        try {
            val existing = children(res, outTree).firstOrNull { it.name == outName }
            // A join that was stopped after it deleted the first parts left a file the rest continue into.
            val resume = existing != null && ((m != null && files.first().number > 1) || existing.size == 0L)
            val outUri = if (resume) {
                uriOf(outTree, existing!!.id)
            } else {
                val parent = DocumentsContract.buildDocumentUriUsingTree(outTree, DocumentsContract.getTreeDocumentId(outTree))
                (DocumentsContract.createDocument(res, parent, "application/octet-stream", outName) ?: throw IOException("Could not create the file there")).also { created = it }
            }
            val pfd = res.openFileDescriptor(outUri, "rw") ?: throw IOException("Could not open the file for writing")
            val last = m?.count ?: files.last().number
            val meter = Meter(t, total - joinedBefore, joinedBefore, "Joining")
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { os ->
                Merger.join(files, m, os.channel, delete, { meter.add(it) }, { t.cancelled }, { name ->
                    meter.label = "Joining part ${PartPlan.split(name)?.second ?: ""} of $last"
                })
            }
            Transfers.finish(t, total)
            browser.toast("Joined: $outName (${sizeLabel(total)})")
        } catch (e: Exception) {
            val msg = friendly(e)
            if (t.cancelled) Transfers.fail(t) else {
                Transfers.fail(t, msg)
                browser.toast(msg)
            }
            // The parts are all still there unless deleting was on, so a half file is only clutter.
            if (!delete) created?.let { u -> runCatching { DocumentsContract.deleteDocument(res, u) } }
        }
    }

    private fun friendly(e: Exception): String {
        if (e is JoinProblem) return e.message.orEmpty()
        val m = e.message.orEmpty()
        return when {
            m.contains("too large", true) || m.contains("EFBIG") -> "the drive cannot hold a file this big. FAT32 drives stop at 4 GB. Format it as exFAT, or join on a PC"
            m.contains("ENOSPC") || m.contains("No space", true) -> "the drive is full"
            m == "cancelled" -> "cancelled"
            m.isEmpty() -> "something went wrong while joining"
            else -> m
        }
    }
}
