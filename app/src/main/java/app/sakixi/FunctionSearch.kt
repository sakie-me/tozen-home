package app.sakixi

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import java.text.Normalizer
import java.util.Locale

/*
 * Search by function: typing "photo", "mail" or "calc" also finds the apps that do it, whatever their
 * name. Each function is recognised from what the apps declare to Android (the intents they handle, or
 * the category set by their developer), never from a list of app names, so it works with any app.
 *
 * Keywords of all seven UI languages are accepted at once: the search box has no language, and
 * someone may type in a language other than the phone's.
 * Package visibility: the launcher already sees every package with a launcher activity (see <queries>
 * in the manifest), so querying their other activities needs nothing more.
 */
object FunctionSearch {
    private class Function(val keywords: List<String>, val find: (Context) -> Set<String>)

    private fun handlers(ctx: Context, i: Intent): Set<String> =
        runCatching { ctx.packageManager.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.toSet() }.getOrDefault(emptySet())
    /**
     * Apps whose main screen (the one opened from their icon) opens a media file of this type.
     * Catches apps that declare no gallery or music category: Immich only says "View in Immich"
     * for content:// images and videos. Requiring the main screen leaves out apps that open a file
     * in a side screen (a bank scanning an invoice, a chat app previewing an attachment).
     */
    private fun viewers(ctx: Context, mime: String): Set<String> = runCatching {
        val pm = ctx.packageManager
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://media/external/file/1"), mime)
        pm.queryIntentActivities(view, 0).map { it.activityInfo }.filter { a ->
            val main = pm.getLaunchIntentForPackage(a.packageName)?.component?.className
            main != null && (a.name == main || a.targetActivity == main)
        }.map { it.packageName }.toSet()
    }.getOrDefault(emptySet())
    private fun main(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)
    private fun byCategory(ctx: Context, category: Int): Set<String> = runCatching {
        ctx.packageManager.getInstalledApplications(0).filter { it.category == category }.map { it.packageName }.toSet()
    }.getOrDefault(emptySet())

    /*
     * Banking: the one function Android has no signal for (no intent, no category; the Play Store's
     * "Finance" category never reaches the phone). Banks are recognised by name instead, the only
     * exception to this file's rule. Generic words catch most banks worldwide; the known names cover
     * Belgium, France and common neobanks or payment apps. Incomplete elsewhere, said in TESTING.md.
     * Matched against the package name and the app label, split into words.
     */
    private val BANK_WORDS = listOf(   // matched inside a word ("mobilebanking", "bankieren")
        "bank", "banque", "banca", "banco", "sparkasse", "caisse", "credit", "kredit", "raiffeisen",
        "belfius", "argenta", "beobank", "crelan", "keytrade", "fintro", "hellobank", "nagelmackers",
        "boursorama", "bnpparibas", "societegenerale", "creditmutuel", "labanquepostale", "fortuneo", "sumeria", "lydia", "qonto",
        "revolut", "transferwise", "paypal", "klarna", "payconiq", "monzo", "starling", "barclays", "santander", "unicredit",
        "rabobank", "abnamro", "triodos", "nordea", "swedbank", "commerzbank", "postbank", "postfinance", "venmo", "cashapp",
        "walletnfcrel",   // Google Wallet (com.google.android.apps.walletnfcrel), contactless payment without a bank app
    )
    private val BANK_TOKENS = setOf(   // short names, matched as a whole word only ("ing", not "settings")
        "ing", "kbc", "cbc", "lcl", "cic", "n26", "bunq", "wise", "ubs", "hsbc", "bbva", "chase", "nickel", "shine", "vdk", "spay",   // spay: Samsung Wallet (com.samsung.android.spay)
    )

