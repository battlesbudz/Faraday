package com.battlesbudz.jarvis.v2.display
data class FinishPlan(val keepOpen: List<String>, val close: List<String>, val ignoredKeepOpen: List<String>)
object FinishDisplayPolicy {
 fun sort(candidates: Collection<String>, keepOpen: Set<String>, ownPackage: String, launcherPackage: String?): FinishPlan {
  val distinct = candidates.distinct()
  val kept = distinct.filter { it in keepOpen && it != ownPackage && it != launcherPackage }
  val ignored = keepOpen.filter { it !in kept }
  return FinishPlan(kept, distinct.filter { it !in kept }, ignored)
 }
 fun report(plan: FinishPlan, movedToMain: List<String>, moveFailed: List<String>): String = "finish_display keep_open=${plan.keepOpen} moved_to_main=$movedToMain move_failed=$moveFailed close=${plan.close} ignored_keep_open=${plan.ignoredKeepOpen}"
}
