package cafe.miafetta.tsuki.providers

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

// Fatigue projection across base rooms and fatigue-aware manufacturing slowdown.
class ArknightsFatigueAndManufactureTest : SklandFixtureTest() {
    private val nowSec = now / 1000

    private fun operator(id: String, ap: Long, lastApAdd: Long) =
        JSONObject().put("charId", id).put("ap", ap).put("lastApAddTime", lastApAdd)

    private fun fatigue(data: JSONObject) =
        ArknightsParser.snapshot(data, "000000001", now).metrics.single { it.label == "干员疲劳" }

    private fun manufactureMetric(data: JSONObject) =
        ArknightsParser.snapshot(data, "000000001", now).metrics.single { it.label == "制造进度" }

    @Test fun fatigueProjectsTwentyFourTiredOperatorsAcrossAllActiveBaseRooms() {
        val data = fixture("player")
        val updated = nowSec - 86_400
        val building = data.getJSONObject("building").put("tiredChars", JSONArray())
        building.put("powers", JSONArray((1..3).map {
            JSONObject().put("chars", JSONArray().put(operator("char_power_$it", 8_640_000, updated)))
        }))
        building.put("tradings", JSONArray((1..2).map { room ->
            JSONObject().put("stock", JSONArray()).put("stockLimit", 10).put("completeWorkTime", updated + 10_800)
                .put("lastUpdateTime", updated)
                .put("chars", JSONArray((1..3).map { operator("char_trade_${room}_$it", 8_640_000, updated) }))
        }))
        building.put("manufactures", JSONArray((1..4).map { room ->
            // 18 items * 10800 / 1.8 = 108,000s (> 86,400s), so operators stay working until mood runs dry.
            JSONObject().put("formulaId", "3").put("capacity", 90).put("weight", 0).put("remain", 99)
                .put("complete", 0).put("lastUpdateTime", updated).put("speed", 1.8)
                .put("completeWorkTime", updated + 108_000)
                .put("chars", JSONArray((1..3).map { operator("char_mfg_${room}_$it", 8_640_000, updated) }))
        }))
        building.put("meeting", JSONObject().put("lastUpdateTime", updated).put("completeWorkTime", updated + 28_800)
            .put("clue", JSONObject().put("own", 2).put("board", JSONArray()))
            .put("chars", JSONArray((1..2).map { operator("char_meet_$it", 8_640_000, updated) })))
        building.put("hire", JSONObject().put("refreshCount", 1).put("completeWorkTime", updated + 43_200)
            .put("chars", JSONArray().put(operator("char_hire_1", 8_640_000, updated))))
        // Control center is intentionally excluded from projection, matching official Skland.
        building.put("control", JSONObject().put("chars", JSONArray((1..5).map {
            operator("char_ctrl_$it", 8_640_000, updated)
        })))

        val metric = fatigue(data)
        assertEquals(24, metric.value)
        assertTrue(metric.estimated)
    }

    @Test fun fatigueDeduplicatesServerListSubtractsDormitoriesAndStopsOnIdleRooms() {
        val data = fixture("player")
        val updated = nowSec - 86_400
        val building = data.getJSONObject("building")
        building.put("tiredChars", JSONArray()
            .put(operator("char_already", 0, updated))
            .put(operator("char_resting", 0, updated)))
        building.put("powers", JSONArray().put(JSONObject().put("chars", JSONArray()
            .put(operator("char_already", 0, updated))
            .put(operator("char_fresh", 8_640_000, nowSec - 3600)))))
        building.put("tradings", JSONArray())
        // Full factory (needed == 0) stops draining mood, except already-empty (< 36,000) operators.
        building.put("manufactures", JSONArray().put(JSONObject()
            .put("formulaId", "3").put("capacity", 50).put("weight", 50).put("remain", 10)
            .put("complete", 10).put("lastUpdateTime", updated).put("speed", 1.8).put("completeWorkTime", -1)
            .put("chars", JSONArray()
                .put(operator("char_mfg_idle", 2_000_000, updated))
                .put(operator("char_mfg_empty", 15_000, updated)))))
        // Reception with own == 10 and office with 3/3 refreshes are stopped.
        building.put("meeting", JSONObject().put("lastUpdateTime", updated).put("completeWorkTime", updated - 1000)
            .put("clue", JSONObject().put("own", 10).put("board", JSONArray()))
            .put("chars", JSONArray().put(operator("char_meet_idle", 8_640_000, updated))))
        building.put("hire", JSONObject().put("refreshCount", 3).put("completeWorkTime", -1)
            .put("chars", JSONArray().put(operator("char_hire_idle", 8_640_000, updated))))
        building.put("dormitories", JSONArray().put(JSONObject().put("level", 5).put("comfort", 5000)
            .put("chars", JSONArray().put(operator("char_resting", 4_000_000, updated)))))
        // Trainer only drains up to remainSecs (3600s -> 360,000 ap), so 800,000 ap stays non-tired.
        building.put("training", JSONObject().put("trainee", JSONObject.NULL)
            .put("trainer", operator("char_trainer_ok", 800_000, updated))
            .put("remainSecs", 3600).put("lastUpdateTime", updated))

        // Expected: char_already (1, deduped) + char_mfg_empty (1) - char_resting (removed by dorm) = 2.
        assertEquals(2, fatigue(data).value)

        // When trainer's remaining mood after remainSecs drops to <= 360,000, trainer counts as tired.
        building.getJSONObject("training").put("trainer", operator("char_trainer_tired", 720_000, updated))
        assertEquals(3, fatigue(data).value)
    }

