package de.sparkarmy.service.ticket

import de.sparkarmy.model.ticket.MultiPanelLayout
import de.sparkarmy.model.ticket.TicketColor
import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.ticket.TicketManager.Problem
import de.sparkarmy.service.ticket.TicketService.Panel
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.slot
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.Component
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.section.Section
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageType
import net.dv8tion.jda.api.entities.PermissionOverride
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.concrete.PrivateChannel
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.managers.channel.concrete.ThreadChannelManager
import net.dv8tion.jda.api.requests.RestAction
import net.dv8tion.jda.api.requests.restaction.CacheRestAction
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.requests.restaction.PermissionOverrideAction
import net.dv8tion.jda.api.requests.restaction.ThreadChannelAction
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.restaction.MessageEditAction
import net.dv8tion.jda.api.utils.TimeUtil
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture

/** Added: tickets against a mocked server. */
class TicketManagerTest {

    private val db = testDb()
    private val service = TicketService(db)
    private val manager = TicketManager(service, PersistenceService(db), LoggingService(db), LogMessageSender())

    private fun <T> done(value: T): CompletableFuture<T> = CompletableFuture.completedFuture(value)

    private fun sendAction(works: Boolean = true) = mockk<MessageCreateAction> {
        every { setAllowedMentions(any()) } returns this
        every { mentionUsers(*longArrayOf(OPENER)) } returns this
        every { mentionRoles(*anyLongVararg()) } returns this
        every { submit(true) } returns
            if (works) done(mockk<Message>()) else CompletableFuture.failedFuture(IllegalStateException("rejected"))
    }

    private fun restAction() = mockk<RestAction<Void>> { every { submit(true) } returns CompletableFuture.completedFuture(null) }

    private val threadManager = mockk<ThreadChannelManager> {
        every { setLocked(any()) } returns this
        every { setArchived(any()) } returns this
        every { submit(true) } returns CompletableFuture.completedFuture(null)
    }
    private val thread = mockk<ThreadChannel> {
        val add = restAction()
        val deleted = mockk<AuditableRestAction<Void>> { every { submit(true) } returns CompletableFuture.completedFuture(null) }
        val send = sendAction()
        every { idLong } returns TICKET_CHANNEL
        every { addThreadMemberById(any<Long>()) } returns add
        every { sendMessage(any<MessageCreateData>()) } returns send
        every { delete() } returns deleted
        every { this@mockk.manager } returns threadManager
    }
    private val panelChannel = mockk<TextChannel> {
        val create = mockk<ThreadChannelAction> {
            every { setInvitable(false) } returns this
            every { setAutoArchiveDuration(any()) } returns this
            every { submit(true) } returns done(thread)
        }
        every { createThreadChannel(any(), true) } returns create
    }
    private val teamRole = mockk<Role> {
        every { idLong } returns TEAM_ROLE
        every { isMentionable } returns true
        every { hasPermission(panelChannel, Permission.VIEW_CHANNEL) } returns true
    }
    private val guild = mockk<Guild> {
        every { idLong } returns GUILD
        every { selfMember.idLong } returns SELF
        every { selfMember.hasPermission(panelChannel, *anyVararg<Permission>()) } returns true
        every { getTextChannelById(PANEL_CHANNEL) } returns panelChannel
        every { getRoleById(TEAM_ROLE) } returns teamRole
        every { hint(GuildMessageChannel::class); getChannelById(GuildMessageChannel::class.java, TICKET_CHANNEL) } returns thread
    }
    private val buttons = object : TicketManager.Buttons {
        override suspend fun ticket(ticketId: Long, texts: Texts): List<ActionRowChildComponent> = listOf(Button.primary("a", "a"))
        override suspend fun join(ticketId: Long, texts: Texts): ActionRowChildComponent = Button.primary("b", "b")
        override suspend fun rating(ticketId: Long): List<ActionRowChildComponent> = listOf(Button.primary("c", "c"))
    }

