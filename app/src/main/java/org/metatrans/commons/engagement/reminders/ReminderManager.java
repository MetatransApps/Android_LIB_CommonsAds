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

import java.util.TimeZone;
import java.util.concurrent.TimeUnit;


/**
 * Local re-engagement reminders: up to 3 notifications (around days 3, 6 and 9)
 * after the user stops using the app, but only once at least one test was completed.
 * Any new foreground session resets the inactivity cycle.
 * <p>
 * Opt-in per application: the Application implements {@link Provider} and calls {@link #register(Application)}
 * in onCreate, the manifest declares POST_NOTIFICATIONS and {@link ReminderUpdateReceiver},
 * and the application depends on androidx.work:work-runtime (compileOnly here).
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


	//Guards the persisted state against races between the UI thread and the worker thread
	private static final Object LOCK = new Object();

	private static volatile boolean inForeground;


	//Accessed only on the main thread (lifecycle callbacks)
	private int startedActivities;

	private boolean changingConfigurations;


	private final AppIntegration appIntegration;


	protected ReminderManager(AppIntegration appIntegration) {

		this.appIntegration = appIntegration;
	}


	@StringRes
	protected abstract int getReminderMessageResId();


	@StringRes
	protected abstract int getReminderChannelNameResId();


	@StringRes
	protected abstract int getApplicationNameResId();


	/**
	 * Starts tracking the foreground sessions. Process start alone is not user activity.
	 */
	public void register(Application application) {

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

		maybeRequestNotificationPermission(activity);
	}


	@Override
	public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
	}


	@Override
	public void onActivityPaused(Activity activity) {
	}


	@Override
	public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
	}


	@Override
	public void onActivityDestroyed(Activity activity) {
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

		if (eligible) {

			createChannel(context);

			schedule(context, ReminderPolicy.scheduledTime(now, 0, TimeZone.getDefault()), now, ExistingWorkPolicy.REPLACE);
		}
	}


	/**
	 * Called by {@link ReminderWorker} when a scheduled reminder is due.
	 */
	void onReminderDue(Context context) {

		synchronized (LOCK) {

			SharedPreferences prefs = getPrefs(context);

			boolean eligible = prefs.getBoolean(KEY_ELIGIBLE, false);
			long lastActive = prefs.getLong(KEY_LAST_ACTIVE, 0);
			int sentCount = prefs.getInt(KEY_SENT_COUNT, 0);
			long lastShown = prefs.getLong(KEY_LAST_SHOWN, 0);
			long now = System.currentTimeMillis();

			ReminderPolicy.DueOutcome outcome = ReminderPolicy.onDue(eligible, inForeground, lastActive, sentCount, lastShown, now, TimeZone.getDefault());

			if (outcome.show) {

				//A disabled notification still consumes its slot, so we never retry endlessly
				showNotification(context);
			}

			prefs.edit()
					.putInt(KEY_SENT_COUNT, outcome.sentCount)
					.putLong(KEY_LAST_SHOWN, outcome.lastShown)
					.apply();

			//Appended after the currently running work, which must not cancel itself
			schedule(context, outcome.nextTime, now, ExistingWorkPolicy.APPEND_OR_REPLACE);
		}
	}


	/**
	 * Called by {@link ReminderUpdateReceiver} after an app update (not user activity).
	 * Preserves an existing cycle and an already scheduled job; starts a cycle only if none exists.
	 *
	 * @return the scheduling operation, or null if nothing was scheduled
	 */
	Operation onPackageReplaced(Context context) {

		long now = System.currentTimeMillis();

		ReminderPolicy.UpdatePlan plan;

		synchronized (LOCK) {

			SharedPreferences prefs = getPrefs(context);

			long lastActive = prefs.getLong(KEY_LAST_ACTIVE, 0);

			plan = ReminderPolicy.onPackageReplaced(
					isEligible(context),
					inForeground,
					lastActive,
					prefs.getInt(KEY_SENT_COUNT, 0),
					prefs.getLong(KEY_LAST_SHOWN, 0),
					now,
					TimeZone.getDefault()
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

		createChannel(context);

		//KEEP: an already scheduled reminder is neither replaced nor postponed
		return schedule(context, plan.nextTime, now, ExistingWorkPolicy.KEEP);
	}


	private static Operation schedule(Context context, long time, long now, ExistingWorkPolicy policy) {

		if (time == ReminderPolicy.NONE) {

			//Limit for this inactivity cycle reached: wait for the user to come back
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


	private void maybeRequestNotificationPermission(Activity activity) {

		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {

			//No runtime permission below Android 13
			return;
		}

		SharedPreferences prefs = getPrefs(activity);

		if (prefs.getBoolean(KEY_PERMISSION_ASKED, false)) {

			return;
		}

		if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {

			return;
		}

		//Right screen and moment, e.g. the test screen without a running test
		if (!appIntegration.canRequestPermission(activity)) {

			return;
		}

		boolean eligible;

		synchronized (LOCK) {

			eligible = isEligible(activity);
		}

		if (!eligible) {

			return;
		}

		//Ask only once, whatever the answer is
		prefs.edit().putBoolean(KEY_PERMISSION_ASKED, true).apply();

		ActivityCompat.requestPermissions(activity, new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQUEST_CODE_NOTIFICATIONS);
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


	private static boolean canPostNotifications(Context context) {

		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
				&& ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {

			return false;
		}

		if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {

			return false;
		}

		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {

			NotificationChannel channel = context.getSystemService(NotificationManager.class).getNotificationChannel(CHANNEL_ID);

			if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {

				return false;
			}
		}

		return true;
	}


	//POST_NOTIFICATIONS is declared by the opting-in application and checked in canPostNotifications()
	@SuppressLint("MissingPermission")
	private void showNotification(Context context) {

		createChannel(context);

		if (!canPostNotifications(context)) {

			return;
		}

		String message = context.getString(getReminderMessageResId());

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

		try {

			NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build());

		} catch (SecurityException e) {

			//Permission revoked in the meantime
			e.printStackTrace();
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
}
