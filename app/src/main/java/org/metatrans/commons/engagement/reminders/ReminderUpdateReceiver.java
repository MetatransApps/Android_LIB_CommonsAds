package org.metatrans.commons.engagement.reminders;


import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.work.Operation;

import java.util.concurrent.TimeUnit;


/**
 * Schedules the inactivity reminders after an app update, even if the user does not open the app.
 * Never shows a notification itself and is not treated as user activity.
 */
public class ReminderUpdateReceiver extends BroadcastReceiver {


	private static final long TIMEOUT_SECONDS = 5;


	@Override
	public void onReceive(Context context, Intent intent) {

		if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {

			return;
		}

		final Context appContext = context.getApplicationContext();

		final ReminderManager manager = ReminderManager.from(appContext);

		if (manager == null) {

			return;
		}

		//Storage reads and WorkManager persistence off the main thread, within the receiver's time limit
		final PendingResult pendingResult = goAsync();

		new Thread(new Runnable() {

			@Override
			public void run() {

				try {

					Operation operation = manager.onPackageReplaced(appContext);

					if (operation != null) {

						operation.getResult().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
					}

				} catch (Exception e) {

					e.printStackTrace();

				} finally {

					pendingResult.finish();
				}
			}
		}).start();
	}
}
