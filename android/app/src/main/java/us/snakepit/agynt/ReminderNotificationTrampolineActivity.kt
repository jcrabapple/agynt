package us.snakepit.agynt

import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Non-exported internal trampoline for reminder notification taps.
 *
 * Resolves reminder prompt content strictly from local [us.snakepit.agynt.data.ReminderStore]
 * using [MainActivity.EXTRA_REMINDER_ID] (or forwards [MainActivity.EXTRA_OPEN_CONVERSATION_ID]
 * for conversation-linked routine notifications), registers a single-use process-local token in
 * [ReminderHandoffStore], launches [MainActivity] with only that opaque token, and finishes
 * immediately.
 *
 * If the reminder no longer exists in [us.snakepit.agynt.data.ReminderStore], this activity fails
 * closed and opens [MainActivity] without registering any prompt handoff.
 */
class ReminderNotificationTrampolineActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val conversationId = intent?.getStringExtra(MainActivity.EXTRA_OPEN_CONVERSATION_ID)
            ?.takeIf { it.isNotBlank() }
        val reminderId = intent?.getStringExtra(MainActivity.EXTRA_REMINDER_ID)
            ?.takeIf { it.isNotBlank() }

        val handoff: PendingReminderHandoff? = when {
            conversationId != null -> PendingReminderHandoff(
                reminderId = reminderId,
                title = null,
                notes = null,
                conversationId = conversationId,
            )
            reminderId != null -> {
                val app = applicationContext as? AgyntApp
                val record = app?.reminderStore?.getReminder(reminderId)
                val title = record?.title?.takeIf { it.isNotBlank() }
                if (title != null) {
                    PendingReminderHandoff(
                        reminderId = record.reminderId,
                        title = title,
                        notes = record.notes,
                        conversationId = null,
                    )
                } else {
                    null
                }
            }
            else -> null
        }

        startActivity(MainActivity.createReminderHandoffIntent(this, handoff))
        finish()
    }
}
