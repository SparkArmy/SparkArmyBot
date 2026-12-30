package de.sparkarmy.jda.listener

import de.sparkarmy.service.archive.ArchiveService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent

/** Added: a deleted channel cannot be restored, so nothing about it has to be kept. */
@BService
class ArchiveListener(private val service: ArchiveService) {

    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onChannelDelete(event: ChannelDeleteEvent) {
        if (event.isFromGuild) service.delete(event.channel.idLong)
    }
}
