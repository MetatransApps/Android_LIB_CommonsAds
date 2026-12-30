package org.metatrans.commons.engagement.reminders;


import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewTreeObserver;

import androidx.annotation.ArrayRes;
import androidx.annotation.StringRes;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.Operation;
import androidx.work.WorkManager;

import org.metatrans.commons.ads.R;
import org.metatrans.commons.ads.impl.AdsManager;

import java.util.TimeZone;
import java.util.concurrent.TimeUnit;


/**
 * Local re-engagement reminders: up to 3 notifications (around days 3, 6 and 9)
 * after the user stops using the app, but only once at least one test was completed.
 * Any new foreground session resets the inactivity cycle.
 * Reminder number n (1..3) shows message n of {@link #getReminderMessagesResId()}.
 * Only a notification actually submitted to Android consumes a reminder slot.
 * <p>
 * Opt-in per application: the Application implements {@link Provider} and calls {@link #register(Application)}
 * in onCreate, the manifest declares POST_NOTIFICATIONS and {@link ReminderUpdateReceiver},
 * and the application depends on androidx.work:work-runtime (compileOnly here).
 * <p>
 * Application modules report meaningful achievements through {@link ReminderEvents}. The notification permission
 * (Android 13+) is requested once, only after such an event (persisted, so it survives process death), on a resumed
 * activity that holds the window focus (no dialog, consent form or other permission dialog on top), while no
 * fullscreen ad is loading and only on a screen that the {@link AppIntegration} accepts as a safe moment.
 */
public abstract class ReminderManager implements Application.ActivityLifecycleCallbacks {


	/**
	 * Implemented by the Application, so the worker and the receiver find the concrete manager
	 * in any process start (WorkManager, package update, reboot), without any Activity.
	 */
	public interface Provider {

		ReminderManager getReminderManager();
	}


	/**
	 * Application specific checks, passed to the constructor.
	 */
	public interface AppIntegration {

		/**
		 * @return true if at least one test was completed, which makes the user eligible for reminders
		 */
		boolean hasCompletedTest(Context context);

		/**
		 * @return true if the notification permission may be requested on this resumed activity now
		 */
		boolean canRequestPermission(Activity activity);


		/**
		 * @param event one of the ReminderEvents.EVENT_* constants
		 * @return true if the event makes the user eligible and allows the permission request
		 */
		default boolean isEligibilityEvent(int event) {
			return true;
		}
	}


	static final String WORK_NAME = "inactivity_reminder";

	static final String CHANNEL_ID = "inactivity_reminders";

	private static final int NOTIFICATION_ID = 7301;

	private static final int REQUEST_CODE_NOTIFICATIONS = 7302;

	private static final String PREFS_NAME = "inactivity_reminders";
	private static final String KEY_ELIGIBLE = "eligible";
	private static final String KEY_LAST_ACTIVE = "last_active";
	private static final String KEY_SENT_COUNT = "sent_count";
	private static final String KEY_LAST_SHOWN = "last_shown";
	private static final String KEY_PERMISSION_ASKED = "permission_asked";
	private static final String KEY_PERMISSION_REQUEST_PENDING = "permission_request_pending";


	//Guards the persisted state against races between the UI thread and the worker thread
	private static final Object LOCK = new Object();

	private static volatile boolean inForeground;


	//Accessed only on the main thread (lifecycle callbacks)
	private int startedActivities;

	private boolean changingConfigurations;

	private Activity resumedActivity;

	private Activity focusWatchedActivity;

	private ViewTreeObserver.OnWindowFocusChangeListener focusListener;


	//Created in register() on the main thread; used to evaluate a result screen shown by any thread
	private volatile Handler mainHandler;


	private final ReminderPermissionFlow permissionFlow = new ReminderPermissionFlow();

	private final AppIntegration appIntegration;


	protected ReminderManager(AppIntegration appIntegration) {

		this.appIntegration = appIntegration;
	}


	/**
	 * @return a string-array with exactly {@link ReminderPolicy#MAX_REMINDERS_PER_CYCLE} messages,
	 * message n is used for reminder number n of an inactivity cycle
	 */
	@ArrayRes
	protected abstract int getReminderMessagesResId();


	@StringRes
	protected abstract int getReminderChannelNameResId();


	@StringRes
	protected abstract int getApplicationNameResId();


