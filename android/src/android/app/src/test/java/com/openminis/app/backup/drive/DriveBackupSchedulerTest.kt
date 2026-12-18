package com.openminis.app.backup.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveBackupSchedulerTest {
    @Test
    fun offHasNoNextTrigger() {
        assertEquals(
            0L,
            DriveBackupScheduler.nextTriggerMillis(
                DriveBackupSettings.Frequency.OFF,
                System.currentTimeMillis(),
                3,
                0,
            ),
        )
    }

    @Test
    fun repeatingFrequenciesAlwaysReturnAFutureInstantWithinTheirPeriod() {
        val now = System.currentTimeMillis()
        val daily = DriveBackupScheduler.nextTriggerMillis(DriveBackupSettings.Frequency.DAILY, now, 3, 0)
        val weekly = DriveBackupScheduler.nextTriggerMillis(DriveBackupSettings.Frequency.WEEKLY, now, 3, 0)
        val monthly = DriveBackupScheduler.nextTriggerMillis(DriveBackupSettings.Frequency.MONTHLY, now, 3, 0)

        assertTrue(daily > now && daily <= now + 24L * 60 * 60 * 1000)
        assertTrue(weekly > now && weekly <= now + 7L * 24 * 60 * 60 * 1000)
        assertTrue(monthly > now && monthly <= now + 32L * 24 * 60 * 60 * 1000)
    }
}
