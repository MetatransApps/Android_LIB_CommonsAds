package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;


/**
 * N2.3: the permission request is evaluated at real safe UI moments, also when a round completes
 * without any Activity transition, and never during gameplay, dialogs, ads or transitions.
 * Combines ReminderPolicy.isSafeMoment, ResultScreenSignal and ReminderPermissionFlow as ReminderManager does.
 */
public class ReminderSafeMomentTest {


	private static final int ANDROID_13 = 33;


	/**
	 * The observable state of the resumed screen at an evaluation moment.
	 */
	private static final class Screen {

		boolean resumed = true;
		boolean focus = true;
		boolean finishingOrDestroyed;
		boolean appAcceptsScreen;
		boolean fullscreenAdPending;

		boolean safe() {
			return ReminderPolicy.isSafeMoment(resumed, focus, finishingOrDestroyed, appAcceptsScreen, fullscreenAdPending);
		}
	}


	private final ReminderPermissionFlowTest.MapStore store = new ReminderPermissionFlowTest.MapStore();

	private final ReminderPermissionFlow flow = new ReminderPermissionFlow();

	private final ReminderPermissionFlowTest.CountingRequester requester = new ReminderPermissionFlowTest.CountingRequester();


	private ReminderPermissionFlow.Evaluation evaluate(Screen screen) {

		return flow.evaluate(store, ANDROID_13, false, screen.safe(), requester);
	}


	@Test
	public void givenSameActivityStaysResumed_whenLevelCompletedScreenShown_thenRequestedWithoutTransition() {

		Screen game = new Screen();
		ResultScreenSignal signal = new ResultScreenSignal();

		//Active level: frames without a result, the app does not accept the screen
		assertFalse(signal.onFrame(false));

		//Completion event on the game thread, then the first frame of the level completed screen
		flow.onEligibilityEvent(store, ANDROID_13, false);
		game.appAcceptsScreen = true;

		assertTrue(signal.onFrame(true));
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, evaluate(game));
		assertEquals(1, requester.requests);
	}


	@Test
	public void givenResultScreen_whenManyFramesDrawn_thenSignalledOncePerRound() {

		ResultScreenSignal signal = new ResultScreenSignal();

		assertTrue(signal.onFrame(true));
		assertFalse(signal.onFrame(true));
		assertFalse(signal.onFrame(true));

		//Next level started, then completed again
		assertFalse(signal.onFrame(false));
		assertTrue(signal.onFrame(true));
	}


	@Test
	public void givenCompletionEventDuringActiveRound_whenEvaluated_thenWaits() {

		Screen game = new Screen();
		game.appAcceptsScreen = false;

		flow.onEligibilityEvent(store, ANDROID_13, false);

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluate(game));
		assertEquals(0, requester.requests);
	}


	@Test
	public void givenActiveResultDialog_whenEvaluated_thenWaitsUntilDialogClosed() {

		Screen results = new Screen();
		results.appAcceptsScreen = true;
		results.focus = false;

		flow.onEligibilityEvent(store, ANDROID_13, false);

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluate(results));

		//Dialog dismissed: the window regains the focus
		results.focus = true;
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, evaluate(results));
	}


	@Test
	public void givenInterstitialLoading_whenEvaluated_thenWaitsUntilAdFinished() {

		Screen results = new Screen();
		results.appAcceptsScreen = true;
		results.fullscreenAdPending = true;

		flow.onEligibilityEvent(store, ANDROID_13, false);

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluate(results));

		//Ad shown (focus lost), then closed (focus regained, flow no longer active)
		results.focus = false;
		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluate(results));

		results.focus = true;
		results.fullscreenAdPending = false;
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, evaluate(results));
	}


	@Test
	public void givenConsentFormOnTop_whenEvaluated_thenWaits() {

		Screen menu = new Screen();
		menu.appAcceptsScreen = true;
		menu.focus = false;

		flow.onEligibilityEvent(store, ANDROID_13, false);

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluate(menu));
	}


	@Test
	public void givenWindowFocusAlone_whenAppDoesNotAcceptScreen_thenNotSafe() {

		assertFalse(ReminderPolicy.isSafeMoment(true, true, false, false, false));
	}


	@Test
	public void givenBackgroundActivity_whenEvaluated_thenNotSafe() {

		assertFalse(ReminderPolicy.isSafeMoment(false, true, false, true, false));
	}


	@Test
	public void givenFinishingOrDestroyedActivity_whenEvaluated_thenNotSafe() {

		assertFalse(ReminderPolicy.isSafeMoment(true, true, true, true, false));
	}


	@Test
	public void givenAllConditions_whenEvaluated_thenSafe() {

		assertTrue(ReminderPolicy.isSafeMoment(true, true, false, true, false));
	}


	@Test
	public void givenEventOnGameScreen_whenUserReturnsToMainMenu_thenRequestedOnMenu() {

		Screen board = new Screen();
		board.appAcceptsScreen = false;

		flow.onEligibilityEvent(store, ANDROID_13, false);
		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluate(board));

		//Activity transition: the board is paused (not resumed) before the menu is resumed
		board.resumed = false;
		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluate(board));

		Screen menu = new Screen();
		menu.appAcceptsScreen = true;
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, evaluate(menu));
		assertEquals(1, requester.requests);
	}


	@Test
	public void givenNewRoundStartedImmediately_whenDeferredEvaluationRuns_thenRoundNotInterruptedAndStillPending() {

		Screen game = new Screen();
		ResultScreenSignal signal = new ResultScreenSignal();

		flow.onEligibilityEvent(store, ANDROID_13, false);
		assertTrue(signal.onFrame(true));

		//The player tapped "next level" before the main thread evaluated: the app no longer accepts the screen
		game.appAcceptsScreen = false;

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluate(game));
		assertEquals(0, requester.requests);
		assertTrue(store.isPermissionRequestPending());

		//Next safe opportunity (next level completed screen)
		assertFalse(signal.onFrame(false));
		assertTrue(signal.onFrame(true));
		game.appAcceptsScreen = true;
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, evaluate(game));
	}


	@Test
	public void givenSystemPermissionDialogOnTop_whenFocusLost_thenNoSecondRequest() {

		Screen menu = new Screen();
		menu.appAcceptsScreen = true;

		flow.onEligibilityEvent(store, ANDROID_13, false);
		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, evaluate(menu));

		//Dialog answered (deny): focus regained, still not granted
		assertEquals(ReminderPermissionFlow.Evaluation.NOT_NEEDED, evaluate(menu));
		assertEquals(1, requester.requests);
	}
}
