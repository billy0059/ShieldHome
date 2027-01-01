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
 * Discovers installed Android TV (LEANBACK_LAUNCHER) and optional sideloaded apps.
 * Caps decoded banner bitmaps to 320x180 (exact 1080p tile resolution), skips loading redundant
 * icons when a banner is present, recycles temporary Palette bitmaps, and caches results in-memory
 * to minimize Native Heap consumption.
 */
class AppRepository(private val context: Context) {

    companion object {
        private const val MAX_BANNER_W = 320
        private const val MAX_BANNER_H = 180
        private const val MAX_ICON_SIZE = 128
    }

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
    private val infoCache = mutableMapOf<String, TvAppInfo>()

    fun invalidateCache() {
        infoCache.clear()
    }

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
            seen[pkg] = infoCache.getOrPut(pkg) { buildAppInfo(pm, ri, isLeanback = true) }
        }

        // 2. Optional sideloaded phone/tablet apps
        if (includeMobileApps) {
            val mobileIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val mobileList = pm.queryIntentActivities(mobileIntent, PackageManager.MATCH_ALL)
            for (ri in mobileList) {
                val pkg = ri.activityInfo.packageName
                if (pkg == selfPkg || seen.containsKey(pkg)) continue
                seen[pkg] = infoCache.getOrPut(pkg) { buildAppInfo(pm, ri, isLeanback = false) }
            }
        }

        // Prune uninstalled packages from cache
        infoCache.keys.retainAll(seen.keys)

        seen.values.sortedBy { it.label.lowercase() }
    }

    fun resolveDockApps(allApps: List<TvAppInfo>, savedDock: List<String>): List<TvAppInfo> {
        val byPkg = allApps.associateBy { it.packageName }
        if (savedDock.isNotEmpty()) {
            val resolved = savedDock.mapNotNull { byPkg[it] }
            if (resolved.isNotEmpty()) return resolved.take(7)
        }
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
        val banner = loadCappedBanner(pm, ri)
        // Skip decoding icon completely when a banner exists (saves significant Native Heap!)
        val icon = if (banner == null) {
            try {
                capDrawable(ri.loadIcon(pm), MAX_ICON_SIZE, MAX_ICON_SIZE)
            } catch (_: Exception) {
                null
            }
        } else {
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

    private fun loadCappedBanner(pm: PackageManager, ri: ResolveInfo): Drawable? {
        val raw = run {
            val bannerRes = ri.activityInfo.banner.takeIf { it != 0 }
                ?: ri.activityInfo.applicationInfo.banner.takeIf { it != 0 }
            if (bannerRes != null) {
                try {
                    val res = pm.getResourcesForApplication(ri.activityInfo.applicationInfo)
                    val d = res.getDrawableForDensity(bannerRes, DisplayMetrics.DENSITY_XHIGH, null)
                    if (d != null) return@run d
                } catch (_: Exception) {
                }
            }
            try {
                ri.activityInfo.loadBanner(pm)
            } catch (_: Exception) {
                null
            }
        } ?: return null

        return capDrawable(raw, MAX_BANNER_W, MAX_BANNER_H)
    }

    private fun capDrawable(d: Drawable, maxW: Int, maxH: Int): Drawable {
        if (d is BitmapDrawable) {
            val bmp = d.bitmap
            if (bmp != null && !bmp.isRecycled && (bmp.width > maxW || bmp.height > maxH)) {
                val scale = minOf(maxW.toFloat() / bmp.width, maxH.toFloat() / bmp.height)
                val tw = (bmp.width * scale).toInt().coerceAtLeast(1)
                val th = (bmp.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(bmp, tw, th, true)
                return BitmapDrawable(context.resources, scaled)
            }
        }
        return d
    }

    private fun extractMutedAmbientColor(drawable: Drawable?): Int {
        val defaultTint = Color.rgb(28, 32, 38)
        if (drawable == null) return defaultTint
        var tempBmp: Bitmap? = null
        return try {
            val (bmp, ownsBitmap) = drawableToSmallBitmap(drawable)
            if (ownsBitmap) tempBmp = bmp
            val palette = Palette.from(bmp).maximumColorCount(8).generate()
            val raw = palette.getDarkMutedColor(
                palette.getMutedColor(
                    palette.getDominantColor(defaultTint)
                )
            )
            val hsv = FloatArray(3)
            Color.colorToHSV(raw, hsv)
            hsv[1] = hsv[1].coerceAtMost(0.42f)
            hsv[2] = hsv[2].coerceIn(0.14f, 0.28f)
            Color.HSVToColor(hsv)
        } catch (_: Exception) {
            defaultTint
        } finally {
            tempBmp?.recycle()
        }
    }

    private fun drawableToSmallBitmap(d: Drawable): Pair<Bitmap, Boolean> {
        if (d is BitmapDrawable && d.bitmap != null && !d.bitmap.isRecycled) {
            val src = d.bitmap
            val scaled = Bitmap.createScaledBitmap(src, 48, 27, true)
            return scaled to (scaled !== src)
        }
        val bmp = Bitmap.createBitmap(48, 27, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        d.setBounds(0, 0, canvas.width, canvas.height)
        d.draw(canvas)
        return bmp to true
    }
}
