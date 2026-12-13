package app.sakixi

/** One home row: the label shown and the app it opens. */
class Entry(val label: String, val pkg: String, val children: MutableList<Entry>? = null) {
    /** A folder (e.g. BANKS): opens a sub-list instead of an app. */
    val isFolder get() = children != null
}

/**
 * The home list. Edited by finger (long press, + ADD) or on the PC in Lanceur/entrees.txt,
 * pushed with `appli/entrees.sh envoyer`.
 * Phone copy: Android/data/app.tozen.launcher/files/entrees.txt, rewritten on every change by finger,
 * re-read when the PC replaced it.
 * Format: one "LABEL = package" line per entry, in order; lines starting with # are ignored.
 * Folder: a "NAME >" line, then its entries indented.
 */
class EntryStore(private val context: android.content.Context) {
    // Stored names ("sakixi", "entrees", entrees.txt) are kept: renaming them would lose the person's list.
    private val prefs = context.getSharedPreferences("sakixi", android.content.Context.MODE_PRIVATE)
    private val file get() = java.io.File(context.getExternalFilesDir(null), "entrees.txt")
    val list: MutableList<Entry> = mutableListOf()

    init {
        val raw = prefs.getString("entrees", null)
        list += if (raw == null) StarterList.build(context) else parse(raw)   // first launch: generated list
        sortList()
        rereadIfChanged()
        if (!file.exists()) writeFile()
    }

    /** The PC sent a new file: take it. Returns true if the list changed. */
    fun rereadIfChanged(): Boolean {
        val f = file
        if (!f.exists() || f.lastModified() == prefs.getLong("entrees_date", 0L)) return false
        val fresh = runCatching { parse(f.readText()) }.getOrNull() ?: return false
        if (fresh.isEmpty()) return false // empty or unreadable file: keep the current list
        list.clear(); list += fresh
        sortList()
        writeFile()   // the file takes the enforced order back, the PC gets it as is
        return true
    }

    /** Rule: entries in the chosen order, THEN folders alphabetically. Order inside a folder is its own. */
    fun sortList() {
        val (folders, others) = list.partition { it.isFolder }
        val key = { e: Entry -> java.text.Normalizer.normalize(e.label, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "") }
        list.clear(); list += others; list += folders.sortedBy(key)
    }

    /** Entries before the folders (highest number an entry can take). */
    val entryCount get() = list.count { !it.isFolder }

    fun save() {
        sortList()
        writeFile()
    }

    private fun writeFile() {
        val f = file
        runCatching { f.parentFile?.mkdirs(); f.writeText(serialize()) }
        prefs.edit().putString("entrees", serialize()).putLong("entrees_date", f.lastModified()).apply()
    }

    private fun serialize() = buildString {
        append("# Tozen Home : une entrée par ligne, dans l'ordre.  MOT = nom du paquet Android\n")
        append("# Dossier : une ligne \"NOM >\", puis son contenu en lignes décalées (espaces au début).\n")
        append("# Noms des paquets : voir applis.txt (toutes les applis installées).\n")
        for (e in list) {
            if (e.isFolder) {
                append("${e.label} >\n")
                for (c in e.children!!) append("    ${c.label} = ${c.pkg}\n")
            } else append("${e.label} = ${e.pkg}\n")
        }
    }

    private fun parse(t: String): List<Entry> {
        val res = mutableListOf<Entry>()
        var folder: Entry? = null
        for (l in t.lines()) {
            val x = l.trim()
            if (x.isEmpty() || x.startsWith("#")) continue
            val indented = l.first().isWhitespace()
            if (x.endsWith(">") && !x.contains('=')) {          // "BANKS >": folder start
                val name = x.dropLast(1).trim().uppercase(java.util.Locale.FRENCH)
                if (name.isEmpty()) continue
                folder = Entry(name, "", mutableListOf()); res += folder; continue
            }
            val i = x.lastIndexOf('=')
            if (i <= 0) continue
            val label = x.substring(0, i).trim().uppercase(java.util.Locale.FRENCH)
            val pkg = x.substring(i + 1).trim()
            if (label.isEmpty() || pkg.isEmpty()) continue
            val e = Entry(label, pkg)
            if (indented && folder != null) folder.children!! += e else { folder = null; res += e }
        }
        return res
    }

    /** Every package in the list, folders included (to never offer the same app twice). */
    fun allPackages(): Set<String> =
        list.flatMap { if (it.isFolder) it.children!!.map { c -> c.pkg } else listOf(it.pkg) }.toSet()

    /** All launchable apps, written to applis.txt as a reference for the PC. */
    fun writeAppList(apps: List<Pair<String, String>>) {
        runCatching {
            java.io.File(context.getExternalFilesDir(null), "applis.txt").writeText(
                "# Toutes les applis installées : NOM = paquet (à recopier dans entrees.txt)\n" +
                apps.joinToString("") { "${it.first.uppercase(java.util.Locale.FRENCH)} = ${it.second}\n" })
        }
    }
}
