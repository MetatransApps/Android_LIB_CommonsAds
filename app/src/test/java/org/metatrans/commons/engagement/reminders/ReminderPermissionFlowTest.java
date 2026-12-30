package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;


/**
 * N2.2: the pending permission request is persisted in the reminder preferences and survives
 * process death, recreation and updates; denial and the one-time rule are respected.
 * A new ReminderPermissionFlow instance with the same MapStore simulates a new process.
 */
public class ReminderPermissionFlowTest {


	private static final int ANDROID_13 = 33;

	private static final int ANDROID_12 = 32;


	/**
	 * The persisted preferences (survive a "process death", i.e. a new flow instance).
	 */
	static final class MapStore implements ReminderPermissionFlow.Store {

		final Map<String, Boolean> values = new HashMap<>();

		int writes;

		private boolean get(String key) {
			Boolean value = values.get(key);
			return value != null && value;
		}

		@Override
		public boolean isEligible() {
			return get("eligible");
		}

		@Override
		public void setEligible() {
			writes++;
			values.put("eligible", true);
		}

		@Override
		public boolean isPermissionAsked() {
			return get("permission_asked");
		}

		@Override
		public boolean isPermissionRequestPending() {
			return get("permission_request_pending");
		}

		@Override
		public void setPermissionRequestPending(boolean pending) {
			writes++;
			if (pending) {
				values.put("permission_request_pending", true);
			} else {
				values.remove("permission_request_pending");
			}
		}

		@Override
		public void markPermissionAsked() {
			writes++;
			values.put("permission_asked", true);
			values.remove("permission_request_pending");
		}
	}


	/**
	 * Counts the system dialog requests; may fail.
	 */
	static final class CountingRequester implements ReminderPermissionFlow.Requester {

		int requests;

		RuntimeException failure;

		@Override
		public void request() {
			requests++;
			if (failure != null) {
				throw failure;
			}
		}
	}


	@Test
	public void givenEligibilityEvent_whenProcessDiesBeforeSafeMoment_thenPendingRestoredAndRequestedLater() {

		MapStore store = new MapStore();

		new ReminderPermissionFlow().onEligibilityEvent(store, ANDROID_13, false);

		//Process death: a new flow instance, the same persisted preferences
		ReminderPermissionFlow restarted = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		assertTrue(store.isPermissionRequestPending());
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, restarted.evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(1, requester.requests);
		assertTrue(store.isPermissionAsked());
		assertFalse(store.isPermissionRequestPending());
	}


	@Test
	public void givenEligibilityEvent_whenConfigurationChangeRecreatesActivity_thenStillPending() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		flow.onEligibilityEvent(store, ANDROID_13, false);

