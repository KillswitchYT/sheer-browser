package com.killswitch.sheer

import android.content.Context
import android.net.Uri
import com.killswitch.sheer.ui.Ask
import com.killswitch.sheer.ui.Choice
import com.killswitch.sheer.ui.DateSpec
import com.killswitch.sheer.ui.PageAsks
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.Autocomplete
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate

/** The site name to show in a question, "This page" when there is none. */
private fun hostOf(url: String?): String =
    runCatching { Uri.parse(url ?: "").host }.getOrNull()?.removePrefix("www.")?.takeIf { it.isNotEmpty() } ?: "This page"

/**
 * What a page asks through JavaScript and forms: alert, confirm, prompt, the "leave this page?" question, <select> lists, date and colour
 * pickers, file choosers, and popup windows. Without this the engine answers none of them, and a <select> does not even open.
 * Each one becomes an [Ask] in a glass dialog; the engine is told the answer when the person gives it.
 */
class PagePrompts(private val app: Context, private val browser: Browser, private val tab: BTab) : PromptDelegate {
    private val site get() = hostOf(tab.url)
    private fun says(title: String?) = if (title.isNullOrEmpty()) "$site says" else title

    private fun question(
        prompt: PromptDelegate.BasePrompt,
        title: String,
        message: String = "",
        yes: String = "OK",
        no: String? = null,
        input: String? = null,
        choices: List<Choice>? = null,
        multiple: Boolean = false,
        secret: Boolean = false,
        date: DateSpec? = null,
        answer: (Boolean, String, List<String>) -> PromptDelegate.PromptResponse,
    ): GeckoResult<PromptDelegate.PromptResponse> =
        questionAsync(prompt, title, message, yes, no, input, choices, multiple, secret, date) { y, text, picked, done -> done(answer(y, text, picked)) }

    /** Like [question], but the answer may be given later (after the vault unlocks or a save finishes): [decide] calls `done` with the response. */
    private fun questionAsync(
        prompt: PromptDelegate.BasePrompt,
        title: String,
        message: String = "",
        yes: String = "OK",
        no: String? = null,
        input: String? = null,
        choices: List<Choice>? = null,
        multiple: Boolean = false,
        secret: Boolean = false,
        date: DateSpec? = null,
        decide: (Boolean, String, List<String>, (PromptDelegate.PromptResponse) -> Unit) -> Unit,
    ): GeckoResult<PromptDelegate.PromptResponse> {
        val result = GeckoResult<PromptDelegate.PromptResponse>()
        var done = false
        val kind = prompt.javaClass.simpleName
        android.util.Log.w("SheerPrompt", "asking: $kind")
        val shown = Ask(title, message, yes, no, input, choices, multiple, secret = secret, date = date) { y, text, picked ->
            if (!done) {
                done = true
                if (input != null) browser.view?.requestFocus()
                runCatching { decide(y, text, picked) { r -> result.complete(r) } }
                    .onSuccess { android.util.Log.w("SheerPrompt", "answered: $kind yes=$y") }
                    .onFailure { android.util.Log.w("SheerPrompt", "answer failed: $kind", it) }
            } else {
                android.util.Log.w("SheerPrompt", "answer too late: $kind")
            }
        }
        // The page can take the question back (it navigated away): then the dialog goes too and nothing is sent.
        prompt.delegate = object : PromptDelegate.PromptInstanceDelegate {
            override fun onPromptDismiss(prompt: PromptDelegate.BasePrompt) {
                android.util.Log.w("SheerPrompt", "the page took it back: $kind")
                done = true
                PageAsks.finish(shown)
            }

            override fun onPromptUpdate(prompt: PromptDelegate.BasePrompt) {}
        }
        PageAsks.show(shown)
        return result
    }

    override fun onAlertPrompt(session: GeckoSession, prompt: PromptDelegate.AlertPrompt): GeckoResult<PromptDelegate.PromptResponse>? =
        question(prompt, says(prompt.title), prompt.message.orEmpty()) { _, _, _ -> prompt.dismiss() }

