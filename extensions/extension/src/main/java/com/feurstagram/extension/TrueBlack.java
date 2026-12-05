package com.feurstagram.extension;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.Window;

/**
 * True black, at the moment colours are painted.
 *
 * Instagram's dark background, "Prism black" #0C1014, doesn't only come from its colour resources
 * and palette constants (TrueBlackPatch changes those): some screens get it from strings parsed at
 * runtime, server-driven styles or colour maths. So every call in the app that paints a solid
 * colour (Paint.setColor, View.setBackgroundColor, Canvas.drawColor, a window's bars...) is routed
 * through here, and that colour, at any opacity, becomes black.
 *
 * Only colours within a hair of #0C1014 change. Raised surfaces (#1C1F23, #25292E...) keep
 * their greys. In light mode the same colour is used for some text: it becomes #000000, which
 * looks the same.
 */
public final class TrueBlack {
    private TrueBlack() {}

    /** [argb], or black at the same opacity if it's Instagram's dark blue-grey. */
    public static int c(int argb) {
        int b = argb & 0xFF;
        if (b < 17 || b > 23) return argb;                 // cheap first: most colours stop here
        int g = (argb >> 8) & 0xFF;
        if (g < 13 || g > 19) return argb;
        int r = (argb >> 16) & 0xFF;
        if (r < 9 || r > 15) return argb;
        if ((argb >>> 24) == 0) return argb;              // fully see-through: never shows
        return argb & 0xFF000000;
    }

    /** The same for an Android colour long (API 29+), when it's plain sRGB. */
    public static long cl(long color) {
        if ((color & 0x3FL) != 0) return color;            // another colour space: leave it
        int argb = (int) (color >>> 32);
        int black = c(argb);
        return black == argb ? color : ((long) black & 0xFFFFFFFFL) << 32;
    }

    // Stand-ins for the framework calls; each does exactly what the original call did.

    public static void paintSetColor(Paint p, int color) { p.setColor(c(color)); }

    public static void paintSetColorLong(Paint p, long color) { p.setColor(cl(color)); }

    public static void viewSetBackgroundColor(View v, int color) { v.setBackgroundColor(c(color)); }

    public static void canvasDrawColor(Canvas canvas, int color) { canvas.drawColor(c(color)); }

    public static void colorDrawableSetColor(ColorDrawable d, int color) { d.setColor(c(color)); }

    public static void gradientSetColor(GradientDrawable d, int color) { d.setColor(c(color)); }

    public static void windowSetStatusBarColor(Window w, int color) { w.setStatusBarColor(c(color)); }

    public static void windowSetNavigationBarColor(Window w, int color) { w.setNavigationBarColor(c(color)); }

    public static ColorStateList colorStateList(int color) { return ColorStateList.valueOf(c(color)); }

    public static int parseColor(String s) { return c(android.graphics.Color.parseColor(s)); }
}