		//Old activity destroyed during the rotation: no focus, not a safe moment
		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, flow.evaluate(store, ANDROID_13, false, false, requester));

		//New activity instance resumed with focus at a safe screen
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, flow.evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(1, requester.requests);
	}


	@Test
	public void givenEligibilityEvent_whenAppUpdatedBeforeSafeMoment_thenPendingSurvivesUpdate() {

		MapStore store = new MapStore();

		new ReminderPermissionFlow().onEligibilityEvent(store, ANDROID_13, false);

		//The update keeps the preferences file; the new version uses the same key
		ReminderPermissionFlow newVersion = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, newVersion.evaluate(store, ANDROID_13, false, true, requester));
	}


	@Test
	public void givenColdStartWithoutAnyEvent_whenSafeScreen_thenNoRequest() {

		MapStore store = new MapStore();
		CountingRequester requester = new CountingRequester();

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, new ReminderPermissionFlow().evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(0, requester.requests);
	}


	@Test
	public void givenOnlyAnOldEligibleFlag_whenSafeScreen_thenNoPendingIsInferred() {

		MapStore store = new MapStore();
		store.values.put("eligible", true);
		CountingRequester requester = new CountingRequester();

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, new ReminderPermissionFlow().evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(0, requester.requests);
		assertFalse(store.isPermissionRequestPending());
	}


	@Test
	public void givenExistingDenial_whenNewEligibilityEvent_thenNoPendingAndNoRequest() {

		MapStore store = new MapStore();
		store.values.put("permission_asked", true);
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		assertFalse(flow.onEligibilityEvent(store, ANDROID_13, false));
		assertFalse(store.isPermissionRequestPending());
		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, flow.evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(0, requester.requests);
		//permission_asked is never reset
		assertTrue(store.isPermissionAsked());
	}


	@Test
	public void givenStalePendingAndExistingDenial_whenEvaluated_thenPendingClearedWithoutRequest() {

		MapStore store = new MapStore();
		store.values.put("permission_asked", true);
		store.values.put("permission_request_pending", true);
		CountingRequester requester = new CountingRequester();

		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, new ReminderPermissionFlow().evaluate(store, ANDROID_13, false, true, requester));
		assertFalse(store.isPermissionRequestPending());
		assertEquals(0, requester.requests);
	}


	@Test
	public void givenPermissionAlreadyGranted_whenEventAndEvaluation_thenPendingCleared() {

		MapStore store = new MapStore();
		store.values.put("permission_request_pending", true);
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		assertFalse(flow.onEligibilityEvent(store, ANDROID_13, true));
		assertFalse(store.isPermissionRequestPending());

		store.values.put("permission_request_pending", true);
		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, flow.evaluate(store, ANDROID_13, true, true, requester));
		assertFalse(store.isPermissionRequestPending());
		assertEquals(0, requester.requests);
	}


	@Test
	public void givenAndroid12_whenEligibilityEvent_thenNoPendingAndNoRequest() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		assertFalse(flow.onEligibilityEvent(store, ANDROID_12, true));
		assertTrue(store.isEligible());
		assertFalse(store.isPermissionRequestPending());
		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, flow.evaluate(store, ANDROID_12, true, true, requester));
		assertEquals(0, requester.requests);
	}


	@Test
	public void givenPostedReminder_whenUserClicksNotification_thenNoPermissionDialog() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		//A reminder can only be posted with the permission (Android 13+) or below Android 13
		flow.onEligibilityEvent(store, ANDROID_13, false);
		flow.onNotificationPosted(store);

		assertFalse(store.isPermissionRequestPending());

		//The click opens the launcher activity (a safe menu): nothing pending, so no request
		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, flow.evaluate(store, ANDROID_13, true, true, requester));
		assertEquals(0, requester.requests);
	}


	@Test
	public void givenTwoSimultaneousEligibilityEvents_whenEvaluatedRepeatedly_thenExactlyOneRequest() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		assertTrue(flow.onEligibilityEvent(store, ANDROID_13, false));
		assertTrue(flow.onEligibilityEvent(store, ANDROID_13, false));

		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, flow.evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, flow.evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(1, requester.requests);
	}


	@Test
	public void givenRepeatedEvents_whenAlreadyStored_thenNoRedundantWrites() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();

		flow.onEligibilityEvent(store, ANDROID_13, false);
		int writesAfterFirst = store.writes;
		flow.onEligibilityEvent(store, ANDROID_13, false);
		flow.onEligibilityEvent(store, ANDROID_13, false);

		assertEquals(writesAfterFirst, store.writes);
	}


	@Test
	public void givenRepeatedWindowFocusCallbacks_whenRequested_thenOnlyOneRequest() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		flow.onEligibilityEvent(store, ANDROID_13, false);

		for (int focusChange = 0; focusChange < 5; focusChange++) {
			flow.evaluate(store, ANDROID_13, false, true, requester);
		}

		assertEquals(1, requester.requests);
	}


	@Test
	public void givenReentrantCallbackDuringRequest_whenEvaluated_thenNoSecondRequest() {

		final MapStore store = new MapStore();
		final ReminderPermissionFlow flow = new ReminderPermissionFlow();
		final int[] nested = {0};

		flow.onEligibilityEvent(store, ANDROID_13, false);

		ReminderPermissionFlow.Requester reentrant = new ReminderPermissionFlow.Requester() {

			@Override
			public void request() {
				nested[0]++;
				//E.g. a synchronous focus loss/gain callback while the request is being initiated
				assertEquals(ReminderPermissionFlow.Evaluation.WAITING, flow.evaluate(store, ANDROID_13, false, true, this));
			}
		};

		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, flow.evaluate(store, ANDROID_13, false, true, reentrant));
		assertEquals(1, nested[0]);
	}


	@Test
	public void givenRequestInitiationFails_whenEvaluated_thenPendingKeptAndRetriedAtNextSafeMoment() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();
		requester.failure = new IllegalStateException("activity gone");

		flow.onEligibilityEvent(store, ANDROID_13, false);

		assertEquals(ReminderPermissionFlow.Evaluation.REQUEST_FAILED, flow.evaluate(store, ANDROID_13, false, true, requester));
		assertTrue(store.isPermissionRequestPending());
		assertFalse(store.isPermissionAsked());

		requester.failure = null;
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, flow.evaluate(store, ANDROID_13, false, true, requester));
		assertEquals(2, requester.requests);
		assertTrue(store.isPermissionAsked());
	}


	@Test
	public void givenPendingRequest_whenNotSafeMoment_thenWaitsWithoutRequest() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		flow.onEligibilityEvent(store, ANDROID_13, false);

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, flow.evaluate(store, ANDROID_13, false, false, requester));
		assertEquals(0, requester.requests);
		assertTrue(store.isPermissionRequestPending());
	}


	@Test
	public void givenPermissionGrantedInSettingsWhilePending_whenEvaluated_thenNoRequest() {

		MapStore store = new MapStore();
		ReminderPermissionFlow flow = new ReminderPermissionFlow();
		CountingRequester requester = new CountingRequester();

		flow.onEligibilityEvent(store, ANDROID_13, false);

		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, flow.evaluate(store, ANDROID_13, true, true, requester));
		assertEquals(0, requester.requests);
		assertFalse(store.isPermissionRequestPending());
	}


	@Test
	public void givenApplicability_whenChecked_thenOnlyAndroid13NotGrantedNotAsked() {

		assertTrue(ReminderPermissionFlow.isRequestApplicable(33, false, false));
		assertFalse(ReminderPermissionFlow.isRequestApplicable(32, false, false));
		assertFalse(ReminderPermissionFlow.isRequestApplicable(33, true, false));
		assertFalse(ReminderPermissionFlow.isRequestApplicable(33, false, true));
	}
}