    private fun member(id: Long, vararg roles: Role) = mockk<Member> {
        every { idLong } returns id
        every { user.name } returns "user$id"
        every { this@mockk.roles } returns roles.toList()
        every { hasPermission(Permission.ADMINISTRATOR) } returns false
        every { hasPermission(panelChannel, Permission.MESSAGE_SEND_IN_THREADS) } returns true
    }

    private val opener = member(OPENER)
    private val supporter = member(SUPPORTER, teamRole)

    private suspend fun panel(mode: TicketMode = TicketMode.THREAD) = service.savePanel(
        Panel(
            guildId = GUILD, channelId = PANEL_CHANNEL, mode = mode, teamRoleIds = setOf(TEAM_ROLE),
            title = "Support", description = "text", buttonLabel = "open"
        )
    )

    /** A stored ticket which is held in [thread], or in whatever the server returns for its channel. */
    private suspend fun ticket(mode: TicketMode = TicketMode.THREAD): TicketService.Ticket {
        val id = service.createTicket(panel(mode), OPENER).id
        service.setChannel(id, TICKET_CHANNEL)
        return reload(id)
    }

    private suspend fun reload(id: Long) = service.findTicket(id, GUILD)!!

    @Test
    fun `opens a private thread, but only one per user and panel`() = runBlocking<Unit> {
        val panel = panel()
        val first = manager.open(guild, panel, opener, listOf("Who?" to "me"), buttons)
        assertNull(first.problem)
        assertEquals(TICKET_CHANNEL, first.channelId)
        verify { thread.addThreadMemberById(OPENER) }
        // Greeting and answers.
        verify(exactly = 2) { thread.sendMessage(any<MessageCreateData>()) }

        val second = manager.open(guild, panel, opener, emptyList(), buttons)
        assertEquals(TicketManager.OpenResult(Problem.ALREADY_OPEN, TICKET_CHANNEL), second)
    }

    @Test
    fun `a ticket which cannot be set up leaves nothing behind`() = runBlocking<Unit> {
        val broken = sendAction(works = false)
        every { thread.sendMessage(any<MessageCreateData>()) } returns broken
        val panel = panel()
        assertEquals(Problem.FAILED, manager.open(guild, panel, opener, emptyList(), buttons).problem)
        assertEquals(0, service.findOpen(panel.id, OPENER).size)
        verify { thread.delete() }
    }

    @Test
    fun `tells why threads would not work`() = runBlocking<Unit> {
        val panel = panel()
        assertNull(manager.checkPanel(guild, panel))
        every { teamRole.isMentionable } returns false
        every { guild.selfMember.hasPermission(panelChannel, Permission.MESSAGE_MENTION_EVERYONE) } returns false
        assertEquals(Problem.ROLES_NOT_MENTIONABLE, manager.checkPanel(guild, panel))
        every { teamRole.hasPermission(panelChannel, Permission.VIEW_CHANNEL) } returns false
        assertEquals(Problem.ROLES_NOT_MENTIONABLE, manager.checkPanel(guild, panel))
    }

    @Test
    fun `a team role which does not see the channel is only a hint`() = runBlocking<Unit> {
        val panel = panel()
        assertEquals(emptyList<Role>(), manager.rolesWithoutAccess(guild, panel))
        every { teamRole.hasPermission(panelChannel, Permission.VIEW_CHANNEL) } returns false
        assertEquals(listOf(teamRole), manager.rolesWithoutAccess(guild, panel))
        // Own channels give the team access themselves.
        assertEquals(emptyList<Role>(), manager.rolesWithoutAccess(guild, panel.copy(mode = TicketMode.CHANNEL)))
        assertNull(manager.checkPanel(guild, panel))
        assertNull(manager.open(guild, panel, opener, emptyList(), buttons).problem)
    }

