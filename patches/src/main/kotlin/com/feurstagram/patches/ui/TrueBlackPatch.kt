package com.feurstagram.patches.ui

import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.util.findMutableMethodOf
import app.morphe.util.forEachChildElement
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.BuilderInstruction
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction31i
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction51l
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction35c
import com.android.tools.smali.dexlib2.iface.instruction.formats.Instruction3rc
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
import com.feurstagram.patches.shared.Constants.EXTENSION
import com.feurstagram.patches.shared.Constants.EXTENSION_PACKAGE
import java.util.logging.Logger

/**
 * Instagram's dark mode isn't black: since the 2025 redesign its background is "Prism black",
 * #0C1014, a dark blue-grey. This makes it pure black (#000000), like the old AMOLED dark mode.
 *
 * The colour lives in two places:
 *  - resources: igds_prism_black and its see-through variants (res/values/colors.xml), which the
 *    dark themes use for igds_color_primary_background, the status bar, media backgrounds...
 *  - code: the Compose screens (the Messages inbox, among others) take their palette from
 *    BasePrismColors / BasePrismColorsV2, built from colour literals, and a few views draw it
 *    directly. Every literal with that colour, at any opacity, gets the same colour in black.
 *
 *  - paint time: some screens get the colour another way (strings parsed at runtime, server-driven
 *    styles, colour maths). So every call that paints a solid colour (Paint.setColor,
 *    View.setBackgroundColor, Canvas.drawColor, ColorDrawable/GradientDrawable.setColor, the
 *    window's bars, ColorStateList.valueOf, Color.parseColor) is routed through TrueBlack in the
 *    extension, which turns that colour black as it's painted, wherever it came from.
 *
 * Only that one colour changes. Raised surfaces (search bar, chips, sheets) keep their greys, so
 * they still stand out from the background. In light mode the same colour is used for text,
 * which becomes #000000 too: no visible difference.
 */
private const val PRISM_RGB = 0x0C1014

/** The same colour in black, keeping its opacity; null if [argb] isn't Prism black. */
private fun blackFor(argb: Int): Int? {
    if (argb and 0xFFFFFF != PRISM_RGB) return null
    if (argb ushr 24 == 0) return null          // fully see-through: the colour never shows
    return argb and 0xFF000000.toInt()
}

@Suppress("unused")
val trueBlackPatch = resourcePatch(
    name = "True black dark mode",
    description = "Makes dark mode's background pure black (#000000) instead of Instagram's " +
        "dark blue-grey (#0C1014).",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)

    var bytecode: BytecodePatchContext? = null
    dependsOn(
        bytecodePatch {
            extendWith(EXTENSION)
            execute { bytecode = this }
        },
    )

    execute {
        val logger = Logger.getLogger("TrueBlack")
        val hex = Regex("^#([0-9a-fA-F]{2})0[cC]1014$")
        var resources = 0
        for (path in listOf("res/values/colors.xml", "res/values-night/colors.xml")) {
            if (!get(path, copy = false).exists()) continue
            document(path).use { doc ->
                doc.documentElement.forEachChildElement { el ->
                    if (el.tagName != "color") return@forEachChildElement
                    val m = hex.matchEntire(el.textContent.trim()) ?: return@forEachChildElement
                    if (m.groupValues[1] == "00") return@forEachChildElement
                    el.textContent = "#" + m.groupValues[1] + "000000"
                    resources++
                }
            }
        }

        context(bytecode!!) { blackenLiterals(logger, resources) }
        bytecode = null
    }
}

private const val TRUE_BLACK = "$EXTENSION_PACKAGE/TrueBlack;"

/** A framework call that paints a colour, and the TrueBlack stand-in that paints it black instead. */
private class Reroute(val name: String, val params: List<String>, val receiver: String?, val wrapper: String, val wrapperParams: List<String>, val returns: String = "V")

private val reroutes = listOf(
    Reroute("setColor", listOf("I"), "Landroid/graphics/Paint;", "paintSetColor", listOf("Landroid/graphics/Paint;", "I")),
    Reroute("setColor", listOf("J"), "Landroid/graphics/Paint;", "paintSetColorLong", listOf("Landroid/graphics/Paint;", "J")),
    Reroute("setBackgroundColor", listOf("I"), "Landroid/view/View;", "viewSetBackgroundColor", listOf("Landroid/view/View;", "I")),
    Reroute("drawColor", listOf("I"), "Landroid/graphics/Canvas;", "canvasDrawColor", listOf("Landroid/graphics/Canvas;", "I")),
    Reroute("setColor", listOf("I"), "Landroid/graphics/drawable/ColorDrawable;", "colorDrawableSetColor", listOf("Landroid/graphics/drawable/ColorDrawable;", "I")),
    Reroute("setColor", listOf("I"), "Landroid/graphics/drawable/GradientDrawable;", "gradientSetColor", listOf("Landroid/graphics/drawable/GradientDrawable;", "I")),
    Reroute("setStatusBarColor", listOf("I"), "Landroid/view/Window;", "windowSetStatusBarColor", listOf("Landroid/view/Window;", "I")),
    Reroute("setNavigationBarColor", listOf("I"), "Landroid/view/Window;", "windowSetNavigationBarColor", listOf("Landroid/view/Window;", "I")),
)

/** Framework classes that are Views (a call on any of them, or on an app class built on one, is a View's). */
private fun isFrameworkView(type: String) =
    type == "Landroid/view/View;" || type == "Landroid/view/ViewGroup;" || type == "Landroid/view/SurfaceView;" ||
        type == "Landroid/view/TextureView;" || type == "Landroid/webkit/WebView;" || type.startsWith("Landroid/widget/")

