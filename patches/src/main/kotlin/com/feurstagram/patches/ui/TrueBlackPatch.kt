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
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction51l
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.feurstagram.patches.shared.Constants.COMPATIBILITY_INSTAGRAM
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

context(ctx: BytecodePatchContext)
private fun blackenLiterals(logger: Logger, resources: Int) {
    // Find first, change after: changing a class while walking the class list isn't safe.
    val found = ArrayList<ClassDef>()
    ctx.classDefForEach { classDef ->
        val hit = classDef.methods.any { method ->
            method.implementation?.instructions?.any { replacement(it) != null } == true
        }
        if (hit) found += classDef
    }

    var literals = 0
    for (classDef in found) {
        val mutableClass = ctx.mutableClassDefBy(classDef)
        for (method in classDef.methods) {
            val instructions = method.implementation?.instructions?.toList() ?: continue
            if (instructions.none { replacement(it) != null }) continue
            val mutableMethod = mutableClass.findMutableMethodOf(method)
            instructions.forEachIndexed { index, instruction ->
                val new = replacement(instruction) ?: return@forEachIndexed
                mutableMethod.replaceInstruction(index, new)
                literals++
            }
        }
    }
    logger.info("True black: $resources colour resources, $literals colour literals in ${found.size} classes")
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
