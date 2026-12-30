package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;


/**
 * N2.7: app update scenarios A-L for the production Stroop / MAT state and the first
 * reminder-enabled update of the nine new wrappers. Exercises ReminderPolicy.onPackageReplaced
 * (with the N2 delivery gate) and ReminderPermissionFlow as ReminderManager / ReminderUpdateReceiver call them.
 */
public class ReminderMigrationTest {


	private static final TimeZone TZ = TimeZone.getTimeZone("Europe/Sofia");

	private static final long DAY = TimeUnit.DAYS.toMillis(1);

	private static final int ANDROID_13 = 33;


	private static long at(int year, int month, int day, int hour, int minute) {

		Calendar calendar = Calendar.getInstance(TZ);
		calendar.clear();
		calendar.set(year, month - 1, day, hour, minute, 0);
		return calendar.getTimeInMillis();
	}


	private static final long LAST_ACTIVE = at(2025, 5, 1, 18, 0);

	private static final long UPDATE = LAST_ACTIVE + DAY;


	private static ReminderPolicy.UpdatePlan update(int sentCount, long lastShown, boolean foreground, ReminderPolicy.DeliveryResult blocked) {

		return ReminderPolicy.onPackageReplaced(true, foreground, LAST_ACTIVE, ReminderPolicy.sanitizeSentCount(sentCount), lastShown, UPDATE, TZ, blocked);
	}


	@Test
	public void caseA_givenSentCountZero_whenUpdated_thenFirstReminderKeptAndCyclePreserved() {

		ReminderPolicy.UpdatePlan plan = update(0, 0, false, null);

		assertEquals(LAST_ACTIVE, plan.lastActive);
		assertEquals(ReminderPolicy.scheduledTime(LAST_ACTIVE, 0, TZ), plan.nextTime);
	}


	@Test
	public void caseB_givenSentCountOne_whenUpdated_thenSecondReminderNext() {

		long lastShown = LAST_ACTIVE + 3 * DAY;
		long update = lastShown + DAY;

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, LAST_ACTIVE, 1, lastShown, update, TZ, null);

