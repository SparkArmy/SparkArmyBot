package de.sparkarmy.jda.interaction

import de.sparkarmy.model.DeletedUser
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.punishment.PunishmentExecutor
import de.sparkarmy.service.punishment.PunishmentService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.components.Button
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.components.annotations.ComponentData
import io.github.freya022.botcommands.api.components.annotations.JDAButtonListener
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.core.annotations.Handler
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.utils.messages.MessageEditData
import java.time.Instant

private const val UNBAN = "Honeypot: unban"

/**
 * Added: the button which takes back a ban of the catch zone, below its log message.
 *
 * Works like `/punishment forgive`, also if the features of the catch zone or the punishments are
 * turned off, as the ban stays in force as well.
 */
@Handler
class HoneypotUnbanButton(
    private val service: PunishmentService,
    private val executor: PunishmentExecutor,
    private val buttons: Buttons
) {

    /** Works after a restart and without a time limit. [logId] is the entry in the moderation log. */
    suspend fun create(guildId: Long, logId: Long): Button = buttons.danger(Texts.of(guildId)["button.unban"]).persistent {
        bindTo(UNBAN, logId)
        noTimeout()
    }

    @JDAButtonListener(UNBAN)
    suspend fun onUnban(
        event: ButtonEvent,
        @ComponentData logId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        val member = event.member ?: return
        suspend fun answer(key: String) {
            event.hook.sendMessage(localizationContext.localizeUser(key)).setEphemeral(true).await()
        }

        event.deferEdit().await()
        // The log message may be in a channel everyone can see.
        if (!member.hasPermission(Permission.BAN_MEMBERS)) return answer("punishment.permission_denied")

        val row = service.find(logId, guild.idLong)
        when {
            row == null || row.targetUserId == DeletedUser.ID -> return answer("punishment.not_found")
            row.revertedAt != null -> return answer("punishment.already_forgiven")
            // Unbanned by hand or replaced by another ban, which must stay in force.
            row.endedAt != null -> return answer("honeypot.unban_over")
        }
        val problem = executor.forgive(guild, member, row, null)
        if (problem != null) return answer(problem.key)

        // The same message without the button.
        val message = LogMessages.of(guild.idLong).catchZoneHit(
            userId = row.targetUserId,
            channelId = row.channelId ?: 0,
            action = ModerationAction.BAN,
            roleId = null,
            durationMinutes = null,
            reason = row.reason,
            executedAt = Instant.ofEpochMilli(row.executedAt),
            unbannedBy = member.idLong
        )
        event.hook.editOriginal(MessageEditData.fromCreateData(message)).useComponentsV2().await()
    }
}
