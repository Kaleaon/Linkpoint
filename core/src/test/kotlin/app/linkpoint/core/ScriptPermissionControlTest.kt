package app.linkpoint.core

import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ScriptPermissionControlTest {

    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun login(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = "",
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "",
        firstName = "Test",
        lastName = "Resident",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = null,
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun scriptQuestionBody(
        taskId: UUID,
        itemId: UUID,
        objectName: String,
        objectOwner: String,
        questions: Int,
    ): ByteArray = WireWriter()
        .uuid(taskId)
        .uuid(itemId)
        .str1(objectName)
        .str1(objectOwner)
        .s32(questions)
        .toByteArray()

    @Test
    fun repeatedScriptQuestionsForSameScriptDeduplicateQueueAndActiveNotification() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = createTestViewerSession(noHttp, sc)
            session.connect(login(sim))

            val taskId = UUID.randomUUID()
            val itemId = UUID.randomUUID()
            val otherItemId = UUID.randomUUID()

            repeat(4) {
                sim.inject(
                    Outgoing(
                        Msg.ScriptQuestion,
                        scriptQuestionBody(
                            taskId = taskId,
                            itemId = itemId,
                            objectName = "Nagging Dance HUD",
                            objectOwner = "DJ Resident",
                            questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION,
                        ),
                        true,
                    ),
                )
            }
            // Fifth packet from the same (taskId, itemId) updates the requested permission mask.
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(
                        taskId = taskId,
                        itemId = itemId,
                        objectName = "Nagging Dance HUD",
                        objectOwner = "DJ Resident",
                        questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION or ScriptPermissionPrompt.PERM_TAKE_CONTROLS,
                    ),
                    true,
                ),
            )
            // A distinct script on the same object remains separate.
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(
                        taskId = taskId,
                        itemId = otherItemId,
                        objectName = "Nagging Dance HUD",
                        objectOwner = "DJ Resident",
                        questions = ScriptPermissionPrompt.PERM_CONTROL_CAMERA,
                    ),
                    true,
                ),
            )

            val queued = session.scriptPermissions.awaitStateValue(what = "deduplicated scriptPermissions") { list ->
                list.takeIf { it.any { p -> p.itemId == otherItemId } }
            }
            assertEquals(2, queued.size)
            val updated = queued.single { it.taskId == taskId && it.itemId == itemId }
            assertEquals(
                ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION or ScriptPermissionPrompt.PERM_TAKE_CONTROLS,
                updated.questions,
            )

            val activePerms = session.notifications.awaitStateValue(what = "active script permission notifications") { list ->
                val active = list.filter { it.kind == NotificationKind.SCRIPT_PERMISSION && it.isActive }
                active.takeIf { it.size == 2 }
            }
            assertEquals(1, activePerms.count { it.referenceId == session.scriptPermissionRefId(updated) })
            assertEquals(1, activePerms.count { it.referenceId?.startsWith("perm:$taskId:$itemId:") == true })
            assertTrue(
                activePerms.single { it.referenceId == session.scriptPermissionRefId(updated) }.body.contains("Take Controls"),
            )

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun ignoreScriptPermissionWhileConnectedRemovesPromptResolvesNotificationAndSendsNoUdp() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = createTestViewerSession(noHttp, sc)
            session.connect(login(sim))

            val taskId = UUID.randomUUID()
            val itemId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(
                        taskId = taskId,
                        itemId = itemId,
                        objectName = "Nagging Poseball",
                        objectOwner = "Pose Creator",
                        questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION,
                    ),
                    true,
                ),
            )

            val prompt = session.scriptPermissions.awaitStateValue(what = "queued animation permission") { it.firstOrNull() }
            val notif = session.notifications.awaitStateValue(what = "animation notification") { list ->
                list.firstOrNull { it.kind == NotificationKind.SCRIPT_PERMISSION && it.isActive }
            }

            session.ignoreScriptPermission(prompt)

            assertTrue(session.scriptPermissions.value.isEmpty())
            val resolved = session.notifications.value.first { it.id == notif.id }
            assertEquals(NotificationStatus.DISMISSED, resolved.status)
            assertEquals("Ignored", resolved.resolutionSummary)
            val auditLine = session.chat.value.lastOrNull {
                it.kind == ChatKind.SYSTEM && it.text.contains("[Script Permissions] Ignored")
            }
            assertNotNull("Expected nearby-chat audit line for ignored script permission", auditLine)
            assertTrue(auditLine!!.text.contains("Nagging Poseball"))
            assertTrue(
                "ignoreScriptPermission must not send ScriptAnswerYes",
                sim.packets.none { it.first == Msg.ScriptAnswerYes },
            )

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun ignoreScriptPermissionSucceedsOfflineWithQueuedPromptAndZeroUdpPackets() = runBlocking {
        val sc = scope()
        val session = createTestViewerSession(noHttp, sc)
        assertNotEquals(ConnectionState.CONNECTED, session.state.value)

        val taskId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        session.dispatchMessageForTest(
            Received(
                Msg.ScriptQuestion,
                scriptQuestionBody(
                    taskId = taskId,
                    itemId = itemId,
                    objectName = "Offline Tip Jar",
                    objectOwner = "Club Host",
                    questions = ScriptPermissionPrompt.PERM_DEBIT,
                ),
            ),
        )
        val prompt = session.scriptPermissions.value.single()
        val notif = session.notifications.value.single { it.kind == NotificationKind.SCRIPT_PERMISSION && it.isActive }

        session.ignoreScriptPermission(prompt)

        assertTrue(session.scriptPermissions.value.isEmpty())
        val updated = session.notifications.value.first { it.id == notif.id }
        assertEquals(NotificationStatus.DISMISSED, updated.status)
        assertEquals("Ignored", updated.resolutionSummary)
        val auditLine = session.chat.value.lastOrNull {
            it.kind == ChatKind.SYSTEM && it.text.contains("[Script Security Audit] Ignored")
        }
        assertNotNull("Expected security audit line for ignored debit prompt", auditLine)
        sc.cancel()
    }

    @Test
    fun explicitDenyStillSendsScriptAnswerYesZero() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = createTestViewerSession(noHttp, sc)
            session.connect(login(sim))

            val taskId = UUID.randomUUID()
            val itemId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(
                        taskId = taskId,
                        itemId = itemId,
                        objectName = "Prize Chair",
                        objectOwner = "Vex Resident",
                        questions = ScriptPermissionPrompt.PERM_DEBIT,
                    ),
                    true,
                ),
            )

            val prompt = session.scriptPermissions.awaitStateValue(what = "debit prompt") { it.firstOrNull() }
            val answerDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) {
                    sim.inboundPackets.first { it.first == Msg.ScriptAnswerYes }
                }
            }
            session.answerScriptPermission(prompt, grant = false)

            val (_, body) = answerDeferred.await()
            val r = WireReader(body)
            val _ = r.uuid() // AgentID
            val _ = r.uuid() // SessionID
            assertEquals(taskId, r.uuid())
            assertEquals(itemId, r.uuid())
            assertEquals(0, r.s32())
            assertTrue(session.scriptPermissions.value.isEmpty())

            session.logout()
            sc.cancel()
        }
    }

    @Test
    fun muteObjectPersistsMuteEntryAndPurgesAllQueuedPromptsFromThatObject() = runBlocking {
        FakeSim().use { sim ->
            val sc = scope()
            val session = createTestViewerSession(noHttp, sc)
            session.connect(login(sim))

            val spamObjectId = UUID.randomUUID()
            val otherObjectId = UUID.randomUUID()
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(spamObjectId, UUID.randomUUID(), "Spam Orb", "Griefer Resident", ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(spamObjectId, UUID.randomUUID(), "Spam Orb", "Griefer Resident", ScriptPermissionPrompt.PERM_TAKE_CONTROLS),
                    true,
                ),
            )
            sim.inject(
                Outgoing(
                    Msg.ScriptQuestion,
                    scriptQuestionBody(otherObjectId, UUID.randomUUID(), "Friendly HUD", "Pal Resident", ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION),
                    true,
                ),
            )

            val before = session.scriptPermissions.awaitStateValue(what = "3 script permission prompts") { list ->
                list.takeIf { it.size == 3 }
            }
            assertEquals(3, before.size)

            val muteDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) {
                    sim.inboundPackets.first { it.first == Msg.UpdateMuteListEntry }
                }
            }
            session.muteEntity(spamObjectId, "Spam Orb", isObject = true)

            val (_, body) = muteDeferred.await()
            val r = WireReader(body)
            val _ = r.uuid() // AgentID
            val _ = r.uuid() // SessionID
            assertEquals(spamObjectId, r.uuid())
            assertEquals("Spam Orb", r.str1())
            assertEquals(MuteType.OBJECT.code, r.s32())

            assertTrue(session.muteList.value.any { it.id == spamObjectId && it.type == MuteType.OBJECT })
            val remaining = session.scriptPermissions.value
            assertEquals(1, remaining.size)
            assertEquals(otherObjectId, remaining.single().taskId)

            session.logout()
            sc.cancel()
        }
    }
}
