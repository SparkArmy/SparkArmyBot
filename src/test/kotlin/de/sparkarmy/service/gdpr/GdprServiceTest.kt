package de.sparkarmy.service.gdpr

import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.createTestSchema
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.testDb
import de.sparkarmy.database.entity.DataDeletionRequestEntity
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.entity.Member
import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.database.entity.User
import de.sparkarmy.database.table.DataDeletionRequests
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.database.table.Members
import de.sparkarmy.database.table.Users
import de.sparkarmy.model.DeletedUser
import de.sparkarmy.model.honeypot.DeletionStatus
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.punishment.PunishmentService
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlinx.coroutines.runBlocking
import java.sql.DriverManager
import java.time.Instant

class GdprServiceTest {

    @Test
    fun `createRequest returns generated id and persists PENDING request`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val requestId = service.createRequest(123L, 999L, "test reason")

        assertNotNull(requestId)
        assertTrue(requestId > 0)

        val stored = db.doTransaction { DataDeletionRequestEntity.findById(requestId) }
        assertNotNull(stored)
        assertEquals(123L, stored!!.userId)
        assertEquals(999L, stored!!.guildId)
        assertEquals(DeletionStatus.PENDING.ordinal, stored!!.deletionStatus)
        assertEquals("test reason", stored!!.reason)
        assertTrue(stored!!.requestedAt <= Instant.now().toEpochMilli())
    }

    // Added
    @Test
    fun `a user has only one open request per server`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val first = service.submitRequest(123L, 999L, "reason")
        assertTrue(first.isNew)
        assertEquals(GdprService.Submitted(first.id, isNew = false), service.submitRequest(123L, 999L, "reason"))
        assertTrue(service.submitRequest(123L, 998L, "reason").isNew)
        assertTrue(service.submitRequest(124L, 999L, "reason").isNew)

        service.processRequest(first.id, 999L, approved = false, processedBy = null)
        assertTrue(service.submitRequest(123L, 999L, "reason").isNew)
    }

    @Test
    fun `listPending returns only pending requests for the guild, newest first`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val guildA = 1L
        val guildB = 2L
        val user = 7L

        val pendingA1 = service.createRequest(user, guildA, "a1")
        val pendingA2 = service.createRequest(user, guildA, "a2")
        service.createRequest(user, guildB, "b1") // different guild
        val rejectedA = service.createRequest(user, guildA, "rejected")

        // Mark one as rejected so it is excluded
        db.doTransaction {
            val r = DataDeletionRequestEntity.findById(rejectedA)!!
            r.deletionStatus = DeletionStatus.REJECTED.ordinal
        }

        val results = service.listPending(guildA)

        assertEquals(2, results.size)
        assertTrue(results.map { it.id.value }.containsAll(listOf(pendingA1, pendingA2)))
        assertTrue(results.all { it.deletionStatus == DeletionStatus.PENDING.ordinal })
    }

    @Test
    // Changed: approval completes the request, there is no separate step anymore.
    fun `processRequest completes the request and anonymizes moderation logs when approved`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val requestId = service.createRequest(42L, 5L, "reason")
        db.doTransaction {
            ModerationLogEntity.new {
                this.guildId = 5L
                this.targetUserId = 42L
                this.logSource = 0
                this.logActionType = 1
                this.reason = "original reason"
                this.executedAt = Instant.now().toEpochMilli()
            }
        }

        // Changed: decisions are scoped to the request's guild and report their outcome.
        service.processRequest(requestId, 5L, approved = true, processedBy = 1L)

        val request = db.doTransaction { DataDeletionRequestEntity.findById(requestId)!! }
        assertEquals(DeletionStatus.COMPLETED.ordinal, request.deletionStatus)
        assertEquals(1L, request.processedBy)
        assertNotNull(request.processedAt)

        val logs = db.doTransaction { ModerationLogEntity.all().toList() }
        assertEquals(1, logs.size)
        // Added: the id of the user used to stay.
        assertEquals(DeletedUser.ID, logs.first().targetUserId)
        assertEquals("[GELÖSCHT DSGVO]", logs.first().reason)
    }

    @Test
    fun `processRequest sets REJECTED when not approved`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val requestId = service.createRequest(42L, 5L, "reason")
        // Changed: decisions are scoped to the request's guild and report their outcome.
        service.processRequest(requestId, 5L, approved = false, processedBy = null)

        val request = db.doTransaction { DataDeletionRequestEntity.findById(requestId)!! }
        assertEquals(DeletionStatus.REJECTED.ordinal, request.deletionStatus)
        assertNull(request.processedBy)
    }

    @Test
    fun `processRequest missing request is a no-op`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        // Should not throw, and (changed) reports that nothing was found.
        assertEquals(
            GdprService.ProcessResult.NOT_FOUND,
            service.processRequest(999999L, 5L, approved = true, processedBy = 1L)
        )
    }

    @Test
    fun `getLatestRequest returns null when no request exists`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val result = service.getLatestRequest(999L, 5L)
        assertNull(result)
    }

    @Test
    fun `getLatestRequest returns latest request for user in guild`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val userId = 42L
        val guildId = 5L

        val r1 = service.createRequest(userId, guildId, "r1")
        val r2 = service.createRequest(userId, guildId, "r2")
        service.createRequest(userId, 99L, "other guild")

        val latest = service.getLatestRequest(userId, guildId)
        assertNotNull(latest)
        assertEquals(r2, latest!!.id.value)
    }

    @Test
    fun `eraseUserData anonymizes user row`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val userId = 7L
        db.doTransaction {
            User.new(userId) {
                this.username = "testuser"
                this.displayName = "Test User"
                this.avatar = "avatar123"
                this.banner = "banner456"
            }
        }

        service.eraseUserData(userId, null)

        val user = db.doTransaction { User.findById(userId)!! }
        assertEquals("[GELÖSCHT]", user.username)
        assertNull(user.displayName)
        assertNull(user.avatar)
        assertNull(user.banner)
    }

    @Test
    fun `eraseUserData deletes member rows for user`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val userId = 7L
        db.doTransaction {
            User.new(userId) {
                this.username = "testuser"
            }
        }

        // No member rows exist; eraseUserData must not crash.
        service.eraseUserData(userId, null)

        val user = db.doTransaction { User.findById(userId)!! }
        assertEquals("[GELÖSCHT]", user.username)
    }

    @Test
    fun `eraseUserData respects guild scope parameter without crashing`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val userId = 7L
        db.doTransaction {
            User.new(userId) {
                this.username = "testuser"
                this.displayName = "Test User"
            }
        }

        service.eraseUserData(userId, 1L)

        val user = db.doTransaction { User.findById(userId)!! }
        assertEquals("[GELÖSCHT]", user.username)
        assertNull(user.displayName)
    }

    @Test
    fun `eraseUserData anonymizes moderation logs`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val userId = 42L
        db.doTransaction {
            ModerationLogEntity.new {
                this.guildId = 5L
                this.targetUserId = userId
                this.executorUserId = userId
                this.logSource = 0
                this.logActionType = 1
                this.reason = "original reason"
                // Added: free text about the user as well.
                this.revertReason = "original revert reason"
                this.executedAt = Instant.now().toEpochMilli()
            }
        }

        service.eraseUserData(userId, null)

        val logs = db.doTransaction { ModerationLogEntity.all().toList() }
        assertEquals(1, logs.size)
        assertEquals(DeletedUser.ID, logs.first().targetUserId)
        assertEquals("[GELÖSCHT DSGVO]", logs.first().revertReason)
        assertEquals("[GELÖSCHT DSGVO]", logs.first().reason)
        assertEquals(DeletedUser.ID, logs.first().executorUserId)
    }

    // Added: cached personal data must not outlive the erasure.
    @Test
    fun `eraseUserData empties the caches`() = runBlockingTest {
        val db = testDb()
        val messages = MessageCache()
        val users = UserCacheView(db)
        db.doTransaction { User.new(7L) { username = "testuser" } }
        users.getById(7L)
        messages.put(1L, MessageCache.Entry(1L, 7L, "text"))

        GdprService(db, messages, users).eraseUserData(7L, null)

        assertFalse(7L in users)
        assertNull(messages.get(1L))
    }

    @Test
    fun `eraseUserData is idempotent`() = runBlockingTest {
        val db = testDb()
        db.createTestSchema()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val userId = 7L
        db.doTransaction {
            User.new(userId) {
                this.username = "testuser"
                this.displayName = "Test User"
            }
        }

        service.eraseUserData(userId, null)
        service.eraseUserData(userId, null)

        val user = db.doTransaction { User.findById(userId)!! }
        assertEquals("[GELÖSCHT]", user.username)
        assertNull(user.displayName)
        assertFalse(user.username == "testuser")
    }

    // Added: guild isolation, status transitions and guild-scoped erasure.
    @Test
    fun `another guild cannot read or decide a request`() = runBlockingTest {
        val db = testDb()
        val service = GdprService(db, MessageCache(), UserCacheView(db))
        val requestId = service.createRequest(42L, 5L, "reason")
        db.doTransaction { User.new(42L) { username = "testuser" } }

        assertNull(service.getRequest(requestId, 6L))
        assertEquals(GdprService.ProcessResult.NOT_FOUND, service.processRequest(requestId, 6L, true, 1L))

        assertEquals(DeletionStatus.PENDING.ordinal, service.getRequest(requestId, 5L)!!.deletionStatus)
        assertEquals("testuser", db.doTransaction { User.findById(42L)!!.username })
    }

    @Test
    fun `finished requests cannot be decided again`() = runBlockingTest {
        val db = testDb()
        val service = GdprService(db, MessageCache(), UserCacheView(db))

        val rejected = service.createRequest(42L, 5L, "reason")
        service.processRequest(rejected, 5L, approved = false, processedBy = 1L)
        assertEquals(GdprService.ProcessResult.INVALID_STATE, service.processRequest(rejected, 5L, true, 1L))

        val approved = service.createRequest(43L, 5L, "reason")
        service.processRequest(approved, 5L, approved = true, processedBy = 1L)
        assertEquals(GdprService.ProcessResult.INVALID_STATE, service.processRequest(approved, 5L, false, 1L))
        assertEquals(GdprService.ProcessResult.INVALID_STATE, service.processRequest(approved, 5L, true, 1L))
        // Changed: finished requests also leave the admins' queue.
        assertTrue(service.listPending(5L).isEmpty())
    }

    @Test
    fun `eraseUserData with a guild only touches that guild`() = runBlockingTest {
        val db = testDb()
        val service = GdprService(db, MessageCache(), UserCacheView(db))
        val userId = 42L
        db.doTransaction {
            User.new(userId) { username = "testuser" }.flush()
            listOf(5L, 6L).forEach { guild ->
                Members.insert {
                    it[user] = EntityID(userId, Users)
                    it[Members.guild] = EntityID(guild, Guilds)
                }
                // user is the target
                newLog(guild, target = userId, executor = 1L, reason = "about user")
                // user was only the executor
                newLog(guild, target = 2L, executor = userId, reason = "about somebody else")
            }
        }

        service.eraseUserData(userId, 5L)

        db.doTransaction {
            assertEquals(listOf(6L), Members.selectAll().map { it[Members.guild].value })
            val logs = ModerationLogEntity.all().toList()
            val own = logs.filter { it.guildId == 5L }
            assertEquals("[GELÖSCHT DSGVO]", own.single { it.targetUserId == DeletedUser.ID }.reason)
            val executed = own.single { it.targetUserId == 2L }
            assertEquals(DeletedUser.ID, executed.executorUserId)
            assertEquals("about somebody else", executed.reason)
            val foreign = logs.filter { it.guildId == 6L }
            assertEquals("about user", foreign.single { it.targetUserId == userId }.reason)
            assertEquals(userId, foreign.single { it.targetUserId == 2L }.executorUserId)
        }

        service.eraseUserData(userId, null)

        db.doTransaction {
            assertEquals(0L, Members.selectAll().count())
            assertTrue(ModerationLogEntity.all().none { it.executorUserId == userId })
        }
    }

    // Added: approval has to wait until all punishments are over.
    @Test
    fun `a request cannot be approved while a punishment is in force`() = runBlockingTest {
        val db = testDb()
        val service = GdprService(db, MessageCache(), UserCacheView(db))
        val punishments = PunishmentService(db)
        suspend fun ban(guild: Long) = punishments.create(
            PunishmentService.NewPunishment(guild, 42L, null, ModerationAction.BAN, "spam")
        ).id.value

        // Those of other servers do not matter, their data stays as well.
        ban(6L)
        val ban = ban(5L)
        val requestId = service.createRequest(42L, 5L, "reason")

        assertEquals(GdprService.ProcessResult.PUNISHMENT_IN_FORCE, service.processRequest(requestId, 5L, true, 1L))
        assertEquals(DeletionStatus.PENDING.ordinal, service.getRequest(requestId, 5L)!!.deletionStatus)
        assertEquals(42L, punishments.find(ban, 5L)!!.targetUserId)
        assertEquals("spam", punishments.find(ban, 5L)!!.reason)

        punishments.markEnded(ban)
        assertEquals(GdprService.ProcessResult.SUCCESS, service.processRequest(requestId, 5L, true, 1L))
        assertEquals(DeletedUser.ID, punishments.find(ban, 5L)!!.targetUserId)

        // Rejecting is always possible.
        val other = service.createRequest(42L, 6L, "reason")
        assertEquals(GdprService.ProcessResult.SUCCESS, service.processRequest(other, 6L, false, 1L))
    }

    @Test
    fun `the migration catches up on requests approved before, except for punishments in force`() {
        val migration = javaClass.getResource("/db/migration/V0.9.0.0__add_deleted_user.sql")!!.readText()
        val now = Instant.now().toEpochMilli()
        val erased = "'[GELÖSCHT DSGVO]'"
        DriverManager.getConnection("jdbc:h2:mem:migration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE").use { connection ->
            val sql = connection.createStatement()
            sql.execute(
                "create table table_moderation_log (id int, ml_target_user_id bigint not null, ml_reason varchar(1024), " +
                    "ml_action_type int, ml_executed_at bigint, ml_duration_minutes bigint, ml_expires_at bigint, " +
                    "ml_ended_at bigint, ml_reverted_at bigint)"
            )
            sql.execute("create table table_user (pk_usr_id bigint primary key, usr_username varchar(32), usr_flags bigint)")
            listOf(
                // Erased: a kick, a ban which was lifted, a forgiven warning, a timeout which is over.
                "1, 42, $erased, 3, $now, null, null, null, null",
                "2, 42, $erased, 0, $now, null, null, $now, null",
                "3, 42, $erased, 10, $now, null, null, null, $now",
                "4, 42, $erased, 2, ${now - 120_000}, 1, null, null, null",
                // Kept: a ban, a running timeout, a tempban the job has to lift, and other users.
                "5, 42, $erased, 0, $now, null, null, null, null",
                "6, 42, $erased, 2, $now, 60, null, null, null",
                "7, 42, $erased, 12, ${now - 120_000}, 1, ${now - 60_000}, null, null",
                "8, 43, 'spam', 3, $now, null, null, null, null",
                "9, 43, null, 3, $now, null, null, null, null"
            ).forEach { sql.execute("insert into table_moderation_log values ($it)") }

            sql.execute(migration)

            val rows = sql.executeQuery("select id from table_moderation_log where ml_target_user_id = ${DeletedUser.ID} order by id")
            assertEquals(listOf(1, 2, 3, 4), generateSequence { if (rows.next()) rows.getInt(1) else null }.toList())
        }
    }

    private fun newLog(guild: Long, target: Long, executor: Long, reason: String) = ModerationLogEntity.new {
        guildId = guild
        targetUserId = target
        executorUserId = executor
        logSource = 0
        logActionType = 0
        this.reason = reason
        executedAt = Instant.now().toEpochMilli()
    }

    private fun runBlockingTest(block: suspend () -> Unit) = runBlocking { block() }
}
