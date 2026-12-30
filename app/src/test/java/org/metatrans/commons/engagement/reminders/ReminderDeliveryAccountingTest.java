package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;


/**
 * N2.1: only a notification actually submitted to Android consumes a reminder slot.
 * Exercises ReminderPolicy.onDue(..., Delivery) exactly as ReminderManager.onReminderDue calls it.
 */
public class ReminderDeliveryAccountingTest {


	private static final TimeZone TZ = TimeZone.getTimeZone("Europe/Sofia");

	private static final long DAY = TimeUnit.DAYS.toMillis(1);

	private static final String[] MESSAGES = {"m1", "m2", "m3"};


	private static long at(int year, int month, int day, int hour, int minute) {

		Calendar calendar = Calendar.getInstance(TZ);
		calendar.clear();
		calendar.set(year, month - 1, day, hour, minute, 0);
		return calendar.getTimeInMillis();
	}


	/**
	 * Fake delivery: returns a fixed result (or throws) and records every attempt.
	 */
	private static final class FakeDelivery implements ReminderPolicy.Delivery {

		final List<Integer> attempts = new ArrayList<>();

		ReminderPolicy.DeliveryResult result;

		RuntimeException failure;

		FakeDelivery(ReminderPolicy.DeliveryResult result) {
			this.result = result;
		}

		@Override
		public ReminderPolicy.DeliveryResult post(int sentCount) {

			attempts.add(sentCount);

			if (failure != null) {
				throw failure;
			}

			return result;
		}
	}


	/**
	 * Persisted reminder state as ReminderManager keeps it in the preferences.
	 */
	private static final class State {

		long lastActive;
		int sentCount;
		long lastShown;
		long nextTime = ReminderPolicy.NONE;

		/** Applies an outcome exactly like ReminderManager.onReminderDue does. */
		void apply(ReminderPolicy.DueOutcome outcome) {

			if (outcome.changesState()) {
				sentCount = outcome.sentCount;
				lastShown = outcome.lastShown;
			}

			nextTime = outcome.nextTime;
		}
	}


	private static final long LAST_ACTIVE = at(2025, 3, 10, 12, 0);


	private static ReminderPolicy.DueOutcome due(State state, long now, ReminderPolicy.Delivery delivery) {

		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, false, state.lastActive, state.sentCount, state.lastShown, now, TZ, delivery);

		state.apply(outcome);

