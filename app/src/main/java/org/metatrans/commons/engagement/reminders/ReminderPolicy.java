package org.metatrans.commons.engagement.reminders;


import java.util.Calendar;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;


/**
 * Pure (Android independent) rules of the inactivity reminders.
 * All times are epoch milliseconds, so the rules can be tested with any clock.
 */
final class ReminderPolicy {


	static final long INTERVAL_MS = TimeUnit.DAYS.toMillis(3);

	static final int MAX_REMINDERS_PER_CYCLE = 3;

	static final int PREFERRED_HOUR_OF_DAY = 19;

	/**
	 * Minimal time between two delivered reminders, so a delayed job (Doze, clock change)
	 * never causes a catch-up burst. Slightly below INTERVAL_MS, so a job running a bit late
	 * does not push the next one to the following evening.
	 */
	static final long MIN_GAP_MS = INTERVAL_MS - TimeUnit.HOURS.toMillis(6);

	static final long NONE = -1;

	/**
	 * Build.VERSION_CODES.TIRAMISU: runtime POST_NOTIFICATIONS permission.
	 */
	static final int SDK_RUNTIME_NOTIFICATION_PERMISSION = 33;


	enum PermissionDecision {
		/** Show the system permission dialog now. */
		REQUEST,
		/** Not now: no pending eligibility event or not a safe moment. */
		WAIT,
		/** Never needed any more: below Android 13, already granted or already asked once. */
		DONE
	}


	enum Decision {
		SHOW,
		RESCHEDULE,
		STOP
	}


	/**
	 * Result of an attempt to submit a reminder notification to Android.
	 * Only POSTED consumes a reminder slot of the inactivity cycle.
	 */
	enum DeliveryResult {
		/** NotificationManager accepted the notification. Visibility or user interaction is not guaranteed. */
		POSTED,
		/** Android 13+ without the POST_NOTIFICATIONS permission. */
		PERMISSION_DENIED,
		/** Notifications of the application are disabled by the user. */
		NOTIFICATIONS_DISABLED,
		/** The reminder notification channel is disabled by the user. */
		CHANNEL_DISABLED,
		/** No usable message for this reminder number (missing, empty or invalid index). */
		INVALID_MESSAGE,
		/** Building or posting the notification failed, e.g. a SecurityException. */
		POST_FAILED
	}


	/**
	 * Submits the notification of reminder number sentCount + 1 and reports the actual result.
	 * Implemented with the Android notification API in ReminderManager and by fakes in the tests.
	 */
	interface Delivery {

		DeliveryResult post(int sentCount);
	}


	/**
	 * Result of a woken up reminder job: whether to show a notification,
	 * the new persisted state and when the next job has to run (or NONE).
	 */
	static final class DueOutcome {

		final boolean show;
		final int sentCount;
		final long lastShown;
		final long nextTime;
		/** The result of the delivery attempt, or null if no notification was due. */
		final DeliveryResult delivery;

		DueOutcome(boolean show, int sentCount, long lastShown, long nextTime) {
			this(show, sentCount, lastShown, nextTime, null);
		}

		DueOutcome(boolean show, int sentCount, long lastShown, long nextTime, DeliveryResult delivery) {
			this.show = show;
			this.sentCount = sentCount;
			this.lastShown = lastShown;
			this.nextTime = nextTime;
			this.delivery = delivery;
		}

		/**
		 * @return true if the persisted sent_count / last_shown have to be written
		 * (a delivered reminder or a rescheduled job), false if the state is kept as it is
		 */
		boolean changesState() {
			return delivery == DeliveryResult.POSTED || (delivery == null && nextTime != NONE);
		}
	}


	private ReminderPolicy() {
	}


	/**
	 * @return the earliest moment the next reminder (number sentCount + 1) becomes eligible,
	 * or NONE if the limit for the current inactivity cycle is reached.
	 */
	static long dueTime(long lastActive, int sentCount) {

		if (sentCount >= MAX_REMINDERS_PER_CYCLE) {

			return NONE;
		}

		return lastActive + (sentCount + 1) * INTERVAL_MS;
	}


	/**
	 * @return the due time moved forward to the next PREFERRED_HOUR_OF_DAY:00 local time (inclusive),
	 * or NONE if no further reminder is allowed in the current cycle.
	 */
	static long scheduledTime(long lastActive, int sentCount, TimeZone timeZone) {

		return nextTime(lastActive, sentCount, 0, 0, timeZone);
	}


