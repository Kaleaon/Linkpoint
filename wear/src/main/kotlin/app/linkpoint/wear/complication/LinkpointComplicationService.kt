package app.linkpoint.wear.complication

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.wear.R
import app.linkpoint.wear.data.WearPresenceStore
import app.linkpoint.wear.locale.WearLocaleHelper
import app.linkpoint.wear.ui.WearMainActivity
import app.linkpoint.wear.ui.isolateWearDynamicName

/**
 * Pure, testable builder for Linkpoint Watch Face Complication data.
 *
 * - Connected with unread IMs -> displays unread IM count.
 * - Connected with zero unread IMs -> displays online friends count.
 * - Disconnected -> displays offline fallback text.
 */
internal fun buildLinkpointComplicationData(
    context: Context,
    type: ComplicationType,
    snapshot: WearPresenceSnapshot,
    tapAction: PendingIntent? = null,
): ComplicationData? {
    val norm = snapshot.normalized()
    val shortText: String
    val shortTitle: String
    val longText: String
    val contentDescription: String
    val rangedValue: Float
    val rangedMax: Float

    when {
        !norm.connected -> {
            shortText = context.getString(R.string.wear_complication_offline_short)
            shortTitle = context.getString(R.string.wear_app_name)
            longText = context.getString(R.string.wear_complication_offline_long)
            contentDescription = context.getString(R.string.wear_complication_offline_cd)
            rangedValue = 0f
            rangedMax = 1f
        }

        norm.unreadImCount > 0 -> {
            val count = norm.unreadImCount
            shortText = context.getString(R.string.wear_complication_im_short, count)
            shortTitle = context.getString(R.string.wear_complication_im_title)
            longText = context.resources.getQuantityString(R.plurals.wear_complication_im_long, count, count)
            contentDescription = context.resources.getQuantityString(R.plurals.wear_complication_im_cd, count, count)
            rangedValue = count.coerceAtMost(99).toFloat()
            rangedMax = 99f
        }

        else -> {
            val friends = norm.onlineFriendsCount
            shortText = friends.toString()
            shortTitle = context.getString(R.string.wear_complication_friends_title)
            longText = context.resources.getQuantityString(R.plurals.wear_complication_friends_long, friends, friends)
            contentDescription = context.resources.getQuantityString(R.plurals.wear_complication_friends_cd, friends, friends)
            rangedValue = friends.coerceAtMost(50).toFloat()
            rangedMax = 50f
        }
    }

    val cdText = PlainComplicationText.Builder(contentDescription).build()

    return when (type) {
        ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(
            text = PlainComplicationText.Builder(shortText).build(),
            contentDescription = cdText,
        ).setTitle(PlainComplicationText.Builder(shortTitle).build())
            .setTapAction(tapAction)
            .build()

        ComplicationType.LONG_TEXT -> LongTextComplicationData.Builder(
            text = PlainComplicationText.Builder(longText).build(),
            contentDescription = cdText,
        ).setTitle(
            PlainComplicationText.Builder(
                norm.regionName?.let { isolateWearDynamicName(it) }
                    ?: context.getString(R.string.wear_app_name),
            ).build(),
        ).setTapAction(tapAction)
            .build()

        ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(
            value = rangedValue,
            min = 0f,
            max = rangedMax,
            contentDescription = cdText,
        ).setText(PlainComplicationText.Builder(shortText).build())
            .setTitle(PlainComplicationText.Builder(shortTitle).build())
            .setTapAction(tapAction)
            .build()

        else -> null
    }
}

/**
 * Watch Face Complication data source exposing live Second Life online friends count or
 * unread IM count, with offline fallback text when disconnected.
 */
class LinkpointComplicationService : SuspendingComplicationDataSourceService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        val languageTag = WearPresenceStore.read(this).appLanguageTag
        val localizedContext = WearLocaleHelper.createLocalizedContext(this, languageTag)
        val previewSnapshot = WearPresenceSnapshot(
            connected = true,
            regionName = "Ahern",
            onlineFriendsCount = 5,
            unreadImCount = 0,
            appLanguageTag = languageTag,
        )
        return buildLinkpointComplicationData(
            context = localizedContext,
            type = type,
            snapshot = previewSnapshot,
            tapAction = null,
        )
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val snapshot = WearPresenceStore.read(this)
        val localizedContext = WearLocaleHelper.createLocalizedContext(this, snapshot.appLanguageTag)
        val launchIntent = Intent(this, WearMainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val tapAction = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return buildLinkpointComplicationData(
            context = localizedContext,
            type = request.complicationType,
            snapshot = snapshot,
            tapAction = tapAction,
        )
    }
}
