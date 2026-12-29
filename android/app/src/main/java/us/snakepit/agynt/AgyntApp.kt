package us.snakepit.agynt

import android.app.Application
import us.snakepit.agynt.runtime.AgyAuthFlow
import us.snakepit.agynt.runtime.ProotRuntimeManager

class AgyntApp : Application() {
    lateinit var runtimeManager: ProotRuntimeManager
        private set
    lateinit var authFlow: AgyAuthFlow
        private set

    override fun onCreate() {
        super.onCreate()
        runtimeManager = ProotRuntimeManager(this)
        authFlow = AgyAuthFlow(runtimeManager)
    }
}
