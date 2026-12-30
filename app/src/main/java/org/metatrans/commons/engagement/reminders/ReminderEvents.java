package org.metatrans.commons.engagement.reminders;


import android.content.Context;


/**
 * Entry point for application modules and shared libraries to report a meaningful user achievement
 * (completed test, game, level, analysis ...) to the inactivity reminders.
 * <p>
 * Safe to call from any application and any thread: it is a no-op unless the application opted in
 * by implementing {@link ReminderManager.Provider}. This class does not reference WorkManager,
 * so consumers without the WorkManager runtime (Paid, Ads_Home, F-Droid ...) are not affected.
 * <p>
 * An event never shows the permission dialog by itself: it only makes the user eligible and persists
 * a pending permission request until the next safe, visible screen (also after a process restart).
 */
public final class ReminderEvents {


	/**
	 * No event (returned by the session trackers when nothing has to be reported).
	 */
	public static final int NO_EVENT = 0;

	public static final int EVENT_TEST_COMPLETED = 1;

	public static final int EVENT_GAME_COMPLETED = 2;

	/**
	 * A playing session with enough moves (e.g. at least {@link #MIN_HALF_MOVES_PER_SESSION} half-moves in chess).
	 */
	public static final int EVENT_PLAYING_SESSION = 3;

	public static final int EVENT_ANALYSIS_COMPLETED = 4;

	public static final int EVENT_LEVEL_COMPLETED = 5;

	public static final int EVENT_GAME_OVER = 6;

	public static final int EVENT_LEARNING_SESSION_COMPLETED = 7;


	/**
	 * Minimal number of half-moves of a chess session counted as meaningful.
	 */
	public static final int MIN_HALF_MOVES_PER_SESSION = 10;

	/**
	 * Minimal number of new words of a learning session counted as meaningful.
	 */
	public static final int MIN_WORDS_PER_SESSION = 10;


	private ReminderEvents() {
	}


	public static void onEvent(Context context, int event) {

		if (event == NO_EVENT) {

			return;
		}

		ReminderManager manager = managerOf(context);

		if (manager != null) {

			manager.onEligibilityEvent(context.getApplicationContext(), event);
		}
	}


	/**
	 * Reports that the current screen now shows the result of a completed round without an Activity transition
	 * (e.g. the level completed screen of a 2D game), which is a candidate moment for a pending permission request.
	 * Any thread. The request is still evaluated on the main thread against the then current screen and state.
	 */
	public static void onResultScreenShown(Context context) {

		ReminderManager manager = managerOf(context);

		if (manager != null) {

			manager.onResultScreenShown();
		}
	}


	private static ReminderManager managerOf(Context context) {

		if (context == null) {

			return null;
		}

		Context application = context.getApplicationContext();

		if (!(application instanceof ReminderManager.Provider)) {

			//The application does not use reminders
			return null;
		}

		return ((ReminderManager.Provider) application).getReminderManager();
	}


	/**
	 * @return true exactly once, when a session counter reaches the given minimum
	 */
	public static boolean reachesMinimum(int countBefore, int countAfter, int minimum) {

		return countBefore < minimum && countAfter >= minimum;
	}
}
