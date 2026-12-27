package cafe.miafetta.tsuki.core

import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import cafe.miafetta.tsuki.providers.ArknightsParser

class DashboardTest {
    private fun fixture() = JSONObject(javaClass.getResource("/skland/player-redacted.json")!!.readText())

    @Test fun fifteenSlotsKeepMissingMetricsUnknownAndSplitServerRewards() {
        val snapshot = ArknightsParser.snapshot(fixture(), "000000001", 1700000000000)
        assertEquals(15, (realtimeLabels + buildingLabels).distinct().size)
        assertNull(dashboardMetric(snapshot, "公招刷新"))
        assertNull(dashboardMetric(snapshot, "线索收集"))
        assertNull(dashboardMetric(snapshot, "每周任务"))
        assertEquals("4/24", dashboardMetric(snapshot, "数据增补仪")!!.amount())
        assertEquals("8/60", dashboardMetric(snapshot, "数据增补条")!!.amount())
        assertEquals("12/84", dashboardMetric(snapshot, "保全酬劳")!!.amount())
        assertNotNull(dashboardMetric(snapshot, "休息进度"))
    }

    @Test fun weeklyProgressIsOptionalAndValidated() {
        val data = fixture()
        data.getJSONObject("routine").put("weekly", JSONObject().put("current", 2).put("total", 5))
        assertEquals("2/5", dashboardMetric(ArknightsParser.snapshot(data, "000000001", 1), "每周任务")!!.amount())
        data.getJSONObject("routine").getJSONObject("weekly").put("current", 8)
        assertNull(dashboardMetric(ArknightsParser.snapshot(data, "000000001", 1), "每周任务"))
    }

    @Test fun completeRecruitmentHasDetailWithoutTimerAndMissingMaximumIsNotComplete() {
        val snapshot = ArknightsParser.snapshot(fixture(), "000000001", 1700000000000)
        fun recruitment(current: Int, total: Int?) = snapshot.copy(metrics = snapshot.metrics.filter {
            canonicalMetricLabel(it.label) != "公开招募"
        } + WidgetMetric("公开招募", current, total))
        assertEquals("招募已全部完成", dashboardDetail(recruitment(4, 4), "公开招募", snapshot.fetchedAt))
        assertNull(dashboardDetail(recruitment(3, 4), "公开招募", snapshot.fetchedAt))
        assertNull(dashboardDetail(recruitment(0, null), "公开招募", snapshot.fetchedAt))
    }

    @Test fun onlyKnownRecruitmentTimersExpireAndProductionTimersCoverJustTheNextOutput() {
        val at = 1700000300000L
        for ((label, suffix) in listOf("公开招募" to "已知招募计时结束", "订单进度" to "预计完成下一笔订单", "制造进度" to "预计完成下一件产物")) {
            val progress = WidgetMetric(label, 1, 4, at, MetricTimer.NEXT_COMPLETION)
            val snapshot = WidgetSnapshot("博士", listOf(progress), at - 300_000)
            assertEquals("0小时1分钟后$suffix", dashboardDetail(snapshot, label, at - 1))
            for (now in listOf(at, at + 60_000)) {
                assertEquals("计时已到，请刷新概览", dashboardDetail(snapshot, label, now))
                assertEquals("1/4", dashboardRowMetric(snapshot, label, now)!!.amount())
            }
        }
    }

    @Test fun weeklyJadeFollowsServerProgressAndOldDashboardRequiresRefresh() {
        val data = fixture()
        val reward = data.getJSONObject("campaign").getJSONObject("reward")
        val now = 1700000000000L
        reward.put("current", 1800).put("total", 1800)
        val full = ArknightsParser.snapshot(data, "000000001", now)
        assertEquals("1800/1800", dashboardMetric(full, "每周报酬合成玉")!!.amount())
        reward.put("current", 0)
        val reset = ArknightsParser.snapshot(data, "000000001", now + 300000)
        assertEquals("0/1800", dashboardMetric(reset, "每周报酬合成玉")!!.amount())
        reward.put("current", 400)
        assertEquals("400/1800", dashboardMetric(ArknightsParser.snapshot(data, "000000001", now), "每周报酬合成玉")!!.amount())
        assertFalse(dashboardNeedsRefresh(full, now + 299999))
        assertTrue(dashboardNeedsRefresh(full, now + 300000))
        assertFalse(dashboardNeedsRefresh(reset, now + 300000))
        assertTrue(dashboardNeedsRefresh(null, now))
    }

