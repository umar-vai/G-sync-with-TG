package app.gallerysync

import android.accounts.AccountManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.Process

data class AccountRecord(
    val name: String,
    val type: String,
    val firstSeen: Long,
    val lastSeen: Long,
    val removedAt: Long?,
)

data class AppRecord(
    val pkg: String,
    val label: String,
    val version: String,
    val installedAt: Long,
    val updatedAt: Long,
    val isSystem: Boolean,
    val launchable: Boolean,
    val firstSeen: Long,
    val removedAt: Long?,
    val lastUsed: Long,
    val usage7d: Long,
    val iconRes: Int,
)

/**
 * Keeps a history of the Google accounts and apps on this phone.
 * Everything stays in the app's own database on the phone.
 */
object DeviceInfo {
    const val GOOGLE = "com.google"

    fun createTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS accounts(
                name TEXT NOT NULL, type TEXT NOT NULL,
                first_seen INTEGER NOT NULL, last_seen INTEGER NOT NULL, removed_at INTEGER,
                posted_add INTEGER NOT NULL DEFAULT 0, posted_remove INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(name, type))"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS apps(
                pkg TEXT PRIMARY KEY, label TEXT NOT NULL, version TEXT NOT NULL,
                installed_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                is_system INTEGER NOT NULL, launchable INTEGER NOT NULL,
                first_seen INTEGER NOT NULL, removed_at INTEGER,
                last_used INTEGER NOT NULL DEFAULT 0, usage_7d INTEGER NOT NULL DEFAULT 0,
                icon_res INTEGER NOT NULL DEFAULT 0,
                posted_add INTEGER NOT NULL DEFAULT 0, posted_remove INTEGER NOT NULL DEFAULT 0)"""
        )
    }

    // ---------------- accounts ----------------

    /** Android shows the app only accounts the user picked; this opens that picker. */
    fun chooseAccountIntent(): Intent =
        AccountManager.newChooseAccountIntent(null, null, arrayOf(GOOGLE), null, null, null, null)

    fun recordAccount(ctx: Context, name: String, type: String = GOOGLE) {
        val db = Db.get(ctx).writableDatabase
        val now = System.currentTimeMillis()
        db.execSQL(
            "INSERT OR IGNORE INTO accounts(name, type, first_seen, last_seen) VALUES(?,?,?,?)",
            arrayOf<Any>(name, type, now, now)
        )
        db.execSQL(
            "UPDATE accounts SET posted_add=0, posted_remove=0 WHERE name=? AND type=? AND removed_at IS NOT NULL",
            arrayOf(name, type)
        )
        db.execSQL("UPDATE accounts SET last_seen=?, removed_at=NULL WHERE name=? AND type=?", arrayOf<Any>(now, name, type))
        Db.get(ctx).notifyChanged()
    }

    /** Compare what is on the phone now with the history. */
    fun snapshotAccounts(ctx: Context) {
        val visible = try {
            AccountManager.get(ctx).getAccountsByType(GOOGLE).map { it.name }.toSet()
        } catch (e: SecurityException) {
            return
        }
        val db = Db.get(ctx).writableDatabase
        val now = System.currentTimeMillis()
        visible.forEach { recordAccount(ctx, it) }
        // Accounts we knew about that are no longer on the phone.
        db.rawQuery("SELECT name FROM accounts WHERE type=? AND removed_at IS NULL", arrayOf(GOOGLE)).use { c ->
            val gone = ArrayList<String>()
            while (c.moveToNext()) if (c.getString(0) !in visible) gone += c.getString(0)
            gone.forEach { db.execSQL("UPDATE accounts SET removed_at=? WHERE name=? AND type=?", arrayOf<Any>(now, it, GOOGLE)) }
        }
        Db.get(ctx).notifyChanged()
    }

    fun accounts(ctx: Context): List<AccountRecord> =
        Db.get(ctx).readableDatabase.rawQuery(
            "SELECT name, type, first_seen, last_seen, removed_at FROM accounts ORDER BY removed_at IS NOT NULL, first_seen", null
        ).use { c ->
            val l = ArrayList<AccountRecord>()
            while (c.moveToNext()) l += AccountRecord(
                c.getString(0), c.getString(1), c.getLong(2), c.getLong(3), if (c.isNull(4)) null else c.getLong(4)
            )
            l
        }

    // ---------------- apps ----------------

    fun hasUsageAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun snapshotApps(ctx: Context) {
        val pm = ctx.packageManager
        val now = System.currentTimeMillis()
        val packages = try {
            if (Build.VERSION.SDK_INT >= 33) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.getInstalledPackages(0)
        } catch (e: Exception) {
            return
        }
        val launcher = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
        ).map { it.activityInfo.packageName }.toSet()

        val usage = HashMap<String, Pair<Long, Long>>() // pkg -> (last used, foreground ms in 7 days)
        if (hasUsageAccess(ctx)) {
            runCatching {
                val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                usm.queryAndAggregateUsageStats(now - 7L * 24 * 3600 * 1000, now).forEach { (pkg, s) ->
                    usage[pkg] = s.lastTimeUsed to s.totalTimeInForeground
                }
            }
        }

        val db = Db.get(ctx).writableDatabase
        val present = HashSet<String>()
        db.beginTransaction()
        try {
            for (p in packages) {
                val ai = p.applicationInfo ?: continue
                val pkg = p.packageName
                present += pkg
                val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                val label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pkg)
                val u = usage[pkg]
                val cv = ContentValues().apply {
                    put("label", label)
                    put("version", p.versionName ?: "")
                    put("installed_at", p.firstInstallTime)
                    put("updated_at", p.lastUpdateTime)
                    put("is_system", if (system) 1 else 0)
                    put("launchable", if (pkg in launcher) 1 else 0)
                    put("icon_res", ai.icon)
                    putNull("removed_at")
                    if (u != null) {
                        put("last_used", u.first)
                        put("usage_7d", u.second)
                    }
                }
                // Reinstalled after being removed: report it again.
                db.execSQL("UPDATE apps SET posted_add=0, posted_remove=0 WHERE pkg=? AND removed_at IS NOT NULL", arrayOf(pkg))
                if (db.update("apps", cv, "pkg=?", arrayOf(pkg)) == 0) {
                    cv.put("pkg", pkg)
                    cv.put("first_seen", now)
                    db.insert("apps", null, cv)
                }
            }
            // Apps that were here before and are now uninstalled.
            db.rawQuery("SELECT pkg FROM apps WHERE removed_at IS NULL", null).use { c ->
                val gone = ArrayList<String>()
                while (c.moveToNext()) if (c.getString(0) !in present) gone += c.getString(0)
                gone.forEach { db.execSQL("UPDATE apps SET removed_at=? WHERE pkg=?", arrayOf<Any>(now, it)) }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Db.get(ctx).notifyChanged()
    }

    fun apps(ctx: Context): List<AppRecord> =
        Db.get(ctx).readableDatabase.rawQuery(
            """SELECT pkg, label, version, installed_at, updated_at, is_system, launchable, first_seen, removed_at,
                      last_used, usage_7d, icon_res FROM apps ORDER BY label COLLATE NOCASE""", null
        ).use { c ->
            val l = ArrayList<AppRecord>()
            while (c.moveToNext()) l += AppRecord(
                pkg = c.getString(0), label = c.getString(1), version = c.getString(2),
                installedAt = c.getLong(3), updatedAt = c.getLong(4),
                isSystem = c.getInt(5) == 1, launchable = c.getInt(6) == 1,
                firstSeen = c.getLong(7), removedAt = if (c.isNull(8)) null else c.getLong(8),
                lastUsed = c.getLong(9), usage7d = c.getLong(10), iconRes = c.getInt(11),
            )
            l
        }

    /** Take both snapshots; cheap enough to run on every app open and background sync. */
    fun snapshot(ctx: Context) {
        runCatching { snapshotAccounts(ctx) }.onFailure { android.util.Log.e("GallerySync", "accounts snapshot", it) }
        runCatching { snapshotApps(ctx) }.onFailure { android.util.Log.e("GallerySync", "apps snapshot", it) }
    }
}
