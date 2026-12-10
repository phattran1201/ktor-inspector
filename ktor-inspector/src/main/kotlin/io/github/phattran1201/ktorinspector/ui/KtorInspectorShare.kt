package io.github.phattran1201.ktorinspector.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.github.phattran1201.ktorinspector.R
import java.io.File

// The clipboard travels through a binder transaction (~1 MB); bigger text goes through Share.
internal const val CLIPBOARD_MAX_CHARS = 300_000

/** Serves the shared log file; declared in this library's manifest under `<applicationId>.ktorinspector.fileprovider`. */
public class KtorInspectorFileProvider : FileProvider(R.xml.ktorinspector_file_paths)

/** False when [text] is too large for the clipboard (or there is none). */
internal fun Context.copyText(
  label: String,
  text: String,
): Boolean {
  if (text.length > CLIPBOARD_MAX_CHARS) return false
  val clipboard = getSystemService(ClipboardManager::class.java) ?: return false
  // A clip the binder still refuses (TransactionTooLargeException) counts as too large, not a crash.
  return runCatching { clipboard.setPrimaryClip(ClipData.newPlainText(label, text)) }.isSuccess
}

/** Opens the share sheet with [text] inline, so a chat app pastes it; text too big for an intent goes as a file. */
internal fun Context.shareText(
  text: String,
  options: KtorInspectorShareOptions,
): Boolean {
  if (text.length > CLIPBOARD_MAX_CHARS) return shareTextFile(text, options)
  return runCatching {
    val send =
      Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
        putExtra(Intent.EXTRA_SUBJECT, options.title)
      }
    startActivity(Intent.createChooser(send, options.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }.isSuccess
}

/**
 * Opens the share sheet with [text] as a `.txt` attachment: a file, because a long log overflows the binder limit of an
 * `EXTRA_TEXT` intent. False when the file or chooser can't be created.
 */
internal fun Context.shareTextFile(
  text: String,
  options: KtorInspectorShareOptions,
): Boolean =
  runCatching {
    val dir = File(cacheDir, "ktor-inspector").apply { mkdirs() }
    val file = File(dir, options.fileName).apply { writeText(text) }
    val uri = FileProvider.getUriForFile(this, "$packageName.ktorinspector.fileprovider", file)
    val send =
      Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, options.title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    startActivity(Intent.createChooser(send, options.title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }.isSuccess
