package io.github.gprot42.trupost.providers.imap

/**
 * What one POP3 sync does, worked out from what is on the server and on the phone. Kept apart from the engine so
 * the rules can be tested on their own.
 *
 * A message is either *on the server* (the phone holds its headers and body, and fetches attachments from the
 * server) or *kept* (the phone holds the whole original, so the server copy can go).
 */
internal data class Pop3Plan(
    /** New on the server: fetch the headers only. */
    val fetchHeaders: List<String>,
    /** Fetch whole and keep on the phone: new ones, or ones the phone so far only had the headers of. */
    val fetchWhole: List<String>,
    /** Kept on the phone and still on the server: delete them there now. */
    val removeFromServer: Set<String>,
    /** Gone from the server and not kept here: deleted from another device, so gone here too. */
    val gone: Set<String>,
) {
    companion object {
        fun plan(
            onServer: List<String>,
            /** Unique IDs the phone has headers for, fetching the rest from the server. */
            onPhoneFromServer: Set<String>,
            /** Unique IDs the phone keeps whole. */
            kept: Set<String>,
            /** Of [onPhoneFromServer], the ones in Trash here. */
            trashed: Set<String>,
            removal: Pop3Removal,
            maxNew: Int,
        ): Pop3Plan {
            val server = onServer.toSet()
            val new = onServer.filter { it !in onPhoneFromServer && it !in kept }.takeLast(maxNew)
            val gone = onPhoneFromServer - server
            return when (removal) {
                Pop3Removal.KEEP -> Pop3Plan(new, emptyList(), emptySet(), gone)
                Pop3Removal.AFTER_DOWNLOAD -> {
                    // Everything still only on the server is fetched whole first, including mail from before the switch.
                    val convert = onPhoneFromServer.filter { it in server }
                    Pop3Plan(emptyList(), new + convert, (kept intersect server) + new + convert, gone)
                }
                // Trashed before the setting changed, or a deletion that failed last time: finish the job.
                Pop3Removal.WHEN_DELETED -> Pop3Plan(new, trashed.filter { it in server }, (kept intersect server) + (trashed intersect server), gone)
            }
        }
    }
}
