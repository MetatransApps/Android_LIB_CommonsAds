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
 * When the POST_NOTIFICATIONS dialog may be shown.
 */
public class ReminderPermissionPolicyTest {


	private static final int API_32 = 32;

	private static final int API_33 = 33;

	private static final int API_36 = 36;


	private static ReminderPolicy.PermissionDecision decide(int sdk, boolean granted, boolean asked, boolean pending, boolean eligible, boolean safe) {
		return ReminderPolicy.permissionDecision(sdk, granted, asked, pending, eligible, safe);
	}


	@Test
	public void belowAndroid13NeverShowsARuntimeDialog() {
		assertEquals(ReminderPolicy.PermissionDecision.DONE, decide(API_32, false, false, true, true, true));
		assertEquals(ReminderPolicy.PermissionDecision.DONE, decide(23, false, false, true, true, true));
	}


	@Test
	public void android13WithEventAtSafeMomentRequests() {
		assertEquals(ReminderPolicy.PermissionDecision.REQUEST, decide(API_33, false, false, true, true, true));
		assertEquals(ReminderPolicy.PermissionDecision.REQUEST, decide(API_36, false, false, true, true, true));
	}


	@Test
	public void alreadyGrantedNeverRequests() {
		assertEquals(ReminderPolicy.PermissionDecision.DONE, decide(API_33, true, false, true, true, true));
	}


	@Test
	public void neverRequestedAndNoEventWaits() {
		//First launch: no meaningful activity yet
		assertEquals(ReminderPolicy.PermissionDecision.WAIT, decide(API_33, false, false, false, false, true));
		//Eligible from an earlier session, but no event in this session (app start, notification click)
		assertEquals(ReminderPolicy.PermissionDecision.WAIT, decide(API_33, false, false, false, true, true));
	}


	@Test
	public void deniedOrDismissedIsNeverRequestedAgain() {
		//The dialog was shown once: denial and dismissal are both remembered as asked
		assertEquals(ReminderPolicy.PermissionDecision.DONE, decide(API_33, false, true, true, true, true));
	}


	@Test
	public void unsafeMomentKeepsThePendingEvent() {
		//During a game, test, advertisement, consent form or another dialog
		assertEquals(ReminderPolicy.PermissionDecision.WAIT, decide(API_33, false, false, true, true, false));
	}


	@Test
	public void notEligibleWaits() {
		assertEquals(ReminderPolicy.PermissionDecision.WAIT, decide(API_33, false, false, true, false, true));
	}


	@Test
	public void revokedAfterTheRequestIsNotAskedAgain() {
		assertEquals(ReminderPolicy.PermissionDecision.DONE, decide(API_33, false, true, true, true, true));
	}


	@Test
	public void manuallyRestoredPermissionNeedsNoDialog() {
		assertEquals(ReminderPolicy.PermissionDecision.DONE, decide(API_33, true, true, true, true, true));
	}


	@Test
	public void updatedInstallationKeepsAnEarlierDecision() {
		//permission_asked survives the update (same SharedPreferences): no new dialog
		assertEquals(ReminderPolicy.PermissionDecision.DONE, decide(API_36, false, true, true, true, true));
	}
}
