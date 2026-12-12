package com.killswitch.sheer.ui

import android.content.Context
import com.killswitch.sheer.Bitwarden
import com.killswitch.sheer.BwError
import com.killswitch.sheer.BwSecondStep
import com.killswitch.sheer.BwServer

/** The questions around a Bitwarden account, one glass dialog after another. Everything here runs on the main thread. */
object BitwardenAsks {
    private fun ask(
        title: String, message: String = "", yes: String = "OK", no: String? = null, input: String? = null, secret: Boolean = false,
        choices: List<Choice>? = null, onAnswer: (Boolean, String, List<String>) -> Unit,
    ) {
        PageAsks.show(Ask(title, message, yes, no, input, choices, false, secret = secret, onAnswer = onAnswer))
    }

    private fun notice(title: String, message: String) = ask(title, message) { _, _, _ -> }

    /** Asks for the master password. [done] says whether the vault is open afterwards. A wrong password asks again. */
    fun unlock(c: Context, why: String? = null, done: (Boolean) -> Unit = {}) {
        if (Bitwarden.unlocked()) return done(true)
        ask(why ?: "Unlock Bitwarden", "Type the master password for ${Bitwarden.email()}.", "Unlock", "Cancel", input = "", secret = true) { yes, text, _ ->
            if (!yes || text.isEmpty()) {
                done(false)
            } else {
                Bitwarden.unlock(c, text) { err ->
                    when {
                        err == null -> done(true)
                        err.startsWith("Wrong master password") -> unlock(c, "Wrong password. Try again.", done)
                        else -> { notice("Could not unlock", err); done(false) }
                    }
                }
            }
        }
    }

    fun addAccount(c: Context) {
        val rows = listOf(Choice("com", "bitwarden.com"), Choice("eu", "bitwarden.eu"), Choice("own", "My own server"))
        ask("Add a Bitwarden account", "Which server is your account on?", "Choose", "Cancel", choices = rows) { yes, _, picked ->
            if (!yes || picked.isEmpty()) return@ask
            when (picked[0]) {
                "com" -> email(c, BwServer.COM)
                "eu" -> email(c, BwServer.EU)
                else -> ask("Your server", "Type its address, for example vault.example.com. Bitwarden and Vaultwarden both work.", "Next", "Cancel", input = "https://") { y, text, _ ->
                    if (!y) return@ask
                    try { email(c, BwServer.custom(text)) } catch (e: BwError) { notice("That address does not work", e.message ?: "") }
                }
            }
        }
    }

    private fun email(c: Context, server: BwServer) {
        ask("Email", "The email address of your Bitwarden account on ${server.label}.", "Next", "Cancel", input = "") { yes, text, _ ->
            if (!yes || !text.contains('@')) return@ask
            password(c, server, text.trim())
        }
    }

    private fun password(c: Context, server: BwServer, email: String) {
        ask("Master password", "Sheer uses it once to open your vault and never stores it.", "Log in", "Cancel", input = "", secret = true) { yes, text, _ ->
            if (!yes || text.isEmpty()) return@ask
            var session: Bitwarden.Session? = null
            val listener = object : Bitwarden.Session.Listener {
                override fun twoFactor(providers: List<Int>, hints: Map<Int, String>, problem: String?) { session?.let { secondStep(it, providers, hints, problem) } }
                override fun newDevice(problem: String?) { session?.let { deviceCode(it, email, problem) } }
                override fun failed(message: String) = notice("Could not log in", message)
                override fun done(count: Int) = notice("Bitwarden is ready", "$count logins found. Sheer fills and saves passwords through your vault. Unlock it again after the lock time you set in Settings.")
            }
            val s = Bitwarden.Session(c, server, email, text, listener)
            session = s
            s.start()
        }
    }

    private fun deviceCode(session: Bitwarden.Session, email: String, problem: String?) {
        ask("Check your email", (if (problem != null) "$problem\n\n" else "") + "Bitwarden sent a code to $email because this is a new device. Type it here.", "Continue", "Cancel", input = "") { yes, text, _ ->
            if (yes && text.isNotBlank()) session.submitDeviceCode(text) else session.cancel()
        }
    }

    private val NAMES = mapOf(0 to "Authenticator app code", 1 to "Email code", 3 to "YubiKey")

