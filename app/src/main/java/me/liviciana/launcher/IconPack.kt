package me.liviciana.launcher

import android.content.Context
import android.content.res.Resources
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import androidx.core.content.res.ResourcesCompat
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.util.Calendar

class IconPack(context: Context) {

    private val appContext = context.applicationContext
    private val pm = appContext.packageManager
    private val lock = Any()

    private var loaded = false
    private var packResources: Resources? = null
    private val componentDrawables = HashMap<String, String>()
    private val packageDrawables = HashMap<String, String>()

    fun invalidate() {
        synchronized(lock) {
            loaded = false
            packResources = null
            componentDrawables.clear()
            packageDrawables.clear()
        }
    }

    fun loadIcon(pkg: String, cls: String, fallbackProvider: () -> Drawable?): Drawable {
        ensureLoaded()
        val drawableName = resolveDrawableName(pkg, cls)
        if (drawableName != null) {
            val res = packResources
            if (res != null) {
                val resId = res.getIdentifier(drawableName, "drawable", ARCTICONS_PACKAGE)
                if (resId != 0) {
                    val packIcon = try {
                        ResourcesCompat.getDrawable(res, resId, null)
                    } catch (_: Exception) {
                        null
                    }
                    if (packIcon != null) {
                        val target = if (packIcon is AdaptiveIconDrawable && packIcon.foreground != null) {
                            packIcon.foreground.mutate()
                        } else {
                            packIcon.mutate()
                        }
                        target.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
                        return target
                    }
                }
            }
        }
        val raw = try {
            fallbackProvider()
        } catch (_: Exception) {
            null
        } ?: pm.defaultActivityIcon
        val mutated = raw.mutate()
        val matrix = ColorMatrix().apply { setSaturation(0f) }
        mutated.colorFilter = ColorMatrixColorFilter(matrix)
        return mutated
    }

    private fun resolveDrawableName(pkg: String, cls: String): String? {
        if (componentDrawables.isEmpty() && packageDrawables.isEmpty()) return null
        if (cls.isNotEmpty()) {
            componentDrawables["ComponentInfo{$pkg/$cls}"]?.let { return it }
            if (cls.startsWith(pkg)) {
                val shortCls = cls.removePrefix(pkg)
                componentDrawables["ComponentInfo{$pkg/$shortCls}"]?.let { return it }
            }
        }
        return packageDrawables[pkg]
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            loaded = true
            val res = try {
                pm.getResourcesForApplication(ARCTICONS_PACKAGE)
            } catch (_: Exception) {
                null
            } ?: return
            packResources = res
            val parsedFromRes = parseFromResXml(res)
            if (!parsedFromRes) {
                parseFromAssetsXml(res)
            }
        }
    }

    private fun parseFromResXml(res: Resources): Boolean {
        val xmlId = res.getIdentifier("appfilter", "xml", ARCTICONS_PACKAGE)
        if (xmlId == 0) return false
        val parser = try {
            res.getXml(xmlId)
        } catch (_: Exception) {
            return false
        }
        return try {
            parseAppFilter(parser)
            true
        } catch (_: Exception) {
            false
        } finally {
            try {
                parser.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun parseFromAssetsXml(res: Resources): Boolean {
        return try {
            res.assets.open("appfilter.xml").use { input ->
                val factory = XmlPullParserFactory.newInstance()
                val parser = factory.newPullParser()
                parser.setInput(input, "UTF-8")
                parseAppFilter(parser)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun parseAppFilter(parser: XmlPullParser) {
        val dayOfMonth = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "item" -> {
                        val component = parser.getAttributeValue(null, "component")
                        val drawable = parser.getAttributeValue(null, "drawable")
                        if (!component.isNullOrBlank() && !drawable.isNullOrBlank()) {
                            registerEntry(component.trim(), drawable.trim())
                        }
                    }
                    "calendar" -> {
                        val component = parser.getAttributeValue(null, "component")
                        val prefix = parser.getAttributeValue(null, "prefix")
                        if (!component.isNullOrBlank() && !prefix.isNullOrBlank()) {
                            registerEntry(component.trim(), "${prefix.trim()}$dayOfMonth")
                        }
                    }
                }
            }
            event = parser.next()
        }
    }

    private fun registerEntry(component: String, drawable: String) {
        componentDrawables[component] = drawable
        if (component.startsWith("ComponentInfo{") && component.endsWith("}")) {
            val inner = component.substring("ComponentInfo{".length, component.length - 1)
            val slash = inner.indexOf('/')
            if (slash > 0 && slash < inner.length - 1) {
                val pkg = inner.substring(0, slash)
                val cls = inner.substring(slash + 1)
                if (cls.startsWith(".")) {
                    componentDrawables["ComponentInfo{$pkg/$pkg$cls}"] = drawable
                }
                packageDrawables.putIfAbsent(pkg, drawable)
            }
        }
    }

    companion object {
        const val ARCTICONS_PACKAGE = "com.donnnno.arcticons.daynight"
    }
}