    override fun onButtonPrompt(session: GeckoSession, prompt: PromptDelegate.ButtonPrompt): GeckoResult<PromptDelegate.PromptResponse>? =
        question(prompt, says(prompt.title), prompt.message.orEmpty(), "OK", "Cancel") { yes, _, _ ->
            prompt.confirm(if (yes) PromptDelegate.ButtonPrompt.Type.POSITIVE else PromptDelegate.ButtonPrompt.Type.NEGATIVE)
        }

    override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt): GeckoResult<PromptDelegate.PromptResponse>? =
        question(prompt, says(prompt.title), prompt.message.orEmpty(), "OK", "Cancel", input = prompt.defaultValue.orEmpty()) { yes, text, _ ->
            if (yes) prompt.confirm(text) else prompt.dismiss()
        }

    override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: PromptDelegate.BeforeUnloadPrompt): GeckoResult<PromptDelegate.PromptResponse>? =
        question(prompt, "Leave this page?", "What you entered may not be saved.", "Leave", "Stay") { yes, _, _ ->
            prompt.confirm(if (yes) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }

    override fun onPopupPrompt(session: GeckoSession, prompt: PromptDelegate.PopupPrompt): GeckoResult<PromptDelegate.PromptResponse>? =
        question(prompt, "Open a new window?", "$site wants to open:\n${prompt.targetUri.orEmpty()}", "Allow", "Block") { yes, _, _ ->
            prompt.confirm(if (yes) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }

    override fun onRepostConfirmPrompt(session: GeckoSession, prompt: PromptDelegate.RepostConfirmPrompt): GeckoResult<PromptDelegate.PromptResponse>? =
        question(prompt, "Send the form again?", "Reloading this page sends what you entered a second time.", "Send", "Cancel") { yes, _, _ ->
            prompt.confirm(if (yes) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }

    /**
     * The engine offers saved logins for a field the person tapped, and sometimes a strong new password. A strong password is saved to the vault FIRST
     * (with this page's address) and only put into the form once that worked, so a password that was never kept is never used. In a private tab, or with
     * saving switched off, it is filled without saving.
     */
    override fun onLoginSelect(session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.LoginSelectOption>): GeckoResult<PromptDelegate.PromptResponse>? {
        val opts = request.options
        if (opts.isEmpty()) return GeckoResult.fromValue(request.dismiss())
        fun generated(o: Autocomplete.LoginSelectOption) = (o.hint and Autocomplete.SelectOption.Hint.GENERATED) != 0
        // One saved login and nothing else to choose: fill it, no question.
        if (opts.size == 1 && !generated(opts[0])) return GeckoResult.fromValue(request.confirm(opts[0]))
        val rows = opts.mapIndexed { i, o -> Choice(i.toString(), if (generated(o)) "Make a strong password and save it" else o.value.username.ifEmpty { "(no username)" }) }
        return questionAsync(request, "Fill from Bitwarden", "Choose a login for $site.", "OK", "Cancel", choices = rows) { yes, _, picked, done ->
            val n = picked.firstOrNull()?.toIntOrNull()
            if (!yes || n == null || n !in opts.indices) {
                done(request.dismiss())
            } else if (!generated(opts[n]) || tab.incognito || !Bitwarden.canSave(app) || !Privacy.bitwarden) {
                done(request.confirm(opts[n]))
            } else {
                val opt = opts[n]
                val origin = BwVault.originOf(tab.url)
                Bitwarden.ensureUnlocked("Unlock Bitwarden to save the new password") { ok ->
                    if (!ok || origin == null) {
                        done(request.dismiss())
                    } else {
                        // Sheer makes the password itself (the engine gives the same "new" one again for the same site until the page is left), keeps it in the vault
                        // with the user name typed on the form, and only then lets the engine fill it. No question is asked.
                        val pw = PasswordGen.make(Bitwarden.genLength(app))
                        Bitwarden.saveGenerated(origin, pw) { err ->
                            if (err == null) {
                                done(request.confirm(Autocomplete.LoginSelectOption(Autocomplete.LoginEntry.Builder().password(pw).build(), opt.hint)))
                            } else {
                                Bitwarden.notice("The new password was not saved", "$err\n\nIt was not put into the form, so you will not lose track of it.")
                                done(request.dismiss())
                            }
                        }
                    }
                }
            }
        }
    }

    /** A form with a new or changed password was sent. Ask, then the engine hands the login to [BwStorage], which puts it in the vault. */
    override fun onLoginSave(session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.LoginSaveOption>): GeckoResult<PromptDelegate.PromptResponse>? {
        val opt = request.options.firstOrNull()
        if (opt == null || tab.incognito || !Bitwarden.canSave(app)) return GeckoResult.fromValue(request.dismiss())
        val e = opt.value
        val out = GeckoResult<PromptDelegate.PromptResponse>()
        val after: (Boolean) -> Unit = { ok ->
            if (!ok) {
                out.complete(request.dismiss())
            } else {
                val update = Bitwarden.wouldUpdate(e)
                if (!update || !Bitwarden.askUpdate(app)) {
                    // New login, or a user name added, or the person chose not to be asked: saved at once (Bitwarden.saveLogin keeps the old password in the item's history).
                    out.complete(request.confirm(opt))
                } else {
                    val who = if (e.username.isEmpty()) "this login" else e.username
                    question(
                        request, "Update the password?", "Replace the saved password for $who on $site ${if (Privacy.bitwarden) "in Bitwarden" else "on this phone"}?", "Update", "Not now",
                    ) { yes, _, _ -> if (yes) request.confirm(opt) else request.dismiss() }.accept(
                        GeckoResult.Consumer<PromptDelegate.PromptResponse> { out.complete(it) },
                        GeckoResult.Consumer<Throwable> { out.complete(request.dismiss()) },
                    )
                }
            }
        }
        if (Privacy.bitwarden) Bitwarden.ensureUnlocked("Unlock Bitwarden to save this password", after) else after(true) // convenient mode keeps logins on the phone: nothing to unlock
        return out
    }

    private fun cardLabel(c: Autocomplete.CreditCard): String {
        val exp = AutofillCodec.expiryText(c.expirationMonth.orEmpty(), c.expirationYear.orEmpty())
        return listOf(AutofillCodec.masked(c.number.orEmpty()), if (exp.isEmpty()) "" else "expires $exp", c.name.orEmpty()).filter { it.isNotEmpty() }.joinToString(", ")
    }

    private fun addressLabel(a: Autocomplete.Address): String {
        val who = a.name.orEmpty().ifBlank { listOf(a.givenName.orEmpty(), a.familyName.orEmpty()).filter { it.isNotBlank() }.joinToString(" ") }
        return listOf(who, a.streetAddress.orEmpty().replace('\n', ' ')).filter { it.isNotBlank() }.joinToString(", ").ifEmpty { "Saved address" }
    }

    /**
     * The engine offers saved cards for a payment form. Only with the cards switch on, in a normal tab, on an https page, and on a phone with a screen
     * lock. The person picks one, then confirms with fingerprint, face or screen lock, every time. Only then does the card go to the engine.
     */
    override fun onCreditCardSelect(session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.CreditCardSelectOption>): GeckoResult<PromptDelegate.PromptResponse>? {
        val opts = request.options
        if (opts.isEmpty() || tab.incognito || !Autofill.cardsUsable(app) || !tab.url.startsWith("https://")) return GeckoResult.fromValue(request.dismiss())
        val rows = opts.mapIndexed { i, o -> Choice(i.toString(), cardLabel(o.value)) }
        return questionAsync(request, "Fill a card", "Pick a card for $site. You'll confirm with your fingerprint or screen lock next.", "Continue", "Cancel", choices = rows) { yes, _, picked, done ->
            val n = picked.firstOrNull()?.toIntOrNull()
            val saved = if (yes && n != null && n in opts.indices) Autofill.card(opts[n].value.guid) else null
            if (saved == null || n == null) {
                done(request.dismiss())
            } else {
                PrivateLock.confirmFront("Fill your card on $site") { ok ->
                    if (ok) {
                        Autofill.used(saved.id)
                        done(request.confirm(opts[n])) // the engine's own option for the card the person picked: its card came from our own store
                    } else {
                        done(request.dismiss())
                    }
                }
            }
        }
    }

    /** A payment form was sent with a new card. Ask first. The security code is never given to Sheer, so it cannot be saved. */
    override fun onCreditCardSave(session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.CreditCardSaveOption>): GeckoResult<PromptDelegate.PromptResponse>? {
        val opt = request.options.firstOrNull()
        if (opt == null || tab.incognito || !Autofill.cardsUsable(app) || !AutofillCodec.validNumber(opt.value.number.orEmpty())) return GeckoResult.fromValue(request.dismiss())
        return question(
            request, "Save this card?", "${cardLabel(opt.value)}\n\nIt stays on this phone, locked with a key only this phone has. The security code is never saved, and filling the card needs your fingerprint or screen lock.",
            "Save", "Not now",
        ) { yes, _, _ -> if (yes) request.confirm(opt) else request.dismiss() }
    }

    /** The engine offers saved addresses for an address form. The person picks one; nothing is filled without that. */
    override fun onAddressSelect(session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.AddressSelectOption>): GeckoResult<PromptDelegate.PromptResponse>? {
        val opts = request.options
        if (opts.isEmpty() || tab.incognito || !Autofill.addressesOn(app)) return GeckoResult.fromValue(request.dismiss())
        val rows = opts.mapIndexed { i, o -> Choice(i.toString(), addressLabel(o.value)) }
        return question(request, "Fill an address", "Choose an address for $site.", "Fill", "Cancel", choices = rows) { yes, _, picked ->
            val n = picked.firstOrNull()?.toIntOrNull()
            if (!yes || n == null || n !in opts.indices) {
                request.dismiss()
            } else {
                Autofill.used(opts[n].value.guid.orEmpty())
                request.confirm(opts[n])
            }
        }
    }

    /** A form with a new address was sent. Ask first. */
    override fun onAddressSave(session: GeckoSession, request: PromptDelegate.AutocompleteRequest<Autocomplete.AddressSaveOption>): GeckoResult<PromptDelegate.PromptResponse>? {
        val opt = request.options.firstOrNull()
        if (opt == null || tab.incognito || !Autofill.addressesOn(app)) return GeckoResult.fromValue(request.dismiss())
        return question(
            request, "Save this address?", "${addressLabel(opt.value)}\n\nIt stays on this phone, locked with a key only this phone has.", "Save", "Not now",
        ) { yes, _, _ -> if (yes) request.confirm(opt) else request.dismiss() }
    }

    /** A <select> list. Without this the dropdown never opens. */
    override fun onChoicePrompt(session: GeckoSession, prompt: PromptDelegate.ChoicePrompt): GeckoResult<PromptDelegate.PromptResponse>? {
        val rows = ArrayList<Choice>()
        fun add(c: PromptDelegate.ChoicePrompt.Choice) {
            val kids = c.items
            if (kids != null && kids.isNotEmpty()) {
                rows.add(Choice(c.id.orEmpty(), c.label.orEmpty(), enabled = false, header = true))
                kids.forEach { add(it) }
            } else if (!c.separator) {
                rows.add(Choice(c.id.orEmpty(), c.label.orEmpty(), enabled = !c.disabled, selected = c.selected))
            }
        }
        prompt.choices.forEach { add(it) }
        val multiple = prompt.type == PromptDelegate.ChoicePrompt.Type.MULTIPLE
        return question(
            prompt, says(prompt.title).takeIf { !prompt.title.isNullOrEmpty() } ?: "Choose", prompt.message.orEmpty(),
            if (multiple) "Done" else "OK", "Cancel", choices = rows, multiple = multiple,
        ) { yes, _, picked ->
            when {
                !yes || picked.isEmpty() -> prompt.dismiss()
                multiple -> prompt.confirm(picked.toTypedArray())
                else -> prompt.confirm(picked[0])
            }
        }
    }

    /** A real picker (calendar, month grid, time steppers) in Sheer's own glass dialog, in place of typing the value. */
    override fun onDateTimePrompt(session: GeckoSession, prompt: PromptDelegate.DateTimePrompt): GeckoResult<PromptDelegate.PromptResponse>? {
        val spec = DateSpec(prompt.type, prompt.defaultValue, prompt.minValue, prompt.maxValue, prompt.stepValue)
        return question(prompt, spec.title(), "", "OK", "Cancel", date = spec) { yes, text, _ ->
            if (yes) prompt.confirm(text) else prompt.dismiss()
        }
    }

    override fun onColorPrompt(session: GeckoSession, prompt: PromptDelegate.ColorPrompt): GeckoResult<PromptDelegate.PromptResponse>? =
        question(prompt, "Pick a colour", "Type a colour like #ff8800.", "OK", "Cancel", input = prompt.defaultValue.orEmpty()) { yes, text, _ ->
            if (yes && text.isNotBlank()) prompt.confirm(text.trim()) else prompt.dismiss()
        }

    /** The system file picker for <input type=file>. The engine copies what is chosen into its own folder. */
    override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt): GeckoResult<PromptDelegate.PromptResponse>? {
        val picker = browser.filePicker ?: return GeckoResult.fromValue(prompt.dismiss())
        val result = GeckoResult<PromptDelegate.PromptResponse>()
        val multiple = prompt.type == PromptDelegate.FilePrompt.Type.MULTIPLE
        picker(prompt.mimeTypes ?: emptyArray(), multiple) { uris ->
            runCatching {
                result.complete(
                    when {
                        uris.isEmpty() -> prompt.dismiss()
                        multiple -> prompt.confirm(app, uris.toTypedArray())
                        else -> prompt.confirm(app, uris[0])
                    },
                )
            }
        }
        return result
    }
}

/**
 * What a site asks to use: location, notifications, camera, microphone. Location and notification answers are kept by the engine for that
 * site until the person changes them (lock icon in the address bar, or Settings > Site permissions). Camera and microphone answers are only
 * kept when the person picks "always", and only outside private tabs; Sheer saves them itself. Tracking exceptions, persistent storage,
 * third-party storage access and loud autoplay are refused without asking.
 */
class PagePermissions(private val browser: Browser, private val tab: BTab) : PermissionDelegate {

    /** The engine needs an Android permission (camera, location...). Ask Android; the activity does the asking. */
    override fun onAndroidPermissionsRequest(session: GeckoSession, permissions: Array<out String>?, callback: PermissionDelegate.Callback) {
        val list = permissions?.toList().orEmpty()
        val askAndroid = browser.askAndroid
        if (list.isEmpty() || askAndroid == null) {
            callback.reject()
            return
        }
        askAndroid(list) { granted -> if (granted) callback.grant() else callback.reject() }
    }

    /** One question as rows to pick from. The Not now button answers with an empty id. */
    private fun rows(title: String, message: String, picks: List<Pair<String, String>>, notNow: String, done: (String) -> Unit) {
        PageAsks.show(
            Ask(title, message, "OK", notNow, choices = picks.map { Choice(it.first, it.second) }) { yes, _, picked ->
                done(if (yes && picked.isNotEmpty()) picked[0] else "")
            },
        )
    }

    override fun onContentPermissionRequest(session: GeckoSession, perm: PermissionDelegate.ContentPermission): GeckoResult<Int>? {
        val allow = PermissionDelegate.ContentPermission.VALUE_ALLOW
        val deny = PermissionDelegate.ContentPermission.VALUE_DENY
        val later = PermissionDelegate.ContentPermission.VALUE_PROMPT
        return when (perm.permission) {
            PermissionDelegate.PERMISSION_GEOLOCATION -> {
                val result = GeckoResult<Int>()
                rows(
                    "Location", "${hostOf(perm.uri)} wants to know where you are. Your answer is remembered for this site. You can change it from the lock icon in the address bar.",
                    listOf("allow" to "Allow", "block" to "Block"), "Not now",
                ) { id -> result.complete(when (id) { "allow" -> allow; "block" -> deny; else -> later }) }
                result
            }
            PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION -> {
                // A private tab never shows notifications: they would put what you browse on the lock screen.
                if (tab.incognito || perm.privateMode) return GeckoResult.fromValue(deny)
                val result = GeckoResult<Int>()
                rows(
                    "Notifications", "${hostOf(perm.uri)} wants to send you notifications. Sheer has no push service, so they only arrive while Sheer is running. Your answer is remembered for this site.",
                    listOf("allow" to "Allow", "block" to "Block"), "Not now",
                ) { id ->
                    if (id == "allow" && android.os.Build.VERSION.SDK_INT >= 33) browser.askAndroid?.invoke(listOf(android.Manifest.permission.POST_NOTIFICATIONS)) { }
                    result.complete(when (id) { "allow" -> allow; "block" -> deny; else -> later })
                }
                result
            }
            PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE, PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS -> GeckoResult.fromValue(allow)
            else -> GeckoResult.fromValue(deny)
        }
    }

    override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        video: Array<out PermissionDelegate.MediaSource>?,
        audio: Array<out PermissionDelegate.MediaSource>?,
        callback: PermissionDelegate.MediaCallback,
    ) {
        val v = video?.firstOrNull()
        val a = audio?.firstOrNull()
        val what = when {
            v != null && a != null -> "camera and microphone"
            v != null -> "camera"
            a != null -> "microphone"
            else -> {
                callback.reject()
                return
            }
        }
        // Sheer's own QR scanner page: the person just pressed Scan, so the camera is given without a second question.
        if (v != null && a == null && Media.baseUrl.isNotEmpty() && uri.startsWith(Media.baseUrl)) {
            callback.grant(v, null)
            return
        }
        val ctx = browser.appContext
        // Answers are saved per site, and never from a private tab.
        val origin = if (tab.incognito) null else SiteRules.originOf(uri)
        if (origin != null) {
            val saved = listOfNotNull(
                if (v != null) SitePerms.get(ctx, origin, SitePerms.CAMERA) else null,
                if (a != null) SitePerms.get(ctx, origin, SitePerms.MICROPHONE) else null,
            )
            if (saved.any { it == SiteRules.BLOCK }) { callback.reject(); return }
            if (saved.isNotEmpty() && saved.all { it == SiteRules.ALLOW }) { callback.grant(v, a); return }
        }
        fun remember(state: Int) {
            if (origin == null) return
            if (v != null) SitePerms.set(ctx, origin, SitePerms.CAMERA, state)
            if (a != null) SitePerms.set(ctx, origin, SitePerms.MICROPHONE, state)
        }
        val message = "${hostOf(uri)} wants to use your $what."
        if (origin == null) {
            PageAsks.show(
                Ask("Use your $what?", message, "Allow", "Block") { yes, _, _ -> if (yes) callback.grant(v, a) else callback.reject() },
            )
        } else {
            rows(
                "Use your $what?", "$message \"Always\" is remembered for this site and can be changed from the lock icon in the address bar.",
                listOf("once" to "Allow this time", "always" to "Always allow on this site", "never" to "Never allow on this site"), "Not now",
            ) { id ->
                when (id) {
                    "once" -> callback.grant(v, a)
                    "always" -> { remember(SiteRules.ALLOW); callback.grant(v, a) }
                    "never" -> { remember(SiteRules.BLOCK); callback.reject() }
                    else -> callback.reject()
                }
            }
        }
    }
}