    @Test fun officialProgressUsesStoreTimeRatherThanTheFreshHttpTimestamp() {
        fun timestamp(value: String) = java.time.OffsetDateTime.parse(value).toEpochSecond()
        val data = fixture()
        val monday = timestamp("2026-10-12T11:16:00+08:00")
        data.put("currentTs", monday)
        data.getJSONObject("status").put("storeTs", timestamp("2026-10-11T22:00:00+08:00"))
            .put("lastOnlineTs", monday)
        val routine = data.getJSONObject("routine")
        routine.put("daily", JSONObject().put("current", 10).put("total", 10))
            .put("weekly", JSONObject().put("current", 13).put("total", 13))
        val reset = ArknightsParser.snapshot(data, "000000001", monday * 1000)
        assertEquals("0/10", dashboardMetric(reset, "每日任务")!!.amount())
        assertEquals("0/13", dashboardMetric(reset, "每周任务")!!.amount())
        assertEquals("0/1800", dashboardMetric(reset, "每周报酬合成玉")!!.amount())
        assertEquals("4/24", dashboardMetric(reset, "数据增补仪")!!.amount())
        assertEquals("3天12小时后刷新", dashboardDetail(reset, "数据增补仪", reset.fetchedAt))
        data.getJSONObject("status").put("storeTs", timestamp("2026-10-12T04:00:00+08:00"))
        val fresh = ArknightsParser.snapshot(data, "000000001", monday * 1000)
        assertEquals("10/10", dashboardMetric(fresh, "每日任务")!!.amount())
        assertEquals("13/13", dashboardMetric(fresh, "每周任务")!!.amount())
        assertEquals("1800/1800", dashboardMetric(fresh, "每周报酬合成玉")!!.amount())
        data.put("currentTs", timestamp("2026-10-16T00:00:00+08:00"))
        val towerReset = ArknightsParser.snapshot(data, "000000001", monday * 1000)
        assertEquals("0/24", dashboardMetric(towerReset, "数据增补仪")!!.amount())
        assertEquals("0/60", dashboardMetric(towerReset, "数据增补条")!!.amount())
        assertEquals("0/84", dashboardMetric(towerReset, "保全酬劳")!!.amount())
        data.getJSONObject("routine").getJSONObject("daily").put("current", 11)
        assertNull(dashboardMetric(ArknightsParser.snapshot(data, "000000001", monday * 1000), "每日任务"))
    }

    @Test fun resetBoundariesHandleShanghaiDailyWeeklyAndMonthlyRollover() {
        fun millis(value: String) = java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli()
        for ((label, from, to) in listOf(
            Triple("每日任务", "2026-10-12T03:59:59+08:00", "2026-10-12T04:00:00+08:00"),
            Triple("每日任务", "2026-10-12T04:00:00+08:00", "2026-10-13T04:00:00+08:00"),
            Triple("每周报酬合成玉", "2026-10-12T03:59:59+08:00", "2026-10-12T04:00:00+08:00"),
            Triple("每周任务", "2026-10-12T04:00:00+08:00", "2026-10-19T04:00:00+08:00"),
            Triple("数据增补仪", "2026-10-16T00:00:00+08:00", "2026-11-16T00:00:00+08:00"),
            Triple("数据增补条", "2028-02-29T10:00:00+08:00", "2028-03-16T00:00:00+08:00"))) {
            assertEquals(millis(to), nextDashboardReset(label, millis(from)))
        }
    }

