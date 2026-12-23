package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;


/**
 * Scheduling triggered by ACTION_MY_PACKAGE_REPLACED (ReminderManager.onPackageReplaced).
 */
public class ReminderUpdatePolicyTest {


	private static final TimeZone TZ = TimeZone.getTimeZone("Europe/Sofia");

	private static final long DAY = TimeUnit.DAYS.toMillis(1);


	private static long at(int year, int month, int day, int hour, int minute) {

		Calendar calendar = Calendar.getInstance(TZ);
		calendar.clear();
		calendar.set(year, month - 1, day, hour, minute, 0);
		return calendar.getTimeInMillis();
	}


	private static ReminderPolicy.UpdatePlan update(boolean eligible, long lastActive, int sentCount, long lastShown, long now) {

		return ReminderPolicy.onPackageReplaced(eligible, false, lastActive, sentCount, lastShown, now, TZ);
	}


	@Test
	public void completedTestWithoutCycleSchedulesFirstReminderAboutThreeDaysAfterUpdate() {

		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, 0, 0, 0, updateTime);

		assertEquals(updateTime, plan.lastActive);
		assertEquals(at(2026, 12, 23, 19, 0), plan.nextTime);
	}


	@Test
	public void neverCompletedTestSchedulesNothingAndKeepsState() {

		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(false, 0, 0, 0, updateTime);

		assertEquals(0, plan.lastActive);
		assertEquals(ReminderPolicy.NONE, plan.nextTime);
	}


	@Test
	public void existingIncompleteCycleKeepsItsActivityTimeAndTiming() {

		long lastActive = at(2026, 12, 18, 10, 0);
		long lastShown = 0;
		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, lastActive, 0, lastShown, updateTime);

		//Not reset to the update time: same job time as scheduled when the user left the app
		assertEquals(lastActive, plan.lastActive);
		assertEquals(ReminderPolicy.scheduledTime(lastActive, 0, TZ), plan.nextTime);
	}


	@Test
	public void cycleWithDeliveredRemindersKeepsCountAndMinimumGap() {

		long lastActive = at(2026, 12, 10, 10, 0);
		long lastShown = at(2026, 12, 19, 19, 0); //Second reminder delivered late
		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, lastActive, 2, lastShown, updateTime);

		assertEquals(lastActive, plan.lastActive);
		assertEquals(ReminderPolicy.nextTime(lastActive, 2, lastShown, updateTime, TZ), plan.nextTime);
		assertTrue(plan.nextTime >= lastShown + ReminderPolicy.MIN_GAP_MS);
	}


	@Test
	public void repeatedUpdatesDoNotResetTheCycle() {

		long firstUpdate = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan first = update(true, 0, 0, 0, firstUpdate);

		//Duplicate broadcast a minute later and another update a day later, using the persisted state
		ReminderPolicy.UpdatePlan duplicate = update(true, first.lastActive, 0, 0, firstUpdate + TimeUnit.MINUTES.toMillis(1));
		ReminderPolicy.UpdatePlan second = update(true, first.lastActive, 0, 0, firstUpdate + DAY);

		assertEquals(firstUpdate, duplicate.lastActive);
		assertEquals(first.nextTime, duplicate.nextTime);

		assertEquals(firstUpdate, second.lastActive);
		assertEquals(first.nextTime, second.nextTime);
	}


	@Test
	public void threeDeliveredRemindersAreNotFollowedByAFourth() {

		long lastActive = at(2026, 12, 1, 10, 0);
		long lastShown = at(2026, 12, 10, 19, 0);
		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, lastActive, 3, lastShown, updateTime);

		assertEquals(lastActive, plan.lastActive);
		assertEquals(ReminderPolicy.NONE, plan.nextTime);
	}


	@Test
	public void updateIsNotForegroundActivity() {

		long lastActive = at(2026, 12, 1, 10, 0);
		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, lastActive, 1, at(2026, 12, 4, 19, 0), updateTime);

		//The inactivity start stays the last real session, unlike the reset done when the app is opened
		assertEquals(lastActive, plan.lastActive);
	}


	@Test
	public void updateWhileTheAppIsOpenLeavesSchedulingToTheLifecycle() {

		long lastActive = at(2026, 12, 20, 9, 0);

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, true, lastActive, 0, 0, at(2026, 12, 20, 10, 0), TZ);

		assertEquals(lastActive, plan.lastActive);
		assertEquals(ReminderPolicy.NONE, plan.nextTime);
	}


	@Test
	public void overdueCycleWithoutJobIsNotDeliveredRightAfterTheUpdate() {

		//Job lost (e.g. force stop) long ago: every nominal time of the cycle is in the past
		long lastActive = at(2026, 11, 1, 10, 0);
		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, lastActive, 1, at(2026, 11, 4, 19, 0), updateTime);

		assertEquals(lastActive, plan.lastActive);
		assertEquals(at(2026, 12, 23, 19, 0), plan.nextTime);
	}


	@Test
	public void updateNeverSchedulesAnImmediateNotification() {

		long updateTime = at(2026, 12, 20, 10, 0);

		long[] lastActives = {0, updateTime - 2 * DAY, updateTime - 9 * DAY, updateTime - 60 * DAY};

		for (long lastActive : lastActives) {

			for (int sent = 0; sent < ReminderPolicy.MAX_REMINDERS_PER_CYCLE; sent++) {

				long lastShown = sent == 0 ? 0 : updateTime - DAY;

				ReminderPolicy.UpdatePlan plan = update(true, lastActive, sent, lastShown, updateTime);

				assertTrue(plan.nextTime == ReminderPolicy.NONE || plan.nextTime > updateTime);
			}
		}
	}


	@Test
	public void updateStartsTheUsualDaysThreeSixNineSequence() {

		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, 0, 0, 0, updateTime);

		//From here on the regular worker logic (with the catch-up protection) takes over
		long lastActive = plan.lastActive;
		long nextTime = plan.nextTime;
		int sentCount = 0;
		long lastShown = 0;

		long[] shown = new long[0];

		while (nextTime != ReminderPolicy.NONE) {

			ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, lastActive, sentCount, lastShown, nextTime, TZ);

			assertTrue(outcome.show);

			shown = java.util.Arrays.copyOf(shown, shown.length + 1);
			shown[shown.length - 1] = nextTime;

			sentCount = outcome.sentCount;
			lastShown = outcome.lastShown;
			nextTime = outcome.nextTime;
		}

		assertEquals(3, shown.length);
		assertEquals(at(2026, 12, 23, 19, 0), shown[0]);
		assertEquals(at(2026, 12, 26, 19, 0), shown[1]);
		assertEquals(at(2026, 12, 29, 19, 0), shown[2]);
	}


	@Test
	public void lateWorkerAfterUpdateKeepsCatchUpProtection() {

		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, 0, 0, 0, updateTime);

		//First job delayed by Doze until after the nominal time of the second reminder
		long now = plan.nextTime + 4 * DAY;

		ReminderPolicy.DueOutcome first = ReminderPolicy.onDue(true, false, plan.lastActive, 0, 0, now, TZ);

		assertTrue(first.show);
		assertTrue(first.nextTime >= now + ReminderPolicy.MIN_GAP_MS);
	}


	@Test
	public void openingTheAppAfterAnUpdateStillResetsTheCycle() {

		long updateTime = at(2026, 12, 20, 10, 0);

		ReminderPolicy.UpdatePlan plan = update(true, 0, 0, 0, updateTime);

		//ReminderManager.onAppForeground/onAppBackground persist the new activity time and reset the count
		long reopened = updateTime + 2 * DAY;

		ReminderPolicy.DueOutcome staleJob = ReminderPolicy.onDue(true, false, reopened, 0, 0, plan.nextTime, TZ);

		assertFalse(staleJob.show);
		assertEquals(ReminderPolicy.scheduledTime(reopened, 0, TZ), staleJob.nextTime);
	}
}