		return outcome;
	}


	private static State freshCycle() {

		State state = new State();
		state.lastActive = LAST_ACTIVE;
		state.nextTime = ReminderPolicy.scheduledTime(LAST_ACTIVE, 0, TZ);
		return state;
	}


	@Test
	public void givenPostedNotification_whenDue_thenCounterLastShownAndNextReminderAdvance() {

		State state = freshCycle();
		long now = state.nextTime;

		ReminderPolicy.DueOutcome outcome = due(state, now, new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED));

		assertTrue(outcome.show);
		assertEquals(ReminderPolicy.DeliveryResult.POSTED, outcome.delivery);
		assertEquals(1, state.sentCount);
		assertEquals(now, state.lastShown);
		assertEquals(ReminderPolicy.nextTime(LAST_ACTIVE, 1, now, now, TZ), state.nextTime);
	}


	@Test
	public void givenPermissionDenied_whenDue_thenCounterAndLastShownUnchanged() {

		assertBlockedKeepsState(ReminderPolicy.DeliveryResult.PERMISSION_DENIED);
	}


	@Test
	public void givenNotificationsDisabled_whenDue_thenCounterAndLastShownUnchanged() {

		assertBlockedKeepsState(ReminderPolicy.DeliveryResult.NOTIFICATIONS_DISABLED);
	}


	@Test
	public void givenChannelDisabled_whenDue_thenCounterAndLastShownUnchanged() {

		assertBlockedKeepsState(ReminderPolicy.DeliveryResult.CHANNEL_DISABLED);
	}


	@Test
	public void givenInvalidMessage_whenDue_thenCounterAndLastShownUnchanged() {

		assertBlockedKeepsState(ReminderPolicy.DeliveryResult.INVALID_MESSAGE);
	}


	@Test
	public void givenPostingFailure_whenDue_thenLastShownNotUpdated() {

		assertBlockedKeepsState(ReminderPolicy.DeliveryResult.POST_FAILED);
	}


	private static void assertBlockedKeepsState(ReminderPolicy.DeliveryResult blocked) {

		State state = freshCycle();
		state.sentCount = 1;
		state.lastShown = LAST_ACTIVE + 3 * DAY;
		long now = LAST_ACTIVE + 6 * DAY + DAY / 2;

		ReminderPolicy.DueOutcome outcome = due(state, now, new FakeDelivery(blocked));

		assertFalse(outcome.show);
		assertEquals(blocked, outcome.delivery);
		assertFalse(outcome.changesState());
		assertEquals(1, state.sentCount);
		assertEquals(LAST_ACTIVE + 3 * DAY, state.lastShown);
		//No retry and no further background work for this blocked cycle
		assertEquals(ReminderPolicy.NONE, state.nextTime);
	}


	@Test
	public void givenSecurityException_whenDue_thenCounterNotAdvanced() {

		State state = freshCycle();
		FakeDelivery delivery = new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED);
		delivery.failure = new SecurityException("revoked");

		ReminderPolicy.DueOutcome outcome = due(state, state.nextTime, delivery);

		assertEquals(ReminderPolicy.DeliveryResult.POST_FAILED, outcome.delivery);
		assertEquals(0, state.sentCount);
		assertEquals(0, state.lastShown);
		assertEquals(ReminderPolicy.NONE, state.nextTime);
	}


	@Test
	public void givenDeliveryReturningNull_whenDue_thenTreatedAsPostFailed() {

		State state = freshCycle();

		ReminderPolicy.DueOutcome outcome = due(state, state.nextTime, new FakeDelivery(null));

		assertEquals(ReminderPolicy.DeliveryResult.POST_FAILED, outcome.delivery);
		assertEquals(0, state.sentCount);
	}


	@Test
	public void givenBlockedDelivery_whenChainRuns_thenExactlyOneAttemptAndNoRetryLoop() {

		State state = freshCycle();
		FakeDelivery delivery = new FakeDelivery(ReminderPolicy.DeliveryResult.PERMISSION_DENIED);

		int guard = 0;

		while (state.nextTime != ReminderPolicy.NONE && guard++ < 100) {
			due(state, state.nextTime, delivery);
		}

		assertEquals(1, delivery.attempts.size());
		assertEquals(1, guard);
		assertEquals(0, state.sentCount);
	}


	@Test
	public void givenAllPosted_whenChainRuns_thenThreeRemindersInOrderAndNoFourth() {

		State state = freshCycle();
		FakeDelivery delivery = new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED);

		int guard = 0;

		while (state.nextTime != ReminderPolicy.NONE && guard++ < 100) {
			due(state, state.nextTime, delivery);
		}

		assertEquals(3, delivery.attempts.size());
		assertEquals(Integer.valueOf(0), delivery.attempts.get(0));
		assertEquals(Integer.valueOf(1), delivery.attempts.get(1));
		assertEquals(Integer.valueOf(2), delivery.attempts.get(2));
		assertEquals(3, state.sentCount);

		//A late or duplicated job after the third reminder never posts a fourth one
		ReminderPolicy.DueOutcome extra = due(state, state.lastShown + 10 * DAY, delivery);

		assertFalse(extra.show);
		assertNull(extra.delivery);
		assertEquals(3, delivery.attempts.size());
	}


	@Test
	public void givenTwoWorkersRunningForTheSameReminder_whenSecondRunsAfterFirst_thenOnlyOneNotification() {

		State state = freshCycle();
		FakeDelivery delivery = new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED);
		long now = state.nextTime;

		//ReminderManager serializes both workers with its lock; the second one sees the persisted state of the first
		ReminderPolicy.DueOutcome first = due(state, now, delivery);
		ReminderPolicy.DueOutcome second = due(state, now + 1000, delivery);

		assertTrue(first.show);
		assertFalse(second.show);
		assertNull(second.delivery);
		assertEquals(1, delivery.attempts.size());
		assertEquals(1, state.sentCount);
	}


	@Test
	public void givenBlockedThenPermissionRestored_whenAppUpdated_thenCycleContinuesWithNextMessage() {

		State state = freshCycle();

		//Reminder 1 posted, reminder 2 blocked (permission revoked)
		due(state, state.nextTime, new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED));
		long dueSecond = state.nextTime;
		due(state, dueSecond, new FakeDelivery(ReminderPolicy.DeliveryResult.PERMISSION_DENIED));

		assertEquals(1, state.sentCount);
		assertEquals(ReminderPolicy.NONE, state.nextTime);

		//Later legitimate opportunity (app update) with the permission granted again: the preserved count continues
		long updateTime = dueSecond + DAY;
		ReminderPolicy.UpdatePlan plan = ReminderPolicy.onPackageReplaced(true, false, state.lastActive, state.sentCount, state.lastShown, updateTime, TZ, null);

		assertTrue(plan.nextTime > updateTime);

		FakeDelivery restored = new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED);
		state.nextTime = plan.nextTime;
		due(state, plan.nextTime, restored);

		//Message 2 (index 1), never message 1 again
		assertEquals(Integer.valueOf(1), restored.attempts.get(0));
		assertEquals(2, state.sentCount);
	}


	@Test
	public void givenBlockedThenPermissionRestored_whenNewSession_thenNewCycleStartsWithFirstMessage() {

		long background = LAST_ACTIVE + 20 * DAY;

		assertTrue(ReminderPolicy.maySchedule(true, ReminderPolicy.blockedReason(33, true, true, true)));

		State state = new State();
		state.lastActive = background;
		state.nextTime = ReminderPolicy.scheduledTime(background, 0, TZ);

		FakeDelivery delivery = new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED);
		due(state, state.nextTime, delivery);

		assertEquals(Integer.valueOf(0), delivery.attempts.get(0));
	}


	@Test
	public void givenAppInForeground_whenDue_thenNothingPostedAndStateKept() {

		State state = freshCycle();
		FakeDelivery delivery = new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED);

		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(true, true, state.lastActive, 0, 0, state.nextTime, TZ, delivery);

		assertFalse(outcome.show);
		assertNull(outcome.delivery);
		assertFalse(outcome.changesState());
		assertTrue(delivery.attempts.isEmpty());
	}


	@Test
	public void givenStaleEarlyWorker_whenDue_thenRescheduledWithoutPosting() {

		State state = freshCycle();
		FakeDelivery delivery = new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED);

		//E.g. a job of the previous cycle running after a new session reset last_active
		ReminderPolicy.DueOutcome outcome = due(state, LAST_ACTIVE + DAY, delivery);

		assertFalse(outcome.show);
		assertNull(outcome.delivery);
		assertTrue(delivery.attempts.isEmpty());
		assertEquals(0, state.sentCount);
		assertEquals(ReminderPolicy.scheduledTime(LAST_ACTIVE, 0, TZ), state.nextTime);
	}


	@Test
	public void givenNotEligible_whenDue_thenNoAttempt() {

		FakeDelivery delivery = new FakeDelivery(ReminderPolicy.DeliveryResult.POSTED);

		ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(false, false, LAST_ACTIVE, 0, 0, LAST_ACTIVE + 4 * DAY, TZ, delivery);

		assertFalse(outcome.show);
		assertTrue(delivery.attempts.isEmpty());
		assertEquals(ReminderPolicy.NONE, outcome.nextTime);
	}


	@Test
	public void givenAndroid13WithoutPermission_whenBlockedReason_thenPermissionDenied() {

		assertEquals(ReminderPolicy.DeliveryResult.PERMISSION_DENIED, ReminderPolicy.blockedReason(33, false, true, true));
		assertEquals(ReminderPolicy.DeliveryResult.PERMISSION_DENIED, ReminderPolicy.blockedReason(34, false, true, true));
	}


	@Test
	public void givenAndroid12WithoutRuntimePermission_whenBlockedReason_thenDeliverable() {

		assertNull(ReminderPolicy.blockedReason(32, false, true, true));
	}


	@Test
	public void givenDisabledSettings_whenBlockedReason_thenSpecificReason() {

		assertEquals(ReminderPolicy.DeliveryResult.NOTIFICATIONS_DISABLED, ReminderPolicy.blockedReason(33, true, false, true));
		assertEquals(ReminderPolicy.DeliveryResult.NOTIFICATIONS_DISABLED, ReminderPolicy.blockedReason(26, true, false, false));
		assertEquals(ReminderPolicy.DeliveryResult.CHANNEL_DISABLED, ReminderPolicy.blockedReason(33, true, true, false));
		assertNull(ReminderPolicy.blockedReason(33, true, true, true));
	}


	@Test
	public void givenAndroid13UserWithoutPermission_whenSchedulingDecided_thenNoBackgroundWork() {

		assertFalse(ReminderPolicy.maySchedule(true, ReminderPolicy.blockedReason(33, false, true, true)));
		assertFalse(ReminderPolicy.maySchedule(false, null));
		assertTrue(ReminderPolicy.maySchedule(true, null));
	}


	@Test
	public void givenMessages_whenSelectMessage_thenOnlyTheMessageOfThisReminder() {

		assertEquals("m1", ReminderPolicy.selectMessage(MESSAGES, 0));
		assertEquals("m2", ReminderPolicy.selectMessage(MESSAGES, 1));
		assertEquals("m3", ReminderPolicy.selectMessage(MESSAGES, 2));
	}


	@Test
	public void givenInvalidMessages_whenSelectMessage_thenNull() {

		assertNull(ReminderPolicy.selectMessage(MESSAGES, 3));
		assertNull(ReminderPolicy.selectMessage(MESSAGES, -1));
		assertNull(ReminderPolicy.selectMessage(null, 0));
		assertNull(ReminderPolicy.selectMessage(new String[] {"m1", "  ", "m3"}, 1));
		assertNull(ReminderPolicy.selectMessage(new String[] {"m1", null, "m3"}, 1));
		assertNull(ReminderPolicy.selectMessage(new String[] {"m1"}, 1));
	}
}
