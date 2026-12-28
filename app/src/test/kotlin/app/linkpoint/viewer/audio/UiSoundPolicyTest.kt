package app.linkpoint.viewer.audio

import android.app.NotificationManager
import android.content.SharedPreferences
import android.media.AudioManager
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.abs

class UiSoundPolicyTest {

    @Test
    fun allElevenUiSoundEffectsSynthesizeNonEmptyAudibleMonoPcm() {
        assertEquals(11, UiSoundEffect.entries.size)
        assertEquals(5, UiSoundCategory.entries.size)
        val engine = LocalUiSounds(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            settings = MutableStateFlow(AudioSettings()),
            policyCoordinator = UiAudioPolicyCoordinator(
                policyGate = SystemAudioPolicyGate(
                    object : SystemAudioPolicyGate.PolicyBridge {
                        override fun getAudioMode(): Int = AudioManager.MODE_NORMAL
                        override fun getRingerMode(): Int = AudioManager.RINGER_MODE_NORMAL
                        override fun getCurrentInterruptionFilter(): Int = NotificationManager.INTERRUPTION_FILTER_ALL
                        override fun isSoundEffectsEnabled(): Boolean = true
                    },
                ),
                audioFocusCoordinator = AppAudioFocusCoordinator(
                    object : AppAudioFocusCoordinator.FocusBridge {
                        override fun requestVoiceFocus(
                            token: Long,
                            onFocusChange: (Int) -> Unit,
                        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

                        override fun abandonVoiceFocus(token: Long) = Unit

                        override fun requestMediaFocus(
                            token: Long,
                            onFocusChange: (Int) -> Unit,
                        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

                        override fun abandonMediaFocus(token: Long) = Unit
                    },
                ),
                isAppInForeground = { true },
                isVoiceActive = { false },
            ),
        )
        assertEquals(1, LocalUiSounds.CHANNELS)
        for (effect in UiSoundEffect.entries) {
            val pcm = engine.synthesize(effect, volume = 0.7f)
            assertTrue("$effect must synthesize non-empty PCM", pcm.isNotEmpty())
            val expectedFrames = (LocalUiSounds.SAMPLE_RATE * LocalUiSounds.durationMsFor(effect) / 1_000L).toInt()
            assertTrue(
                "$effect PCM should match mono frame count (expected ~$expectedFrames, got ${pcm.size})",
                abs(pcm.size - expectedFrames) <= 10,
            )
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("$effect PCM must have audible non-zero peak (was $peak)", peak > 50)
        }
    }

    @Test
    fun audioSettingsEffectiveCategoryVolumeRespectsGlobalAndCategoryFlagsIndependentlyOfWorldMaster() {
        val base = AudioSettings(masterVolume = 0.8f, uiSoundsVolume = 0.5f)
        for (category in UiSoundCategory.entries) {
            assertTrue("Category $category must default to enabled", base.isCategoryEnabled(category))
            assertEquals(0.5f, base.effectiveCategoryVolume(category), 0.0001f)
        }

        val chatMuted = base.withCategoryEnabled(UiSoundCategory.CHAT, false)
        assertEquals(0f, chatMuted.effectiveCategoryVolume(UiSoundCategory.CHAT), 0.0001f)
        assertEquals(0.5f, chatMuted.effectiveCategoryVolume(UiSoundCategory.IM_AND_GROUPS), 0.0001f)
        assertEquals(0.5f, chatMuted.effectiveCategoryVolume(UiSoundCategory.INVENTORY_AND_COMMERCE), 0.0001f)
        assertEquals(0.5f, chatMuted.effectiveCategoryVolume(UiSoundCategory.WORLD_EVENTS), 0.0001f)
        assertEquals(0.5f, chatMuted.effectiveCategoryVolume(UiSoundCategory.CAMERA_AND_UI), 0.0001f)

        val masterMuted = base.copy(masterMuted = true)
        for (category in UiSoundCategory.entries) {
            assertEquals(0.5f, masterMuted.effectiveCategoryVolume(category), 0.0001f)
        }

        val uiOff = base.copy(uiSoundsOn = false)
        for (category in UiSoundCategory.entries) {
            assertEquals(0f, uiOff.effectiveCategoryVolume(category), 0.0001f)
        }
    }

    @Test
    fun policyGatesGlobalSwitchAndCategoryMutesIndependentlyOfWorldMaster() {
        var now = 10_000L
        val policy = UiSoundPolicy(clockMs = { now })

        val chatMuted = AudioSettings(chatSoundsOn = false)
        assertFalse(policy.shouldPlay(UiSoundEffect.CHAT_MESSAGE, chatMuted))
        assertTrue(policy.shouldPlay(UiSoundEffect.IM_RECEIVED, chatMuted))
        assertTrue(policy.shouldPlay(UiSoundEffect.OFFER_RECEIVED, chatMuted))
        assertTrue(policy.shouldPlay(UiSoundEffect.TELEPORT, chatMuted))
        assertTrue(policy.shouldPlay(UiSoundEffect.SNAPSHOT_SHUTTER, chatMuted))

        now += 5_000L
        assertTrue(policy.shouldPlay(UiSoundEffect.IM_RECEIVED, AudioSettings(masterMuted = true)))
        now += 5_000L
        assertFalse(policy.shouldPlay(UiSoundEffect.IM_RECEIVED, AudioSettings(uiSoundsOn = false)))
        assertFalse(policy.shouldPlay(UiSoundEffect.GROUP_NOTICE, AudioSettings(imAndGroupSoundsOn = false)))
        assertFalse(policy.shouldPlay(UiSoundEffect.PAYMENT, AudioSettings(inventoryAndCommerceSoundsOn = false)))
        assertFalse(policy.shouldPlay(UiSoundEffect.INVENTORY_UNPACKED, AudioSettings(inventoryAndCommerceSoundsOn = false)))
        assertFalse(policy.shouldPlay(UiSoundEffect.FRIEND_ONLINE, AudioSettings(worldEventSoundsOn = false)))
        assertFalse(policy.shouldPlay(UiSoundEffect.ALERT, AudioSettings(worldEventSoundsOn = false)))
        assertFalse(policy.shouldPlay(UiSoundEffect.SNAPSHOT_SHUTTER, AudioSettings(cameraAndUiSoundsOn = false)))
    }

    @Test
    fun policyRespectsDoNotDisturbAndMutedSenders() {
        var now = 1_000L
        val policy = UiSoundPolicy(clockMs = { now })
        val settings = AudioSettings()
        val mutedSender = UUID.randomUUID()
        val unmutedSender = UUID.randomUUID()

        // DND blocks incoming notifications when respectDoNotDisturb = true
        assertFalse(
            policy.shouldPlay(
                effect = UiSoundEffect.IM_RECEIVED,
                settings = settings,
                doNotDisturb = true,
                respectDoNotDisturb = true,
            ),
        )
        // User-initiated actions like snapshot shutter can bypass DND
        assertTrue(
            policy.shouldPlay(
                effect = UiSoundEffect.SNAPSHOT_SHUTTER,
                settings = settings,
                doNotDisturb = true,
                respectDoNotDisturb = false,
            ),
        )

        // Muted sender is blocked without consuming the category cooldown
        assertFalse(
            policy.shouldPlay(
                effect = UiSoundEffect.CHAT_MESSAGE,
                settings = settings,
                senderId = mutedSender,
                mutedIds = setOf(mutedSender),
            ),
        )
        // Unmuted sender immediately afterward still plays
        assertTrue(
            policy.shouldPlay(
                effect = UiSoundEffect.CHAT_MESSAGE,
                settings = settings,
                senderId = unmutedSender,
                mutedIds = setOf(mutedSender),
            ),
        )
    }

    @Test
    fun policyDebouncesPerCategoryCooldownsIndependently() {
        var now = 10_000L
        val policy = UiSoundPolicy(clockMs = { now })
        val settings = AudioSettings()

        // First local chat plays; burst within 1200ms is debounced
        assertTrue(policy.shouldPlay(UiSoundEffect.CHAT_MESSAGE, settings))
        now += 400L
        assertFalse(policy.shouldPlay(UiSoundEffect.CHAT_MESSAGE, settings))

        // Independent category (IM_AND_GROUPS) is unaffected by CHAT cooldown
        assertTrue(policy.shouldPlay(UiSoundEffect.IM_RECEIVED, settings))
        now += 500L
        assertFalse(policy.shouldPlay(UiSoundEffect.GROUP_NOTICE, settings))

        // After CHAT cooldown (>= 1200ms since 10_000), local chat plays again
        now = 11_200L
        assertTrue(policy.shouldPlay(UiSoundEffect.CHAT_MESSAGE, settings))

        // CAMERA_AND_UI has 0ms cooldown so consecutive shutter clicks both play
        assertTrue(policy.shouldPlay(UiSoundEffect.SNAPSHOT_SHUTTER, settings))
        assertTrue(policy.shouldPlay(UiSoundEffect.SNAPSHOT_SHUTTER, settings))

        // resetCooldowns allows immediate playback again
        policy.resetCooldowns()
        assertTrue(policy.shouldPlay(UiSoundEffect.CHAT_MESSAGE, settings))
        assertTrue(policy.shouldPlay(UiSoundEffect.IM_RECEIVED, settings))
    }

    @Test
    fun canPlayIsNonMutatingAndCooldownCommitsOnlyAfterRecordPlayed() {
        var now = 10_000L
        val policy = UiSoundPolicy(clockMs = { now })
        val settings = AudioSettings()

        // Repeated canPlay calls do NOT consume cooldown if downstream playback rejects.
        assertTrue(policy.canPlay(UiSoundEffect.IM_RECEIVED, settings))
        assertTrue(policy.canPlay(UiSoundEffect.IM_RECEIVED, settings))

        // Only once playback is accepted and recordPlayed is invoked does the cooldown start.
        policy.recordPlayed(UiSoundEffect.IM_RECEIVED.category)
        assertFalse(policy.canPlay(UiSoundEffect.IM_RECEIVED, settings))
        assertFalse(policy.canPlay(UiSoundEffect.GROUP_NOTICE, settings))

        // Cooldown expires after IM_AND_GROUPS_COOLDOWN_MS.
        now += UiSoundPolicy.IM_AND_GROUPS_COOLDOWN_MS - 1L
        assertFalse(policy.canPlay(UiSoundEffect.IM_RECEIVED, settings))
        now += 1L
        assertTrue(policy.canPlay(UiSoundEffect.IM_RECEIVED, settings))

        // Default UiSoundPolicy uses monotonic System.nanoTime() rather than wall-clock currentTimeMillis().
        val policySrc = listOf(
            java.io.File("src/main/kotlin/app/linkpoint/viewer/audio/UiSoundPolicy.kt"),
            java.io.File("app/src/main/kotlin/app/linkpoint/viewer/audio/UiSoundPolicy.kt"),
        ).first { it.exists() }.readText()
        assertTrue(policySrc.contains("System.nanoTime()"))
        assertFalse(policySrc.contains("System.currentTimeMillis()"))
    }

    @Test
    fun prefsAndAudioSettingsPersistAllFiveCategoryFlags() {
        val backing = InMemorySharedPreferences()
        val prefs = Prefs(backing)

        val defaults = AudioSettings.load(prefs)
        for (category in UiSoundCategory.entries) {
            assertTrue("Default persisted $category must be true", defaults.isCategoryEnabled(category))
        }

        prefs.uiSoundsChatOn = false
        prefs.uiSoundsImAndGroupsOn = true
        prefs.uiSoundsInventoryAndCommerceOn = false
        prefs.uiSoundsWorldEventsOn = true
        prefs.uiSoundsCameraAndUiOn = false

        val reloaded = AudioSettings.load(Prefs(backing))
        assertFalse(reloaded.chatSoundsOn)
        assertTrue(reloaded.imAndGroupSoundsOn)
        assertFalse(reloaded.inventoryAndCommerceSoundsOn)
        assertTrue(reloaded.worldEventSoundsOn)
        assertFalse(reloaded.cameraAndUiSoundsOn)
    }

    @Test
    fun keywordAlertBypassesWorldEventsMuteWhileHonoringGlobalUiDndAndMutedSenders() {
        var now = 10_000L
        val policy = UiSoundPolicy(clockMs = { now })
        val mutedSender = UUID.randomUUID()

        val worldMuted = AudioSettings(uiSoundsOn = true, worldEventSoundsOn = false)
        assertFalse(policy.canPlay(UiSoundEffect.FRIEND_ONLINE, worldMuted))
        assertFalse(policy.canPlay(UiSoundEffect.ALERT, worldMuted))
        assertTrue(policy.canPlay(UiSoundEffect.KEYWORD_ALERT, worldMuted))
        assertTrue(policy.shouldPlay(UiSoundEffect.KEYWORD_ALERT, worldMuted))

        now += 1_000L
        assertFalse(policy.canPlay(UiSoundEffect.KEYWORD_ALERT, AudioSettings(uiSoundsOn = false, worldEventSoundsOn = true)))
        assertFalse(policy.canPlay(UiSoundEffect.KEYWORD_ALERT, worldMuted, doNotDisturb = true, respectDoNotDisturb = true))
        assertFalse(
            policy.canPlay(
                UiSoundEffect.KEYWORD_ALERT,
                worldMuted,
                senderId = mutedSender,
                mutedIds = setOf(mutedSender),
            ),
        )
    }

    @Test
    fun isolatedCooldownBucketsPreventRoutineEventsFromSuppressingHighPriorityAlerts() {
        var now = 10_000L
        val policy = UiSoundPolicy(clockMs = { now })
        val settings = AudioSettings()

        // FRIEND_ONLINE or TELEPORT within 500ms does not block KEYWORD_ALERT, ALERT, or DEBIT_ALERT.
        assertTrue(policy.shouldPlay(UiSoundEffect.FRIEND_ONLINE, settings))
        now += 100L
        assertFalse(policy.canPlay(UiSoundEffect.TELEPORT, settings))
        assertTrue(policy.shouldPlay(UiSoundEffect.KEYWORD_ALERT, settings))
        assertTrue(policy.shouldPlay(UiSoundEffect.ALERT, settings))
        assertTrue(
            policy.shouldPlay(
                UiSoundEffect.ALERT,
                settings,
                cooldownBucket = UiSoundCooldownBucket.DEBIT_ALERT,
            ),
        )

        // Group chat (IM_AND_GROUPS) within 1200ms does not block Private IM (PRIVATE_IM).
        assertTrue(
            policy.shouldPlay(
                UiSoundEffect.IM_RECEIVED,
                settings,
                cooldownBucket = UiSoundCooldownBucket.IM_AND_GROUPS,
            ),
        )
        now += 200L
        assertFalse(
            policy.canPlay(
                UiSoundEffect.IM_RECEIVED,
                settings,
                cooldownBucket = UiSoundCooldownBucket.IM_AND_GROUPS,
            ),
        )
        assertTrue(
            policy.shouldPlay(
                UiSoundEffect.IM_RECEIVED,
                settings,
                cooldownBucket = UiSoundCooldownBucket.PRIVATE_IM,
            ),
        )
    }

    @Test
    fun radarAlertBucketDoesNotSuppressHighPriorityWorldAlerts() {
        var now = 10_000L
        val policy = UiSoundPolicy(clockMs = { now })
        val settings = AudioSettings()

        assertTrue(
            policy.shouldPlay(
                UiSoundEffect.ALERT,
                settings,
                cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT,
            ),
        )

        // Rapid consecutive radar alerts still debounce within the RADAR_ALERT bucket.
        now += 100L
        assertFalse(
            policy.canPlay(
                UiSoundEffect.ALERT,
                settings,
                cooldownBucket = UiSoundCooldownBucket.RADAR_ALERT,
            ),
        )

        // High-priority WORLD_EVENTS buckets remain unblocked immediately after a radar alert.
        assertTrue(
            policy.shouldPlay(
                UiSoundEffect.ALERT,
                settings,
                cooldownBucket = UiSoundCooldownBucket.ALERT,
            ),
        )
        assertTrue(
            policy.shouldPlay(
                UiSoundEffect.ALERT,
                settings,
                cooldownBucket = UiSoundCooldownBucket.DEBIT_ALERT,
            ),
        )
        assertTrue(
            policy.shouldPlay(
                UiSoundEffect.ALERT,
                settings,
                cooldownBucket = UiSoundCooldownBucket.MCP_APPROVAL,
            ),
        )
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            return (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        }
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply {
                if (key != null) {
                    val _ = removals.add(key)
                }
            }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                for (k in removals) {
                    val _ = data.remove(k)
                }
                data.putAll(pending)
            }
        }
    }
}
