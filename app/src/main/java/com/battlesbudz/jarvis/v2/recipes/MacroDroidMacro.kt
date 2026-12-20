package com.battlesbudz.jarvis.v2.recipes

import org.json.JSONArray
import org.json.JSONObject

/** Runtime importer/interpreter. The placeholder step only satisfies the legacy registry schema;
 * macroText is the byte-for-byte program and is never converted into recipe steps. */
object MacroDroidMacro {
    sealed interface Result { data class Accepted(val recipe: Recipe) : Result; data class Rejected(val errors: List<String>) : Result }
    private val actionTypes = setOf("SetVariableAction","IfConditionAction","ElseIfConditionAction","ElseAction","EndIfAction","PauseAction","UIInteractionAction","LaunchActivityAction","PressBackAction","ControlMediaAction","SendIntentAction","SetBrightnessAction","ToastAction","CameraFlashLightAction","VolumeIncrementDecrementAction","TakePictureAction","LaunchHomeScreenAction","TakeScreenshotAction","ClipboardAction","WriteToFileAction","HttpServerResponseAction")
    private val constraints = setOf("MacroDroidVariableConstraint", "ActiveApplicationConstraint")
    private val namePattern = Regex("^[a-z][a-z0-9-]{1,63}$")
    private val inputPattern = Regex("^[a-z][a-z0-9_]{0,31}$")
    fun isMacroText(text: String): Boolean = try { JSONObject(text).optJSONObject("macro")?.optJSONArray("m_actionList") != null } catch (_: Exception) { false }

