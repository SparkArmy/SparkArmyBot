package de.sparkarmy.model

/**
 * Added: stands for every user whose data was erased, like Discord's own "Deleted User".
 *
 * All of them share this entry of table_user (created by V0.9.0.0), so nobody can tell them apart.
 */
object DeletedUser {
    /** No real user can have it, as Discord's ids contain the time of their creation. */
    const val ID = 0L

    /** For log messages, which are always German. */
    const val NAME = "Gelöschter Benutzer"
}
