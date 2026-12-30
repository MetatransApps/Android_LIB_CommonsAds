package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;


/**
 * Three-message rotation: reminder number n of an inactivity cycle shows message n.
 */
public class ReminderRotationTest {


	private static final TimeZone TZ = TimeZone.getTimeZone("Europe/Sofia");

	private static final long DAY = TimeUnit.DAYS.toMillis(1);

	private static final long HOUR = TimeUnit.HOURS.toMillis(1);

	private static final int MESSAGES = 3;


	private static long at(TimeZone timeZone, int year, int month, int day, int hour, int minute) {

		Calendar calendar = Calendar.getInstance(timeZone);
		calendar.clear();
		calendar.set(year, month - 1, day, hour, minute, 0);
		return calendar.getTimeInMillis();
	}


	private static int hourOf(long time, TimeZone timeZone) {

		Calendar calendar = Calendar.getInstance(timeZone);
		calendar.setTimeInMillis(time);
		return calendar.get(Calendar.HOUR_OF_DAY);
	}


	/**
	 * Simulates the worker chain like ReminderManager.onReminderDue: returns the indexes of the shown messages.
	 */
	private static List<Integer> runWorkerChain(long lastActive, int sentCount, long lastShown, long firstRun, long delayPerRun, long until, TimeZone timeZone) {

		List<Integer> shown = new ArrayList<>();

		long next = firstRun;

		int guard = 0;

		while (next != ReminderPolicy.NONE && next <= until && guard++ < 100) {

			long now = next + delayPerRun;

			ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, lastActive,
					ReminderPolicy.sanitizeSentCount(sentCount), lastShown, now, timeZone);

			if (outcome.show) {

				shown.add(ReminderPolicy.messageIndex(ReminderPolicy.sanitizeSentCount(sentCount), MESSAGES));
			}

			sentCount = outcome.sentCount;
			lastShown = outcome.lastShown;
			next = outcome.nextTime;
		}

