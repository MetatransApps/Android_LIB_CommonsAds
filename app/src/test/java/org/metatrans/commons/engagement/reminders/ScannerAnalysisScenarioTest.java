package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;


/**
 * N2.5: Chess Board Scanner. Eligibility needs a fresh live engine evaluation on the analysis screen
 * (camera scan or FEN import, no camera required); the request is issued only after returning to the
 * board editor or the main menu (ChessScannerReminderManager accepts only those screens).
 * Uses ChessReminderSession (the board activity) and ReminderPermissionFlow (ReminderManager).
 */
public class ScannerAnalysisScenarioTest {


	private static final int ANDROID_13 = 33;


	private final ReminderPermissionFlowTest.MapStore store = new ReminderPermissionFlowTest.MapStore();

	private final ReminderPermissionFlow flow = new ReminderPermissionFlow();

	private final ReminderPermissionFlowTest.CountingRequester requester = new ReminderPermissionFlowTest.CountingRequester();


	/**
	 * Delivers an event of the board activity like ReminderEvents.onEvent: only the analysis event is accepted by the Scanner.
	 */
	private void report(int event) {

		if (event == ReminderEvents.EVENT_ANALYSIS_COMPLETED) {
			flow.onEligibilityEvent(store, ANDROID_13, false);
		}
	}


	private ReminderPermissionFlow.Evaluation evaluateOn(boolean editorOrMenu) {

		return flow.evaluate(store, ANDROID_13, false, ReminderPolicy.isSafeMoment(true, true, false, editorOrMenu, false), requester);
	}


	private void analysisScreenWithLiveEvaluation() {

		ChessReminderSession analysis = new ChessReminderSession();
		analysis.onResume(false, -1);

		//While the engine thinks, SearchInfoView reports the live evaluation on every draw
		report(analysis.onLiveAnalysisShown());
		report(analysis.onLiveAnalysisShown());

		//Still on the analysis screen: never a safe moment
		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluateOn(false));
	}


	@Test
	public void givenCameraScan_whenLiveAnalysisThenBackToEditor_thenRequestedOnEditor() {

		//Camera -> processing -> editor (not eligible yet)
		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluateOn(true));

		analysisScreenWithLiveEvaluation();

		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, evaluateOn(true));
		assertEquals(1, requester.requests);
	}


	@Test
	public void givenFenImport_whenLiveAnalysisThenBackToMenu_thenRequestedWithoutCamera() {

		analysisScreenWithLiveEvaluation();

		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED, evaluateOn(true));
	}


	@Test
	public void givenFailedRecognition_whenNoAnalysisScreenReached_thenNoEligibility() {

		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluateOn(true));
		assertFalse(store.isEligible());
		assertFalse(store.isPermissionRequestPending());
	}


	@Test
	public void givenNoEngineEvaluation_whenAnalysisScreenLeft_thenNoEligibility() {

		ChessReminderSession analysis = new ChessReminderSession();
		analysis.onResume(false, -1);

		//No live evaluation shown, screen left (onPause reports nothing)
		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluateOn(true));
		assertFalse(store.isPermissionRequestPending());
	}


	@Test
	public void givenOldStoredSearchInformation_whenAnalysisScreenRecreated_thenNoEligibility() {

		//Stored search infos of the game are drawn without calling onLiveAnalysisShown
		ChessReminderSession recreated = new ChessReminderSession();
		recreated.onResume(false, 15);

		assertFalse(recreated.isAnalysisReported());
		assertFalse(store.isPermissionRequestPending());
	}


	@Test
	public void givenTemporaryPause_whenNotificationShadeOrSystemDialog_thenNoRequestOnAnalysisScreen() {

		analysisScreenWithLiveEvaluation();

		//Back on the analysis screen after a temporary pause: still not accepted, still pending
		assertEquals(ReminderPermissionFlow.Evaluation.WAITING, evaluateOn(false));
		assertTrue(store.isPermissionRequestPending());
		assertEquals(0, requester.requests);
	}


	@Test
	public void givenGenuineReturnFromAnalysis_whenProcessKilledBeforeEditorShown_thenStillRequestedOnEditor() {

		analysisScreenWithLiveEvaluation();

		ReminderPermissionFlow restarted = new ReminderPermissionFlow();

		assertEquals(ReminderPermissionFlow.Evaluation.REQUESTED,
				restarted.evaluate(store, ANDROID_13, false, ReminderPolicy.isSafeMoment(true, true, false, true, false), requester));
	}


	@Test
	public void givenPlayingAndGameEventsOfTheBoard_whenScannerFilters_thenNotEligible() {

		ChessReminderSession analysis = new ChessReminderSession();
		analysis.onResume(false, -1);

		for (int index = 0; index < 12; index++) {
			report(analysis.onMoveAccepted(index, true));
		}

		assertFalse(store.isPermissionRequestPending());
	}
}