    private fun banks(ctx: Context): Set<String> = runCatching {
        val pm = ctx.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).filter { r ->
            val words = (r.activityInfo.packageName + " " + normalize(r.loadLabel(pm).toString()))
                .lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            words.any { w -> w in BANK_TOKENS || BANK_WORDS.any { w.contains(it) } }
        }.map { it.activityInfo.packageName }.toSet()
    }.getOrDefault(emptySet())

    private val FUNCTIONS = listOf(
        Function(listOf("telephone", "phone", "appel", "appeler", "call", "telefon", "anruf", "telefono", "llamar", "llamada", "chiamata", "bellen", "電話")) {
            handlers(it, Intent(Intent.ACTION_DIAL)) },
        Function(listOf("messages", "sms", "texto", "message", "nachricht", "mensaje", "messaggio", "bericht", "メッセージ")) {
            handlers(it, main(Intent.CATEGORY_APP_MESSAGING)) + handlers(it, Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))) },
        Function(listOf("navigateur", "browser", "internet", "web", "navegador", "ブラウザ")) {
            handlers(it, Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org"))) + handlers(it, main(Intent.CATEGORY_APP_BROWSER)) },
        Function(listOf("mail", "email", "e-mail", "courriel", "correo", "posta", "メール")) {
            handlers(it, Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))) + handlers(it, main(Intent.CATEGORY_APP_EMAIL)) },
        Function(listOf("agenda", "calendrier", "calendar", "kalender", "calendario", "カレンダー")) {
            handlers(it, main(Intent.CATEGORY_APP_CALENDAR)) },
        Function(listOf("camera", "appareil photo", "kamera", "fotocamera", "カメラ")) {
            handlers(it, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)) },
        Function(listOf("photos", "galerie", "gallery", "fotos", "galeria", "galleria", "写真")) {
            handlers(it, main(Intent.CATEGORY_APP_GALLERY)) + byCategory(it, ApplicationInfo.CATEGORY_IMAGE) +
                (viewers(it, "image/*") intersect viewers(it, "video/*")) },   // a gallery shows both
        Function(listOf("carte", "cartes", "maps", "plan", "gps", "navigation", "karte", "mapa", "mappe", "kaart", "地図")) {
            handlers(it, main(Intent.CATEGORY_APP_MAPS)) + handlers(it, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))) + byCategory(it, ApplicationInfo.CATEGORY_MAPS) },
        Function(listOf("musique", "music", "musik", "musica", "muziek", "audio", "podcast", "音楽")) {
            handlers(it, main(Intent.CATEGORY_APP_MUSIC)) + byCategory(it, ApplicationInfo.CATEGORY_AUDIO) + viewers(it, "audio/*") },
        Function(listOf("video", "videos", "film", "films", "movie", "ビデオ", "動画")) {
            byCategory(it, ApplicationInfo.CATEGORY_VIDEO) + viewers(it, "video/*") },
        Function(listOf("contacts", "repertoire", "kontakte", "contactos", "contatti", "contacten", "連絡先")) {
            handlers(it, main(Intent.CATEGORY_APP_CONTACTS)) },
        Function(listOf("calculatrice", "calculator", "calcul", "rechner", "calculadora", "calcolatrice", "rekenmachine", "電卓")) {
            handlers(it, main(Intent.CATEGORY_APP_CALCULATOR)) },
        Function(listOf("horloge", "reveil", "alarme", "alarm", "minuteur", "timer", "clock", "wecker", "uhr", "reloj", "alarma", "sveglia", "orologio", "wekker", "klok", "時計", "アラーム")) {
            handlers(it, Intent(AlarmClock.ACTION_SET_ALARM)) + handlers(it, Intent(AlarmClock.ACTION_SHOW_ALARMS)) },
        Function(listOf("fichiers", "files", "dateien", "archivos", "file", "bestanden", "documents", "ファイル")) {
            handlers(it, main(Intent.CATEGORY_APP_FILES)) },
        Function(listOf("boutique", "store", "magasin", "apps", "tienda", "negozio", "winkel", "ストア")) {
            handlers(it, main(Intent.CATEGORY_APP_MARKET)) },
        Function(listOf("reglages", "parametres", "settings", "einstellungen", "ajustes", "impostazioni", "instellingen", "設定")) {
            handlers(it, Intent(Settings.ACTION_SETTINGS)) },
        Function(listOf("jeu", "jeux", "game", "games", "spiel", "spiele", "juego", "juegos", "gioco", "giochi", "spel", "ゲーム")) {
            byCategory(it, ApplicationInfo.CATEGORY_GAME) },
        Function(listOf("banque", "banques", "bank", "banking", "bankieren", "banca", "banco", "finances", "argent", "money", "geld", "dinero", "denaro", "銀行")) {
            banks(it) },
        Function(listOf("actualites", "actu", "infos", "news", "nachrichten", "noticias", "notizie", "nieuws", "ニュース")) {
            byCategory(it, ApplicationInfo.CATEGORY_NEWS) },
        Function(listOf("social", "reseaux", "sociaux", "soziale", "redes", "sociale", "ソーシャル")) {
            byCategory(it, ApplicationInfo.CATEGORY_SOCIAL) },
    )

    /** Results per function, computed on first use and kept until the app list changes. */
    private var cache: Map<Function, Set<String>>? = null

    fun invalidate() { cache = null }

    private fun normalize(s: String) =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").lowercase(Locale.ROOT)

    /**
     * Packages whose function matches the typed text. A keyword matches when it starts with the text
     * (3 characters minimum, to avoid noise while typing) or equals it (short Japanese words).
     */
    fun packages(ctx: Context, typed: String): Set<String> {
        val t = normalize(typed.trim())
        if (t.isEmpty()) return emptySet()
        val all = cache ?: FUNCTIONS.associateWith { f -> runCatching { f.find(ctx) }.getOrDefault(emptySet()) }.also { cache = it }
        return all.filterKeys { f -> f.keywords.any { k -> val n = normalize(k); n == t || (t.length >= 3 && n.startsWith(t)) } }
            .values.flatten().toSet()
    }
}