    @Test
    fun `only the team can claim, assign and reopen`() = runBlocking<Unit> {
        val ticket = ticket()
        assertEquals(Problem.NOT_TEAM, manager.claim(guild, ticket, opener))
        assertEquals(Problem.NOT_TEAM, manager.assign(guild, ticket, opener, supporter))
        assertEquals(Problem.TARGET_NOT_TEAM, manager.assign(guild, ticket, supporter, opener))
        assertEquals(Problem.NOT_TEAM, manager.reopen(guild, ticket, opener))
        assertNull(manager.claim(guild, ticket, supporter))
        assertEquals(SUPPORTER, reload(ticket.id).handlerId)
    }

    @Test
    fun `closing locks and archives the thread, reopening undoes both`() = runBlocking<Unit> {
        val ticket = ticket()
        assertEquals(Problem.NOT_TEAM, manager.close(guild, ticket, member(99L), null))
        assertNull(manager.close(guild, ticket, supporter, "done"))
        assertTrue(manager.lock(guild, ticket))
        assertTrue(reload(ticket.id).closed)

        assertNull(manager.reopen(guild, reload(ticket.id), supporter))
        assertFalse(reload(ticket.id).closed)
        verifyOrder {
            threadManager.setLocked(true)
            threadManager.setArchived(true)
            threadManager.setArchived(false)
            threadManager.setLocked(false)
        }
    }

    @Test
    fun `the opener can only close the ticket if the team asked`() = runBlocking<Unit> {
        val ticket = ticket()
        assertEquals(Problem.NOT_TEAM, manager.close(guild, ticket, opener, null))
        assertEquals(Problem.NOT_TEAM, manager.close(guild, ticket, member(99L), null, requested = true))
        assertFalse(reload(ticket.id).closed)
        assertNull(manager.close(guild, ticket, opener, null, requested = true))
        assertTrue(reload(ticket.id).closed)
    }

    @Test
    fun `in a claimed channel the rest of the team can only read`() = runBlocking<Unit> {
        fun action() = mockk<PermissionOverrideAction> {
            every { grant(*anyVararg<Permission>()) } returns this
            every { grant(any<Collection<Permission>>()) } returns this
            every { deny(*anyVararg<Permission>()) } returns this
            every { submit(true) } returns done(mockk())
        }
        val teamAccess = action()
        val openerAccess = action()
        val handlerAccess = action()
        fun override(id: Long, isMember: Boolean, action: PermissionOverrideAction) = mockk<PermissionOverride> {
            every { idLong } returns id
            every { isMemberOverride } returns isMember
            every { this@mockk.manager } returns action
        }
        val teamOverride = override(TEAM_ROLE, false, teamAccess)
        val openerOverride = override(OPENER, true, openerAccess)
        val send = sendAction()
        val channel = mockk<TextChannel> {
            every { guild } returns this@TicketManagerTest.guild
            every { permissionOverrides } returns listOf(teamOverride, openerOverride)
            every { memberPermissionOverrides } returns listOf(openerOverride)
            every { upsertPermissionOverride(supporter) } returns handlerAccess
            every { sendMessage(any<MessageCreateData>()) } returns send
        }
        every { hint(GuildMessageChannel::class); guild.getChannelById(GuildMessageChannel::class.java, TICKET_CHANNEL) } returns channel

        val ticket = ticket(TicketMode.CHANNEL)
        assertNull(manager.claim(guild, ticket, supporter))
        verify { teamAccess.deny(Permission.MESSAGE_SEND) }
        verify { openerAccess.grant(Permission.MESSAGE_SEND) }
        verify { handlerAccess.grant(any<Collection<Permission>>()) }

        assertNull(manager.release(guild, reload(ticket.id), supporter))
        verify { teamAccess.grant(Permission.MESSAGE_SEND) }

        // Closed: nobody but the bot.
        assertTrue(manager.lock(guild, reload(ticket.id)))
        verify { openerAccess.deny(Permission.MESSAGE_SEND) }
    }

    // Added: options of panels.

    private suspend fun panelWith(options: TicketService.Options) = service.savePanel(panel().copy(options = options))

