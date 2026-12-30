package org.metatrans.commons.engagement.reminders;


import static org.junit.Assert.assertEquals;

import org.junit.Test;


/**
 * N2.4 / N2.5 / N2.6: chess session events of the shared board activity (Bagatur, Kids Chess, Scanner).
 */
public class ChessReminderSessionTest {


	private static final boolean HUMAN = true;

	private static final boolean COMPUTERS_ONLY = false;

	private static final boolean FINISHED = true;

	private static final boolean RUNNING = false;


	/**
	 * Plays half-moves from the given index on, as the game controller accepts them.
	 *
	 * @return the number of PLAYING_SESSION events
	 */
	private static int play(ChessReminderSession session, int fromIndex, int count, boolean human) {

		int events = 0;

		for (int index = fromIndex; index < fromIndex + count; index++) {

			if (session.onMoveAccepted(index, human) == ReminderEvents.EVENT_PLAYING_SESSION) {
				events++;
			}
		}

		return events;
	}


	private static ChessReminderSession newGame() {

		ChessReminderSession session = new ChessReminderSession();
		session.onNewGame(-1);
		session.onResume(RUNNING, -1);
		return session;
	}


	@Test
	public void givenNewGame_whenNineHalfMoves_thenNoPlayingSession() {

		assertEquals(0, play(newGame(), 0, 9, HUMAN));
	}


	@Test
	public void givenNewGame_whenTenHalfMoves_thenOnePlayingSession() {

		ChessReminderSession session = newGame();

		assertEquals(0, play(session, 0, 9, HUMAN));
		assertEquals(ReminderEvents.EVENT_PLAYING_SESSION, session.onMoveAccepted(9, HUMAN));
	}


	@Test
	public void givenNewGame_whenElevenHalfMoves_thenStillExactlyOnePlayingSession() {

		assertEquals(1, play(newGame(), 0, 11, HUMAN));
	}


	@Test
	public void givenLoadedGameWithTenMoves_whenResumed_thenHistoryDoesNotCount() {

		ChessReminderSession session = new ChessReminderSession();
		session.onResume(RUNNING, 9);

		assertEquals(0, play(session, 10, 9, HUMAN));
		assertEquals(ReminderEvents.EVENT_PLAYING_SESSION, session.onMoveAccepted(19, HUMAN));
	}


	@Test
	public void givenComputerVersusComputer_whenManyMovesAndMate_thenNoEvent() {

		ChessReminderSession session = newGame();

		assertEquals(0, play(session, 0, 40, COMPUTERS_ONLY));
		assertEquals(ReminderEvents.NO_EVENT, session.onGameResultShown(39, COMPUTERS_ONLY));
	}


	@Test
	public void givenHumanVersusHuman_whenTenMoves_thenPlayingSession() {

		assertEquals(1, play(newGame(), 0, 10, HUMAN));
	}


	@Test
	public void givenGenuineGame_whenMateReachedByAcceptedMove_thenGameCompletedOnce() {

		ChessReminderSession session = newGame();
		play(session, 0, 5, HUMAN);

		assertEquals(ReminderEvents.EVENT_GAME_COMPLETED, session.onGameResultShown(4, HUMAN));
		assertEquals(ReminderEvents.NO_EVENT, session.onGameResultShown(4, HUMAN));
	}


	@Test
	public void givenRestoredCompletedGame_whenResultShownOnResume_thenNoEvent() {

		ChessReminderSession session = new ChessReminderSession();
		session.onResume(FINISHED, 30);

		assertEquals(ReminderEvents.NO_EVENT, session.onGameResultShown(30, HUMAN));
	}


	@Test
	public void givenStoredFinishedGameViewedMidway_whenNavigatingForwardToMate_thenNoEvent() {

		//Saved finished game displayed at move 20 of 30: status "running" at resume
		ChessReminderSession session = new ChessReminderSession();
		session.onResume(RUNNING, 20);

		//Forward navigation buttons do not accept moves; the stored mate is shown at index 30
		assertEquals(ReminderEvents.NO_EVENT, session.onGameResultShown(30, HUMAN));
	}


	@Test
	public void givenResumedGame_whenMoveAcceptedThenNavigatedForwardToStoredMate_thenNoEvent() {

		ChessReminderSession session = new ChessReminderSession();
		session.onResume(RUNNING, 20);
		session.onMoveAccepted(21, HUMAN);

		assertEquals(ReminderEvents.NO_EVENT, session.onGameResultShown(30, HUMAN));
	}


	@Test
	public void givenUndoAndReplay_whenSameMovesPlayedAgain_thenCountedOnlyOnce() {

		ChessReminderSession session = newGame();
		play(session, 0, 6, HUMAN);

		//Undo three half-moves and play them again (or an alternative continuation) at the same indexes
		assertEquals(0, play(session, 3, 3, HUMAN));
		assertEquals(6, session.getHalfMoves());

		assertEquals(0, play(session, 6, 3, HUMAN));
		assertEquals(ReminderEvents.EVENT_PLAYING_SESSION, session.onMoveAccepted(9, HUMAN));
	}


