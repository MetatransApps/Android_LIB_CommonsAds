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


	enum Decision {
		SHOW,
		RESCHEDULE,
		STOP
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

		DueOutcome(boolean show, int sentCount, long lastShown, long nextTime) {
			this.show = show;
			this.sentCount = sentCount;
			this.lastShown = lastShown;
			this.nextTime = nextTime;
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

		if (!eligible || appInForeground) {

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