    @Test
    fun `options are stored`() = runBlocking<Unit> {
        val options = TicketService.Options(
            TicketColor.RED, "🎫", 3, setOf(1L, 2L), setOf(3L), true, 5, true, "Mo 9-17", "Europe/London", true, "help-{number}"
        )
        val panel = panelWith(options)
        assertEquals(options, service.findPanel(panel.id, GUILD)!!.options)
        assertEquals(TicketService.Options(), service.findPanel(panel().id, GUILD)!!.options)
    }

    @Test
    fun `tickets are named by the scheme of the panel`() = runBlocking<Unit> {
        val panel = panel()
        fun name(scheme: String?, title: String = "Support") =
            TicketManager.channelName(panel.copy(title = title, options = TicketService.Options(nameScheme = scheme)), 42)
        assertEquals("ticket-42", name(null))
        assertEquals("Support 42", name("{panel} {number}"))
        // The title is shortened and not searched for placeholders.
        assertEquals("a".repeat(97) + "-42", name("{panel}-{number}", "a".repeat(100)))
        assertEquals("{number}-42", name("{panel}-{number}", "{number}"))

        for (valid in listOf("help-{number}", "{panel} {number}")) assertTrue(TicketManager.isNameScheme(valid), valid)
        for (invalid in listOf("help", "{user}-{number}", "{number}" + "a".repeat(90))) {
            assertFalse(TicketManager.isNameScheme(invalid), invalid)
        }

        manager.open(guild, panelWith(TicketService.Options(nameScheme = "help-{number}")), opener, emptyList(), buttons)
        verify { panelChannel.createThreadChannel(match { it.matches(Regex("help-\\d+")) }, true) }
    }

    @Test
    fun `panels show their color and image`() = runBlocking<Unit> {
        val image = "https://example.org/a.png"
        val panel = service.savePanel(panel().copy(accentColor = 0x123456, imageUrl = image))
        assertEquals(panel, service.findPanel(panel.id, GUILD))
        val multi = service.saveMultiPanel(multi(panel).copy(accentColor = 0, imageUrl = image))
        assertEquals(multi, service.findMultiPanel(multi.id, GUILD))

        val button = Button.primary("a", "a")
        TicketMessages.panel(panel, button).toData().toString().let {
            assertTrue(image in it && "\"accent_color\":${0x123456}" in it, it)
        }
        TicketMessages.multiPanel(multi, listOf(panel), listOf(listOf(button))).toData().toString().let {
            assertTrue(image in it && "\"accent_color\":0" in it, it)
        }
        val plain = TicketMessages.panel(panel(), button).toData().toString()
        assertTrue("\"accent_color\":${0x3498DB}" in plain && "https" !in plain, plain)
    }

    @Test
    fun `the panel limits the open tickets per person`() = runBlocking<Unit> {
        val panel = panelWith(TicketService.Options(maxOpen = 2))
        repeat(2) { assertNull(manager.open(guild, panel, opener, emptyList(), buttons).problem) }
        assertEquals(Problem.LIMIT_REACHED, manager.open(guild, panel, opener, emptyList(), buttons).problem)
    }

    @Test
    fun `blocked roles take precedence over allowed ones`() = runBlocking<Unit> {
        val other = mockk<Role> { every { idLong } returns 77L }
        val panel = panelWith(TicketService.Options(allowedRoleIds = setOf(TEAM_ROLE), deniedRoleIds = setOf(77L)))
        assertEquals(Problem.ROLE_NOT_ALLOWED, manager.checkOpener(panel, opener)?.problem)
        assertNull(manager.checkOpener(panel, supporter))
        assertEquals(Problem.ROLE_NOT_ALLOWED, manager.checkOpener(panel, member(5L, teamRole, other))?.problem)
        assertEquals(Problem.ROLE_NOT_ALLOWED, manager.open(guild, panel, opener, emptyList(), buttons).problem)
        assertTrue(service.findOpen(panel.id, OPENER).isEmpty())
    }

