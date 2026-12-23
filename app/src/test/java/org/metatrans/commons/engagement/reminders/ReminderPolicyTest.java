package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;


public class ReminderPolicyTest {


	private static final TimeZone TZ = TimeZone.getTimeZone("Europe/Sofia");

	private static final long DAY = TimeUnit.DAYS.toMillis(1);


	private static long at(int year, int month, int day, int hour, int minute) {

		Calendar calendar = Calendar.getInstance(TZ);
		calendar.clear();
		calendar.set(year, month - 1, day, hour, minute, 0);
		return calendar.getTimeInMillis();
	}


	@Test
	public void noReminderBeforeFirstCompletedTest() {

		long lastActive = at(2026, 12, 1, 10, 0);

		assertEquals(ReminderPolicy.Decision.STOP,
				ReminderPolicy.decide(false, false, lastActive, 0, 0, lastActive + 10 * DAY));
	}


	@Test
	public void firstReminderBecomesEligibleAfterThreeDays() {

		long lastActive = at(2026, 12, 1, 10, 0);

		assertEquals(ReminderPolicy.Decision.RESCHEDULE,
				ReminderPolicy.decide(true, false, lastActive, 0, 0, lastActive + 3 * DAY - 1));

		assertEquals(ReminderPolicy.Decision.SHOW,
				ReminderPolicy.decide(true, false, lastActive, 0, 0, lastActive + 3 * DAY));
	}


	@Test
	public void remindersAreDueAtDaysThreeSixAndNineOnly() {

		long lastActive = at(2026, 12, 1, 10, 0);

		assertEquals(lastActive + 3 * DAY, ReminderPolicy.dueTime(lastActive, 0));
		assertEquals(lastActive + 6 * DAY, ReminderPolicy.dueTime(lastActive, 1));
		assertEquals(lastActive + 9 * DAY, ReminderPolicy.dueTime(lastActive, 2));
		assertEquals(ReminderPolicy.NONE, ReminderPolicy.dueTime(lastActive, 3));
		assertEquals(ReminderPolicy.NONE, ReminderPolicy.scheduledTime(lastActive, 3, TZ));
	}


	@Test
	public void atMostThreeRemindersPerUninterruptedInactivityCycle() {

		long lastActive = at(2026, 12, 1, 10, 0);

		int sent = 0;

		//Worker woken up every 12 hours during 30 days without any user activity
		for (long now = lastActive; now <= lastActive + 30 * DAY; now += DAY / 2) {

			if (ReminderPolicy.decide(true, false, lastActive, sent, 0, now) == ReminderPolicy.Decision.SHOW) {

				sent++;
			}
		}

		assertEquals(3, sent);

		assertEquals(ReminderPolicy.Decision.STOP,
				ReminderPolicy.decide(true, false, lastActive, sent, 0, lastActive + 100 * DAY));
	}


	@Test
	public void returningToTheAppStartsANewCycle() {

		long firstSession = at(2026, 12, 1, 10, 0);

		//Third reminder sent, so the old cycle is exhausted
		assertEquals(ReminderPolicy.Decision.STOP,
				ReminderPolicy.decide(true, false, firstSession, 3, 0, firstSession + 12 * DAY));

		//The user returns: last activity is updated and the counter reset
		long secondSession = firstSession + 12 * DAY;

		assertEquals(ReminderPolicy.Decision.RESCHEDULE,
				ReminderPolicy.decide(true, false, secondSession, 0, 0, secondSession + 2 * DAY));

		assertEquals(ReminderPolicy.Decision.SHOW,
				ReminderPolicy.decide(true, false, secondSession, 0, 0, secondSession + 3 * DAY));
	}


	@Test
	public void returningBeforeThreeDaysPostponesTheReminder() {

		long firstSession = at(2026, 12, 1, 10, 0);
		long secondSession = firstSession + 2 * DAY;

		//The job scheduled for the first session would fire at day 3 relative to it,
		//but is evaluated against the new (later) last activity
		assertEquals(ReminderPolicy.Decision.RESCHEDULE,
				ReminderPolicy.decide(true, false, secondSession, 0, 0, firstSession + 3 * DAY));
	}


	@Test
	public void neverShownWhileTheAppIsInForeground() {

		long lastActive = at(2026, 12, 1, 10, 0);

		assertEquals(ReminderPolicy.Decision.STOP,
				ReminderPolicy.decide(true, true, lastActive, 0, 0, lastActive + 5 * DAY));
	}


