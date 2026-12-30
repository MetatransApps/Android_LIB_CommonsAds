package org.metatrans.commons.engagement.reminders;


/**
 * Pure (Android independent) flow of the one-time notification permission request.
 * <p>
 * A genuine eligibility event persists a pending request (key permission_request_pending of the existing
 * reminder preferences), so it survives process death, activity recreation, restarts and app updates.
 * The request itself is issued only at a safe moment of a later visible screen, at most once per
 * installation (permission_asked), never after a previous request or denial and never only because
 * an old eligibility flag exists.
 * <p>
 * The storage is abstracted by {@link Store} (SharedPreferences in ReminderManager, a map in the tests).
 * Events may arrive on any thread; {@link #evaluate} is called on the main thread only.
 */
final class ReminderPermissionFlow {


	/**
	 * Persisted state of the reminders, shared with the scheduling (same preferences file).
	 */
	interface Store {

		boolean isEligible();

		void setEligible();

		boolean isPermissionAsked();

		boolean isPermissionRequestPending();

		void setPermissionRequestPending(boolean pending);

		/**
		 * Marks the permission as asked and clears the pending request in one write.
		 */
		void markPermissionAsked();
	}


	/**
	 * Starts the system permission dialog. May throw, e.g. if the activity is no longer valid.
	 */
	interface Requester {

		void request();
	}


	enum Evaluation {
		/** The system dialog was requested now; permission_asked is stored, the pending request is cleared. */
		REQUESTED,
		/** Pending request kept for a later safe moment (or no pending request at all). */
		WAITING,
		/** The request initiation failed; the pending request is kept for a later safe moment. */
		REQUEST_FAILED,
		/** No request is needed any more (below Android 13, granted or already asked); pending state cleared. */
		NOT_NEEDED
	}


	//Main thread only: a request is being initiated (guards against re-entrant focus callbacks)
	private boolean requestInProgress;


	/**
	 * A genuine eligibility event of the application (any thread). Never shows any UI.
	 *
	 * @return true if a permission request is pending after this event
	 */
	boolean onEligibilityEvent(Store store, int sdkInt, boolean permissionGranted) {

		if (!store.isEligible()) {

			store.setEligible();
		}

		if (!isRequestApplicable(sdkInt, permissionGranted, store.isPermissionAsked())) {

			if (store.isPermissionRequestPending()) {

				store.setPermissionRequestPending(false);
			}

			return false;
		}

		if (!store.isPermissionRequestPending()) {

			store.setPermissionRequestPending(true);
		}

		return true;
	}


	/**
	 * Called on the main thread at every candidate moment (resumed activity, window focus gained,
	 * result screen shown). Issues the request only if one is pending and the moment is safe.
	 */
	Evaluation evaluate(Store store, int sdkInt, boolean permissionGranted, boolean safeMoment, Requester requester) {

		ReminderPolicy.PermissionDecision decision = ReminderPolicy.permissionDecision(
				sdkInt,
				permissionGranted,
				store.isPermissionAsked(),
				store.isPermissionRequestPending(),
				store.isEligible(),
				safeMoment
		);

		if (decision == ReminderPolicy.PermissionDecision.DONE) {

			if (store.isPermissionRequestPending()) {

				store.setPermissionRequestPending(false);
			}

			return Evaluation.NOT_NEEDED;
		}

		if (decision != ReminderPolicy.PermissionDecision.REQUEST || requestInProgress) {

			return Evaluation.WAITING;
		}

		requestInProgress = true;

		try {

			requester.request();

		} catch (RuntimeException e) {

			//Keep the pending request: it is retried at the next safe moment, never immediately
			return Evaluation.REQUEST_FAILED;

		} finally {

			requestInProgress = false;
		}

		//Ask only once, whatever the answer is (also if the dialog is dismissed)
		store.markPermissionAsked();

		return Evaluation.REQUESTED;
	}


	/**
	 * A reminder was submitted to Android: the permission is evidently not needed any more,
	 * so a click on the notification can never lead to a permission dialog.
	 */
	void onNotificationPosted(Store store) {

		if (store.isPermissionRequestPending()) {

			store.setPermissionRequestPending(false);
		}
	}


	/**
	 * @return true if a permission request may still be shown on this device and installation
	 */
	static boolean isRequestApplicable(int sdkInt, boolean permissionGranted, boolean alreadyAsked) {

		return sdkInt >= ReminderPolicy.SDK_RUNTIME_NOTIFICATION_PERMISSION && !permissionGranted && !alreadyAsked;
	}
}
