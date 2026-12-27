package cafe.miafetta.tsuki.core

internal val realtimeLabels = listOf("理智", "训练室", "公开招募", "公招刷新", "每周报酬合成玉",
    "每日任务", "每周任务", "数据增补仪", "数据增补条")
internal val buildingLabels = listOf("无人机", "休息进度", "订单进度", "制造进度", "干员疲劳", "线索收集")

internal fun dashboardMetric(snapshot: WidgetSnapshot?, label: String): WidgetMetric? {
    val key = when (label) {
        "每周报酬合成玉" -> "合成玉"
        "休息进度" -> "宿舍休息"
        else -> label
    }
    return snapshot?.let { it.metrics + it.dashboardMetrics }?.firstOrNull { canonicalMetricLabel(it.label) == key }
}

internal fun validateAccountUpdate(oldRoles: List<String>, newRoles: List<String>, otherRoles: List<String>) {
    if (newRoles.isEmpty() || oldRoles.none { it in newRoles }) {
        throw AccountProblemException(AccountProblem.ACCOUNT_MISMATCH, "Credential belongs to a different account")
    }
    if (newRoles.any { it in otherRoles }) throw AccountProblemException(AccountProblem.ACCOUNT_CONFLICT, "Account already added")
}

private class RecruitRefresh(val status: String, val detail: String)

private fun WidgetMetric.recruitRefresh(now: Long) = when {
    value > 0 -> RecruitRefresh("可刷新", "可进行公开招募标签刷新")
    recoveryAt == null || recoveryAt <= 0 -> RecruitRefresh("0 次", "暂无刷新次数")
    recoveryAt <= now -> RecruitRefresh("预计可刷新", "联络计时已到，实际次数以游戏内为准")
    else -> RecruitRefresh("联络中", "${durationWords(recoveryAt - now)}后获取刷新次数")
}

// Only change the displayed text. An elapsed contact timer does not establish a new refresh count.
internal fun dashboardRowMetric(snapshot: WidgetSnapshot?, label: String, now: Long): WidgetMetric? {
    val metric = dashboardMetric(snapshot, label) ?: return null
    return when {
        label == "公招刷新" -> metric.copy(text = metric.recruitRefresh(now).status)
        label == "线索收集" && metric.text == "交流中" && metric.recoveryAt != null && metric.recoveryAt <= now -> null
        else -> metric
    }
}

internal fun dashboardDetail(snapshot: WidgetSnapshot?, label: String, now: Long): String? {
    if (snapshot == null) return null
    if (label == "公招刷新") return dashboardMetric(snapshot, label)?.recruitRefresh(now)?.detail
    // PAUSED, read back from snapshots of earlier versions, has no end time and falls through to the unknown wording.
    if (label == "训练室") return snapshot.training.let {
        when {
            it.state == TrainingState.COMPLETE || it.completedByTime(now) -> "干员已完成专精"
            it.endsAt != null -> "${durationWords(it.endsAt - now)}后完成专精"
            it.state == TrainingState.IDLE -> "设备空闲中"
            else -> "专精时间未知"
        }
    }
    if (label in listOf("每日任务", "每周任务", "每周报酬合成玉", "数据增补仪", "数据增补条")) {
        if (dashboardMetric(snapshot, label) == null) return null
        val serverNow = snapshot.dataAt + now - snapshot.fetchedAt
        return "${durationWords(nextDashboardReset(label, serverNow) - serverNow)}后刷新"
    }
    val metric = dashboardMetric(snapshot, label) ?: return null
    if (label == "公开招募" && metric.maximum != null && metric.maximum > 0 && metric.value >= metric.maximum)
        return "招募已全部完成"
    val at = metric.recoveryAt ?: return null
    if (at <= now && (label == "理智" || label == "无人机") && (metric.maximum == null || metric.value < metric.maximum)) {
        return "预计已恢复，请刷新概览"
    }
    if (at <= now) return when (label) {
        "理智" -> "理智已全部恢复"
        "公开招募", "订单进度", "制造进度", "线索收集" -> "计时已到，请刷新概览"
        else -> "已完成"
    }
    // Only slots with known finish times contribute to the last recruitment timer.
    val suffix = when (label) {
        "理智", "无人机" -> "全部恢复"
        "公开招募" -> "已知招募计时结束"
        "订单进度" -> "预计完成下一笔订单"
        "制造进度" -> "预计完成下一件产物"
        else -> "完成"
    }
    return "${durationWords(at - now)}后$suffix"
}

internal fun dashboardNeedsRefresh(snapshot: WidgetSnapshot?, now: Long): Boolean =
    snapshot == null || now - snapshot.fetchedAt >= 5 * 60_000L

// Age, server resets and each countdown can cross a displayed minute at different offsets.
internal fun dashboardTickDelay(snapshot: WidgetSnapshot, now: Long): Long {
    val minute = 60_000L
    var wait = minute - now.mod(minute)
    fun include(at: Long) {
        val offset = (at - now).mod(minute)
        if (offset > 0) wait = minOf(wait, offset)
    }
    if (snapshot.dataTimeKnown) include(snapshot.dataAt)
    include(snapshot.fetchedAt - snapshot.dataAt)
    snapshot.training.endsAt?.takeIf { it > now }?.let(::include)
    for (metric in snapshot.metrics + snapshot.dashboardMetrics) {
        metric.recoveryAt?.takeIf { it > now }?.let(::include)
    }
    return wait
}

internal fun nextDashboardReset(label: String, at: Long): Long {
    val now = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.of("Asia/Shanghai"))
    val reset = if (label == "数据增补仪" || label == "数据增补条") {
        // The official status page uses the monthly 16th boundary for tower rewards.
        val boundary = now.withDayOfMonth(16).toLocalDate().atStartOfDay(now.zone)
        if (boundary.isAfter(now)) boundary else boundary.plusMonths(1)
    } else {
        var boundary = now.toLocalDate().atTime(4, 0).atZone(now.zone)
        if (!boundary.isAfter(now)) boundary = boundary.plusDays(1)
        if (label != "每日任务") while (boundary.dayOfWeek != java.time.DayOfWeek.MONDAY) boundary = boundary.plusDays(1)
        boundary
    }
    return reset.toInstant().toEpochMilli()
}

internal fun durationWords(millis: Long): String {
    val minutes = (millis.coerceAtLeast(0) + 59999) / 60000
    return if (minutes >= 1440) "${minutes / 1440}天${minutes % 1440 / 60}小时"
    else "${minutes / 60}小时${minutes % 60}分钟"
}

internal fun recoveryClock(at: Long?, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    if (at == null || at <= 0) return "未知"
    val target = java.time.Instant.ofEpochMilli(at).atZone(zone)
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = when (target.toLocalDate()) {
        today -> "今天"
        today.plusDays(1) -> "明天"
        else -> target.format(java.time.format.DateTimeFormatter.ofPattern("MM-dd"))
    }
    return "$day ${target.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))}"
}

internal fun syncAge(at: Long?, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
    if (at == null || at <= 0) return "时间未知"
    val age = (now - at).coerceAtLeast(0)
    return when {
        age < 60_000L -> "刚刚"
        age < 3_600_000L -> "${age / 60_000} 分钟前"
        else -> java.time.Instant.ofEpochMilli(at).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))
    }
}
