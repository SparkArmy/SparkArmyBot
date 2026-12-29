package de.sparkarmy.service.persistence

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.entity.User
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.database.table.Users
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.eq

/**
 * Idempotent persistence helpers used to satisfy foreign-key constraints before
 * writing [ModerationLogEntity] rows (guild / user targets & executors).
 *
 * Guilds are normally synced via [GuildSyncService] on ready, but a honeypot or
 * audit-log event can fire for a guild that has not been synced yet. These
 * methods guarantee the referenced row exists without overwriting existing data.
 */
@BService
class PersistenceService(private val dbContext: DBContext) {

    /**
     * Ensures a [Guild] row exists for [guildId], inserting a minimal placeholder
     * if it is missing. Existing rows are left untouched.
     */
    suspend fun ensureGuild(guildId: Long) = dbContext.doTransaction {
        Guild.find { Guilds.id eq guildId }.firstOrNull() ?: Guild.new(guildId) {
            this.guildName = "Unknown Guild"
            this.guildOwner = 0L
        }
    }

    /**
     * Ensures a [User] row exists for [userId], inserting a minimal placeholder
     * if it is missing. Existing rows are left untouched.
     *
     * @param username optional display name used only when inserting a new row.
     */
    suspend fun ensureUser(userId: Long, username: String? = null) = dbContext.doTransaction {
        User.find { Users.id eq userId }.firstOrNull() ?: User.new(userId) {
            this.username = username ?: "Unknown User"
        }
    }
}
