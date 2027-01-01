package app.phonedive

/** One system picker result can authorize only the session that requested it. */
internal class ShareRequest {
    data class Start(val provider: String, val voice: Boolean, val text: String?)
    private var pending: Start? = null

    fun begin(provider: String, voice: Boolean, text: String?): Boolean {
        if (pending != null) return false
        pending = Start(provider, voice, text)
        return true
    }

    fun finish(provider: String, approved: Boolean, hasGrant: Boolean): Start? {
        val request = pending
        pending = null
        return request?.takeIf { approved && hasGrant && provider == it.provider }
    }
}
