package de.sparkarmy.service.ticket

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.TicketEntity
import de.sparkarmy.database.entity.TicketMultiPanelEntity
import de.sparkarmy.database.entity.TicketPanelEntity
import de.sparkarmy.database.table.TicketMultiPanels
import de.sparkarmy.database.table.TicketPanels
import de.sparkarmy.database.table.Tickets
import de.sparkarmy.model.ticket.MultiPanelLayout
import de.sparkarmy.model.ticket.TicketColor
import de.sparkarmy.model.ticket.TicketMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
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
        val questions: List<String> = emptyList(),
        /** Added: 0xRRGGBB, null for the default color. */
        val accentColor: Int? = null,
        /** Added: shown below the text. */
        val imageUrl: String? = null,
        // Added: set by /ticket-settings.
        val options: Options = Options()
    )

    /** Added: further settings of a panel, see V0.11.4.0. */
    data class Options(
        val color: TicketColor = TicketColor.BLUE,
        val emoji: String? = null,
        /** Per person. */
        val maxOpen: Int = 1,
        /** Empty for everyone. */
        val allowedRoleIds: Set<Long> = emptySet(),
        /** Takes precedence over [allowedRoleIds]. */
        val deniedRoleIds: Set<Long> = emptySet(),
        val closeOnLeave: Boolean = false,
        /** 0 for never. */
        val closeAfterDays: Int = 0,
        val rating: Boolean = false,
        val supportHours: String? = null,
        val timezone: String = "Europe/Berlin",
        val blockOutsideHours: Boolean = false,
        /** Name of new tickets, see [TicketManager.channelName]. Null for the default. */
        val nameScheme: String? = null
    ) {
        /** Null if there are none. */
        val hours: SupportHours? get() = supportHours?.let { SupportHours.parse(it) }
    }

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
        /** Added: a [dropdown] always uses the list. */
        val layout: MultiPanelLayout = MultiPanelLayout.LIST,
        /** Added: 0xRRGGBB, null for the default color. */
        val accentColor: Int? = null,
        /** Added: shown below the text. */
        val imageUrl: String? = null,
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
        val closed: Boolean,
        /** Added: null once the panel was deleted. */
        val panelId: Long?,
        /** Added: the message which tells the opener that the ticket is closed soon. */
        val warningMessageId: Long?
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
        row.layout = multi.layout.ordinal
        row.accentColor = multi.accentColor
        row.imageUrl = multi.imageUrl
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

    /** Added: open tickets of one person on a server, with their panels. */
    suspend fun findOpenByOpener(guildId: Long, openerId: Long): List<Pair<Ticket, Panel>> = dbContext.doTransaction {
        TicketEntity.find {
            (Tickets.guildId eq guildId) and (Tickets.openerId eq openerId) and Tickets.closedAt.isNull()
        }.mapNotNull { withPanel(it) }
    }

    /** Added: open tickets of all panels which close them after some time, with their panels. */
    suspend fun findOpenWithTimeLimit(): List<Pair<Ticket, Panel>> = dbContext.doTransaction {
        val panelIds = TicketPanelEntity.find { TicketPanels.closeAfterDays greater 0 }.map { it.id.value }
        if (panelIds.isEmpty()) return@doTransaction emptyList()
        TicketEntity.find { (Tickets.panelId inList panelIds) and Tickets.closedAt.isNull() }.mapNotNull { withPanel(it) }
    }

    private fun withPanel(ticket: TicketEntity): Pair<Ticket, Panel>? =
        ticket.panelId?.let { TicketPanelEntity.findById(it) }?.let { ticket.toDto() to it.toDto() }

    suspend fun setWarning(id: Long, messageId: Long?) = update(id) { it.warningMessageId = messageId }

    /** Added: for ratings by DM, where the guild is not known. The caller has to check the opener. */
    suspend fun findForRating(id: Long): Ticket? = dbContext.doTransaction { TicketEntity.findById(id)?.toDto() }

    /** Added: returns false if the ticket was rated already or is open again. */
    suspend fun rate(id: Long, stars: Int): Boolean = dbContext.doTransaction {
        val row = TicketEntity.findById(id)
        if (row == null || row.closedAt == null || row.rating != null) return@doTransaction false
        row.rating = stars
        true
    }

    /** Added: all ratings for the tickets of a panel. */
    suspend fun ratings(panelId: Long): List<Int> = dbContext.doTransaction {
        TicketEntity.find { (Tickets.panelId eq panelId) and Tickets.rating.isNotNull() }.mapNotNull { it.rating }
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

    /** Returns false if the ticket is closed already. Changed: [userId] is null if the bot closes it. */
    suspend fun close(id: Long, userId: Long?, reason: String?): Boolean = dbContext.doTransaction {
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
        // Added: asked for again the next time.
        it.rating = null
        it.warningMessageId = null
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
        val options = panel.options
        buttonColor = options.color.ordinal
        emoji = options.emoji
        maxOpen = options.maxOpen
        allowedRoleIds = join(options.allowedRoleIds)
        deniedRoleIds = join(options.deniedRoleIds)
        closeOnLeave = options.closeOnLeave
        closeAfterDays = options.closeAfterDays
        rating = options.rating
        supportHours = options.supportHours
        timezone = options.timezone
        blockOutsideHours = options.blockOutsideHours
        nameScheme = options.nameScheme
        accentColor = panel.accentColor
        imageUrl = panel.imageUrl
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
        questions = questions.orEmpty().lines().filter { it.isNotBlank() },
        options = Options(
            color = TicketColor.entries[buttonColor],
            emoji = emoji,
            maxOpen = maxOpen,
            allowedRoleIds = split(allowedRoleIds),
            deniedRoleIds = split(deniedRoleIds),
            closeOnLeave = closeOnLeave,
            closeAfterDays = closeAfterDays,
            rating = rating,
            supportHours = supportHours,
            timezone = timezone,
            blockOutsideHours = blockOutsideHours,
            nameScheme = nameScheme
        ),
        accentColor = accentColor,
        imageUrl = imageUrl
    )

    private fun TicketMultiPanelEntity.toDto() = MultiPanel(
        id = id.value,
        guildId = guildId,
        channelId = channelId,
        messageId = messageId,
        title = title,
        description = description,
        dropdown = dropdown,
        layout = MultiPanelLayout.entries[layout],
        accentColor = accentColor,
        imageUrl = imageUrl,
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
        closed = closedAt != null,
        panelId = panelId,
        warningMessageId = warningMessageId
    )

    companion object {
        const val MAX_REASON_LENGTH = 500

        private fun join(ids: Set<Long>) = ids.joinToString(",")
        private fun split(ids: String) = ids.split(',').mapNotNullTo(linkedSetOf()) { it.toLongOrNull() }
    }
}