    @Test
    fun `outside of the support hours there is a notice or no ticket`() = runBlocking<Unit> {
        // Sunday noon in Berlin.
        manager.now = { Instant.parse("2027-01-03T11:00:00Z") }
        val options = TicketService.Options(supportHours = "Mo-Fr 9-17")
        assertNull(manager.open(guild, panelWith(options), opener, emptyList(), buttons).problem)
        // Greeting and notice.
        verify(exactly = 2) { thread.sendMessage(any<MessageCreateData>()) }

        val blocked = manager.open(guild, panelWith(options.copy(blockOutsideHours = true)), opener, emptyList(), buttons)
        assertEquals(Problem.OUTSIDE_HOURS, blocked.problem)
        assertEquals(Instant.parse("2027-01-04T08:00:00Z").epochSecond, blocked.opensAt)
    }

    @Test
    fun `a ticket can quote a message`() = runBlocking<Unit> {
        val sent = mutableListOf<MessageCreateData>()
        val action = sendAction()
        every { thread.sendMessage(capture(sent)) } returns action
        val source = TicketManager.Source(99L, "https://discord.com/x", "one\n" + "b".repeat(4000), listOf("[a.png](https://cdn/a)"))
        assertNull(manager.open(guild, panel(), opener, emptyList(), buttons, source).problem)
        val json = sent[1].toData().toString()
        assertTrue("<@99>" in json && "> one" in json && "a.png" in json)
    }

    private fun message(author: Long, bot: Boolean = false) = mockk<Message> {
        every { this@mockk.author.isBot } returns bot
        every { this@mockk.author.idLong } returns author
        every { isWebhookMessage } returns false
        every { type } returns MessageType.DEFAULT
    }

    /** The newest message comes first. */
    private fun history(latestId: Long, vararg messages: Message) {
        every { thread.latestMessageIdLong } returns latestId
        val past = mockk<RestAction<List<Message>>> { every { submit(true) } returns done(messages.toList()) }
        every { thread.history.retrievePast(any()) } returns past
    }

    @Test
    fun `warns only if the team waits for the opener, then closes`() = runBlocking<Unit> {
        val start = Instant.parse("2027-01-01T00:00:00Z")
        fun id(time: Instant) = TimeUtil.getDiscordTimestamp(time.toEpochMilli())
        val panel = panelWith(TicketService.Options(closeAfterDays = 3))
        val id = service.createTicket(panel, OPENER).id
        service.setChannel(id, TICKET_CHANNEL)
        assertEquals(listOf(id), service.findOpenWithTimeLimit().map { it.first.id })
        suspend fun check() = manager.closeIfInactive(guild, reload(id), panel)

        // The bot wrote last, before that the opener.
        history(id(start), message(SELF, bot = true), message(OPENER), message(SUPPORTER))
        manager.now = { start + Duration.ofDays(20) }
        assertFalse(check())
        assertNull(reload(id).warningMessageId)

        history(id(start), message(SELF, bot = true), message(SUPPORTER), message(OPENER))
        manager.now = { start + Duration.ofDays(2) }
        assertFalse(check())
        assertNull(reload(id).warningMessageId)

        val warnedAt = start + Duration.ofDays(3)
        val warning = mockk<Message> { every { idLong } returns id(warnedAt) }
        val send = sendAction()
        every { send.submit(true) } returns done(warning)
        every { thread.sendMessage(any<MessageCreateData>()) } returns send
        manager.now = { warnedAt }
        assertFalse(check())
        assertEquals(id(warnedAt), reload(id).warningMessageId)

        // An answer after the warning keeps it open.
        history(id(warnedAt) + 1, message(OPENER))
        manager.now = { warnedAt + Duration.ofDays(10) }
        assertFalse(check())

        history(id(warnedAt))
        manager.now = { warnedAt + Duration.ofHours(23) }
        assertFalse(check())
        manager.now = { warnedAt + Duration.ofHours(24) }
        assertTrue(check())
        assertTrue(reload(id).closed)
        verify { threadManager.setLocked(true) }
    }