	/**
	 * Like {@link #scheduledTime}, but also keeps at least MIN_GAP_MS after the last delivered reminder.
	 * A lastShown in the future (clock moved back) is treated as now.
	 */
	static long nextTime(long lastActive, int sentCount, long lastShown, long now, TimeZone timeZone) {

		long due = dueTime(lastActive, sentCount);

		if (due == NONE) {

			return NONE;
		}

		if (lastShown > 0) {

			due = Math.max(due, Math.min(lastShown, now) + MIN_GAP_MS);
		}

		return alignToPreferredHour(due, timeZone);
	}


	private static long alignToPreferredHour(long due, TimeZone timeZone) {

		Calendar calendar = Calendar.getInstance(timeZone);
		calendar.setTimeInMillis(due);
		calendar.set(Calendar.HOUR_OF_DAY, PREFERRED_HOUR_OF_DAY);
		calendar.set(Calendar.MINUTE, 0);
		calendar.set(Calendar.SECOND, 0);
		calendar.set(Calendar.MILLISECOND, 0);

		if (calendar.getTimeInMillis() < due) {

			calendar.add(Calendar.DAY_OF_YEAR, 1);
		}

		return calendar.getTimeInMillis();
	}


	/**
	 * Decides what a woken up reminder job has to do.
	 */
	static Decision decide(boolean eligible, boolean appInForeground, long lastActive, int sentCount, long lastShown, long now) {

		if (!eligible || appInForeground || lastActive <= 0 || sentCount >= MAX_REMINDERS_PER_CYCLE) {

			return Decision.STOP;
		}

		if (now < dueTime(lastActive, sentCount)) {

			//E.g. the device clock was changed after scheduling
			return Decision.RESCHEDULE;
		}

		if (lastShown > 0 && now < Math.min(lastShown, now) + MIN_GAP_MS) {

			//Too close to the previous reminder (or the clock was moved back)
			return Decision.RESCHEDULE;
		}

		return Decision.SHOW;
	}


	/**
	 * Everything a woken up reminder job has to do, as a pure function of the persisted state.
	 */
	static DueOutcome onDue(boolean eligible, boolean appInForeground, long lastActive, int sentCount, long lastShown, long now, TimeZone timeZone) {

		switch (decide(eligible, appInForeground, lastActive, sentCount, lastShown, now)) {

			case SHOW:

				//The next one is measured from this actual delivery, not from its nominal due time
				return new DueOutcome(true, sentCount + 1, now, nextTime(lastActive, sentCount + 1, now, now, timeZone));

			case RESCHEDULE:

				long clampedLastShown = Math.min(lastShown, now);

				return new DueOutcome(false, sentCount, clampedLastShown, nextTime(lastActive, sentCount, clampedLastShown, now, timeZone));

			case STOP:
			default:

				return new DueOutcome(false, sentCount, lastShown, NONE);
		}
	}


	/**
	 * Everything a woken up reminder job has to do, including the delivery attempt.
	 * <p>
	 * Only a notification actually submitted to Android (POSTED) increments sent_count, updates last_shown
	 * and schedules the next reminder from the new count. Any other result keeps sent_count and last_shown
	 * and stops the chain of this blocked cycle (no retry, no repeated background work): the next
	 * legitimate opportunity is the next app session or app update, which re-evaluate the state.
	 */
	static DueOutcome onDue(boolean eligible, boolean appInForeground, long lastActive, int sentCount, long lastShown, long now,
							TimeZone timeZone, Delivery delivery) {

		DueOutcome planned = onDue(eligible, appInForeground, lastActive, sentCount, lastShown, now, timeZone);

		if (!planned.show) {

			//STOP (foreground, not eligible, limit reached) or RESCHEDULE (stale or early job): nothing is posted
			return planned;
		}

		DeliveryResult result = deliver(delivery, sentCount);

		if (result == DeliveryResult.POSTED) {

			return new DueOutcome(true, planned.sentCount, planned.lastShown, planned.nextTime, result);
		}

		return new DueOutcome(false, sentCount, lastShown, NONE, result);
	}


	/**
	 * @return the result of the delivery; an exception (e.g. SecurityException) or a missing result is POST_FAILED
	 */
	static DeliveryResult deliver(Delivery delivery, int sentCount) {

		try {

			DeliveryResult result = delivery.post(sentCount);

			return result == null ? DeliveryResult.POST_FAILED : result;

		} catch (RuntimeException e) {

			return DeliveryResult.POST_FAILED;
		}
	}


	/**
	 * @return why a notification cannot be posted now, or null if the permission and the user settings allow it
	 */
	static DeliveryResult blockedReason(int sdkInt, boolean permissionGranted, boolean notificationsEnabled, boolean channelEnabled) {

		if (sdkInt >= SDK_RUNTIME_NOTIFICATION_PERMISSION && !permissionGranted) {

			return DeliveryResult.PERMISSION_DENIED;
		}

		if (!notificationsEnabled) {

			return DeliveryResult.NOTIFICATIONS_DISABLED;
		}

		if (!channelEnabled) {

			return DeliveryResult.CHANNEL_DISABLED;
		}

		return null;
	}