    @Test fun hireRefreshAndMeetingCluesAreParsedWithoutInventingMissingOrElapsedCounts() {
        val data = fixture()
        val building = data.getJSONObject("building")
        val hire = JSONObject().put("refreshCount", 2).put("completeWorkTime", 1700000300)
        val board = org.json.JSONArray(listOf("RHINE", "PENGUIN", "BLACKSTEEL", "URSUS", "GLASGOW", "KJERAG"))
        val clue = JSONObject().put("own", 3).put("needReceive", 0).put("received", 30).put("board", board)
            .put("sharing", false).put("shareCompleteTime", -1)
        val meeting = JSONObject().put("clue", clue).put("completeWorkTime", 1699999900)
        building.put("hire", hire).put("meeting", meeting)
        data.getJSONObject("routine").put("weekly", JSONObject().put("current", 2).put("total", 5))
        val now = 1700000000000L
        val snapshot = ArknightsParser.snapshot(data, "000000001", now)
        assertEquals(5, snapshot.dashboardMetrics.size)
        val refresh = dashboardMetric(snapshot, "公招刷新")!!
        assertEquals("2/3", refresh.amount())
        assertEquals(now + 300000, refresh.recoveryAt)
        assertEquals(MetricTimer.NEXT_COMPLETION, refresh.timer)
        val clues = dashboardMetric(snapshot, "线索收集")!!
        assertEquals("6/7", clues.amount())
        assertNull(clues.recoveryAt)
        assertNull(dashboardDetail(snapshot, "线索收集", now))
        assertEquals(snapshot, SnapshotJson.read(SnapshotJson.write(snapshot)))
        clue.put("sharing", true).put("shareCompleteTime", 1700003600)
        val sharing = ArknightsParser.snapshot(data, "000000001", now)
        val sharingClues = dashboardMetric(sharing, "线索收集")!!
        assertEquals("交流中", sharingClues.amount())
        assertNull(sharingClues.maximum)
        assertEquals(now + 3_600_000, sharingClues.recoveryAt)
        assertEquals("1小时0分钟后完成", dashboardDetail(sharing, "线索收集", now))
        val end = now + 3_600_000
        assertEquals("交流中", dashboardRowMetric(sharing, "线索收集", end - 1)!!.amount())
        assertNull(dashboardRowMetric(sharing, "线索收集", end))
        assertEquals("计时已到，请刷新概览", dashboardDetail(sharing, "线索收集", end))
        assertEquals("交流中", dashboardMetric(sharing, "线索收集")!!.amount())
        assertEquals(sharing, SnapshotJson.read(SnapshotJson.write(sharing)))
        clue.put("shareCompleteTime", 1699999900)
        val endedShare = ArknightsParser.snapshot(data, "000000001", now)
        assertEquals("6/7", dashboardMetric(endedShare, "线索收集")!!.amount())
        assertNull(dashboardMetric(endedShare, "线索收集")!!.recoveryAt)
        hire.put("refreshCount", 3).remove("completeWorkTime")
        meeting.remove("completeWorkTime")
        val noTimer = ArknightsParser.snapshot(data, "000000001", now)
        assertEquals("3/3", dashboardMetric(noTimer, "公招刷新")!!.amount())
        assertNull(dashboardMetric(noTimer, "公招刷新")!!.recoveryAt)
        assertEquals("6/7", dashboardMetric(noTimer, "线索收集")!!.amount())
        hire.put("refreshCount", 4)
        clue.put("board", org.json.JSONArray(List(8) { "CLUE_$it" }))
        val invalid = ArknightsParser.snapshot(data, "000000001", now)
        assertNull(dashboardMetric(invalid, "公招刷新"))
        assertNull(dashboardMetric(invalid, "线索收集"))
        assertTrue(invalid.metrics.isNotEmpty())
    }