	@Test
	public void noReminderWithoutKnownLastActivity() {

		assertEquals(ReminderPolicy.Decision.STOP,
				ReminderPolicy.decide(true, false, 0, 0, 0, at(2026, 12, 1, 10, 0)));
	}


	@Test
	public void scheduledTimeIsMovedToTheNextSevenPm() {

		//Morning activity: reminder on the evening of day 3
		assertEquals(at(2026, 12, 4, 19, 0),
				ReminderPolicy.scheduledTime(at(2026, 12, 1, 10, 0), 0, TZ));

		//Late evening activity: reminder on the evening of day 4
		assertEquals(at(2026, 12, 5, 19, 0),
				ReminderPolicy.scheduledTime(at(2026, 12, 1, 22, 30), 0, TZ));

		//Exactly 19:00 stays as it is
		assertEquals(at(2026, 12, 4, 19, 0),
				ReminderPolicy.scheduledTime(at(2026, 12, 1, 19, 0), 0, TZ));
	}


	@Test
	public void scheduledTimeIsNeverBeforeDueTimeAndAtMostOneDayLater() {

		long lastActive = at(2026, 3, 27, 0, 0); //Spans the DST change in Europe

		for (int minutes = 0; minutes < 24 * 60; minutes += 17) {

			long active = lastActive + TimeUnit.MINUTES.toMillis(minutes);

			for (int sent = 0; sent < ReminderPolicy.MAX_REMINDERS_PER_CYCLE; sent++) {

				long due = ReminderPolicy.dueTime(active, sent);
				long scheduled = ReminderPolicy.scheduledTime(active, sent, TZ);

				assertTrue(scheduled >= due);
				assertTrue(scheduled - due <= DAY + TimeUnit.HOURS.toMillis(1));

				//A job running at its scheduled time always shows the reminder
				assertEquals(ReminderPolicy.Decision.SHOW, ReminderPolicy.decide(true, false, active, sent, 0, scheduled));
			}
		}
	}


	//--- Scheduling as done by ReminderManager.onReminderDue (WorkManager never runs a job early, but may run it late) ---


	/**
	 * Runs reminder jobs like WorkManager would, each one {@code lateness[i]} after its scheduled time,
	 * without any user activity. Returns the delivery times.
	 */
	private static long[] runJobsWithoutUserActivity(long lastActive, long... lateness) {

		long[] shown = new long[0];

		int sentCount = 0;
		long lastShown = 0;
		long nextTime = ReminderPolicy.scheduledTime(lastActive, 0, TZ);

		for (int i = 0; i < lateness.length && nextTime != ReminderPolicy.NONE; i++) {

			long now = nextTime + lateness[i];

			ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, lastActive, sentCount, lastShown, now, TZ);

			if (outcome.show) {

				shown = java.util.Arrays.copyOf(shown, shown.length + 1);
				shown[shown.length - 1] = now;
			}

			//Never schedules a job in the past, so no immediate catch-up
			assertTrue(outcome.nextTime == ReminderPolicy.NONE || outcome.nextTime > now);

			sentCount = outcome.sentCount;
			lastShown = outcome.lastShown;
			nextTime = outcome.nextTime;
		}

