package org.metatrans.commons.engagement.reminders;


import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;


public class ReminderWorker extends Worker {


	public ReminderWorker(@NonNull Context context, @NonNull WorkerParameters params) {

		super(context, params);
	}


	@NonNull
	@Override
	public Result doWork() {

		ReminderManager manager = ReminderManager.from(getApplicationContext());

		if (manager != null) {

			manager.onReminderDue(getApplicationContext());
		}

		//Never retry: the next reminder (if any) is scheduled explicitly
		return Result.success();
	}
}
