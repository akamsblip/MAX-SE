package com.avenarius.app

import android.app.Application
import android.content.Context
import com.avenarius.app.data.Prefs
import com.avenarius.app.data.RatePrompt
import com.avenarius.app.e2ee.AndroidE2EEController
import com.avenarius.app.net.CallSession
import com.avenarius.app.net.MaxClient
import com.avenarius.app.ui.clearMediaTempFiles

/**
 * App-scoped singletons shared by the UI (MainActivity/AppViewModel) and the
 * background [ConnectionService]. The single [client] is what lets the connection
 * survive when the Activity is gone — the service keeps the process alive and the
 * client's coroutines (reader + ping) keep running.
 *
 * The volatile flags are written by the Activity and read by the service to decide
 * whether a given incoming message should raise a notification.
 */
object Session {
    lateinit var client: MaxClient
        private set
    lateinit var e2eeController: AndroidE2EEController
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var storage: AndroidStorage
        private set

    /**
     * The call orchestrator, app-scoped for the same reason as [client]: an inbound
     * call must ring (via [ConnectionService]) even when no Activity is alive.
     */
    lateinit var callSession: CallSession
        private set

    /** Application context, for work needing one outside an Activity (e.g. downloads). */
    lateinit var appContext: Context
        private set

    @Volatile var appInForeground: Boolean = false

    @Volatile var openChatId: Long? = null

    @Volatile var contacts: Map<Long, String> = emptyMap()

    /** chatId -> (title, isDialog), so notifications can show the chat + sender. */
    @Volatile var chatInfo: Map<Long, ChatBrief> = emptyMap()

    fun init(context: Context) {
        if (::client.isInitialized) return
        appContext = context.applicationContext
        storage = AndroidStorage(context.applicationContext)
        prefs = Prefs(storage)
        e2eeController = AndroidE2EEController(context.applicationContext, storage)
        // A previously authenticated account ID is reused for the first local cache
        // read; sync may clear it again if the current MAX identity is ambiguous.
        prefs.userId?.takeIf { it > 0L }?.let(e2eeController::setLocalUserId)
        client = MaxClient(e2eeController)
        callSession =
            CallSession(
                client,
                System::currentTimeMillis,
                isSecureChat = e2eeController::isSecureChat,
            )
    }
}

data class ChatBrief(
    val title: String,
    val isDialog: Boolean,
    val muted: Boolean = false,
)

class AvenariusApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Session.init(this)
        rememberCrashes()
        // Copies of shared-in content and camera captures live in the cache dir.
        // Nothing can be staged for sending this early, so anything still there is
        // left over from a previous run.
        clearMediaTempFiles(this)
    }

    /**
     * Notes the time of a crash so the rating card isn't offered in the days after one.
     * commit(), not apply(): the process is about to die, so the write must land now.
     * Same preferences file as [AndroidStorage], so [RatePrompt] reads it back.
     */
    private fun rememberCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                getSharedPreferences("avenarius", MODE_PRIVATE)
                    .edit()
                    .putString(RatePrompt.KEY_LAST_PROBLEM, System.currentTimeMillis().toString())
                    .commit()
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