	/**
	 * Starts tracking the foreground sessions. Process start alone is not user activity.
	 */
	public void register(Application application) {

		mainHandler = new Handler(Looper.getMainLooper());

		application.registerActivityLifecycleCallbacks(this);
	}


	/**
	 * @return the manager of the application, or null if it does not use reminders
	 */
	static ReminderManager from(Context context) {

		Context application = context.getApplicationContext();

		return application instanceof Provider ? ((Provider) application).getReminderManager() : null;
	}


	@Override
	public void onActivityStarted(Activity activity) {

		startedActivities++;

		if (startedActivities == 1) {

			if (changingConfigurations) {

				changingConfigurations = false;

			} else {

				onAppForeground(activity.getApplicationContext());
			}
		}
	}


	@Override
	public void onActivityStopped(Activity activity) {

		startedActivities--;

		if (startedActivities == 0) {

			if (activity.isChangingConfigurations()) {

				changingConfigurations = true;

			} else {

				onAppBackground(activity.getApplicationContext());
			}
		}
	}


	@Override
	public void onActivityResumed(Activity activity) {

		resumedActivity = activity;

		if (!mayRequestPermissionLater(activity)) {

			return;
		}

		//The window gets the focus after onResume, or again when a dialog, a consent form or the system
		//permission dialog on top of it is closed: these are the moments to evaluate
		watchWindowFocus(activity);

		if (activity.hasWindowFocus()) {

			maybeRequestNotificationPermission(activity);
		}
	}


