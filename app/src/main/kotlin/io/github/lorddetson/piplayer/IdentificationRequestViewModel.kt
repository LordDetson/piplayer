package io.github.lorddetson.piplayer

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keeps one pending identification through configuration changes while its temporary URI grant is valid. */
internal class IdentificationRequestViewModel(application: Application) : AndroidViewModel(application) {

    private val pendingResults = Channel<Uri?>(Channel.CONFLATED)
    private var validation: Job? = null

    /** A URI opens its review. A null result reports that the requested file could not be opened. */
    val results = pendingResults.receiveAsFlow()

    fun submit(uri: Uri?) {
        validation?.cancel()
        pendingResults.tryReceive()
        validation = viewModelScope.launch {
            val result = uri?.let {
                withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    SharedAudio.validate(it, { source ->
                        app.checkUriPermission(source, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
                            PackageManager.PERMISSION_GRANTED
                    }, app.contentResolver::getType)
                }
            }
            pendingResults.trySend(result)
        }
    }
}