    private fun secondStep(session: Bitwarden.Session, providers: List<Int>, hints: Map<Int, String>, problem: String?) {
        val usable = providers.filter { it in NAMES }
        if (usable.isEmpty()) {
            session.cancel()
            notice("Two-step login", "This account's second step (such as Duo or a security key) cannot be done in Sheer yet. In Bitwarden's web vault, turn on an authenticator app or email codes as well, then add the account again.")
            return
        }
        if (usable.size == 1) { codeFor(session, usable[0], providers.first(), hints, problem); return }
        val rows = usable.map { Choice(it.toString(), NAMES.getValue(it)) }
        ask("Two-step login", (if (problem != null) "$problem\n\n" else "") + "How do you want to confirm?", "Choose", "Cancel", choices = rows) { yes, _, picked ->
            if (!yes || picked.isEmpty()) session.cancel() else codeFor(session, picked[0].toInt(), providers.first(), hints, null)
        }
    }

    private fun codeFor(session: Bitwarden.Session, provider: Int, first: Int, hints: Map<Int, String>, problem: String?) {
        if (provider == 1 && first != 1) session.requestEmailCode()
        val what = when (provider) {
            0 -> "Open your authenticator app and type the 6 digit code for Bitwarden."
            1 -> "Bitwarden emailed a code${hints[1]?.let { " to $it" } ?: ""}. Type it here."
            else -> "Put the cursor here and touch your YubiKey."
        }
        ask("Two-step login", (if (problem != null) "$problem\n\n" else "") + what, "Continue", "Cancel", input = "") { yes, text, _ ->
            if (yes && text.isNotBlank()) session.submitStep(BwSecondStep(provider, text.trim())) else session.cancel()
        }
    }

    /**
     * Before a strong password is saved: which login is it for? Either one that is already saved for this site (its password is replaced) or a new
     * one, which needs the user name or email typed on the form. [done] gets the saved login's id (or null) and the user name; (null, null) = cancelled.
     */
    fun whoFor(site: String, existing: List<Pair<String, String>>, done: (String?, String?) -> Unit) {
        fun typed() = ask(
            "Username for $site", "Type the username or email you used on this form. Sheer saves it with the new password, so both fill next time.", "Save", "Cancel", input = "",
        ) { yes, text, _ -> if (!yes) done(null, null) else done(null, text.trim()) }
        if (existing.isEmpty()) { typed(); return }
        val rows = existing.mapIndexed { i, e -> Choice(i.toString(), e.second.ifEmpty { "(no username)" }) } + Choice("new", "A new login")
        ask("Which login is this for?", "$site already has saved logins. Pick the one that gets the new password.", "Choose", "Cancel", choices = rows) { yes, _, picked ->
            if (!yes || picked.isEmpty()) done(null, null)
            else if (picked[0] == "new") typed()
            else existing.getOrNull(picked[0].toIntOrNull() ?: -1)?.let { done(it.first, it.second) } ?: done(null, null)
        }
    }

    private val LENGTHS = listOf(14, 20, 32, 48)

    fun genLength(c: Context) {
        val now = Bitwarden.genLength(c)
        val rows = LENGTHS.map { Choice(it.toString(), "$it characters", selected = it == now) }
        ask("Strong password length", "Used when Sheer makes a new password for you. Longer is safer; a few sites refuse very long ones.", "OK", "Cancel", choices = rows) { yes, _, picked ->
            if (yes && picked.isNotEmpty()) Bitwarden.setGenLength(c, picked[0].toInt())
        }
    }

    private val LOCKS = listOf(0 to "When I leave Sheer", 1 to "After 1 minute", 5 to "After 5 minutes", 15 to "After 15 minutes", 60 to "After 1 hour", -1 to "Only when Sheer is closed")

    fun lockLabel(minutes: Int) = LOCKS.firstOrNull { it.first == minutes }?.second ?: "After $minutes minutes"

    fun lockAfter(c: Context) {
        val now = Bitwarden.lockMinutes(c)
        val rows = LOCKS.map { Choice(it.first.toString(), it.second, selected = it.first == now) }
        ask("Lock the vault", "The vault locks itself, and the key is wiped from memory.", "OK", "Cancel", choices = rows) { yes, _, picked ->
            if (yes && picked.isNotEmpty()) Bitwarden.setLockMinutes(c, picked[0].toInt())
        }
    }

    fun remove(c: Context) {
        ask("Remove this account?", "Sheer forgets the account and its saved copy of your vault on this phone. Your vault on the server is not touched.", "Remove", "Cancel") { yes, _, _ ->
            if (yes) Bitwarden.removeAccount(c)
        }
    }
}
