package app.sakixi

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager

/**
 * First-launch list, built ONCE: generic names pointing to the tools found on this phone
 * (default app for each role, else the first one found). A role with no app is skipped;
 * an app already used by a role is not reused. After that the list is the person's own.
 */
object StarterList {
    fun build(ctx: Context): List<Entry> {
        val pm = ctx.packageManager
        fun isLaunchable(p: String?) = p != null && p != "android" && pm.getLaunchIntentForPackage(p) != null
        /** Default app for this intent, else the first one that handles it. */
        fun appFor(i: Intent): String? {
            val default = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            if (isLaunchable(default)) return default
            return pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.firstOrNull { isLaunchable(it) }
        }
        fun category(c: String) = Intent(Intent.ACTION_MAIN).addCategory(c)
        val roles: List<Pair<Int, () -> String?>> = listOf(
            R.string.dep_telephone to {
                runCatching { (ctx.getSystemService(TelecomManager::class.java)).defaultDialerPackage }.getOrNull()
                    ?.takeIf { isLaunchable(it) } ?: appFor(Intent(Intent.ACTION_DIAL))
            },
            R.string.dep_messages to {
                Telephony.Sms.getDefaultSmsPackage(ctx)?.takeIf { isLaunchable(it) } ?: appFor(category(Intent.CATEGORY_APP_MESSAGING))
            },
            R.string.dep_navigateur to { appFor(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org"))) ?: appFor(category(Intent.CATEGORY_APP_BROWSER)) },
            R.string.dep_mail to { appFor(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))) ?: appFor(category(Intent.CATEGORY_APP_EMAIL)) },
            R.string.dep_agenda to { appFor(category(Intent.CATEGORY_APP_CALENDAR)) },
            R.string.dep_camera to { appFor(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)) },
            R.string.dep_photos to { appFor(category(Intent.CATEGORY_APP_GALLERY)) },
            R.string.dep_cartes to { appFor(category(Intent.CATEGORY_APP_MAPS)) ?: appFor(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))) },
            R.string.dep_musique to { appFor(category(Intent.CATEGORY_APP_MUSIC)) },
            R.string.dep_contacts to { appFor(category(Intent.CATEGORY_APP_CONTACTS)) },
            R.string.dep_calculatrice to { appFor(category(Intent.CATEGORY_APP_CALCULATOR)) },
            R.string.dep_boutique to { appFor(category(Intent.CATEGORY_APP_MARKET)) },
            R.string.dep_reglages to { appFor(Intent(Settings.ACTION_SETTINGS)) },
        )
        val taken = HashSet<String>()
        val locale = ctx.resources.configuration.locales[0]
        return roles.mapNotNull { (label, find) ->
            val p = runCatching { find() }.getOrNull() ?: return@mapNotNull null
            if (!taken.add(p)) return@mapNotNull null
            Entry(ctx.getString(label).uppercase(locale), p)
        }
    }
}
