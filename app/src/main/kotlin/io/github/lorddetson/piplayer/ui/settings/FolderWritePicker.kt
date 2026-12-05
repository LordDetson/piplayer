package io.github.lorddetson.piplayer.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract

internal data class FolderWriteSelection(val uri: Uri, val flags: Int)

/** Keeps the modes offered by the system picker so only its actual offer can authorize the upgrade. */
internal class FolderWritePicker : ActivityResultContract<Uri, FolderWriteSelection?>() {
    override fun createIntent(context: Context, input: Uri): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .setFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
        )
        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, input)

    override fun parseResult(resultCode: Int, intent: Intent?): FolderWriteSelection? {
        if (resultCode != Activity.RESULT_OK || intent == null) return null
        val uri = intent.data ?: return null
        return FolderWriteSelection(uri, intent.flags)
    }
}
