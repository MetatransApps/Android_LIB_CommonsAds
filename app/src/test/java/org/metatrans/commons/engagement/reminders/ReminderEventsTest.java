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
 * Session thresholds and the no-op behaviour of the event entry point.
 */
public class ReminderEventsTest {


	@Test
	public void nullContextIsIgnored() {
		ReminderEvents.onEvent(null, ReminderEvents.EVENT_GAME_COMPLETED);
	}


	@Test
	public void sessionOfNineHalfMovesIsNotMeaningful() {
		for (int count = 0; count < 9; count++) {
			assertFalse(ReminderEvents.reachesMinimum(count, count + 1, ReminderEvents.MIN_HALF_MOVES_PER_SESSION));
		}
	}


	@Test
	public void tenthHalfMoveMakesTheSessionMeaningfulOnce() {
		assertTrue(ReminderEvents.reachesMinimum(9, 10, ReminderEvents.MIN_HALF_MOVES_PER_SESSION));
		assertFalse(ReminderEvents.reachesMinimum(10, 11, ReminderEvents.MIN_HALF_MOVES_PER_SESSION));
		assertFalse(ReminderEvents.reachesMinimum(25, 26, ReminderEvents.MIN_HALF_MOVES_PER_SESSION));
	}


	@Test
	public void thresholdsMatchTheApprovedRules() {
		assertEquals(10, ReminderEvents.MIN_HALF_MOVES_PER_SESSION);
		assertEquals(10, ReminderEvents.MIN_WORDS_PER_SESSION);
	}


	@Test
	public void eventIdentifiersAreDistinct() {

		int[] events = {
				ReminderEvents.EVENT_TEST_COMPLETED,
				ReminderEvents.EVENT_GAME_COMPLETED,
				ReminderEvents.EVENT_PLAYING_SESSION,
				ReminderEvents.EVENT_ANALYSIS_COMPLETED,
				ReminderEvents.EVENT_LEVEL_COMPLETED,
				ReminderEvents.EVENT_GAME_OVER,
				ReminderEvents.EVENT_LEARNING_SESSION_COMPLETED
		};

		for (int i = 0; i < events.length; i++) {
			for (int j = i + 1; j < events.length; j++) {
				assertTrue(events[i] != events[j]);
			}
		}
	}
}