    @Test fun overviewClockFollowsAgeThenRecoveryWithoutAnotherSnapshot() {
        val now = 120_000L
        val metric = WidgetMetric("理智", 209, 210, now + 5_000)
        val snapshot = WidgetSnapshot("博士", listOf(metric), now - 56_000)
        assertEquals(4_000L, dashboardTickDelay(snapshot, now))
        assertEquals("刚刚", syncAge(snapshot.dataAt, now))
        assertEquals("1 分钟前", syncAge(snapshot.dataAt, now + 4_000))
        assertEquals(1_000L, dashboardTickDelay(snapshot, now + 4_000))
        assertEquals("0小时1分钟后全部恢复", dashboardDetail(snapshot, "理智", now + 4_999))
        assertEquals("预计已恢复，请刷新概览", dashboardDetail(snapshot, "理智", now + 5_000))
        assertEquals("预计已恢复，请刷新概览", dashboardDetail(snapshot, "理智", now + 65_000))
        assertEquals("209/210", dashboardMetric(snapshot, "理智")!!.amount())
        assertTrue(dashboardTickDelay(snapshot, now + 5_000) in 1L..60_000L)
    }

    @Test fun elapsedRecoveryIsAnEstimateUntilTheNextFullSnapshot() {
        for (label in listOf("理智", "无人机")) {
            fun detail(value: Int, at: Long?) = dashboardDetail(
                WidgetSnapshot("博士", listOf(WidgetMetric(label, value, 210, at)), 100), label, 200)
            assertNull(detail(209, null))
            assertEquals("预计已恢复，请刷新概览", detail(209, 199))
            assertEquals(if (label == "理智") "理智已全部恢复" else "已完成", detail(210, 0))
        }
    }

    @Test fun serverOffsetAndAdditionalMetricsSetTheNextMinuteBoundary() {
        val now = 120_000L
        val snapshot = WidgetSnapshot("博士", listOf(WidgetMetric("每日任务", 3, 10)), now, dataAt = now - 4_000)
        assertEquals(4_000L, dashboardTickDelay(snapshot, now))
        val recruit = WidgetMetric("公招刷新", 0, 3, now + 63_000)
        assertEquals(3_000L, dashboardTickDelay(snapshot.copy(dashboardMetrics = listOf(recruit)), now))
        val training = WidgetTraining(TrainingState.TRAINING, endsAt = now + 2_000)
        assertEquals(2_000L, dashboardTickDelay(snapshot.copy(training = training), now))
    }

    @Test fun recruitRefreshDistinguishesObservedCountsFromElapsedContactTimers() {
        val data = fixture()
        val server = data.getLong("currentTs")
        val received = server * 1000 + 1234
        fun parse(count: Int?, finish: Long? = null): WidgetSnapshot {
            data.getJSONObject("building").put("hire", JSONObject().put("refreshCount", count).put("completeWorkTime", finish))
            return ArknightsParser.snapshot(data, "000000001", received)
        }
        fun checkRow(snapshot: WidgetSnapshot, now: Long, status: String?, detail: String?) {
            val row = dashboardRowMetric(snapshot, "公招刷新", now)
            if (status == null) assertNull(row) else assertEquals(status, row?.text)
            assertEquals(detail, dashboardDetail(snapshot, "公招刷新", now))
        }
        val elapsed = "联络计时已到，实际次数以游戏内为准"
        for (finish in listOf(server - 60, server)) {
            val fresh = parse(0, finish)
            assertEquals(received, dashboardMetric(fresh, "公招刷新")!!.recoveryAt)
            checkRow(fresh, received, "预计可刷新", elapsed)
            assertEquals("0/3", dashboardMetric(fresh, "公招刷新")!!.amount())
        }
        val waiting = parse(0, server + 300)
        val at = received + 300_000
        checkRow(waiting, received, "联络中", "0小时5分钟后获取刷新次数")
        checkRow(waiting, at - 1, "联络中", "0小时1分钟后获取刷新次数")
        assertEquals(1L, dashboardTickDelay(waiting, at - 1))
        checkRow(waiting, at, "预计可刷新", elapsed)
        checkRow(waiting, at + 60_000, "预计可刷新", elapsed)
        assertEquals("0/3", dashboardMetric(waiting, "公招刷新")!!.amount())
        for (finish in listOf(null, -1L, 0L)) checkRow(parse(0, finish), received, "0 次", "暂无刷新次数")
        checkRow(parse(1, server), received, "可刷新", "可进行公开招募标签刷新")
        checkRow(parse(3), received, "可刷新", "可进行公开招募标签刷新")
        checkRow(parse(0, -2), received, null, null)
        for (count in listOf(null, 4)) checkRow(parse(count, server), received, null, null)
    }

