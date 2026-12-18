package cafe.miafetta.tsuki.providers

import cafe.miafetta.tsuki.core.WidgetMetric
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil

private const val LOW_MOOD_IMMEDIATE = 36_000L
private const val TIRED_MOOD_THRESHOLD = 360_000L
private const val MOOD_DRAIN_PER_SEC = 100L
private const val SLOT_STEP_SECS = 43_200L

// Server tiredChars reflects only the last in-game sync (storeTs). Official Skland projects mood drain at 100 ap/s
// across active rooms against currentTs, deduplicates by charId, and subtracts operators already resting in dormitories.
internal fun ArknightsReader.tired(): WidgetMetric {
    val raw = building.getJSONArray("tiredChars")
    val tiredIds = mutableSetOf<String>()
    var anon = 0
    for (index in 0 until raw.length()) {
        val id = raw.getJSONObject(index).optString("charId")
        if (id.isNotEmpty()) tiredIds.add(id) else anon++
    }
    fun record(char: JSONObject, maxWorkSecs: Long? = null, allowZeroWork: Boolean = true) {
        if (!isCharacterTired(char, maxWorkSecs, allowZeroWork)) return
        val id = char.optString("charId")
        if (id.isNotEmpty()) tiredIds.add(id) else anon++
    }
    building.optJSONObject("hire")?.let { hire ->
        val finish = hire.optLong("completeWorkTime", -1)
        val count = hire.optInt("refreshCount", 0)
        if (finish in 1..serverNow && count in 0..3) {
            val workSecs = (serverNow - finish) + (2 - count).coerceAtLeast(0) * SLOT_STEP_SECS
            hire.optJSONArray("chars")?.forEachObject { record(it, workSecs) }
        }
    }
    building.optJSONObject("training")?.let { room ->
        val trainer = room.optJSONObject("trainer")
        val remain = room.optLong("remainSecs", -1)
        val updatedAt = room.optLong("lastUpdateTime", -1)
        if (trainer != null && remain >= 0 && updatedAt in 0..serverNow) record(trainer, remain)
    }
    building.optJSONArray("tradings")?.forEachObject { station ->
        station.optJSONArray("chars")?.forEachObject { record(it) }
    }
    val formulas = data.optJSONObject("manufactureFormulaInfoMap")
    building.optJSONArray("manufactures")?.forEachObject { factory ->
        val workSecs = manufactureFatigueWorkSecs(factory, formulas)
        if (workSecs != null) factory.optJSONArray("chars")?.forEachObject {
            record(it, workSecs, allowZeroWork = false)
        }
    }
    building.optJSONObject("meeting")?.let { meeting ->
        val clue = meeting.optJSONObject("clue")
        val own = clue?.optInt("own", -1) ?: -1
        val finish = meeting.optLong("completeWorkTime", -1)
        val updatedAt = meeting.optLong("lastUpdateTime", -1)
        if (clue != null && own in 0..9 && finish > 0 && updatedAt > 0) {
            val workSecs = (finish - updatedAt) + (9 - own) * SLOT_STEP_SECS
            meeting.optJSONArray("chars")?.forEachObject { record(it, workSecs, allowZeroWork = false) }
        }
    }
    building.optJSONArray("powers")?.forEachObject { power ->
        power.optJSONArray("chars")?.forEachObject { record(it) }
    }
    building.optJSONArray("dormitories")?.forEachObject { dorm ->
        dorm.optJSONArray("chars")?.forEachObject { char ->
            val id = char.optString("charId")
            if (id.isNotEmpty()) tiredIds.remove(id)
        }
    }
    val count = tiredIds.size + anon
    return WidgetMetric("干员疲劳", count, estimated = count != raw.length())
}

private fun ArknightsReader.isCharacterTired(char: JSONObject, maxWorkSecs: Long? = null,
    allowZeroWork: Boolean = true): Boolean {
    if (!char.has("ap")) return false
    val ap = char.optLong("ap", -1)
    val lastApAdd = char.optLong("lastApAddTime", 0)
    if (ap !in 0..FULL_OPERATOR_MOOD || lastApAdd !in 1..32_503_680_000L) return false
    if (ap < LOW_MOOD_IMMEDIATE) return true
    if (lastApAdd > serverNow) return false
    if (maxWorkSecs != null && maxWorkSecs <= 0 && !allowZeroWork) return false
    val elapsed = serverNow - lastApAdd
    val work = if (maxWorkSecs != null) minOf(elapsed, maxWorkSecs.coerceAtLeast(0)) else elapsed
    return ap - work * MOOD_DRAIN_PER_SEC <= TIRED_MOOD_THRESHOLD
}

private fun manufactureFatigueWorkSecs(factory: JSONObject, formulas: JSONObject?): Long? {
    val formulaId = factory.optString("formulaId")
    val formula = if (formulaId.isNotEmpty()) formulas?.optJSONObject(formulaId) else null
    if (formula == null) return null
    val weight = formula.optInt("weight", 0)
    val cost = formula.optInt("costPoint", 0)
    val volume = factory.optInt("capacity", -1)
    val used = factory.optInt("weight", -1)
    val remaining = factory.optInt("remain", -1)
    if (weight <= 0 || cost <= 0 || volume < 0 || used !in 0..volume || remaining < 0) return null
    val needed = minOf(remaining, (volume - used) / weight)
    if (needed <= 0) return 0L
    val rawSpeed = factory.optDouble("speed", 0.0)
    val speed = if (rawSpeed.isFinite() && rawSpeed > 0.0) rawSpeed else 1.0
    val staffedSecs = minOperatorMoodSecs(factory.optJSONArray("chars"))
    return ceil(manufactureWorkSecs(needed, cost, speed, staffedSecs)).toLong()
}

private inline fun JSONArray.forEachObject(action: (JSONObject) -> Unit) {
    for (index in 0 until length()) optJSONObject(index)?.let(action)
}
