package com.battlesbudz.jarvis.v2.privilege

import org.json.JSONArray
import org.json.JSONObject

/** Pure input fences for the deliberately narrow AppFunction helper operation. */
object AppFunctionCommandValidation {
    private val packagePattern = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val functionPattern = Regex("^[A-Za-z0-9_.\\-]{1,200}$")

    /** Returns a refusal reason, or null when the complete argument tuple is valid. */
    fun invalidReason(operation: String?, packageName: String?, functionId: String?, parametersJson: String?): String? {
        if (operation != "list" && operation != "execute") return "operation must be list or execute"
        if (packageName == null || !packagePattern.matches(packageName)) return "packageName has invalid syntax"
        if (operation == "list") {
            if (functionId != "" || parametersJson != "") return "list requires empty functionId and parametersJson"
            return null
        }
        if (functionId == null || !functionPattern.matches(functionId)) return "functionId has invalid syntax"
        if (parametersJson == null) return "parametersJson must be a JSON object or array"
        if (parametersJson.length > 8192) return "parametersJson exceeds 8192 characters"
        val validJsonObjectOrArray = try {
            JSONObject(parametersJson)
            true
        } catch (_: Exception) {
            try { JSONArray(parametersJson); true } catch (_: Exception) { false }
        }
        if (!validJsonObjectOrArray) return "parametersJson must be a JSON object or array"
        return null
    }
}