context(ctx: BytecodePatchContext)
private fun blackenLiterals(logger: Logger, resources: Int) {
    // Every app class's parent, to tell which framework class an app class is built on.
    val parents = HashMap<String, String?>()
    ctx.classDefForEach { parents[it.type] = it.superclass }
    fun frameworkBase(type: String): String {
        var t = type
        repeat(32) { t = parents[t] ?: return t }
        return t
    }
    fun receiverMatches(defining: String, wanted: String): Boolean {
        val base = if (parents.containsKey(defining)) frameworkBase(defining) else defining
        return when (wanted) {
            "Landroid/view/View;" -> isFrameworkView(base)
            "Landroid/graphics/Paint;" -> base == "Landroid/graphics/Paint;" || base == "Landroid/text/TextPaint;"
            else -> base == wanted
        }
    }

    /** The stand-in for a virtual or static call, or null if it paints no colour. */
    fun reroute(instruction: Instruction): BuilderInstruction? {
        val op = instruction.opcode
        val range = op == Opcode.INVOKE_VIRTUAL_RANGE || op == Opcode.INVOKE_STATIC_RANGE
        if (op != Opcode.INVOKE_VIRTUAL && op != Opcode.INVOKE_STATIC && !range) return null
        val ref = (instruction as ReferenceInstruction).reference as? MethodReference ?: return null
        val params = ref.parameterTypes.map { it.toString() }
        val target: ImmutableMethodReference = when {
            op == Opcode.INVOKE_STATIC || op == Opcode.INVOKE_STATIC_RANGE -> when {
                ref.definingClass == "Landroid/content/res/ColorStateList;" && ref.name == "valueOf" && params == listOf("I") ->
                    ImmutableMethodReference(TRUE_BLACK, "colorStateList", listOf("I"), "Landroid/content/res/ColorStateList;")
                ref.definingClass == "Landroid/graphics/Color;" && ref.name == "parseColor" && params == listOf("Ljava/lang/String;") ->
                    ImmutableMethodReference(TRUE_BLACK, "parseColor", listOf("Ljava/lang/String;"), "I")
                else -> return null
            }
            else -> {
                if (ref.returnType != "V") return null
                val r = reroutes.firstOrNull { it.name == ref.name && it.params == params && receiverMatches(ref.definingClass, it.receiver!!) }
                    ?: return null
                ImmutableMethodReference(TRUE_BLACK, r.wrapper, r.wrapperParams, r.returns)
            }
        }
        return if (range) {
            val i = instruction as Instruction3rc
            BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, i.startRegister, i.registerCount, target)
        } else {
            val i = instruction as Instruction35c
            BuilderInstruction35c(Opcode.INVOKE_STATIC, i.registerCount, i.registerC, i.registerD, i.registerE, i.registerF, i.registerG, target)
        }
    }

    fun change(instruction: Instruction) = replacement(instruction) ?: reroute(instruction)

    // Find first, change after: changing a class while walking the class list isn't safe.
    val found = ArrayList<ClassDef>()
    ctx.classDefForEach { classDef ->
        if (classDef.type.startsWith(EXTENSION_PACKAGE)) return@classDefForEach   // TrueBlack itself paints
        val hit = classDef.methods.any { method ->
            method.implementation?.instructions?.any { change(it) != null } == true
        }
        if (hit) found += classDef
    }

    var literals = 0
    var calls = 0
    for (classDef in found) {
        val mutableClass = ctx.mutableClassDefBy(classDef)
        for (method in classDef.methods) {
            val instructions = method.implementation?.instructions?.toList() ?: continue
            if (instructions.none { change(it) != null }) continue
            val mutableMethod = mutableClass.findMutableMethodOf(method)
            instructions.forEachIndexed { index, instruction ->
                // Same size, same registers, in place: jumps to this instruction still land on it.
                replacement(instruction)?.let { mutableMethod.replaceInstruction(index, it); literals++; return@forEachIndexed }
                reroute(instruction)?.let { mutableMethod.replaceInstruction(index, it); calls++ }
            }
        }
    }
    logger.info("True black: $resources colour resources, $literals colour literals, $calls painting calls in ${found.size} classes")
}

/** A copy of [instruction] loading black instead of Prism black, or null if it loads anything else. */
private fun replacement(instruction: Instruction): BuilderInstruction? =
    when (instruction.opcode) {
        Opcode.CONST -> {
            val v = (instruction as NarrowLiteralInstruction).narrowLiteral
            blackFor(v)?.let { BuilderInstruction31i(Opcode.CONST, (instruction as OneRegisterInstruction).registerA, it) }
        }
        Opcode.CONST_WIDE_32 -> {
            // A colour as a Long (Compose's Color(Long)), small enough for 32 bits, sign-extended.
            val v = (instruction as NarrowLiteralInstruction).narrowLiteral
            blackFor(v)?.let { BuilderInstruction31i(Opcode.CONST_WIDE_32, (instruction as OneRegisterInstruction).registerA, it) }
        }
        Opcode.CONST_WIDE -> {
            // A colour as a Long, e.g. Color(0xFF0C1014): 0x00000000_FF0C1014.
            val v = (instruction as WideLiteralInstruction).wideLiteral
            val high = (v ushr 32).toInt()
            if (high != 0 && high != -1) null
            else blackFor(v.toInt())?.let { low ->
                val out = (v and -0x100000000L) or (low.toLong() and 0xFFFFFFFFL)
                BuilderInstruction51l(Opcode.CONST_WIDE, (instruction as OneRegisterInstruction).registerA, out)
            }
        }
        else -> null
    }
