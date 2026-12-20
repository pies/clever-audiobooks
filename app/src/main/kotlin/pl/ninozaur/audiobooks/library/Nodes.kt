package pl.ninozaur.audiobooks.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import pl.ninozaur.audiobooks.app
import pl.ninozaur.audiobooks.remote.RemoteEntry
import pl.ninozaur.audiobooks.remote.RemoteFolders
import java.io.File
import java.util.concurrent.ConcurrentHashMap

// The folders a scan walks: phone folders (with their listings saved between scans) and shares.

/** A file or folder in a phone folder, a share, or app storage. */
interface Node {
  val name: String
  val uri: String
  val isDir: Boolean
  val size: Long
  suspend fun children(): List<Node>
}

/**
 * A file in a phone folder. Children are listed with one query per folder: DocumentFile asks the
 * system separately for every file's name, type and size, which takes minutes for a few thousand
 * files. The URIs are the same ones DocumentFile makes.
 *
 * Even so, Android takes 50–500 ms per folder; with [listings], a folder whose modified time is the
 * same as at the last scan (nothing added, removed or renamed in it) isn't asked again.
 */
class SafNode(
  private val context: Context,
  private val tree: Uri,
  private val docId: String,
  override val name: String,
  override val isDir: Boolean,
  override val size: Long,
  private val modified: Long = 0,
  private val listings: SafListings? = null,
) : Node {
  override val uri: String = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString()

  override suspend fun children(): List<Node> = withContext(Dispatchers.IO) {
    val rows = listings?.get(docId, modified) ?: query().also { listings?.put(docId, modified, it) }
    rows.map { r -> SafNode(context, tree, r.docId, r.name, r.isDir, r.size, r.modified, listings) }
  }

  private fun query(): List<SafListings.Row> {
    val out = mutableListOf<SafListings.Row>()
    val projection = arrayOf(
      DocumentsContract.Document.COLUMN_DOCUMENT_ID,
      DocumentsContract.Document.COLUMN_DISPLAY_NAME,
      DocumentsContract.Document.COLUMN_MIME_TYPE,
      DocumentsContract.Document.COLUMN_SIZE,
      DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )
    context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), projection, null, null, null)?.use { c ->
      while (c.moveToNext()) {
        out += SafListings.Row(
          c.getString(0), c.getString(1) ?: "?",
          c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
          if (c.isNull(3)) 0 else c.getLong(3),
          if (c.isNull(4)) 0 else c.getLong(4),
        )
      }
    }
    return out
  }

  companion object {
    fun root(context: Context, tree: Uri, listings: SafListings? = null): SafNode {
      val id = DocumentsContract.getTreeDocumentId(tree)
      val name = DocumentFile.fromTreeUri(context, tree)?.name ?: "?"
      // The top folder's own time isn't known without asking: it's always listed.
      return SafNode(context, tree, id, name, true, 0, 0, listings)
    }
  }
}

/**
 * Phone folders' listings from the last scan, by folder and its modified time. Only folders seen in
 * the latest scan are kept.
 */
class SafListings(private val file: File, private val reuse: Boolean = true) {
  data class Row(val docId: String, val name: String, val isDir: Boolean, val size: Long, val modified: Long)

  private val old = ConcurrentHashMap<String, Pair<Long, List<Row>>>()
  private val seen = ConcurrentHashMap<String, Pair<Long, List<Row>>>()

  init {
    runCatching {
      val o = JSONObject(file.readText())
      for (k in o.keys()) {
        val e = o.getJSONObject(k)
        val a = e.getJSONArray("rows")
        old[k] = e.getLong("t") to (0 until a.length()).map { i ->
          a.getJSONArray(i).let { r -> Row(r.getString(0), r.getString(1), r.getBoolean(2), r.getLong(3), r.getLong(4)) }
        }
      }
    }
  }

  fun get(docId: String, modified: Long): List<Row>? =
    if (modified == 0L || !reuse) null else old[docId]?.takeIf { it.first == modified }?.second?.also { seen[docId] = modified to it }

  fun put(docId: String, modified: Long, rows: List<Row>) {
    if (modified != 0L) seen[docId] = modified to rows
  }

  fun save() {
    val o = JSONObject()
    seen.forEach { (k, v) ->
      o.put(k, JSONObject().put("t", v.first).put("rows", JSONArray().apply {
        v.second.forEach { r -> put(JSONArray().put(r.docId).put(r.name).put(r.isDir).put(r.size).put(r.modified)) }
      }))
    }
    file.writeText(o.toString())
  }
}

/** A file or folder on a share (WebDAV or SMB). */
class RemoteNode(private val folders: RemoteFolders, private val entry: RemoteEntry) : Node {
  override val name get() = entry.name
  override val uri get() = entry.uri
  override val isDir get() = entry.isDir
  override val size get() = entry.size
  override suspend fun children() = folders.list(entry.uri).map { RemoteNode(folders, it) }
}