		assertEquals(LAST_ACTIVE, plan.lastActive);
		assertEquals(ReminderPolicy.nextTime(LAST_ACTIVE, 1, lastShown, update, TZ), plan.nextTime);
		assertTrue(plan.nextTime >= lastShown + ReminderPolicy.MIN_GAP_MS);
	}


	@Test
	public void caseC_givenSentCountTwo_whenUpdated_thenThirdReminderNext() {

		long lastShown = LAST_ACTIVE + 6 * DAY;
		long update = lastShown + DAY;

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, LAST_ACTIVE, 2, lastShown, update, TZ, null);

		assertEquals(ReminderPolicy.nextTime(LAST_ACTIVE, 2, lastShown, update, TZ), plan.nextTime);
	}


	@Test
	public void caseD_givenSentCountThree_whenUpdated_thenNothingScheduled() {

		ReminderPolicy.UpdatePlan plan = update(3, LAST_ACTIVE + 9 * DAY, false, null);

		assertEquals(LAST_ACTIVE, plan.lastActive);
		assertEquals(ReminderPolicy.NONE, plan.nextTime);
	}


	@Test
	public void caseE_givenExistingDenial_whenUpdated_thenNoWorkAndNoNewRequest() {

		ReminderPolicy.UpdatePlan plan = update(0, 0, false, ReminderPolicy.blockedReason(ANDROID_13, false, true, true));

		assertEquals(LAST_ACTIVE, plan.lastActive);
		assertEquals(ReminderPolicy.NONE, plan.nextTime);

		ReminderPermissionFlowTest.MapStore store = new ReminderPermissionFlowTest.MapStore();
		store.values.put("eligible", true);
		store.values.put("permission_asked", true);
		ReminderPermissionFlowTest.CountingRequester requester = new ReminderPermissionFlowTest.CountingRequester();

		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, new ReminderPermissionFlow().evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(0, requester.requests);
		assertTrue(store.isPermissionAsked());
	}


	@Test
	public void caseF_givenExistingGrant_whenUpdated_thenReminderScheduled() {

		ReminderPolicy.UpdatePlan plan = update(0, 0, false, ReminderPolicy.blockedReason(ANDROID_13, true, true, true));

		assertTrue(plan.nextTime != ReminderPolicy.NONE);
	}


	@Test
	public void caseG_givenExistingPendingWorker_whenUpdated_thenCycleStateUnchanged() {

		//ReminderManager enqueues with ExistingWorkPolicy.KEEP: an existing job is neither replaced nor postponed.
		//The persisted cycle (last_active, sent_count, last_shown) is not rewritten for an existing cycle.
		ReminderPolicy.UpdatePlan plan = update(1, LAST_ACTIVE + 3 * DAY, false, null);

		assertEquals(LAST_ACTIVE, plan.lastActive);
	}


	@Test
	public void caseH_givenAppInForeground_whenUpdated_thenNothingScheduled() {

		ReminderPolicy.UpdatePlan plan = update(0, 0, true, null);

		assertEquals(LAST_ACTIVE, plan.lastActive);
		assertEquals(ReminderPolicy.NONE, plan.nextTime);
	}


	@Test
	public void caseI_givenAppInBackground_whenUpdated_thenScheduledNeverImmediately() {

		long overdueUpdate = LAST_ACTIVE + 4 * DAY;

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, LAST_ACTIVE, 0, 0, overdueUpdate, TZ, null);

		assertTrue(plan.nextTime > overdueUpdate);
		assertTrue(plan.nextTime >= overdueUpdate + ReminderPolicy.INTERVAL_MS);
	}


	@Test
	public void caseJ_givenExhaustedCycleWithCorruptedCounter_whenUpdated_thenNothingScheduled() {

		assertEquals(ReminderPolicy.NONE, update(7, 0, false, null).nextTime);
		assertEquals(ReminderPolicy.NONE, update(-1, 0, false, null).nextTime);
	}


	@Test
	public void caseK_givenUpdateWithoutLaunch_whenEligibleFromStoredResults_thenCycleStartsAtUpdateTime() {

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, 0, 0, 0, UPDATE, TZ, null);

		assertEquals(UPDATE, plan.lastActive);
		assertEquals(ReminderPolicy.scheduledTime(UPDATE, 0, TZ), plan.nextTime);
	}


	@Test
	public void caseK_givenUpdateWithoutLaunchOnAndroid13WithoutPermission_thenNothingChangedOrScheduled() {

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, 0, 0, 0, UPDATE, TZ,
				ReminderPolicy.blockedReason(ANDROID_13, false, true, true));

		assertEquals(0, plan.lastActive);
		assertEquals(ReminderPolicy.NONE, plan.nextTime);
	}


	@Test
	public void caseL_givenPendingPermissionRequest_whenUpdated_thenStillPendingAfterUpdate() {

		ReminderPermissionFlowTest.MapStore store = new ReminderPermissionFlowTest.MapStore();
		new ReminderPermissionFlow().onEligibilityEvent(store, ANDROID_13, false);

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(store.isEligible(), false, LAST_ACTIVE, 0, 0, UPDATE, TZ,
				ReminderPolicy.blockedReason(ANDROID_13, false, true, true));

		//No work without the permission, but the pending request survives for the next safe moment
		assertEquals(ReminderPolicy.NONE, plan.nextTime);
		assertTrue(store.isPermissionRequestPending());
		assertFalse(store.isPermissionAsked());
	}


	@Test
	public void givenNewWrapperFirstReminderUpdate_whenNoPreviousEvent_thenNotEligibleAndNothingScheduled() {

		//The nine new wrappers report hasCompletedTest = false: the update alone is not meaningful usage
		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(false, false, 0, 0, 0, UPDATE, TZ, null);

		assertEquals(0, plan.lastActive);
		assertEquals(ReminderPolicy.NONE, plan.nextTime);
	}


	@Test
	public void givenProductionCounters_whenUpdated_thenNeverReset() {

		for (int sent = 0; sent <= ReminderPolicy.MAX_REMINDERS_PER_CYCLE; sent++) {

			long lastShown = sent == 0 ? 0 : LAST_ACTIVE + sent * 3 * DAY;
			long update = LAST_ACTIVE + (sent * 3 + 1) * DAY;

			ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, LAST_ACTIVE, sent, lastShown, update, TZ, null);

			//last_active unchanged means ReminderManager does not rewrite sent_count / last_shown
			assertEquals(LAST_ACTIVE, plan.lastActive);
		}
	}


	@Test
	public void givenLegacyOverloadWithoutGate_whenUpdated_thenSameAsDeliverable() {

		ReminderPolicy.UpdatePlan legacy = ReminderPolicy.onPackageReplaced(true, false, LAST_ACTIVE, 1, LAST_ACTIVE + 3 * DAY, UPDATE + 3 * DAY, TZ);
		ReminderPolicy.UpdatePlan gated = ReminderPolicy.onPackageReplaced(true, false, LAST_ACTIVE, 1, LAST_ACTIVE + 3 * DAY, UPDATE + 3 * DAY, TZ, null);

		assertEquals(legacy.lastActive, gated.lastActive);
		assertEquals(legacy.nextTime, gated.nextTime);
	}
}