    fun parse(text: String): Result {
        if (text.toByteArray(Charsets.UTF_8).size > 2 * 1024 * 1024) return Result.Rejected(listOf("macro exceeds 2 MiB"))
        val root = try { JSONObject(text) } catch (e: Exception) { return Result.Rejected(listOf("invalid MacroDroid JSON: ${e.message}")) }
        val macro = root.optJSONObject("macro") ?: return Result.Rejected(listOf("missing macro object"))
        val actions = macro.optJSONArray("m_actionList") ?: return Result.Rejected(listOf("macro.m_actionList must be an array"))
        val errors = mutableListOf<String>()
        if (actions.length() !in 1..5000) errors += "macro.m_actionList must contain 1..5000 actions (got ${actions.length()})"
        val stack = mutableListOf<Boolean>()
        for (i in 0 until actions.length()) {
            val a = actions.optJSONObject(i)
            if (a == null) { errors += "action $i must be an object"; continue }
            val type = a.optString("m_classType")
            if (type !in actionTypes) errors += "action $i unsupported type '$type'"
            when (type) {
                "IfConditionAction" -> stack.add(false)
                "ElseIfConditionAction", "ElseAction" -> if (stack.isEmpty()) errors += "action $i $type outside If" else {
                    if (type == "ElseAction") { if (stack.last()) errors += "action $i duplicate Else"; stack[stack.lastIndex] = true }
                    else if (stack.last()) errors += "action $i ElseIf after Else"
                }
                "EndIfAction" -> if (stack.isEmpty()) errors += "action $i EndIf without If" else stack.removeAt(stack.lastIndex)
                "UIInteractionAction" -> {
                    val c = a.optJSONObject("uiInteractionConfiguration")
                    if (a.optInt("action", -1) !in setOf(0,1,4,6)) errors += "action $i unsupported UIInteractionAction action ${a.optInt("action", -1)}"
                    if (c?.optString("type").orEmpty() !in setOf("Click","Paste","Gesture")) errors += "action $i unsupported UIInteractionAction config type '${c?.optString("type")}'"
                }
            }
            val list = a.optJSONArray("m_constraintList") ?: JSONArray()
            for (j in 0 until list.length()) {
                val c = list.optJSONObject(j) ?: continue
                val ct = c.optString("m_classType")
                if (ct !in constraints) errors += "action $i unsupported constraint type '$ct'"
                if (ct == "MacroDroidVariableConstraint" &&
                    (!c.has("m_stringComparisonType") || c.optInt("m_stringComparisonType", -1) != 0))
                    errors += "action $i MacroDroidVariableConstraint comparison type ${c.opt("m_stringComparisonType") ?: "missing"} unsupported (equals only)"
            }
        }
        if (stack.isNotEmpty()) errors += "unbalanced If: ${stack.size} missing EndIfAction"
        if (errors.isNotEmpty()) return Result.Rejected(errors.distinct())
        val title = macro.optString("m_name").trim().ifBlank { return Result.Rejected(listOf("macro.m_name is required")) }
        val name = title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        if (!namePattern.matches(name)) return Result.Rejected(listOf("macro name '$title' produces invalid recipe name '$name' (must match ^[a-z][a-z0-9-]{1,63}$; 2..64 characters)"))
        val desc = macro.optString("m_description")
        val trailingVersion = Regex("v(\\d+)\\s*$", RegexOption.IGNORE_CASE)
        val version = Regex("router\\s+v(\\d+)", RegexOption.IGNORE_CASE).find(desc)?.groupValues?.get(1)?.toIntOrNull()
            ?: trailingVersion.find(title)?.groupValues?.get(1)?.toIntOrNull()
            ?: trailingVersion.find(desc)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val trigger = macro.optJSONArray("m_triggerList")?.let { (0 until it.length()).mapNotNull(it::optJSONObject).firstOrNull { t -> t.has("variableWhiteList") } }
        val vars = trigger?.optJSONArray("variableWhiteList")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }
            ?: macro.optJSONArray("localVariables")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("m_name") } }.orEmpty()
        val bad = vars.filterNot { inputPattern.matches(it) }
        if (bad.isNotEmpty()) return Result.Rejected(listOf("invalid macro input names (must match ^[a-z][a-z0-9_]{0,31}$; 1..32 characters): ${bad.joinToString()}"))
        val inputs = vars.distinct().map { RecipeInput(it, RecipeInputType.STRING, false, maxLength=500, default="", sensitive=it.contains("token",true)||it.contains("password",true)) }
        return Result.Accepted(Recipe(name,version,title,RecipeClass.B,RecipeStatus.DRAFT,RecipeIdempotency.SAFE_TO_REPEAT,RecipeOnFailure.ESCALATE,false,false,inputs,steps=listOf(RecipeStep("write_audit",mapOf("value" to "macrodroid-macro"))),verify=listOf(RecipeVerify("manual","MacroDroid macro result read from its own pre_result/response")),source="macro",macroText=text))
    }

    suspend fun execute(recipe: Recipe, values: Map<String,String>, device: RecipeDevice, sleeper: suspend (Long)->Unit, log:(String)->Unit): RecipeOutcome {
        val macro = runCatching { JSONObject(recipe.macroText ?: "").getJSONObject("macro") }.getOrElse { return RecipeOutcome.Failed("Macro text is invalid") }
        val vars = mutableMapOf<String,String>()
        macro.optJSONArray("localVariables")?.let { arr -> for(i in 0 until arr.length()) arr.optJSONObject(i)?.let { v ->
            val n=v.optString("m_name"); if(n.isNotBlank()) vars[n]=when(v.optInt("m_type",2)){0->v.optInt("m_intValue").toString();1->v.optDouble("m_decimalValue").toString();3->v.optBoolean("m_booleanValue").toString();else->v.optString("m_stringValue")}
        } }
        recipe.inputs.forEach { vars[it.name]=values[it.name].orEmpty() }
        var unknownLogged=false; var response:String?=null; var launchSucceeded=false
        suspend fun expand(s:String):String {
            val foreground = if ("{fg_app_package}" in s) device.observe()?.foregroundPackage.orEmpty() else ""
            return Regex("\\{([^{}]+)\\}").replace(s) { m -> val key=m.groupValues[1]; when {
            key.startsWith("lv=")->vars[key.removePrefix("lv=")].orEmpty()
            key=="fg_app_package"->foreground
            else->{if(!unknownLogged){log("macro_unknown_magic=$key");unknownLogged=true};""}
            } }
        }
        data class Frame(val parent:Boolean,val disabled:Boolean,var branchActive:Boolean=false,var anyTaken:Boolean=false,var elseSeen:Boolean=false)
        val frames=mutableListOf<Frame>(); fun enabled()=frames.all { it.parent && !it.disabled && it.branchActive }
        suspend fun condition(a:JSONObject):Boolean {
            val arr=a.optJSONArray("m_constraintList")?:JSONArray(); if(arr.length()==0)return true
            val results=mutableListOf<Boolean>()
            for(i in 0 until arr.length()) { val c=arr.optJSONObject(i)?:continue
                results += when(c.optString("m_classType")) {
                    "MacroDroidVariableConstraint"->{val n=c.optJSONObject("m_variable")?.optString("m_name").orEmpty();val left=vars[n].orEmpty();val right=expand(c.optString("m_stringValue"));val eq=if(c.optBoolean("enableRegex")) runCatching{Regex(right).containsMatchIn(left)}.getOrDefault(false) else if(c.optBoolean("checkCase",true)) left==right else left.equals(right,true); if(c.optBoolean("m_stringEqual",true))eq else !eq}
                    "ActiveApplicationConstraint"->{val fg=device.observe()?.foregroundPackage;val ps=c.optJSONArray("m_packageNameList");val found=fg!=null&&ps!=null&&(0 until ps.length()).any{ps.optString(it)==fg};if(c.optBoolean("m_active",true)&&c.optBoolean("m_foreground",true))found else !found}
                    else->false
                }
            }; return if(a.optBoolean("m_isOrCondition"))results.any{it}else results.all{it}
        }
        val actions=macro.getJSONArray("m_actionList")
        for(i in 0 until actions.length()) { val a=actions.getJSONObject(i);val t=a.optString("m_classType");val dis=a.optBoolean("m_isDisabled")
            when(t){
                "IfConditionAction"->{val parent=enabled();val branchActive=parent&&!dis&&condition(a);frames+=Frame(parent,dis,branchActive,branchActive);if(parent&&!dis)log("macro_action=$i type=$t ok=$branchActive") ;continue}
                "ElseIfConditionAction"->{if(frames.isEmpty())return RecipeOutcome.Failed("Malformed ElseIf");val f=frames.last();f.branchActive=f.parent&&!f.disabled&&!dis&&!f.anyTaken&&!f.elseSeen&&condition(a);f.anyTaken=f.anyTaken||f.branchActive;if(f.parent&&!f.disabled&&!dis)log("macro_action=$i type=$t ok=${f.branchActive}");continue}
                "ElseAction"->{if(frames.isEmpty())return RecipeOutcome.Failed("Malformed Else");val f=frames.last();f.branchActive=f.parent&&!f.disabled&&!dis&&!f.anyTaken;f.elseSeen=true;f.anyTaken=f.anyTaken||f.branchActive;continue}
                "EndIfAction"->{if(frames.isEmpty())return RecipeOutcome.Failed("Malformed EndIf");frames.removeAt(frames.lastIndex);continue}
            }
            if(!enabled()||dis)continue
            suspend fun ex(k:String)=expand(a.optString(k))
            val ok=when(t){
                "SetVariableAction"->{if(a.optBoolean("m_userPrompt"))return RecipeOutcome.Failed("macro asks for user prompt, unsupported");val v=a.optJSONObject("m_variable")?:return RecipeOutcome.Failed("SetVariable missing variable");val n=v.optString("m_name");vars[n]=when(v.optInt("m_type",2)){0->{val old=vars[n]?.toIntOrNull()?:v.optInt("m_intValue");val base=a.optInt("m_newIntValue");(if(a.optBoolean("m_intValueIncrement"))old+base else if(a.optBoolean("m_intValueDecrement"))old-base else base).toString()};1->a.optDouble("m_newDoubleValue").toString();3->a.optBoolean("m_newBooleanValue").toString();else->ex("m_newStringValue")};true}
                "PauseAction"->{sleeper((a.optLong("m_delayInSeconds")*1000+a.optLong("m_delayInMilliSeconds")).coerceIn(0,30000));true}
                "LaunchActivityAction"->{val p=ex("m_packageToLaunch").ifBlank{ex("m_launchByPackageName")};if(!RecipeFences.validPackageName(p))return RecipeOutcome.Blocked("Macro launch package $p is invalid");device.launch(p).also { launchSucceeded = it }}
                "PressBackAction"->device.key(RecipeKey.BACK)
                "LaunchHomeScreenAction"->device.goHome()
                "ControlMediaAction"->{val x=a.optString("m_option");if(x !in RecipeFences.MEDIA_COMMANDS)return RecipeOutcome.Blocked("Macro media command $x is not allowlisted");device.media(x)}
                "VolumeIncrementDecrementAction"->device.volumeStep(if(a.optBoolean("m_volumeUp"))"up" else "down")
                "SetBrightnessAction"->{val x=a.optInt("m_brightnessPercent");if(x !in setOf(25,50,75,100))return RecipeOutcome.Blocked("Macro brightness $x is not allowlisted");device.setBrightness(x).dispatched}
                "CameraFlashLightAction"->device.torch(when(a.optInt("m_state")){0->"on";1->"off";else->"toggle"}).dispatched
                "ToastAction"->device.toast(ex("m_messageText"))
                "ClipboardAction"->device.clipboardWrite(ex("m_clipboardText"))
                // Deliberate divergence: Faraday does not write arbitrary macro paths or take
                // silent photos/screenshots; router branches already report dispatched_unverified.
                "WriteToFileAction","TakeScreenshotAction","TakePictureAction"->{log("macro_action=$i type=$t ok=false unsupported_in_faraday=side_effect_not_supported");continue}
                "HttpServerResponseAction"->{response=ex("text");log("macro_response=${response!!.take(300)}");true}
                "SendIntentAction"->{val action=ex("m_action");val pkg=ex("m_packageName").ifBlank{null};if(action !in RecipeFences.INTENT_ACTIONS)return RecipeOutcome.Blocked("Macro intent action $action is not allowlisted");if(pkg!=null&&!RecipeFences.validPackageName(pkg))return RecipeOutcome.Blocked("Macro intent package $pkg is invalid");val extras=mutableMapOf<String,String>();for(n in 1..6){val name=ex("m_extra${n}Name");if(name.isNotBlank()){val type=a.optInt("m_extra${n}Type",1).toString();extras[name]=if(type=="1")ex("m_extra${n}Value") else "\u0001$type:${ex("m_extra${n}Value")}"}};device.sendIntent(action,ex("m_data").ifBlank{null},pkg,extras,a.optInt("m_flags"))}
                "UIInteractionAction"->{val c=a.optJSONObject("uiInteractionConfiguration")?:return RecipeOutcome.Failed("UI interaction config missing");val fg=device.observe()?.foregroundPackage.orEmpty();when(a.optInt("action")){
                    0,1->{val text=expand(c.optString("textContent"));val option=c.optInt("clickOption",1);if(option==2){if(fg!="com.spotify.music")return RecipeOutcome.Blocked("XY tap requires Spotify foreground, saw $fg");if(!c.optBoolean("xyPercentages"))return RecipeOutcome.Blocked("Absolute XY tap is not allowed");val point=c.optJSONObject("xyPoint")?:JSONObject();if(point.optInt("x")!=40||point.optInt("y")!=19)return RecipeOutcome.Blocked("Only the proven Spotify result-row tap at 40%,19% is allowlisted");log("macro_xy_tap evidence=macro_own_xy_tap x=${point.optInt("x")} y=${point.optInt("y")}");device.tapPercent(point.optDouble("x"),point.optDouble("y"))}else{if(option !in setOf(1,3))return RecipeOutcome.Failed("unsupported clickOption $option");if(!RecipeFences.validPackageName(fg))return RecipeOutcome.Blocked("Click surface $fg is invalid");val target=if(option==3)expand(c.optString("contentDescription")).ifBlank{text}else text;if(target.equals("Send",true)&&(fg !in RecipeFences.SEND_SURFACES||vars["pre_approval_token"].isNullOrBlank()))return RecipeOutcome.Blocked("Send requires messaging foreground and approval token");if(a.optInt("action")==1||c.optBoolean("longClick"))device.longPressText(target) else device.tapText(target)}}
                    4->{if(!RecipeFences.validPackageName(fg))return RecipeOutcome.Blocked("Paste surface $fg is invalid");if(c.optBoolean("useClipboard"))device.pasteFromClipboard() else device.type(expand(c.optString("text")))}
                    6->{if(!RecipeFences.validPackageName(fg))return RecipeOutcome.Blocked("Gesture surface $fg is invalid");if(!c.optBoolean("xyPercentages"))return RecipeOutcome.Blocked("Absolute gesture coordinates are not allowed");device.swipePercent(c.optDouble("startX"),c.optDouble("startY"),c.optDouble("endX"),c.optDouble("endY"),c.optLong("durationMs"))}
                    else->return RecipeOutcome.Failed("unsupported clickOption/action")}}
                else->return RecipeOutcome.Failed("Unsupported macro action $t")
            }
            if(t!="SetVariableAction")log("macro_action=$i type=$t ok=$ok")
        }
        val payload=response?.let{runCatching{JSONObject(it)}.getOrNull()};val result=payload?.optString("result")?.takeIf{it.isNotBlank()}?:vars["pre_result"].orEmpty();val error=payload?.optString("error")?.takeIf{it.isNotBlank()}?:vars["pre_error"].orEmpty();log("macro_final pre_result=${vars["pre_result"]} pre_error=${vars["pre_error"]}")
        val suffix=if(error.isBlank())"" else ": $error"
        return when(result){"ok"->RecipeOutcome.Verified("Macro ${recipe.name} reported ok$suffix");"dispatched_unverified"->RecipeOutcome.DispatchedUnverified("Macro ${recipe.name} dispatched$suffix");"rejected"->RecipeOutcome.Failed("Macro rejected the command: ${error.ifBlank{"unspecified"}}");else->if(launchSucceeded) RecipeOutcome.Verified("Macro ${recipe.name} launched an app successfully$suffix") else RecipeOutcome.DispatchedUnverified("Macro ${recipe.name} ran to completion; it reported no verifiable result$suffix")}
    }
}