    @Test fun factoryThatFinishesBeforeMoodRunsOutDoesNotMarkOperatorsTired() {
        val data = fixture("player")
        val updated = nowSec - 86_400
        val building = data.getJSONObject("building").put("tiredChars", JSONArray()).put("tradings", JSONArray())
        // 5 items * 4320 / 1.8 = 12,000s work; fresh 8,640,000 ap loses only 1,200,000 ap before factory fills.
        building.put("manufactures", JSONArray().put(JSONObject()
            .put("formulaId", "4").put("capacity", 10).put("weight", 0).put("remain", 5)
            .put("complete", 0).put("lastUpdateTime", updated).put("speed", 1.8)
            .put("completeWorkTime", updated + 12_000)
            .put("chars", JSONArray().put(operator("char_quick_done", 8_640_000, updated)))))
        assertEquals(0, fatigue(data).value)
    }

    @Test fun manufacturingSlowsToBaseSpeedAfterOperatorsTire() {
        val data = fixture("player")
        val updated = nowSec - 72_000
        // 27 Gold (weight 2, cost 4320) at speed 1.9; operator has 10h mood (36,000s).
        // Server completeWorkTime assumed full speed (61,390s < 72,000s), so finish <= serverNow.
        // Actual: first 36,000s -> floor(36000 * 1.9 / 4320) = 15; next 36,000s at 1.0 -> floor(36000 / 4320) = 8; total 23.
        val factory = JSONObject().put("formulaId", "4").put("capacity", 54).put("weight", 0).put("remain", 99)
            .put("complete", 0).put("lastUpdateTime", updated).put("speed", 1.9)
            .put("completeWorkTime", updated + 61_390)
            .put("chars", JSONArray().put(operator("char_worker", 3_600_000, updated)))
        data.getJSONObject("building").put("manufactures", JSONArray().put(factory))

        val slowed = manufactureMetric(data)
        assertEquals(23, slowed.value)
        assertEquals(27, slowed.maximum)
        assertTrue(slowed.estimated)
        // Next item (24th) finishes at updated + 36,000 + 9 * 4320 = updated + 74,880 (2,880s from now).
        assertEquals(now + 2_880_000, slowed.recoveryAt)

        // Before tiring (elapsed 10,000s), runs at full 1.9x: floor(10000 * 1.9 / 4320) = 4, next at ceil(5 * 4320 / 1.9).
        data.put("currentTs", updated + 10_000)
        val fast = manufactureMetric(data)
        assertEquals(4, fast.value)
        assertEquals(now + (11_369 - 10_000) * 1000L, fast.recoveryAt)

        // Crossing fatigue boundary (elapsed 35,000s, already made all 15 fast items): next finishes at 36,000 + 4320.
        data.put("currentTs", updated + 35_000)
        val crossing = manufactureMetric(data)
        assertEquals(15, crossing.value)
        assertEquals(now + (40_320 - 35_000) * 1000L, crossing.recoveryAt)

        // Total slowed time = 27 * 4320 - 36000 * 1.9 + 36000 = 84,240s.
        data.put("currentTs", updated + 84_240)
        val complete = manufactureMetric(data)
        assertEquals(27, complete.value)
        assertNull(complete.recoveryAt)
    }

    @Test fun manufacturingKeepsFullSpeedWhenOperatorsHaveEnoughMoodToFinish() {
        val data = fixture("player")
        val updated = nowSec - 50_000
        // 27 Gold needs 116,640 points; 24h mood (86,400s) * 1.9 = 164,160 >= 116,640 -> never slows down.
        val factory = JSONObject().put("formulaId", "4").put("capacity", 54).put("weight", 0).put("remain", 99)
            .put("complete", 0).put("lastUpdateTime", updated).put("speed", 1.9)
            .put("completeWorkTime", updated + 61_390)
            .put("chars", JSONArray().put(operator("char_fresh", 8_640_000, updated)))
        data.getJSONObject("building").put("manufactures", JSONArray().put(factory))

        val metric = manufactureMetric(data)
        assertEquals(21, metric.value)
        assertEquals(27, metric.maximum)
        // 22nd item at ceil(22 * 4320 / 1.9) = 50,022s (22s from now).
        assertEquals(now + 22_000, metric.recoveryAt)
    }
}
