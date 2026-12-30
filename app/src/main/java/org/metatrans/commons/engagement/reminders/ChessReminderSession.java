package org.metatrans.commons.engagement.reminders;


/**
 * Pure (Android independent) tracking of the chess screen for the inactivity reminders, owned by the board activity.
 * Main thread only.
 * <ul>
 * <li>A half-move counts only if it is accepted by the game controller at a move index above every index
 * already counted in this session: replaying stored moves with the navigation buttons, playing the same
 * move again after an undo and the moves of a loaded game never count.</li>
 * <li>A game counts as completed only if its result is reached by a move accepted after the screen was resumed:
 * a loaded finished game or navigating forward to a stored final position never counts.</li>
 * <li>An analysis counts only for a live evaluation of an engine that is thinking now, never for stored
 * search information, and is reported once per screen instance.</li>
 * <li>Human involvement (at least one human player) is required for the game and playing session events.</li>
 * </ul>
 */
public final class ChessReminderSession {


	public static final int UNSET = Integer.MIN_VALUE;


	private boolean gameRunning;

	private int halfMoves;

	private int maxMoveIndex = UNSET;

	private int lastAcceptedMoveIndex = UNSET;

	private boolean analysisReported;


	/**
	 * A new game was started on this screen.
	 */
	public void onNewGame(int currentMoveIndex) {

		gameRunning = true;

		halfMoves = 0;

		maxMoveIndex = currentMoveIndex;

		lastAcceptedMoveIndex = UNSET;
	}


	/**
	 * The board screen was resumed with the stored game (new process, recreation, return from another screen).
	 */
	public void onResume(boolean gameFinished, int currentMoveIndex) {

		//A finished game restored from storage is never completed again
		gameRunning = !gameFinished;

		//Only a move accepted after this resume can complete the game
		lastAcceptedMoveIndex = UNSET;

		if (maxMoveIndex == UNSET) {

			//The moves already stored before this session are history, not new gameplay
			maxMoveIndex = currentMoveIndex;
		}
	}


	/**
	 * A move (human or computer) was accepted by the game controller.
	 *
	 * @param newMoveIndex the index of the accepted move in the game
	 * @return ReminderEvents.EVENT_PLAYING_SESSION once when the session reaches the minimum, otherwise NO_EVENT
	 */
	public int onMoveAccepted(int newMoveIndex, boolean humanPlayerInvolved) {

		lastAcceptedMoveIndex = newMoveIndex;

		if (newMoveIndex <= maxMoveIndex) {

			//Same position reached again (undo and the same or another move at an already counted index)
			return ReminderEvents.NO_EVENT;
		}

		maxMoveIndex = newMoveIndex;

		int before = halfMoves++;

		if (humanPlayerInvolved && ReminderEvents.reachesMinimum(before, halfMoves, ReminderEvents.MIN_HALF_MOVES_PER_SESSION)) {

			return ReminderEvents.EVENT_PLAYING_SESSION;
		}

		return ReminderEvents.NO_EVENT;
	}


	/**
	 * The result of the game (checkmate, stalemate, draw) is shown, by a move or by the moves navigation.
	 *
	 * @return ReminderEvents.EVENT_GAME_COMPLETED once for a game finished by a move of this session, otherwise NO_EVENT
	 */
	public int onGameResultShown(int currentMoveIndex, boolean humanPlayerInvolved) {

		if (!gameRunning || lastAcceptedMoveIndex == UNSET || currentMoveIndex != lastAcceptedMoveIndex) {

			//Restored finished game, or a stored final position reached with the navigation buttons
			return ReminderEvents.NO_EVENT;
		}

		gameRunning = false;

		return humanPlayerInvolved ? ReminderEvents.EVENT_GAME_COMPLETED : ReminderEvents.NO_EVENT;
	}


	/**
	 * A live evaluation of a thinking engine is shown (never call it for stored search information).
	 *
	 * @return ReminderEvents.EVENT_ANALYSIS_COMPLETED once per screen instance, otherwise NO_EVENT
	 */
	public int onLiveAnalysisShown() {

		if (analysisReported) {

			return ReminderEvents.NO_EVENT;
		}

		analysisReported = true;

		return ReminderEvents.EVENT_ANALYSIS_COMPLETED;
	}


	public int getHalfMoves() {

		return halfMoves;
	}


	public int getMaxMoveIndex() {

		return maxMoveIndex;
	}


	public boolean isAnalysisReported() {

		return analysisReported;
	}


	/**
	 * Restores the counters after an activity recreation (e.g. screen rotation), so the session continues.
	 */
	public void restore(int savedHalfMoves, int savedMaxMoveIndex, boolean savedAnalysisReported) {

		halfMoves = savedHalfMoves;

		maxMoveIndex = savedMaxMoveIndex;

		analysisReported = savedAnalysisReported;
	}
}
