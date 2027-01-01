package de.sparkarmy.jda.interaction.slash.feedback

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.feedback.FeedbackCategory
import de.sparkarmy.model.feedback.FeedbackStatus
import de.sparkarmy.service.feedback.FeedbackManager
import de.sparkarmy.service.feedback.FeedbackManager.Problem
import de.sparkarmy.service.feedback.FeedbackMessages
import de.sparkarmy.service.feedback.FeedbackService
import de.sparkarmy.service.feedback.FeedbackService.Feedback
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.persistence.PersistenceService
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.components.annotations.ComponentData
import io.github.freya022.botcommands.api.components.annotations.JDAButtonListener
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.modals.ModalEvent
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.annotations.ModalData
import io.github.freya022.botcommands.api.modals.annotations.ModalHandler
import io.github.freya022.botcommands.api.modals.annotations.ModalInput
import io.github.freya022.botcommands.api.modals.create
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

private const val CREATE = "Feedback: create"
private const val VOTE_FOR = "Feedback: vote for"
private const val VOTE_AGAINST = "Feedback: vote against"
private const val STATUS = "Feedback: status"

/**
 * Command: /feedback
 *
 * Added: members give feedback, others vote on it and the team sets its status.
 */
@Command
@BService
class FeedbackCommand(
    private val service: FeedbackService,
    private val feedbackManager: FeedbackManager,
    private val persistenceService: PersistenceService,
    private val buttons: Buttons,
    private val modals: Modals
) : GuildApplicationCommandProvider {

    // One change of a message at a time, otherwise an older count could overwrite a newer one.
    private val updateMutexes = Array(16) { Mutex() }

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.FEEDBACK) != true) return

        manager.slashCommand("feedback", function = ::feedback) {
            description = "Gives feedback others can vote on"
            option("category") {
                description = "What your feedback is about"
                usePredefinedChoices = true
            }
            customOption("localizationContext")
        }
    }

    suspend fun feedback(
        event: GuildSlashEvent,
        category: FeedbackCategory,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        // Before anything is typed in vain.
        val problem = when {
            service.findTarget(event.guild.idLong, category) == null -> Problem.NO_CHANNEL
            service.isOnCooldown(event.guild.idLong, event.user.idLong) -> Problem.COOLDOWN
            else -> null
        }
        if (problem != null) {
            event.reply(localizationContext.localizeUser(problem.key)).setEphemeral(true).queue()
            return
        }
        val modal = modals.create("Feedback: ${category.displayName}") {
            label(localizationContext.localizeUser("feedback.title_label")) {
                child = TextInput("title", TextInputStyle.SHORT, isRequired = true) {
                    maxLength = FeedbackService.MAX_TITLE_LENGTH
                }
            }
            label(localizationContext.localizeUser("feedback.text_label")) {
                child = TextInput("text", TextInputStyle.PARAGRAPH, isRequired = true) {
                    maxLength = FeedbackService.MAX_TEXT_LENGTH
                }
            }
            bindTo(CREATE, category)
        }
        event.replyModal(modal).queue()
    }

    @ModalHandler(CREATE)
    suspend fun onCreate(
        event: ModalEvent,
        @ModalData category: FeedbackCategory,
        @ModalInput("title") title: String,
        @ModalInput("text") text: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        // Fields may contain only spaces, which Discord does not accept in messages.
        if (title.isBlank() || text.isBlank()) return answer(hook, localizationContext, "feedback.empty")
        val guild = event.guild ?: return
        val result = feedbackManager.submit(
            guild, category, event.member ?: return, title.trim(), text.trim()
        ) { feedbackButtons(it, Texts.of(guild.idLong)) }
        if (result.problem != null) answer(hook, localizationContext, result.problem.key)
        else answer(hook, localizationContext, "feedback.created", "link" to result.url.orEmpty())
    }

    /** They work after a restart. */
    private suspend fun feedbackButtons(id: Long, texts: Texts): List<ActionRowChildComponent> = listOf(
        buttons.success("👍 ${texts["button.vote_for"]}").persistent { bindTo(VOTE_FOR, id); noTimeout() },
        buttons.danger("👎 ${texts["button.vote_against"]}").persistent { bindTo(VOTE_AGAINST, id); noTimeout() },
        buttons.secondary(texts["field.status"]).persistent { bindTo(STATUS, id); noTimeout() }
    )

    @JDAButtonListener(VOTE_FOR)
    suspend fun onVoteFor(
        event: ButtonEvent,
        @ComponentData feedbackId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = vote(event, feedbackId, inFavor = true, localizationContext)

    @JDAButtonListener(VOTE_AGAINST)
    suspend fun onVoteAgainst(
        event: ButtonEvent,
        @ComponentData feedbackId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = vote(event, feedbackId, inFavor = false, localizationContext)

    private suspend fun vote(event: ButtonEvent, id: Long, inFavor: Boolean, ctx: AppLocalizationContext) {
        event.deferEdit().await()
        val guild = event.guild ?: return
        if (service.find(id, guild.idLong) == null) return answer(event.hook, ctx, "feedback.not_found")
        persistenceService.ensureUser(event.user.idLong, event.user.name)
        if (!service.vote(id, event.user.idLong, inFavor)) return answer(event.hook, ctx, "feedback.voting_closed")
        update(event.hook, event.message, id, guild.idLong)
    }

    @JDAButtonListener(STATUS)
    suspend fun onStatusButton(
        event: ButtonEvent,
        @ComponentData feedbackId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val [feedback, problem] = findForTeam(event.member, feedbackId)
        if (feedback == null) {
            event.reply(localizationContext.localizeUser(problem)).setEphemeral(true).queue()
            return
        }
        val menu = StringSelectMenu.create("status")
        val texts = Texts.of(feedback.guildId)
        FeedbackStatus.entries.forEach { menu.addOption(texts["feedback_status.${it.name.lowercase()}"], it.name) }
        menu.setDefaultValues(feedback.status.name)
        val modal = modals.create(localizationContext.localizeUser("feedback.status_title")) {
            label(localizationContext.localizeUser("feedback.status_label"), -1, null, menu.build())
            label(localizationContext.localizeUser("feedback.comment_label")) {
                child = TextInput("comment", TextInputStyle.PARAGRAPH, isRequired = false) {
                    maxLength = FeedbackService.MAX_COMMENT_LENGTH
                    value = feedback.comment
                }
            }
            bindTo(STATUS, feedbackId)
        }
        event.replyModal(modal).queue()
    }

    @ModalHandler(STATUS)
    suspend fun onStatus(
        event: ModalEvent,
        @ModalData feedbackId: Long,
        @ModalInput("status") selected: List<String>,
        @ModalInput("comment") comment: String?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        event.deferEdit().await()
        val guild = event.guild ?: return
        // The role may be gone since the click.
        val [feedback, problem] = findForTeam(event.member, feedbackId)
        if (feedback == null) return answer(event.hook, localizationContext, problem)
        val status = FeedbackStatus.entries.firstOrNull { it.name == selected.firstOrNull() } ?: return
        val answer = comment?.trim()?.ifEmpty { null }
        service.setStatus(feedbackId, status, answer)
        event.message?.let { update(event.hook, it, feedbackId, guild.idLong) }
        feedbackManager.postLog(
            guild, LogMessages.of(guild.idLong).feedbackStatus(feedbackId, status, answer, event.user.idLong, event.message?.jumpUrl)
        )
    }

    /** The feedback, or null and the localization key of what is wrong. */
    private suspend fun findForTeam(member: net.dv8tion.jda.api.entities.Member?, id: Long): Pair<Feedback?, String> {
        val feedback = member?.let { service.find(id, it.guild.idLong) } ?: return null to "feedback.not_found"
        val target = service.findTarget(feedback.guildId, feedback.category)
        return if (FeedbackManager.isTeam(member, target)) feedback to "" else null to "feedback.not_team"
    }

    /** Shows the current votes and status. The buttons are taken over from [message]. */
    private suspend fun update(hook: InteractionHook, message: Message, id: Long, guildId: Long) {
        updateMutexes[(id % updateMutexes.size).toInt()].withLock {
            val feedback = service.find(id, guildId) ?: return
            val existing = message.componentTree.findAll(Button::class.java)
            // The last one is for the status, which can be changed at any time.
            val current = existing.mapIndexed { index, button ->
                button.withDisabled(!feedback.status.undecided && index < existing.lastIndex)
            }
            // Erased in the meantime, so there is no text to show any more.
            val texts = Texts.of(guildId)
            val content = if (feedback.authorId == null) FeedbackMessages.erased(texts)
            else FeedbackMessages.feedback(feedback, current, texts)
            hook.editOriginal(MessageEditData.fromCreateData(content))
                .setAllowedMentions(emptyList<Message.MentionType>())
                .await()
        }
    }

    private suspend fun answer(
        hook: InteractionHook, ctx: AppLocalizationContext, key: String, vararg args: Pair<String, Any>
    ) {
        hook.sendMessage(ctx.localizeUser(key, *args)).setEphemeral(true).await()
    }
}
