package tw.shield.home.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class TvAppInfo(
    val packageName: String,
    val activityName: String,
    val label: String,
    val isLeanback: Boolean,
    val banner: Drawable?,
    val icon: Drawable?,
    val ambientColor: Int
)

/**
 * Discovers installed Android TV (LEANBACK_LAUNCHER) and optional sideloaded apps,
 * loading banners at xhdpi+ density so tiles stay razor sharp when focused.
 */
class AppRepository(private val context: Context) {

    private val preferredDefaults = listOf(
        "com.teamsmart.videomanager.tv",   // SmartTube
        "com.liskovsoft.smarttubetv.beta", // SmartTube Beta
        "com.google.android.youtube.tv",   // YouTube TV
        "com.netflix.ninja",               // Netflix
        "com.disney.disneyplus",           // Disney+
        "com.plexapp.android",             // Plex
        "org.xbmc.kodi",                   // Kodi
        "org.jellyfin.androidtv",          // Jellyfin
        "com.amazon.amazonvideo.livingroom",
        "com.spotify.tv.android",
        "com.nvidia.tegrazone3",           // NVIDIA Games / GeForce NOW
        "com.android.vending"              // Google Play Store
    )

    private val ambientCache = mutableMapOf<String, Int>()

    suspend fun loadInstalledApps(includeMobileApps: Boolean): List<TvAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val seen = LinkedHashMap<String, TvAppInfo>()

        // 1. Primary Android TV Leanback apps
        val tvIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val tvList = pm.queryIntentActivities(tvIntent, PackageManager.MATCH_ALL)
        for (ri in tvList) {
            val pkg = ri.activityInfo.packageName
            if (pkg == selfPkg || seen.containsKey(pkg)) continue
            seen[pkg] = buildAppInfo(pm, ri, isLeanback = true)
        }

        // 2. Optional sideloaded phone/tablet apps
        if (includeMobileApps) {
            val mobileIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val mobileList = pm.queryIntentActivities(mobileIntent, PackageManager.MATCH_ALL)
            for (ri in mobileList) {
                val pkg = ri.activityInfo.packageName
                if (pkg == selfPkg || seen.containsKey(pkg)) continue
                seen[pkg] = buildAppInfo(pm, ri, isLeanback = false)
            }
        }

        seen.values.sortedBy { it.label.lowercase() }
    }

    fun resolveDockApps(allApps: List<TvAppInfo>, savedDock: List<String>): List<TvAppInfo> {
        val byPkg = allApps.associateBy { it.packageName }
        if (savedDock.isNotEmpty()) {
            val resolved = savedDock.mapNotNull { byPkg[it] }
            if (resolved.isNotEmpty()) return resolved.take(7)
        }
        // Smart initial dock: pick recognizable streaming apps first, then fill up to 6
        val defaults = mutableListOf<TvAppInfo>()
        for (pkg in preferredDefaults) {
            byPkg[pkg]?.let { defaults.add(it) }
            if (defaults.size >= 6) break
        }
        if (defaults.size < 6) {
            for (app in allApps) {
                if (defaults.none { it.packageName == app.packageName }) {
                    defaults.add(app)
                }
                if (defaults.size >= 6) break
            }
        }
        return defaults
    }

    fun launchApp(app: TvAppInfo): Boolean {
        val pm = context.packageManager
        val intent = if (app.isLeanback) {
            pm.getLeanbackLaunchIntentForPackage(app.packageName)
        } else {
            pm.getLaunchIntentForPackage(app.packageName)
        } ?: Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(app.packageName, app.activityName)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun buildAppInfo(pm: PackageManager, ri: ResolveInfo, isLeanback: Boolean): TvAppInfo {
        val pkg = ri.activityInfo.packageName
        val label = ri.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
        val banner = loadHighResBanner(pm, ri)
        val icon = try {
            ri.loadIcon(pm)
        } catch (_: Exception) {
            null
        }
        val ambient = ambientCache.getOrPut(pkg) { extractMutedAmbientColor(banner ?: icon) }
        return TvAppInfo(
            packageName = pkg,
            activityName = ri.activityInfo.name,
            label = label,
            isLeanback = isLeanback,
            banner = banner,
            icon = icon,
            ambientColor = ambient
        )
    }

    private fun loadHighResBanner(pm: PackageManager, ri: ResolveInfo): Drawable? {
        val bannerRes = ri.activityInfo.banner.takeIf { it != 0 }
            ?: ri.activityInfo.applicationInfo.banner.takeIf { it != 0 }
        if (bannerRes != null) {
            try {
                val res = pm.getResourcesForApplication(ri.activityInfo.applicationInfo)
                val d = res.getDrawableForDensity(bannerRes, DisplayMetrics.DENSITY_XHIGH, null)
                if (d != null) return d
            } catch (_: Exception) {
                // fallback below
            }
        }
        return try {
            ri.activityInfo.loadBanner(pm)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractMutedAmbientColor(drawable: Drawable?): Int {
        val defaultTint = Color.rgb(28, 32, 38)
        if (drawable == null) return defaultTint
        return try {
            val bmp = drawableToSmallBitmap(drawable)
            val palette = Palette.from(bmp).maximumColorCount(8).generate()
            val raw = palette.getDarkMutedColor(
                palette.getMutedColor(
                    palette.getDominantColor(defaultTint)
                )
            )
            // Keep saturation and luminance restrained like CleanYourTV default theme
            val hsv = FloatArray(3)
            Color.colorToHSV(raw, hsv)
            hsv[1] = hsv[1].coerceAtMost(0.42f)
            hsv[2] = hsv[2].coerceIn(0.14f, 0.28f)
            Color.HSVToColor(hsv)
        } catch (_: Exception) {
            defaultTint
        }
    }

    private fun drawableToSmallBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null && !d.bitmap.isRecycled) {
            return Bitmap.createScaledBitmap(d.bitmap, 48, 27, true)
        }
        val bmp = Bitmap.createBitmap(48, 27, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        d.setBounds(0, 0, canvas.width, canvas.height)
        d.draw(canvas)
        return bmp
    }
}
