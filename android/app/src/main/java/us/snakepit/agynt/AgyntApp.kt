package us.snakepit.agynt

import android.app.Application
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.runtime.AgyAuthFlow
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.service.AppForegroundTracker

class AgyntApp : Application() {
    lateinit var runtimeManager: ProotRuntimeManager
        private set
    lateinit var authFlow: AgyAuthFlow
        private set
    lateinit var dbHelper: AgyntDbHelper
        private set
    lateinit var conversationStore: ConversationStore
        private set
    lateinit var workspaceManager: AssistantWorkspaceManager
        private set
    lateinit var preferences: AgyntPreferences
        private set
    lateinit var foregroundTracker: AppForegroundTracker
        private set

    override fun onCreate() {
        super.onCreate()
        foregroundTracker = AppForegroundTracker()
        registerActivityLifecycleCallbacks(foregroundTracker)
        runtimeManager = ProotRuntimeManager(this)
        authFlow = AgyAuthFlow(runtimeManager)
        dbHelper = AgyntDbHelper(this)
        conversationStore = ConversationStore(dbHelper)
        workspaceManager = runtimeManager.workspaceManager
        preferences = AgyntPreferences(this)
    }
}