    @Test
    fun `a closed ticket can be rated once, and again after it was reopened`() = runBlocking<Unit> {
        val ticket = ticket()
        assertFalse(service.rate(ticket.id, 5))
        assertTrue(manager.closeAutomatically(guild, ticket, "x"))
        assertFalse(manager.closeAutomatically(guild, ticket, "x"))
        assertTrue(service.rate(ticket.id, 4))
        assertFalse(service.rate(ticket.id, 1))
        assertEquals(listOf(4), service.ratings(ticket.panelId!!))

        assertNull(manager.reopen(guild, reload(ticket.id), supporter))
        assertTrue(service.ratings(ticket.panelId).isEmpty())
    }

    @Test
    fun `asks for a rating only if the panel wants it`() = runBlocking<Unit> {
        manager.askForRating(guild, ticket(), buttons)
        verify(exactly = 0) { guild.jda }

        val dm = mockk<PrivateChannel>()
        val send = sendAction()
        every { dm.sendMessage(any<MessageCreateData>()) } returns send
        val openDm = mockk<CacheRestAction<PrivateChannel>> { every { submit(true) } returns done(dm) }
        val user = mockk<User> { every { openPrivateChannel() } returns openDm }
        val retrieve = mockk<CacheRestAction<User>> { every { submit(true) } returns done(user) }
        every { guild.name } returns "Server"
        every { guild.jda.retrieveUserById(OPENER) } returns retrieve
        manager.askForRating(guild, service.createTicket(panelWith(TicketService.Options(rating = true)), OPENER), buttons)
        verify(exactly = 1) { dm.sendMessage(any<MessageCreateData>()) }
    }

    // Added: multi panels.