		return shown;
	}


	@Test
	public void sentCountZeroSelectsMessageOne() {
		assertEquals(0, ReminderPolicy.messageIndex(0, MESSAGES));
	}


	@Test
	public void sentCountOneSelectsMessageTwo() {
		assertEquals(1, ReminderPolicy.messageIndex(1, MESSAGES));
	}


	@Test
	public void sentCountTwoSelectsMessageThree() {
		assertEquals(2, ReminderPolicy.messageIndex(2, MESSAGES));
	}


	@Test
	public void sentCountThreeSuppressesDelivery() {
		assertEquals(-1, ReminderPolicy.messageIndex(3, MESSAGES));
	}


	@Test
	public void negativeCounterSelectsNoMessage() {
		assertEquals(-1, ReminderPolicy.messageIndex(-1, MESSAGES));
		assertEquals(-1, ReminderPolicy.messageIndex(Integer.MIN_VALUE, MESSAGES));
	}


	@Test
	public void unexpectedHighCounterSelectsNoMessage() {
		assertEquals(-1, ReminderPolicy.messageIndex(4, MESSAGES));
		assertEquals(-1, ReminderPolicy.messageIndex(Integer.MAX_VALUE, MESSAGES));
	}


	@Test
	public void missingMessageResourceSelectsNoMessage() {
		assertEquals(-1, ReminderPolicy.messageIndex(0, 0));
		assertEquals(-1, ReminderPolicy.messageIndex(2, 2));
	}


	@Test
	public void longerArrayNeverAllowsAFourthMessage() {
		assertEquals(2, ReminderPolicy.messageIndex(2, 5));
		assertEquals(-1, ReminderPolicy.messageIndex(3, 5));
	}


	@Test
	public void shorterArrayOnlyServesExistingMessages() {
		assertEquals(0, ReminderPolicy.messageIndex(0, 1));
		assertEquals(-1, ReminderPolicy.messageIndex(1, 1));
	}


	@Test
	public void validCountersAreKeptAsStored() {
		for (int count = 0; count <= ReminderPolicy.MAX_REMINDERS_PER_CYCLE; count++) {
			assertEquals(count, ReminderPolicy.sanitizeSentCount(count));
		}
	}


	@Test
	public void corruptedCountersEndTheCycle() {
		assertEquals(ReminderPolicy.MAX_REMINDERS_PER_CYCLE, ReminderPolicy.sanitizeSentCount(-1));
		assertEquals(ReminderPolicy.MAX_REMINDERS_PER_CYCLE, ReminderPolicy.sanitizeSentCount(4));
		assertEquals(ReminderPolicy.MAX_REMINDERS_PER_CYCLE, ReminderPolicy.sanitizeSentCount(Integer.MIN_VALUE));
		assertEquals(ReminderPolicy.MAX_REMINDERS_PER_CYCLE, ReminderPolicy.sanitizeSentCount(Integer.MAX_VALUE));
	}


	@Test
	public void corruptedCounterNeverShowsAndSchedulesNothing() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);

		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, lastActive,
				ReminderPolicy.sanitizeSentCount(-5), 0, lastActive + 4 * DAY, TZ);

		assertFalse(outcome.show);
		assertEquals(ReminderPolicy.NONE, outcome.nextTime);
	}


	@Test
	public void fullCycleShowsMessagesOneTwoThreeInOrderAndNoFourth() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);

		List<Integer> shown = runWorkerChain(lastActive, 0, 0,
				ReminderPolicy.scheduledTime(lastActive, 0, TZ), 0, lastActive + 60 * DAY, TZ);

		assertEquals(Arrays.asList(0, 1, 2), shown);
	}


	@Test
	public void delayedWorkersStillRotateWithoutBurst() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);

		//Every run 2 days late (Doze, device off)
		List<Integer> shown = runWorkerChain(lastActive, 0, 0,
				ReminderPolicy.scheduledTime(lastActive, 0, TZ), 2 * DAY, lastActive + 60 * DAY, TZ);

		assertEquals(Arrays.asList(0, 1, 2), shown);
	}


	@Test
	public void staleWorkerAfterAllDueTimesShowsOnlyTheNextMessage() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);

		//First worker runs 20 days late: one reminder (message 1), the second one keeps the minimum gap
		ReminderPolicy.DueOutcome first = ReminderPolicy.onDue(true, false, lastActive, 0, 0, lastActive + 20 * DAY, TZ);

		assertTrue(first.show);
		assertEquals(1, first.sentCount);
		assertTrue(first.nextTime >= lastActive + 20 * DAY + ReminderPolicy.MIN_GAP_MS);
		assertEquals(1, ReminderPolicy.messageIndex(first.sentCount, MESSAGES));
	}


	@Test
	public void duplicateWorkerInvocationAtTheSameMomentShowsOnce() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);
		long now = ReminderPolicy.scheduledTime(lastActive, 0, TZ);

		ReminderPolicy.DueOutcome first = ReminderPolicy.onDue(true, false, lastActive, 0, 0, now, TZ);
		//Second (concurrent or restarted) invocation sees the persisted state of the first one
		ReminderPolicy.DueOutcome second = ReminderPolicy.onDue(true, false, lastActive, first.sentCount, first.lastShown, now, TZ);

		assertTrue(first.show);
		assertFalse(second.show);
		assertEquals(1, second.sentCount);
	}


	@Test
	public void processRestartWithPersistedStateContinuesWithTheNextMessage() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);
		long firstShown = ReminderPolicy.scheduledTime(lastActive, 0, TZ);

		//Only the persisted values survive the process death: sent_count = 1, last_shown
		List<Integer> shown = runWorkerChain(lastActive, 1, firstShown,
				ReminderPolicy.nextTime(lastActive, 1, firstShown, firstShown, TZ), 0, lastActive + 60 * DAY, TZ);

		assertEquals(Arrays.asList(1, 2), shown);
	}


	@Test
	public void returnBeforeFirstReminderRestartsWithMessageOne() {

		long newSession = at(TZ, 2026, 12, 3, 9, 0);

		List<Integer> shown = runWorkerChain(newSession, 0, 0,
				ReminderPolicy.scheduledTime(newSession, 0, TZ), 0, newSession + 60 * DAY, TZ);

		assertEquals(Integer.valueOf(0), shown.get(0));
	}


	@Test
	public void returnAfterSecondReminderRestartsWithMessageOne() {

		//The foreground session resets sent_count to 0 and removes last_shown
		long newSession = at(TZ, 2026, 12, 10, 9, 0);

		List<Integer> shown = runWorkerChain(newSession, 0, 0,
				ReminderPolicy.scheduledTime(newSession, 0, TZ), 0, newSession + 60 * DAY, TZ);

		assertEquals(Arrays.asList(0, 1, 2), shown);
	}


	@Test
	public void exhaustedCycleStaysSilentUntilTheUserReturns() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);

		assertEquals(ReminderPolicy.NONE, ReminderPolicy.nextTime(lastActive, 3, lastActive + 9 * DAY, lastActive + 40 * DAY, TZ));
		assertFalse(ReminderPolicy.onDue(true, false, lastActive, 3, lastActive + 9 * DAY, lastActive + 40 * DAY, TZ).show);
	}


	@Test
	public void updateDuringActiveCycleKeepsTheMessageSequence() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);
		long firstShown = ReminderPolicy.scheduledTime(lastActive, 0, TZ);
		long updateTime = firstShown + DAY;

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, lastActive, 1, firstShown, updateTime, TZ);

		assertEquals(lastActive, plan.lastActive);

		List<Integer> shown = runWorkerChain(plan.lastActive, 1, firstShown, plan.nextTime, 0, lastActive + 60 * DAY, TZ);

		assertEquals(Arrays.asList(1, 2), shown);
	}


	@Test
	public void updateAfterExhaustedCycleDoesNotReactivateIt() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, lastActive, 3, lastActive + 9 * DAY, lastActive + 20 * DAY, TZ);

		assertEquals(ReminderPolicy.NONE, plan.nextTime);
		assertEquals(lastActive, plan.lastActive);
	}


	@Test
	public void updateWithCorruptedCounterDoesNotSchedule() {

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);

		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, lastActive,
				ReminderPolicy.sanitizeSentCount(99), 0, lastActive + DAY, TZ);

		assertEquals(ReminderPolicy.NONE, plan.nextTime);
	}


	@Test
	public void remindersStayAtSevenPmAcrossSpringDaylightSavingChange() {

		//Europe/Sofia switches to summer time on 29 March 2026
		long lastActive = at(TZ, 2026, 3, 25, 21, 0);

		long first = ReminderPolicy.scheduledTime(lastActive, 0, TZ);

		assertEquals(19, hourOf(first, TZ));
		assertTrue(first >= lastActive + 3 * DAY);
		assertTrue(first < lastActive + 4 * DAY);
	}


	@Test
	public void remindersStayAtSevenPmAcrossAutumnDaylightSavingChange() {

		//Europe/Sofia switches back to winter time on 25 October 2026
		long lastActive = at(TZ, 2026, 10, 22, 20, 0);

		long first = ReminderPolicy.scheduledTime(lastActive, 0, TZ);
		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, lastActive, 0, 0, first, TZ);

		assertEquals(19, hourOf(first, TZ));
		assertTrue(outcome.show);
		assertEquals(19, hourOf(outcome.nextTime, TZ));
		assertTrue(outcome.nextTime - first >= ReminderPolicy.MIN_GAP_MS);
	}


	@Test
	public void timeZoneChangeKeepsLocalSevenPmAndNoBurst() {

		TimeZone newYork = TimeZone.getTimeZone("America/New_York");

		long lastActive = at(TZ, 2026, 12, 1, 10, 0);
		long first = ReminderPolicy.scheduledTime(lastActive, 0, TZ);

		//The user travels: the worker runs and plans the next reminder in the new local time zone
		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, lastActive, 0, 0, first, newYork);

		assertTrue(outcome.show);
		assertEquals(19, hourOf(outcome.nextTime, newYork));
		assertTrue(outcome.nextTime - first >= ReminderPolicy.MIN_GAP_MS);

		//A worker woken right after the change does not deliver again
		assertFalse(ReminderPolicy.onDue(true, false, lastActive, 1, first, first + 6 * HOUR, newYork).show);
	}
}
