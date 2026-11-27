package com.driveos.core.media.comms

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentHashMap

/**
 * Builds [RawNotification] snapshots from [StatusBarNotification]s (memoised per key + post time, pruned to the
 * currently active set) and resolves app labels. Android-specific glue; all decisions live in pure classes.
 */
internal class RawNotificationFactory(private val context: Context) {

    private val labels = ConcurrentHashMap<String, String>()
    private val memo = HashMap<String, Pair<Long, RawNotification?>>()

    /** Snapshots for [sbns] (unparseable entries dropped). Thread-safe. */
    fun fromAll(sbns: List<StatusBarNotification>): List<RawNotification> = synchronized(memo) {
        val keys = HashSet<String>(sbns.size)
        val out = sbns.mapNotNull { sbn ->
            keys += sbn.key
            val cached = memo[sbn.key]
            if (cached != null && cached.first == sbn.postTime) {
                cached.second
            } else {
                from(sbn).also { memo[sbn.key] = sbn.postTime to it }
            }
        }
        memo.keys.retainAll(keys)
        out
    }

    fun from(sbn: StatusBarNotification): RawNotification? = try {
        val n = sbn.notification
        if (n == null) {
            null
        } else {
            val extras: Bundle = n.extras ?: Bundle.EMPTY
            val style = runCatching { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) }
                .getOrNull()
            val messages = style?.messages.orEmpty().map {
                RawMessage(
                    sender = it.person?.name?.toString(),
                    text = it.text?.toString(),
                    timestampEpochMs = it.timestamp,
                )
            }
            RawNotification(
                key = sbn.key,
                packageName = sbn.packageName,
                appLabel = label(sbn.packageName),
                category = n.category,
                isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
                isOngoing = (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE)) != 0,
                title = extras.text(Notification.EXTRA_TITLE) ?: extras.text(Notification.EXTRA_TITLE_BIG),
                text = extras.text(Notification.EXTRA_TEXT),
                bigText = extras.text(Notification.EXTRA_BIG_TEXT),
                conversationTitle = style?.conversationTitle?.toString()
                    ?: extras.text(Notification.EXTRA_CONVERSATION_TITLE),
                isGroupConversation = style?.isGroupConversation == true,
                messages = messages,
                template = extras.getString(Notification.EXTRA_TEMPLATE),
                visibility = n.visibility,
                postTimeEpochMs = sbn.postTime,
                hasReplyAction = ReplyActions.find(n) != null,
                callType = extras.getInt(Notification.EXTRA_CALL_TYPE, 0).takeIf { it > 0 },
                usesChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false),
                hasFullScreenIntent = n.fullScreenIntent != null,
                whenEpochMs = n.`when`,
            )
        }
    } catch (e: RuntimeException) {
        // Malformed extras (BadParcelableException etc.) from a misbehaving app: skip the notification.
        null
    }

    private fun label(packageName: String): String = labels.getOrPut(packageName) {
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString().ifBlank { packageName }
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    private fun Bundle.text(key: String): String? = runCatching { getCharSequence(key)?.toString() }.getOrNull()
}

/** Locating and firing a notification's free-form RemoteInput reply action. */
internal object ReplyActions {

    fun find(n: Notification): Notification.Action? {
        val candidates = n.actions.orEmpty().asSequence() +
            runCatching { Notification.WearableExtender(n).actions.orEmpty() }.getOrDefault(emptyList()).asSequence()
        return candidates.firstOrNull { action ->
            action.actionIntent != null && action.remoteInputs.orEmpty().any { it.allowFreeFormInput }
        }
    }

    /** Fills the action's free-form RemoteInputs with [text] and sends its PendingIntent. */
    fun send(context: Context, action: Notification.Action, text: String): Boolean {
        val inputs = action.remoteInputs.orEmpty().filter { it.allowFreeFormInput }.toTypedArray()
        if (inputs.isEmpty()) return false
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        RemoteInput.addResultsToIntent(inputs, intent, results)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
        }
        return try {
            action.actionIntent.send(context, 0, intent)
            true
        } catch (e: PendingIntent.CanceledException) {
            false
        }
    }
}
