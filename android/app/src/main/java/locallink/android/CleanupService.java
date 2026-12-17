package locallink.android;

import android.app.job.*;
import locallink.mobile.core.History;
import java.time.Clock;

/** Expired content is also cleaned when the receiver is stopped; JobScheduler may defer execution. */
public final class CleanupService extends JobService {
    @Override public boolean onStartJob(JobParameters params) {
        LocalLinkApp app=(LocalLinkApp)getApplication();
        app.worker.execute(() -> {
            boolean retry=false;
            try {
                if (app.node==null) new History(app.root(),Clock.systemUTC()).purge();
                else app.node.history.purge();
            } catch (Exception e) { retry=true; }
            final boolean reschedule=retry;
            app.main.post(() -> { app.publish(); jobFinished(params,reschedule); });
        });
        return true;
    }
    @Override public boolean onStopJob(JobParameters params) { return true; }
}