	@Override
	public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
	}


	@Override
	public void onActivityPaused(Activity activity) {

		if (resumedActivity == activity) {

			resumedActivity = null;
		}

		unwatchWindowFocus(activity);
	}


	@Override
	public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
	}


	@Override
	public void onActivityDestroyed(Activity activity) {

		if (resumedActivity == activity) {

			resumedActivity = null;
		}

		unwatchWindowFocus(activity);
	}


	/**
	 * Called through {@link ReminderEvents} (any thread). Never shows any UI by itself:
	 * it makes the user eligible and persists a pending permission request if one is still applicable.
	 */
	void onEligibilityEvent(Context context, int event) {

		if (!appIntegration.isEligibilityEvent(event)) {

			return;
		}

		boolean granted = isPermissionGranted(context);

		synchronized (LOCK) {

			permissionFlow.onEligibilityEvent(new PrefsStore(getPrefs(context)), Build.VERSION.SDK_INT, granted);
		}
	}


	/**
	 * Called through {@link ReminderEvents} (any thread) when the current screen starts showing the result of a
	 * completed round without an Activity transition (e.g. the level completed screen of a 2D game).
	 * The evaluation runs later on the main thread with the then current state, so a round started
	 * in the meantime is never interrupted.
	 */
	void onResultScreenShown() {

		Handler handler = mainHandler;

		if (handler == null) {

			return;
		}

		handler.post(new Runnable() {

			@Override
			public void run() {

				Activity activity = resumedActivity;

				if (activity != null) {

					maybeRequestNotificationPermission(activity);
				}
			}
		});
	}


	private void watchWindowFocus(final Activity activity) {

		unwatchWindowFocus(focusWatchedActivity);

		ViewTreeObserver observer = activity.getWindow().getDecorView().getViewTreeObserver();

		if (!observer.isAlive()) {

			return;
		}

		focusListener = new ViewTreeObserver.OnWindowFocusChangeListener() {

			@Override
			public void onWindowFocusChanged(boolean hasFocus) {

				if (hasFocus) {

					maybeRequestNotificationPermission(activity);
				}
			}
		};

		focusWatchedActivity = activity;

		observer.addOnWindowFocusChangeListener(focusListener);
	}


	private void unwatchWindowFocus(Activity activity) {

		if (activity == null || activity != focusWatchedActivity || focusListener == null) {

			return;
		}

		ViewTreeObserver observer = activity.getWindow().getDecorView().getViewTreeObserver();

		if (observer.isAlive()) {

			observer.removeOnWindowFocusChangeListener(focusListener);
		}

		focusListener = null;

		focusWatchedActivity = null;
	}


	private static void onAppForeground(Context context) {

		synchronized (LOCK) {

			inForeground = true;

			//A genuine new session: start a new inactivity cycle
			getPrefs(context).edit()
					.putLong(KEY_LAST_ACTIVE, System.currentTimeMillis())
					.putInt(KEY_SENT_COUNT, 0)
					.remove(KEY_LAST_SHOWN)
					.apply();
		}

		WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME);

		NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID);
	}


	private void onAppBackground(Context context) {

		long now = System.currentTimeMillis();

		boolean eligible;

		synchronized (LOCK) {

			inForeground = false;

			eligible = isEligible(context);

			getPrefs(context).edit()
					.putLong(KEY_LAST_ACTIVE, now)
					.putInt(KEY_SENT_COUNT, 0)
					.remove(KEY_LAST_SHOWN)
					.apply();
		}

		if (!eligible) {

			return;
		}

		createChannel(context);

		//No background work for a user who cannot receive notifications now (e.g. Android 13+ without permission):
		//the next session or app update re-evaluates, e.g. after the permission was granted in the settings
		if (ReminderPolicy.maySchedule(eligible, currentBlockedReason(context))) {

			schedule(context, ReminderPolicy.scheduledTime(now, 0, TimeZone.getDefault()), now, ExistingWorkPolicy.REPLACE);
		}
	}


	/**
	 * Called by {@link ReminderWorker} when a scheduled reminder is due.
	 */
	void onReminderDue(final Context context) {

		synchronized (LOCK) {

			SharedPreferences prefs = getPrefs(context);

			boolean eligible = prefs.getBoolean(KEY_ELIGIBLE, false);
			long lastActive = prefs.getLong(KEY_LAST_ACTIVE, 0);
			int sentCount = ReminderPolicy.sanitizeSentCount(prefs.getInt(KEY_SENT_COUNT, 0));
			long lastShown = prefs.getLong(KEY_LAST_SHOWN, 0);
			long now = System.currentTimeMillis();

			ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(eligible, inForeground, lastActive, sentCount, lastShown, now, TimeZone.getDefault(),
					new ReminderPolicy.Delivery() {

						@Override
						public ReminderPolicy.DeliveryResult post(int count) {

							return showNotification(context, count);
						}
					});

			if (outcome.delivery != null && outcome.delivery != ReminderPolicy.DeliveryResult.POSTED) {

				//Not submitted (permission, settings, message or posting failure): the slot is not consumed,
				//last_shown is kept and no further job is scheduled for this blocked cycle
				System.out.println("ReminderManager: reminder not posted: " + outcome.delivery);
			}

			if (outcome.delivery == ReminderPolicy.DeliveryResult.POSTED) {

				//A click on this notification must never lead to a permission dialog
				permissionFlow.onNotificationPosted(new PrefsStore(prefs));
			}

			if (outcome.changesState()) {

				prefs.edit()
						.putInt(KEY_SENT_COUNT, outcome.sentCount)
						.putLong(KEY_LAST_SHOWN, outcome.lastShown)
						.apply();
			}

			//Appended after the currently running work, which must not cancel itself
			schedule(context, outcome.nextTime, now, ExistingWorkPolicy.APPEND_OR_REPLACE);
		}
	}


	/**
	 * Called by {@link ReminderUpdateReceiver} after an app update (not user activity).
	 * Preserves an existing cycle and an already scheduled job; starts a cycle only if none exists
	 * and only if notifications can currently be posted.
	 *
	 * @return the scheduling operation, or null if nothing was scheduled
	 */
	Operation onPackageReplaced(Context context) {

		long now = System.currentTimeMillis();

		ReminderPolicy.UpdatePlan plan;

		synchronized (LOCK) {

			SharedPreferences prefs = getPrefs(context);

			boolean eligible = isEligible(context);

			ReminderPolicy.DeliveryResult blocked = null;

			if (eligible && !inForeground) {

				//No-op if the channel exists, so user changes of the channel settings are preserved
				createChannel(context);

				blocked = currentBlockedReason(context);
			}

			long lastActive = prefs.getLong(KEY_LAST_ACTIVE, 0);

			plan = ReminderPolicy.onPackageReplaced(
					eligible,
					inForeground,
					lastActive,
					ReminderPolicy.sanitizeSentCount(prefs.getInt(KEY_SENT_COUNT, 0)),
					prefs.getLong(KEY_LAST_SHOWN, 0),
					now,
					TimeZone.getDefault(),
					blocked
			);

			if (plan.lastActive != lastActive) {

				//Synchronous write, as the receiver process may be killed soon
				prefs.edit()
						.putLong(KEY_LAST_ACTIVE, plan.lastActive)
						.putInt(KEY_SENT_COUNT, 0)
						.remove(KEY_LAST_SHOWN)
						.commit();
			}
		}

		if (plan.nextTime == ReminderPolicy.NONE) {

			return null;
		}

		//KEEP: an already scheduled reminder is neither replaced nor postponed
		return schedule(context, plan.nextTime, now, ExistingWorkPolicy.KEEP);
	}


	private static Operation schedule(Context context, long time, long now, ExistingWorkPolicy policy) {

		if (time == ReminderPolicy.NONE) {

			//Limit for this inactivity cycle reached or delivery blocked: wait for the user to come back
			return null;
		}

		OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(ReminderWorker.class)
				.setInitialDelay(Math.max(0, time - now), TimeUnit.MILLISECONDS)
				.build();

		return WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request);
	}


	private boolean isEligible(Context context) {

		SharedPreferences prefs = getPrefs(context);

		if (prefs.getBoolean(KEY_ELIGIBLE, false)) {

			return true;
		}

		if (appIntegration.hasCompletedTest(context)) {

			prefs.edit().putBoolean(KEY_ELIGIBLE, true).apply();

			return true;
		}

		return false;
	}


	/**
	 * @return false if the permission dialog will never be needed (below Android 13, granted or asked once)
	 */
	private boolean mayRequestPermissionLater(Activity activity) {

		return ReminderPermissionFlow.isRequestApplicable(
				Build.VERSION.SDK_INT,
				isPermissionGranted(activity),
				getPrefs(activity).getBoolean(KEY_PERMISSION_ASKED, false));
	}


	private static boolean isPermissionGranted(Context context) {

		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {

			//No runtime permission below Android 13
			return true;
		}

		return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
	}


	private void maybeRequestNotificationPermission(final Activity activity) {

		PrefsStore store = new PrefsStore(getPrefs(activity));

		boolean granted = isPermissionGranted(activity);

		//The application checks run only when a request is actually pending
		boolean candidate = store.isPermissionRequestPending()
				&& ReminderPermissionFlow.isRequestApplicable(Build.VERSION.SDK_INT, granted, store.isPermissionAsked());

		boolean safeMoment = candidate && ReminderPolicy.isSafeMoment(
				activity == resumedActivity,
				activity.hasWindowFocus(),
				activity.isFinishing() || activity.isDestroyed(),
				//Right screen and state, e.g. a menu or the results, never during a game, test or analysis
				acceptsScreen(activity),
				isFullscreenAdPending()
		);

		ReminderPermissionFlow.Evaluation evaluation = permissionFlow.evaluate(store, Build.VERSION.SDK_INT, granted, safeMoment,
				new ReminderPermissionFlow.Requester() {

					@Override
					public void request() {

						//REQUEST implies Android 13+
						if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {

							ActivityCompat.requestPermissions(activity, new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQUEST_CODE_NOTIFICATIONS);
						}
					}
				});

		if (evaluation == ReminderPermissionFlow.Evaluation.REQUESTED || evaluation == ReminderPermissionFlow.Evaluation.NOT_NEEDED) {

			unwatchWindowFocus(activity);
		}
	}


	private boolean acceptsScreen(Activity activity) {

		try {

			return appIntegration.canRequestPermission(activity);

		} catch (RuntimeException e) {

			//E.g. the state of a closing screen is no longer available: not a safe moment
			e.printStackTrace();

			return false;
		}
	}


	/**
	 * @return true while an interstitial or rewarded ad is loading to be shown (read-only check)
	 */
	private static boolean isFullscreenAdPending() {

		try {

			AdsManager adsManager = AdsManager.getSingleton();

			return adsManager != null && adsManager.isFullscreenAdLoading();

		} catch (RuntimeException e) {

			//Unknown ad state (e.g. concurrent modification): not a safe moment now
			return true;
		}
	}


	private void createChannel(Context context) {

		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {

			return;
		}

		NotificationChannel channel = new NotificationChannel(
				CHANNEL_ID,
				context.getString(getReminderChannelNameResId()),
				NotificationManager.IMPORTANCE_LOW
		);

		channel.setSound(null, null);
		channel.enableVibration(false);

		//No-op if the channel exists, so user changes of the channel settings are preserved
		context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
	}


	/**
	 * @return why a notification cannot be posted now, or null if it can
	 */
	private static ReminderPolicy.DeliveryResult currentBlockedReason(Context context) {

		boolean channelEnabled = true;

		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {

			NotificationChannel channel = context.getSystemService(NotificationManager.class).getNotificationChannel(CHANNEL_ID);

			channelEnabled = channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
		}

		return ReminderPolicy.blockedReason(
				Build.VERSION.SDK_INT,
				isPermissionGranted(context),
				NotificationManagerCompat.from(context).areNotificationsEnabled(),
				channelEnabled
		);
	}


	/**
	 * @return POSTED only if the notification was submitted to Android, otherwise the reason why not
	 */
	//POST_NOTIFICATIONS is declared by the opting-in application and checked in currentBlockedReason()
	@SuppressLint("MissingPermission")
	private ReminderPolicy.DeliveryResult showNotification(Context context, int sentCount) {

		createChannel(context);

		ReminderPolicy.DeliveryResult blocked = currentBlockedReason(context);

		if (blocked != null) {

			return blocked;
		}

		String message;

		try {

			message = ReminderPolicy.selectMessage(context.getResources().getStringArray(getReminderMessagesResId()), sentCount);

		} catch (RuntimeException e) {

			//Missing resource
			e.printStackTrace();

			message = null;
		}

		if (message == null) {

			//No message for this reminder: never fall back to another message
			return ReminderPolicy.DeliveryResult.INVALID_MESSAGE;
		}

		try {

			NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
					.setSmallIcon(R.drawable.ic_stat_reminder)
					//The application icon (android:icon in the manifest)
					.setLargeIcon(BitmapFactory.decodeResource(context.getResources(), context.getApplicationInfo().icon))
					.setContentTitle(context.getString(getApplicationNameResId()))
					.setContentText(message)
					.setStyle(new NotificationCompat.BigTextStyle().bigText(message))
					.setPriority(NotificationCompat.PRIORITY_LOW)
					.setCategory(NotificationCompat.CATEGORY_REMINDER)
					.setSilent(true)
					.setOnlyAlertOnce(true)
					.setAutoCancel(true)
					.setContentIntent(createContentIntent(context));

			NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build());

			return ReminderPolicy.DeliveryResult.POSTED;

		} catch (RuntimeException e) {

			//E.g. a SecurityException if the permission was revoked in the meantime
			e.printStackTrace();

			return ReminderPolicy.DeliveryResult.POST_FAILED;
		}
	}


	private static PendingIntent createContentIntent(Context context) {

		//Same intent as the launcher icon: brings an existing task to front or cold starts the launcher activity
		Intent intent = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());

		if (intent == null) {

			intent = new Intent(Intent.ACTION_MAIN)
					.addCategory(Intent.CATEGORY_LAUNCHER)
					.setPackage(context.getPackageName());
		}

		intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

		return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
	}


	private static SharedPreferences getPrefs(Context context) {

		return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
	}


	/**
	 * The permission state in the existing reminder preferences (asynchronous writes, no main thread blocking).
	 */
	private static final class PrefsStore implements ReminderPermissionFlow.Store {


		private final SharedPreferences prefs;


		PrefsStore(SharedPreferences prefs) {

			this.prefs = prefs;
		}


		@Override
		public boolean isEligible() {

			return prefs.getBoolean(KEY_ELIGIBLE, false);
		}


		@Override
		public void setEligible() {

			prefs.edit().putBoolean(KEY_ELIGIBLE, true).apply();
		}


		@Override
		public boolean isPermissionAsked() {

			return prefs.getBoolean(KEY_PERMISSION_ASKED, false);
		}


		@Override
		public boolean isPermissionRequestPending() {

			return prefs.getBoolean(KEY_PERMISSION_REQUEST_PENDING, false);
		}


		@Override
		public void setPermissionRequestPending(boolean pending) {

			if (pending) {

				prefs.edit().putBoolean(KEY_PERMISSION_REQUEST_PENDING, true).apply();

			} else {

				prefs.edit().remove(KEY_PERMISSION_REQUEST_PENDING).apply();
			}
		}


		@Override
		public void markPermissionAsked() {

			prefs.edit()
					.putBoolean(KEY_PERMISSION_ASKED, true)
					.remove(KEY_PERMISSION_REQUEST_PENDING)
					.apply();
		}
	}
}
