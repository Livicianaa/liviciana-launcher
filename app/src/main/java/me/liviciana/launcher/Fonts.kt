package me.liviciana.launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.os.Build
import androidx.annotation.FontRes
import androidx.core.content.res.ResourcesCompat

object Fonts {

    @Volatile
    private var clockTypeface: Typeface? = null

    @Volatile
    private var titleTypeface: Typeface? = null

    @Volatile
    private var bodyTypeface: Typeface? = null

    fun clock(ctx: Context): Typeface {
        return clockTypeface ?: synchronized(this) {
            clockTypeface ?: loadVariable(ctx, R.font.fredoka, R.font.fredoka_bold, 700, true)
                .also { clockTypeface = it }
        }
    }

    fun title(ctx: Context): Typeface {
        return titleTypeface ?: synchronized(this) {
            titleTypeface ?: loadVariable(ctx, R.font.fredoka, R.font.fredoka_semibold, 600, true)
                .also { titleTypeface = it }
        }
    }

    fun body(ctx: Context): Typeface {
        return bodyTypeface ?: synchronized(this) {
            bodyTypeface ?: loadVariable(ctx, R.font.inter, R.font.inter_medium, 500, false)
                .also { bodyTypeface = it }
        }
    }

    private fun loadVariable(
        ctx: Context,
        @FontRes ttfRes: Int,
        @FontRes xmlRes: Int,
        weight: Int,
        withInterFallback: Boolean
    ): Typeface {
        val appCtx = ctx.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val primaryFont = Font.Builder(appCtx.resources, ttfRes)
                    .setWeight(weight)
                    .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                    .setFontVariationSettings("'wght' $weight")
                    .build()
                val primaryFamily = FontFamily.Builder(primaryFont).build()
                val builder = Typeface.CustomFallbackBuilder(primaryFamily)
                    .setSystemFallback("sans-serif")
                    .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
                if (withInterFallback) {
                    val interFallback = Font.Builder(appCtx.resources, R.font.inter)
                        .setWeight(weight)
                        .setSlant(FontStyle.FONT_SLANT_UPRIGHT)
                        .setFontVariationSettings("'wght' $weight")
                        .build()
                    builder.addCustomFallback(FontFamily.Builder(interFallback).build())
                }
                return builder.build()
            } catch (_: Exception) {
            }
        }
        val fromXml = try {
            ResourcesCompat.getFont(appCtx, xmlRes)
        } catch (_: Exception) {
            null
        }
        if (fromXml != null) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(fromXml, weight, false)
            } else {
                fromXml
            }
        }
        val base = try {
            ResourcesCompat.getFont(appCtx, ttfRes)
        } catch (_: Exception) {
            null
        } ?: Typeface.DEFAULT
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(base, weight, false)
        } else {
            base
        }
    }
}