		return shown;
	}


	private static void assertSpacedByMinGap(long[] shown) {

		for (int i = 1; i < shown.length; i++) {

			assertTrue("reminders " + i + " and " + (i + 1) + " too close",
					shown[i] - shown[i - 1] >= ReminderPolicy.MIN_GAP_MS);
		}
	}


	@Test
	public void firstWorkerSeveralDaysLateDoesNotTriggerImmediateSecondReminder() {

		long lastActive = at(2026, 12, 1, 10, 0);

		//First job delayed by Doze from day 3 until day 7, i.e. after the nominal day 6 of the second reminder
		long now = lastActive + 7 * DAY;

		ReminderPolicy.DueOutcome first = ReminderPolicy.onDue(true, false, lastActive, 0, 0, now, TZ);

		assertTrue(first.show);
		assertEquals(1, first.sentCount);
		assertEquals(now, first.lastShown);
		assertTrue(first.nextTime >= now + ReminderPolicy.MIN_GAP_MS);
		assertTrue(first.nextTime <= now + ReminderPolicy.MIN_GAP_MS + DAY);
	}


	@Test
	public void workerRunningAfterAllNominalDueTimesShowsOnlyOneReminder() {

		long lastActive = at(2026, 12, 1, 10, 0);

		//First job runs only at day 12, when reminders 1, 2 and 3 are all nominally overdue
		long[] shown = runJobsWithoutUserActivity(lastActive, 9 * DAY, 0, 0, 0, 0);

		assertEquals(3, shown.length);
		assertSpacedByMinGap(shown);
	}


	@Test
	public void everyWorkerSeveralDaysLateStillSpacesAndLimitsReminders() {

		long lastActive = at(2026, 12, 1, 10, 0);

		long[] shown = runJobsWithoutUserActivity(lastActive, 4 * DAY, 5 * DAY, 2 * DAY, 3 * DAY, 6 * DAY);

		assertEquals(3, shown.length);
		assertSpacedByMinGap(shown);
	}


	@Test
	public void punctualWorkersDeliverAroundDaysThreeSixAndNine() {

		long lastActive = at(2026, 12, 1, 10, 0);

		long[] shown = runJobsWithoutUserActivity(lastActive, 0, TimeUnit.MINUTES.toMillis(10), 0, 0);

		assertEquals(3, shown.length);
		assertEquals(at(2026, 12, 4, 19, 0), shown[0]);
		assertEquals(at(2026, 12, 7, 19, 10), shown[1]);
		assertEquals(at(2026, 12, 10, 19, 0), shown[2]);
	}


	@Test
	public void noFurtherJobAfterTheThirdReminder() {

		long lastActive = at(2026, 12, 1, 10, 0);
		long now = lastActive + 9 * DAY;

		ReminderPolicy.DueOutcome third = ReminderPolicy.onDue(true, false, lastActive, 2, lastActive + 6 * DAY, now, TZ);

		assertTrue(third.show);
		assertEquals(3, third.sentCount);
		assertEquals(ReminderPolicy.NONE, third.nextTime);
	}


	@Test
	public void jobRunningWhileTheAppIsUsedNeitherShowsNorReschedules() {

		long lastActive = at(2026, 12, 1, 10, 0);

		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, true, lastActive, 1, lastActive + 3 * DAY, lastActive + 6 * DAY, TZ);

		assertEquals(false, outcome.show);
		assertEquals(1, outcome.sentCount);
		assertEquals(ReminderPolicy.NONE, outcome.nextTime);
	}


	@Test
	public void staleJobFromAPreviousSessionIsPostponed() {

		long firstSession = at(2026, 12, 1, 10, 0);
		long secondSession = firstSession + 2 * DAY;

		//A job not yet cancelled when the user returned runs against the new cycle state
		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, secondSession, 0, 0, firstSession + 3 * DAY, TZ);

		assertEquals(false, outcome.show);
		assertEquals(ReminderPolicy.scheduledTime(secondSession, 0, TZ), outcome.nextTime);
	}


	@Test
	public void clockMovedBackAfterAReminderDoesNotBlockOrBurst() {

		long lastActive = at(2026, 11, 1, 10, 0);
		long now = at(2026, 12, 1, 10, 0);

		//The first reminder was delivered while the clock was a year ahead, then the clock was corrected
		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, lastActive, 1, now + 365 * DAY, now, TZ);

		assertEquals(false, outcome.show);
		assertEquals(now, outcome.lastShown);
		assertTrue(outcome.nextTime >= now + ReminderPolicy.MIN_GAP_MS);
		assertTrue(outcome.nextTime <= now + ReminderPolicy.MIN_GAP_MS + DAY);

		//At that time it is delivered normally
		ReminderPolicy.DueOutcome next = ReminderPolicy.onDue(true, false, lastActive, 1, outcome.lastShown, outcome.nextTime, TZ);

		assertTrue(next.show);
		assertEquals(2, next.sentCount);
	}


	@Test
	public void clockMovedForwardDeliversOnceThenKeepsTheGap() {

		long lastActive = at(2026, 12, 1, 10, 0);

		//Clock jumped a month ahead: everything is overdue
		long now = lastActive + 30 * DAY;

		ReminderPolicy.DueOutcome first = ReminderPolicy.onDue(true, false, lastActive, 0, 0, now, TZ);

		assertTrue(first.show);
		assertTrue(first.nextTime >= now + ReminderPolicy.MIN_GAP_MS);

		//A duplicate run right afterwards (e.g. a stale job) is postponed instead of shown
		ReminderPolicy.DueOutcome duplicate = ReminderPolicy.onDue(true, false, lastActive, first.sentCount, first.lastShown, now + TimeUnit.MINUTES.toMillis(1), TZ);

		assertEquals(false, duplicate.show);
		assertEquals(first.sentCount, duplicate.sentCount);
	}
}