	@Test
	public void givenAlternativeContinuation_whenMateReachedByNewMove_thenGameCompleted() {

		ChessReminderSession session = newGame();
		play(session, 0, 8, HUMAN);

		//Back to index 5 and another move leading to mate at index 6
		session.onMoveAccepted(6, HUMAN);

		assertEquals(ReminderEvents.EVENT_GAME_COMPLETED, session.onGameResultShown(6, HUMAN));
	}


	@Test
	public void givenRotation_whenActivityRecreatedWithSavedState_thenSessionContinues() {

		ChessReminderSession before = newGame();
		play(before, 0, 7, HUMAN);

		ChessReminderSession after = new ChessReminderSession();
		after.restore(before.getHalfMoves(), before.getMaxMoveIndex(), before.isAnalysisReported());
		after.onResume(RUNNING, 6);

		assertEquals(0, play(after, 7, 2, HUMAN));
		assertEquals(ReminderEvents.EVENT_PLAYING_SESSION, after.onMoveAccepted(9, HUMAN));
	}


	@Test
	public void givenRestart_whenNewGameStarted_thenCountersStartAgain() {

		ChessReminderSession session = newGame();
		assertEquals(1, play(session, 0, 12, HUMAN));

		session.onNewGame(-1);

		assertEquals(0, session.getHalfMoves());
		assertEquals(1, play(session, 0, 10, HUMAN));
	}


	@Test
	public void givenReturnToMenuAndBack_whenResumed_thenCountedMovesKept() {

		ChessReminderSession session = newGame();
		play(session, 0, 6, HUMAN);

		session.onResume(RUNNING, 5);

		assertEquals(1, play(session, 6, 4, HUMAN));
	}


	@Test
	public void givenFinishedGame_whenResumedAndMovesNavigated_thenNoSecondCompletion() {

		ChessReminderSession session = newGame();
		play(session, 0, 5, HUMAN);
		assertEquals(ReminderEvents.EVENT_GAME_COMPLETED, session.onGameResultShown(4, HUMAN));

		session.onResume(FINISHED, 4);

		assertEquals(ReminderEvents.NO_EVENT, session.onGameResultShown(4, HUMAN));
	}


	@Test
	public void givenKidsFreestyleGame_whenHumanPlaysTenMovesAgainstComputer_thenQualifies() {

		//Freestyle and Pieces Aware moves go through the same game controller (moveAccepted)
		ChessReminderSession session = newGame();

		assertEquals(1, play(session, 0, 10, HUMAN));
	}


	// --- Analysis (Bagatur: unsupported path, ignored by its adapter; Scanner: supported) ---


	@Test
	public void givenAnalysisWithZeroPlayedMoves_whenLiveEvaluationShown_thenAnalysisEvent() {

		ChessReminderSession session = new ChessReminderSession();
		session.onResume(RUNNING, -1);

		assertEquals(ReminderEvents.EVENT_ANALYSIS_COMPLETED, session.onLiveAnalysisShown());
	}


	@Test
	public void givenFreshAnalysis_whenEvaluationRedrawnManyTimes_thenReportedOnce() {

		ChessReminderSession session = new ChessReminderSession();

		assertEquals(ReminderEvents.EVENT_ANALYSIS_COMPLETED, session.onLiveAnalysisShown());
		assertEquals(ReminderEvents.NO_EVENT, session.onLiveAnalysisShown());
		assertEquals(ReminderEvents.NO_EVENT, session.onLiveAnalysisShown());
	}


	@Test
	public void givenAnalysisReportedBeforeRotation_whenRestored_thenNotReportedAgain() {

		ChessReminderSession before = new ChessReminderSession();
		before.onLiveAnalysisShown();

		ChessReminderSession after = new ChessReminderSession();
		after.restore(before.getHalfMoves(), before.getMaxMoveIndex(), before.isAnalysisReported());

		assertEquals(ReminderEvents.NO_EVENT, after.onLiveAnalysisShown());
	}


	@Test
	public void givenStoredSearchInformationOnly_whenScreenResumed_thenNoAnalysisEvent() {

		//SearchInfoView calls onLiveAnalysisShown only for a thinking engine; stored info calls nothing
		ChessReminderSession session = new ChessReminderSession();
		session.onResume(RUNNING, 12);

		assertEquals(ReminderEvents.NO_EVENT, session.onGameResultShown(12, HUMAN));
		assertEquals(false, session.isAnalysisReported());
	}


	@Test
	public void givenCancelledAnalysis_whenLeftBeforeAnyEvaluation_thenNoEvent() {

		ChessReminderSession session = new ChessReminderSession();
		session.onResume(RUNNING, -1);

		//Screen paused/left without any live evaluation: nothing is reported on pause
		assertEquals(false, session.isAnalysisReported());
	}
}