	/**
	 * @return the message of reminder number sentCount + 1, or null if there is no usable one (never another message)
	 */
	static String selectMessage(String[] messages, int sentCount) {

		if (messages == null) {

			return null;
		}

		int index = messageIndex(sentCount, messages.length);

		if (index < 0) {

			return null;
		}

		String message = messages[index];

		return message == null || message.trim().isEmpty() ? null : message;
	}


	/**
	 * Background work is scheduled only for an eligible user who can currently receive notifications,
	 * e.g. never for an Android 13+ user without the permission.
	 */
	static boolean maySchedule(boolean eligible, DeliveryResult blockedReason) {

		return eligible && blockedReason == null;
	}


	/**
	 * Whether the current screen is a safe moment for the notification permission dialog.
	 * The window focus alone is not enough: the application must accept the screen and its state
	 * (e.g. results shown, no active round) and no fullscreen ad may be loading or showing.
	 */
	static boolean isSafeMoment(boolean resumed, boolean hasWindowFocus, boolean finishingOrDestroyed,
								boolean appAcceptsScreen, boolean fullscreenAdPending) {

		return resumed && hasWindowFocus && !finishingOrDestroyed && appAcceptsScreen && !fullscreenAdPending;
	}


	/**
	 * @return the index (0, 1, 2) of the message of the next reminder, which is reminder number sentCount + 1,
	 * or -1 if no message may be shown (limit reached, unexpected counter or missing message)
	 */
	static int messageIndex(int sentCount, int availableMessages) {

		if (sentCount < 0 || sentCount >= MAX_REMINDERS_PER_CYCLE || sentCount >= availableMessages) {

			return -1;
		}

		return sentCount;
	}


	/**
	 * A persisted counter outside 0..MAX (corrupted storage) ends the current cycle,
	 * so it can never cause additional or duplicate reminders. The next user session starts a new cycle.
	 */
	static int sanitizeSentCount(int storedSentCount) {

		if (storedSentCount < 0 || storedSentCount > MAX_REMINDERS_PER_CYCLE) {

			return MAX_REMINDERS_PER_CYCLE;
		}

		return storedSentCount;
	}


	/**
	 * When to show the notification permission dialog: once per installation, on Android 13+,
	 * only after an eligibility event of the current session and only at a safe moment.
	 */
	static PermissionDecision permissionDecision(int sdkInt, boolean granted, boolean alreadyAsked,
												 boolean eventPending, boolean eligible, boolean safeMoment) {

		if (sdkInt < SDK_RUNTIME_NOTIFICATION_PERMISSION || granted || alreadyAsked) {

			return PermissionDecision.DONE;
		}

		if (!eventPending || !eligible || !safeMoment) {

			return PermissionDecision.WAIT;
		}

		return PermissionDecision.REQUEST;
	}


	/**
	 * Result of an app update: the last activity to persist (unchanged unless a cycle is started)
	 * and when the reminder job has to run (or NONE).
	 */
	static final class UpdatePlan {

		final long lastActive;
		final long nextTime;

		UpdatePlan(long lastActive, long nextTime) {
			this.lastActive = lastActive;
			this.nextTime = nextTime;
		}
	}


	/**
	 * An app update is not user activity: an existing cycle is preserved,
	 * only a missing one is started with the update time.
	 */
	static UpdatePlan onPackageReplaced(boolean eligible, boolean appInForeground, long lastActive, int sentCount, long lastShown, long now, TimeZone timeZone) {

		return onPackageReplaced(eligible, appInForeground, lastActive, sentCount, lastShown, now, timeZone, null);
	}


	/**
	 * Like {@link #onPackageReplaced(boolean, boolean, long, int, long, long, TimeZone)}, but nothing is scheduled
	 * and nothing is changed while notifications cannot be posted (blockedReason != null).
	 */
	static UpdatePlan onPackageReplaced(boolean eligible, boolean appInForeground, long lastActive, int sentCount, long lastShown, long now,
										TimeZone timeZone, DeliveryResult blockedReason) {

		if (!eligible || appInForeground || blockedReason != null) {

			return new UpdatePlan(lastActive, NONE);
		}

		if (lastActive <= 0) {

			return new UpdatePlan(now, scheduledTime(now, 0, timeZone));
		}

		long next = nextTime(lastActive, sentCount, lastShown, now, timeZone);

		if (next != NONE && next <= now) {

			//Overdue cycle without a job: never deliver right after the update
			next = alignToPreferredHour(now + INTERVAL_MS, timeZone);
		}

		return new UpdatePlan(lastActive, next);
	}
}
