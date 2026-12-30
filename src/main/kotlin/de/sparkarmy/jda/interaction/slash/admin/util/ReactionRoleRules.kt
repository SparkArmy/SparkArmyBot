package de.sparkarmy.jda.interaction.slash.admin.util

import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.emoji.Emoji

/** Added: what may be entered for a reaction role. */
object ReactionRoleRules {
    /** Limit of Discord for the text of a button. Role names can be longer. */
    const val MAX_LABEL_LENGTH = 80

    /** Short enough for ten roles in one message. */
    const val MAX_ROLE_DESCRIPTION_LENGTH = 100
    const val MAX_EMOJI_LENGTH = 100

    /** Limits of the database. */
    const val MAX_TITLE_LENGTH = 200
    const val MAX_DESCRIPTION_LENGTH = 1000

    /**
     * Those of [roles] which [member] must not offer. The same rules as for giving a role by hand,
     * otherwise a button could be used to get e.g. an administrator role.
     */
    fun forbidden(member: Member, roles: Collection<Role>): List<Role> {
        if (!member.hasPermission(Permission.MANAGE_ROLES)) return roles.toList()
        // The bot has to be able to give the role as well; managed ones belong to bots or boosts.
        return roles.filter {
            it.isPublicRole || it.isManaged || !member.canInteract(it) || !member.guild.selfMember.canInteract(it)
        }
    }

    /** Null if [text] is not exactly one Unicode emoji; Discord would reject the whole message. */
    fun parseEmoji(text: String?): Emoji? {
        val emoji = text?.trim().orEmpty()
        // One visible character, which may consist of several code points, e.g. flags or families.
        if (!ONE_CHARACTER.matches(emoji)) return null
        // Digits, # and * count as emojis in Unicode, but only are with the "keycap" sign.
        val isEmoji = emoji.codePoints().anyMatch { it == KEYCAP || it > ASCII_END && Character.isEmoji(it) }
        return if (isEmoji) Emoji.fromUnicode(emoji) else null
    }

    private val ONE_CHARACTER = Regex("\\X")
    private const val KEYCAP = 0x20E3
    private const val ASCII_END = 0x7F
}
