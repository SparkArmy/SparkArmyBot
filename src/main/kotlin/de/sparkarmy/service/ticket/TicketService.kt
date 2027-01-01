package de.sparkarmy.service.ticket

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.TicketEntity
import de.sparkarmy.database.entity.TicketMultiPanelEntity
import de.sparkarmy.database.entity.TicketPanelEntity
import de.sparkarmy.database.table.TicketMultiPanels
import de.sparkarmy.database.table.TicketPanels
import de.sparkarmy.database.table.Tickets
import de.sparkarmy.model.ticket.TicketMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import java.time.Instant

/** Added: stores ticket panels and tickets. Does not talk to Discord, see [TicketManager]. */
@BService
class TicketService(private val dbContext: DBContext) {

    data class Panel(
        /** 0 until it is saved. */
        val id: Long = 0,
        val guildId: Long,
        val channelId: Long,
        val messageId: Long? = null,
        val mode: TicketMode,
        val categoryId: Long? = null,
        val teamChannelId: Long? = null,
        val teamRoleIds: Set<Long>,
        val title: String,
        val description: String,
        val buttonLabel: String,
        val welcome: String? = null,
        val questions: List<String> = emptyList()
    )

    /** Added: one message which offers several panels, as buttons or as a [dropdown]. */
    data class MultiPanel(
        /** 0 until it is saved. */
        val id: Long = 0,
        val guildId: Long,
        val channelId: Long,
        val messageId: Long? = null,
        val title: String,
        val description: String,
        val dropdown: Boolean = false,
        val panelIds: Set<Long>
    )

    data class Ticket(
        val id: Long,
        val guildId: Long,
        val panelTitle: String,
        val teamRoleIds: Set<Long>,
        val mode: TicketMode,
        val parentId: Long,
        val channelId: Long?,
        /** Null once the data of the user was erased. */
        val openerId: Long?,
        val handlerId: Long?,
        val closed: Boolean
    )

    suspend fun savePanel(panel: Panel): Panel = dbContext.doTransaction {
        val row = if (panel.id == 0L) null else TicketPanelEntity.findById(panel.id)
        if (row != null) {
            row.apply(panel)
            row.toDto()
        } else {
            val created = TicketPanelEntity.new {
                guildId = panel.guildId
                channelId = panel.channelId
                apply(panel)
            }
            created.flush()
            created.toDto()
        }
    }

    suspend fun findPanel(id: Long, guildId: Long): Panel? = dbContext.doTransaction {
        TicketPanelEntity.findById(id)?.takeIf { it.guildId == guildId }?.toDto()
    }

    suspend fun listPanels(guildId: Long): List<Panel> = dbContext.doTransaction {
        TicketPanelEntity.find { TicketPanels.guildId eq guildId }.map { it.toDto() }.sortedBy { it.id }
    }

    /** Its tickets stay, they do not depend on the panel. */
    suspend fun deletePanel(id: Long) = dbContext.doTransaction {
        TicketPanelEntity.findById(id)?.delete()
    }

    suspend fun saveMultiPanel(multi: MultiPanel): MultiPanel = dbContext.doTransaction {
        val row = (if (multi.id == 0L) null else TicketMultiPanelEntity.findById(multi.id))
            ?: TicketMultiPanelEntity.new {
                guildId = multi.guildId
                channelId = multi.channelId
                title = multi.title
                description = multi.description
                panelIds = join(multi.panelIds)
            }
        row.channelId = multi.channelId
        row.messageId = multi.messageId
        row.title = multi.title
        row.description = multi.description
        row.dropdown = multi.dropdown
        row.panelIds = join(multi.panelIds)
        row.flush()
        row.toDto()
    }

    suspend fun findMultiPanel(id: Long, guildId: Long): MultiPanel? = dbContext.doTransaction {
        TicketMultiPanelEntity.findById(id)?.takeIf { it.guildId == guildId }?.toDto()
    }

    suspend fun listMultiPanels(guildId: Long): List<MultiPanel> = dbContext.doTransaction {
        TicketMultiPanelEntity.find { TicketMultiPanels.guildId eq guildId }.map { it.toDto() }.sortedBy { it.id }
    }

    /** Its panels stay. */
    suspend fun deleteMultiPanel(id: Long) = dbContext.doTransaction {
        TicketMultiPanelEntity.findById(id)?.delete()
    }

    suspend fun createTicket(panel: Panel, openerId: Long): Ticket = dbContext.doTransaction {
        TicketEntity.new {
            guildId = panel.guildId
            panelId = panel.id
            panelTitle = panel.title
            teamRoleIds = join(panel.teamRoleIds)
            mode = panel.mode.ordinal
            parentId = panel.channelId
            this.openerId = openerId
            openedAt = Instant.now().toEpochMilli()
        }.also { it.flush() }.toDto()
    }