    private fun postedMessage(id: Long) {
        val sent = mockk<Message> { every { idLong } returns id }
        val action = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns done(sent)
        }
        every { panelChannel.sendMessage(any<MessageCreateData>()) } returns action
    }

    private fun multi(vararg panels: Panel) = TicketService.MultiPanel(
        guildId = GUILD, channelId = PANEL_CHANNEL, title = "Help", description = "text",
        panelIds = panels.mapTo(linkedSetOf()) { it.id }
    )

    @Test
    fun `a multi panel tells what each panel is for`() = runBlocking<Unit> {
        val support = panel().copy(title = "Support", description = "Help with **problems**\nof any kind", options = TicketService.Options(emoji = "🎫"))
        val report = panel().copy(title = "Report", description = "Tell us about somebody")
        val button = Button.primary("a", "a")
        TicketMessages.multiPanel(multi(support, report), listOf(support, report), listOf(listOf(button))).toData().toString().let {
            assertTrue("**🎫 Support**\\nHelp with **problems**" in it && "**Report**\\nTell us about somebody" in it, it)
        }
        assertEquals("Help with problems of any kind", TicketMessages.optionDescription(support))
        assertEquals(100, TicketMessages.optionDescription(report.copy(description = "a".repeat(300)))!!.length)

        // Only the long one is shortened.
        val long = report.copy(description = "a".repeat(2000))
        val list = TicketMessages.panelList(listOf(support, long), 500)!!
        assertTrue(list.length in 490..500 && support.description in list && list.endsWith("a…"), list)
        // Without space, only the titles are left, then nothing.
        assertEquals("**Report**\n\n**Report**", TicketMessages.panelList(listOf(long, long), 40))
        assertNull(TicketMessages.panelList(listOf(long, long), 10))

        // The largest possible message is still accepted.
        val largest = List(25) { long.copy(title = "t".repeat(100)) }
        val full = multi(support).copy(title = "t".repeat(100), description = "d".repeat(2000), imageUrl = "https://example.org/a.png")
        TicketMessages.multiPanel(full, largest, List(5) { row -> List(5) { Button.primary("$row-$it", "a") } })
        TicketMessages.multiPanel(full, largest.take(3), listOf(listOf(button)))
    }

    @Test
    fun `the buttons of a multi panel can be next to the texts`() = runBlocking<Unit> {
        val panel = panel()
        val stored = service.saveMultiPanel(multi(panel).copy(layout = MultiPanelLayout.BESIDE))
        assertEquals(MultiPanelLayout.BESIDE, service.findMultiPanel(stored.id, GUILD)!!.layout)

        val small = TicketMessages.multiPanel(stored, listOf(panel, panel), emptyList(), List(2) { Button.primary("b$it", "open") })
        val sections = small.components.single().asContainer().components.filterIsInstance<Section>()
        assertEquals(listOf("b0", "b1"), sections.map { it.accessory.asButton().customId })
        assertTrue("**Support**\\ntext" in small.toData().toString())

        // The largest possible message, which must not exceed the limits of Discord.
        val emoji = TicketService.Options(emoji = "<a:${"e".repeat(32)}:1234567890123456789>")
        val largest = List(TicketMessages.MAX_BESIDE) {
            panel.copy(title = "t".repeat(100), description = "a".repeat(2000), options = emoji)
        }
        val full = stored.copy(title = "t".repeat(100), description = "d".repeat(2000), imageUrl = "https://example.org/a.png")
        val message = TicketMessages.multiPanel(full, largest, emptyList(), largest.indices.map { Button.primary("b$it", "open") })
        assertEquals(40, message.componentTree.findAll(Component::class.java).size)
        assertTrue(message.componentTree.findAll(TextDisplay::class.java).sumOf { it.content.length } <= 4000)
    }

    @Test
    fun `the texts of a multi panel can be side by side`() = runBlocking<Unit> {
        val panel = panel().copy(options = TicketService.Options(emoji = "🎫"))
        val multi = multi(panel).copy(layout = MultiPanelLayout.COLUMNS, accentColor = 0x123456, imageUrl = "https://example.org/a.png")
        val rows = List(5) { row -> List(5) { Button.primary("$row-$it", "a") } }
        val message = TicketMessages.multiPanel(multi, listOf(panel, panel), rows.take(1))
        assertFalse(message.isUsingComponentsV2)
        val embed = message.embeds.single()
        assertEquals(listOf("🎫 Support" to "text", "🎫 Support" to "text"), embed.fields.map { it.name to it.value })
        assertTrue(embed.fields.all { it.isInline })
        assertEquals(0x123456, embed.toData().getInt("color"))
        assertEquals("https://example.org/a.png", embed.image!!.url)

        // The largest possible message, which must not exceed the limits of Discord.
        val emoji = TicketService.Options(emoji = "<a:${"e".repeat(32)}:1234567890123456789>")
        val full = multi.copy(title = "t".repeat(100), description = "d".repeat(2000), imageUrl = "https://example.org/" + "a".repeat(2020))
        for (count in listOf(2, 10, 25)) {
            val largest = List(count) { panel.copy(title = "t".repeat(100), description = "a".repeat(2000), options = emoji) }
            val fields = TicketMessages.multiPanel(full, largest, rows).embeds.single().also { assertTrue(it.isSendable) }.fields
            assertEquals(count, fields.size)
        }
    }

    @Test
    fun `a multi panel is posted again if its kind of message changes`() = runBlocking<Unit> {
        postedMessage(61L)
        val refused = mockk<MessageEditAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns CompletableFuture.failedFuture(
                mockk<ErrorResponseException>(relaxed = true) { every { errorResponse } returns ErrorResponse.INVALID_FORM_BODY }
            )
        }
        every { panelChannel.editMessageById(60L, any<MessageEditData>()) } returns refused
        val deletion = mockk<AuditableRestAction<Void>> { every { submit(true) } returns CompletableFuture.completedFuture(null) }
        every { panelChannel.deleteMessageById(60L) } returns deletion
        val panel = panel()
        val rows = listOf(listOf(Button.primary("a", "a")))

        // With the same kind, something else is wrong and the message stays.
        val stored = service.saveMultiPanel(multi(panel).copy(messageId = 60L))
        assertFalse(manager.publishMultiPanel(guild, stored, listOf(panel), rows))
        verify(exactly = 0) { panelChannel.deleteMessageById(any<Long>()) }

        assertTrue(manager.publishMultiPanel(guild, stored.copy(layout = MultiPanelLayout.COLUMNS), listOf(panel), rows))
        assertEquals(61L, service.findMultiPanel(stored.id, GUILD)!!.messageId)
        verify(exactly = 1) { panelChannel.deleteMessageById(60L) }
    }

    @Test
    fun `a multi panel is posted once, then changed`() = runBlocking<Unit> {
        postedMessage(50L)
        val edited = slot<MessageEditData>()
        val edit = mockk<MessageEditAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns done(mockk())
        }
        every { panelChannel.editMessageById(50L, capture(edited)) } returns edit
        val saved = service.saveMultiPanel(multi(panel(), panel()))
        val rows = List(7) { Button.primary("id$it", "label$it") }.chunked(5)

        assertTrue(manager.publishMultiPanel(guild, saved, emptyList(), rows))
        val stored = service.findMultiPanel(saved.id, GUILD)!!
        assertEquals(saved.copy(messageId = 50L), stored)
        assertNull(service.findMultiPanel(saved.id, GUILD + 1))

        assertTrue(manager.publishMultiPanel(guild, stored.copy(title = "New"), emptyList(), rows))
        verify(exactly = 1) { panelChannel.sendMessage(any<MessageCreateData>()) }
        val json = edited.captured.toData().toString()
        assertTrue("New" in json && "label0" in json && "label6" in json)
    }

    @Test
    fun `panels of a multi panel lose their message and do not get it back by editing`() = runBlocking<Unit> {
        postedMessage(51L)
        val deletion = mockk<AuditableRestAction<Void>> { every { submit(true) } returns CompletableFuture.completedFuture(null) }
        every { panelChannel.deleteMessageById(any<Long>()) } returns deletion
        val button = Button.primary("a", "a")
        val panel = panel()
        assertTrue(manager.publishPanel(guild, panel, button))
        val multi = service.saveMultiPanel(multi(panel, panel()))

        manager.hidePanel(guild, service.findPanel(panel.id, GUILD)!!)
        verify(exactly = 1) { panelChannel.deleteMessageById(51L) }
        assertTrue(manager.publishPanel(guild, service.findPanel(panel.id, GUILD)!!, button))
        // Deleted by hand while the modal was open.
        val unknown = mockk<ErrorResponseException> { every { errorResponse } returns ErrorResponse.UNKNOWN_MESSAGE }
        val edit = mockk<MessageEditAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns CompletableFuture.failedFuture(unknown)
        }
        every { panelChannel.editMessageById(51L, any<MessageEditData>()) } returns edit
        assertTrue(manager.publishPanel(guild, panel.copy(messageId = 51L), button))
        verify(exactly = 1) { panelChannel.sendMessage(any<MessageCreateData>()) }
        assertNull(service.findPanel(panel.id, GUILD)!!.messageId)

        // Without the multi panel nobody could open tickets any more.
        manager.deleteMultiPanel(guild, multi)
        assertTrue(manager.publishPanel(guild, service.findPanel(panel.id, GUILD)!!, button))
        verify(exactly = 2) { panelChannel.sendMessage(any<MessageCreateData>()) }
    }

    @Test
    fun `equal button labels are replaced by the titles`() = runBlocking<Unit> {
        val panel = panel()
        val labels = TicketMessages.buttonLabels(
            listOf(panel.copy(title = "A"), panel.copy(title = "B".repeat(100), buttonLabel = "OPEN"), panel.copy(buttonLabel = "Report"))
        )
        assertEquals(listOf("A", "B".repeat(80), "Report"), labels)
    }

    private companion object {
        const val GUILD = 1L
        const val PANEL_CHANNEL = 2L
        const val TICKET_CHANNEL = 3L
        const val TEAM_ROLE = 4L
        const val SELF = 5L
        const val OPENER = 10L
        const val SUPPORTER = 20L
    }
}