    @Test fun screenshotWordingUsesAvailabilityAndShanghaiResetTimes() {
        val snapshot = ArknightsParser.snapshot(fixture(), "000000001", 1700000000000)
        assertTrue(dashboardDetail(snapshot, "每日任务", snapshot.fetchedAt)!!.endsWith("后刷新"))
        assertEquals("9小时29分钟", durationWords((9 * 60 + 29) * 60000L))
        assertEquals("3天22小时", durationWords((3 * 24 + 22) * 3600000L))
        assertEquals("设备空闲中", dashboardDetail(snapshot.copy(training = WidgetTraining(TrainingState.IDLE)),
            "训练室", snapshot.fetchedAt))
        for (training in listOf(WidgetTraining(TrainingState.COMPLETE),
            WidgetTraining(TrainingState.TRAINING, endsAt = snapshot.fetchedAt))) {
            assertEquals("干员已完成专精", dashboardDetail(snapshot.copy(training = training), "训练室", snapshot.fetchedAt))
        }
    }

    @Test fun pausedTrainingReadBackFromAnEarlierVersionShowsAsUnknown() {
        val snapshot = ArknightsParser.snapshot(fixture(), "000000001", 1700000000000)
        // A specialisation cannot pause; earlier versions stored PAUSED with its remaining seconds and no end time.
        val paused = snapshot.copy(training = WidgetTraining(TrainingState.PAUSED, "char_test_trainee", "测试干员", 2,
            remainingSecs = 3600))
        val read = SnapshotJson.read(SnapshotJson.write(paused))
        assertEquals(paused, read)
        val now = snapshot.fetchedAt + 600_000
        assertEquals("未知", read.training.status(now))
        assertEquals("时间未知", read.training.time(now))
        assertEquals("专精时间未知", dashboardDetail(read, "训练室", now))
    }

    @Test fun roleCacheRoundTripFailureIsolationAndClear() {
        val folder = Files.createTempDirectory("tsuki-role-test").toFile()
        try {
            val store = RoleDataStore(folder, "skland")
            val snapshot = ArknightsParser.snapshot(fixture(), "000000001", 1700000000000)
            val original = RoleData(snapshot, RefreshFailure.NETWORK, 123)
            store.write("skland", "account-a", "000000001", original)
            store.write("skland", "account-b", "000000001", RoleData(snapshot))
            assertEquals(original, store.read("skland", "account-a", "000000001"))
            store.clear("account-a")
            assertNull(store.read("skland", "account-a", "000000001").snapshot)
            assertEquals(snapshot, store.read("skland", "account-b", "000000001").snapshot)
        } finally { folder.deleteRecursively() }
    }

    @Test fun accountUpdatesRejectWrongIdentityAndDuplicateOwnership() {
        validateAccountUpdate(listOf("1", "2"), listOf("2", "3"), listOf("4"))
        for (roles in listOf(listOf("9"), listOf("2", "4"), emptyList())) {
            assertThrows(IllegalArgumentException::class.java) {
                validateAccountUpdate(listOf("1", "2"), roles, listOf("4"))
            }
        }
    }

    @Test fun roleCacheRejectsTraversalAndUnknownSchema() {
        val folder = Files.createTempDirectory("tsuki-role-test").toFile()
        try {
            val store = RoleDataStore(folder, "skland")
            assertThrows(IllegalArgumentException::class.java) { store.read("skland", "../outside", "1") }
            assertThrows(IllegalArgumentException::class.java) { store.read("../skland", "account", "1") }
            assertThrows(IllegalArgumentException::class.java) { store.read("skland.endfield", "account", "../1") }
            java.io.File(folder, "account.1.json").writeText("{\"version\":99}")
            assertThrows(IllegalArgumentException::class.java) { store.read("skland", "account", "1") }
        } finally { folder.deleteRecursively() }
    }
}
