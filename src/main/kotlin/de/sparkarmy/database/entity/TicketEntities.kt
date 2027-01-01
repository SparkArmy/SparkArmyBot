package de.sparkarmy.database.entity

import de.sparkarmy.database.table.TicketMultiPanels
import de.sparkarmy.database.table.TicketPanels
import de.sparkarmy.database.table.Tickets
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

/** Added: a message with a button which opens tickets. */
class TicketPanelEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<TicketPanelEntity>(TicketPanels)

    var guildId by TicketPanels.guildId
    var channelId by TicketPanels.channelId
    var messageId by TicketPanels.messageId
    var mode by TicketPanels.mode
    var categoryId by TicketPanels.categoryId
    var teamChannelId by TicketPanels.teamChannelId
    var teamRoleIds by TicketPanels.teamRoleIds
    var title by TicketPanels.title
    var description by TicketPanels.description
    var buttonLabel by TicketPanels.buttonLabel
    var welcome by TicketPanels.welcome
    var questions by TicketPanels.questions
    var buttonColor by TicketPanels.buttonColor
    var emoji by TicketPanels.emoji
    var maxOpen by TicketPanels.maxOpen
    var allowedRoleIds by TicketPanels.allowedRoleIds
    var deniedRoleIds by TicketPanels.deniedRoleIds
    var closeOnLeave by TicketPanels.closeOnLeave
    var closeAfterDays by TicketPanels.closeAfterDays
    var rating by TicketPanels.rating
    var supportHours by TicketPanels.supportHours
    var timezone by TicketPanels.timezone
    var blockOutsideHours by TicketPanels.blockOutsideHours
    var accentColor by TicketPanels.accentColor
    var imageUrl by TicketPanels.imageUrl
    var nameScheme by TicketPanels.nameScheme
}

/** Added: a message which offers several panels. */
class TicketMultiPanelEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<TicketMultiPanelEntity>(TicketMultiPanels)

    var guildId by TicketMultiPanels.guildId
    var channelId by TicketMultiPanels.channelId
    var messageId by TicketMultiPanels.messageId
    var title by TicketMultiPanels.title
    var description by TicketMultiPanels.description
    var dropdown by TicketMultiPanels.dropdown
    var layout by TicketMultiPanels.layout
    var panelIds by TicketMultiPanels.panelIds
    var accentColor by TicketMultiPanels.accentColor
    var imageUrl by TicketMultiPanels.imageUrl
}

/** Added: a ticket. */
class TicketEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<TicketEntity>(Tickets)

    var guildId by Tickets.guildId
    var panelId by Tickets.panelId
    var panelTitle by Tickets.panelTitle
    var teamRoleIds by Tickets.teamRoleIds
    var mode by Tickets.mode
    var parentId by Tickets.parentId
    var channelId by Tickets.channelId
    var openerId by Tickets.openerId
    var handlerId by Tickets.handlerId
    var openedAt by Tickets.openedAt
    var closedAt by Tickets.closedAt
    var closedBy by Tickets.closedBy
    var closeReason by Tickets.closeReason
    var warningMessageId by Tickets.warningMessageId
    var rating by Tickets.rating
}
