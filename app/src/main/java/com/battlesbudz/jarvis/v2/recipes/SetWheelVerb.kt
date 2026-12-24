package com.battlesbudz.jarvis.v2.recipes

/** Deterministic planning and validation for NumberPicker-backed wheel controls. */
object SetWheelVerb {
    const val MAX_STEPS = 500
    private val placeholder = Regex("\\{[a-z][a-z0-9_]*}")

    fun isWheelClass(className: String): Boolean =
        className == "NumberPicker" || className.endsWith(".NumberPicker")

    fun validate(fields: Map<String, String>, requireTarget: Boolean = true): List<String> {
        val errors = mutableListOf<String>()
        val text = fields["text"]?.takeIf { it.isNotBlank() } ?: fields["target_text"]?.takeIf { it.isNotBlank() }
        val viewId = fields["view_id"]?.takeIf { it.isNotBlank() }
        if (requireTarget && text == null && viewId == null)
            errors += "set_wheel needs text or view_id to identify a target"
        val value = fields["value"]
        if (value == null || (value.isBlank() && !placeholder.matches(value)) ||
            (!placeholder.matches(value) && value.toIntOrNull() == null))
            errors += "set_wheel value must be an integer or whole-field placeholder"
        return errors
    }

    sealed interface Plan {
        data class Steps(val direction: String, val count: Int) : Plan
        data class Refused(val reason: String) : Plan
    }

    fun plan(current: Int, min: Int, max: Int, target: Int): Plan {
        if (target !in min..max) return Plan.Refused("Target $target is outside the wheel range $min..$max.")
        val delta = target.toLong() - current.toLong()
        if (kotlin.math.abs(delta) > MAX_STEPS)
            return Plan.Refused("Setting the wheel would require more than $MAX_STEPS steps.")
        return if (delta > 0) Plan.Steps("scroll_forward", delta.toInt())
        else if (delta < 0) Plan.Steps("scroll_backward", (-delta).toInt())
        else Plan.Steps("scroll_forward", 0)
    }
}
