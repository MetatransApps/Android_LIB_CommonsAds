package org.metatrans.commons.engagement.reminders;


/**
 * Pure (Android independent) edge detector for a result screen drawn by a game loop:
 * reports the first frame that shows the result of a completed round, once per round.
 * Used from a single drawing thread.
 */
public final class ResultScreenSignal {


	private boolean resultShown;


	/**
	 * @param resultOnScreen true if this frame shows the result of a completed round
	 * @return true only for the first such frame of a round
	 */
	public boolean onFrame(boolean resultOnScreen) {

		boolean first = resultOnScreen && !resultShown;

		resultShown = resultOnScreen;

		return first;
	}
}
