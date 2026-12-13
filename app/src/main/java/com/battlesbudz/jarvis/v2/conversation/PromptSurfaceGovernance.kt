package com.battlesbudz.jarvis.v2.conversation

/** Small checks for prompt templates and inventories; prompt assembly remains with its owners. */
internal object PromptSurfaceGovernance {
    private val unresolvedPlaceholder = Regex("""\$\{[^{}]+}|\{\{[^{}]+}}""")

    fun requireNoUnfilledPlaceholders(template: String) {
        require(!unresolvedPlaceholder.containsMatchIn(template)) {
            "Prompt template contains an unfilled placeholder"
        }
    }

    fun requireSystemLayerHasNoToolNames(systemLayer: String, toolNames: Iterable<String>) {
        val namedTool = toolNames.firstOrNull { name ->
            name.isNotBlank() && Regex("(?i)(?<![A-Za-z0-9_])" + Regex.escape(name) + "(?![A-Za-z0-9_])")
                .containsMatchIn(systemLayer)
        }
        require(namedTool == null) { "System layer names a tool: $namedTool" }
    }

    /**
     * Budget ceilings for prompt surfaces (pass 33, 2026-12-05): a surface may grow
     * up to its budget without tripping the guard; only growth past the ceiling
     * fails. Deliberate prompt edits no longer need a re-pin. A budgeted surface
     * that no longer exists still fails — the inventory itself must stay accurate.
     */
    fun requireWithinBudgets(budgets: Map<String, Int>, actual: Map<String, Int>) {
        require(budgets.isNotEmpty()) { "Prompt surface budget inventory is empty" }
        val missing = budgets.keys - actual.keys
        val overBudget = (budgets.keys intersect actual.keys)
            .filter { actual[it]!! > budgets[it]!! }
            .associateWith { actual[it]!! to budgets[it]!! }
        require(missing.isEmpty() && overBudget.isEmpty()) {
            buildString {
                append("Prompt surface sizes exceed their budgets")
                if (missing.isNotEmpty()) append("; missing=").append(missing.sorted())
                if (overBudget.isNotEmpty()) append("; over-budget=").append(overBudget)
            }
        }
    }
}
