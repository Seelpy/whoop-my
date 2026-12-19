package local.wearable.tracker

import java.io.ByteArrayOutputStream
import java.time.LocalTime

fun main() {
    val base = Morning(LocalTime.of(5, 0), Cause.SELF, LocalTime.of(5, 0), 15, null, null, false, false)
    val week = listOf(
        base, base.copy(reservePlanned = true), base.copy(wake = LocalTime.of(4, 40)),
        base.copy(cause = Cause.ALARM), base.copy(cause = Cause.OTHER), base.copy(cause = Cause.UNKNOWN), null,
    )
    check(week.count { it?.success == true } == 2)
    check(week.count { it?.confirmed == true } == 5)
    check(week.count { it?.beforeReserve == true } == 1)
    check(week.count { it?.withoutAlarm == true } == 1)
    check(!base.copy(reserveFiredBeforeWake = true).confirmed)
    check(!base.copy(excluded = true).confirmed)
    check(base.copy(wake = LocalTime.of(23, 55), target = LocalTime.MIDNIGHT).offset == -5)
    val secret = "synthetic history".toByteArray()
    val password = "test password".toCharArray()
    val encrypted = ByteArrayOutputStream().also { BackupEnvelope.write(it, password, secret) }.toByteArray()
    check(!encrypted.toString(Charsets.UTF_8).contains(secret.toString(Charsets.UTF_8)))
    check(BackupEnvelope.read(encrypted.inputStream(), password).contentEquals(secret))
    check(runCatching { BackupEnvelope.read(encrypted.inputStream(), "wrong pass".toCharArray()) }.isFailure)
    encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
    check(runCatching { BackupEnvelope.read(encrypted.inputStream(), password) }.isFailure)
    println("11 checks passed: wake-up metrics and encrypted backups")
}