    suspend fun setChannel(id: Long, channelId: Long) = update(id) { it.channelId = channelId }

    suspend fun deleteTicket(id: Long) = dbContext.doTransaction {
        TicketEntity.findById(id)?.delete()
    }

    suspend fun findTicket(id: Long, guildId: Long): Ticket? = dbContext.doTransaction {
        TicketEntity.findById(id)?.takeIf { it.guildId == guildId }?.toDto()
    }

    suspend fun findByChannel(channelId: Long): Ticket? = dbContext.doTransaction {
        TicketEntity.find { Tickets.channelId eq channelId }.firstOrNull()?.toDto()
    }

    suspend fun findOpen(panelId: Long, openerId: Long): List<Ticket> = dbContext.doTransaction {
        TicketEntity.find {
            (Tickets.panelId eq panelId) and (Tickets.openerId eq openerId) and Tickets.closedAt.isNull()
        }.map { it.toDto() }
    }

    /** Added: open tickets in threads below the channel [parentId], for the archive. */
    suspend fun findOpenThreads(parentId: Long): List<Ticket> = dbContext.doTransaction {
        // Tickets with an own channel also store the channel of their panel, but do not depend on it.
        TicketEntity.find {
            (Tickets.parentId eq parentId) and (Tickets.mode eq TicketMode.THREAD.ordinal) and Tickets.closedAt.isNull()
        }.map { it.toDto() }
    }

    /** Returns false if the ticket is closed or somebody else was faster. */
    suspend fun claim(id: Long, userId: Long): Boolean = dbContext.doTransaction {
        val row = TicketEntity.findById(id)
        if (row == null || row.closedAt != null || row.handlerId != null) return@doTransaction false
        row.handlerId = userId
        true
    }

    /** Hands the ticket over to [userId], or releases it if null. */
    suspend fun setHandler(id: Long, userId: Long?) = update(id) { it.handlerId = userId }

    /** Returns false if the ticket is closed already. */
    suspend fun close(id: Long, userId: Long, reason: String?): Boolean = dbContext.doTransaction {
        val row = TicketEntity.findById(id)
        if (row == null || row.closedAt != null) return@doTransaction false
        row.closedAt = Instant.now().toEpochMilli()
        row.closedBy = userId
        row.closeReason = reason?.take(MAX_REASON_LENGTH)
        true
    }

    suspend fun reopen(id: Long) = update(id) {
        it.closedAt = null
        it.closedBy = null
        it.closeReason = null
    }

    private suspend fun update(id: Long, change: (TicketEntity) -> Unit) = dbContext.doTransaction {
        TicketEntity.findById(id)?.let(change)
    }

    private fun TicketPanelEntity.apply(panel: Panel) {
        messageId = panel.messageId
        mode = panel.mode.ordinal
        categoryId = panel.categoryId
        teamChannelId = panel.teamChannelId
        teamRoleIds = join(panel.teamRoleIds)
        title = panel.title
        description = panel.description
        buttonLabel = panel.buttonLabel
        welcome = panel.welcome
        questions = panel.questions.joinToString("\n").ifEmpty { null }
    }

    private fun TicketPanelEntity.toDto() = Panel(
        id = id.value,
        guildId = guildId,
        channelId = channelId,
        messageId = messageId,
        mode = TicketMode.entries[mode],
        categoryId = categoryId,
        teamChannelId = teamChannelId,
        teamRoleIds = split(teamRoleIds),
        title = title,
        description = description,
        buttonLabel = buttonLabel,
        welcome = welcome,
        questions = questions.orEmpty().lines().filter { it.isNotBlank() }
    )

    private fun TicketMultiPanelEntity.toDto() = MultiPanel(
        id = id.value,
        guildId = guildId,
        channelId = channelId,
        messageId = messageId,
        title = title,
        description = description,
        dropdown = dropdown,
        panelIds = split(panelIds)
    )

    private fun TicketEntity.toDto() = Ticket(
        id = id.value,
        guildId = guildId,
        panelTitle = panelTitle,
        teamRoleIds = split(teamRoleIds),
        mode = TicketMode.entries[mode],
        parentId = parentId,
        channelId = channelId,
        openerId = openerId,
        handlerId = handlerId,
        closed = closedAt != null
    )

    companion object {
        const val MAX_REASON_LENGTH = 500

        private fun join(ids: Set<Long>) = ids.joinToString(",")
        private fun split(ids: String) = ids.split(',').mapNotNullTo(linkedSetOf()) { it.toLongOrNull() }
    }
}
