package locallink.android;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.os.*;
import locallink.mobile.core.*;
import locallink.mobile.transport.MobileNode;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

public final class LocalLinkApp extends Application {
    interface Observer {
        void changed();
        void notice(String text);
        boolean received(History.Entry entry,String body);
        void draftSaved(String body);
    }
    interface Task { String run(MobileNode node) throws Exception; }
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final Handler main=new Handler(Looper.getMainLooper());
    final Set<Observer> observers=new HashSet<>(); // main-thread only
    SharedPreferences preferences;
    volatile MobileNode node;
    volatile boolean online;
    volatile String problem="";
    String draft=""; // main-thread state survives Activity recreation
    boolean sending;

    Path root() { return getFilesDir().toPath().resolve("profile"); }
    @Override public void onCreate() {
        super.onCreate();
        preferences=getSharedPreferences("settings",MODE_PRIVATE);
        draft=preferences.getString("draft","");
        NotificationManager notifications=getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("receiver","Приём с компьютера",NotificationManager.IMPORTANCE_LOW));
        notifications.createNotificationChannel(new NotificationChannel("messages","Новые сообщения",NotificationManager.IMPORTANCE_DEFAULT));
        JobInfo cleanup=new JobInfo.Builder(71,new ComponentName(this,CleanupService.class))
                .setPeriodic(15*60*1000L).build();
        getSystemService(JobScheduler.class).schedule(cleanup);
    }
    void startReceiver() {
        preferences.edit().putBoolean("receiving",true).apply();
        startForegroundService(new Intent(this,ReceiverService.class));
    }
    void initialize(Runnable ready) {
        worker.execute(() -> {
            try {
                if (node==null) node=new MobileNode(root(),Build.MODEL,DeviceIdentity.load(),45873,new MobileNode.Listener() {
                    public void changed() { publish(); }
                    public void received(History.Entry entry,String body) { main.post(() -> incoming(entry,body)); }
                });
                problem="";
                if (!node.peerPin().isEmpty()) {
                    try { node.hello(); online=true; }
                    catch (Exception e) { online=false; }
                }
                main.post(ready);
            } catch (Exception e) { problem=detail(e); notice("Не удалось запустить приёмник: "+problem); }
            publish();
        });
    }
    void stopReceiver() {
        preferences.edit().putBoolean("receiving",false).apply();
        stopService(new Intent(this,ReceiverService.class));
    }
    void shutdown() {
        worker.execute(() -> { if (node!=null) node.close(); node=null; online=false; publish(); });
    }
    void task(Task task) {
        worker.execute(() -> {
            try {
                if (node==null) throw new IllegalStateException("Включите приём в меню приложения.");
                String result=task.run(node);
                if (result!=null && !result.isEmpty()) notice(result);
            } catch (Exception e) { notice(detail(e)); }
            publish();
        });
    }
    void send(String body,boolean fromComposer) {
        if (sending) return;
        sending=true;
        worker.execute(() -> {
            try {
                MobileNode n=node;
                if (n==null) throw new IllegalStateException("Включите приём в меню приложения.");
                History.Entry e=n.prepare(body,preferences.getInt("hours",24));
                if (fromComposer) main.post(() -> {
                    if (draft.equals(body)) { draft=""; preferences.edit().putString("draft","").apply(); }
                    for (Observer o:new ArrayList<>(observers)) o.draftSaved(body);
                });
                try { String result=n.deliver(e.id()); online=true; notice(result); }
                catch (Exception ex) { online=false; throw ex; }
            } catch (Exception e) { notice(detail(e)); }
            finally { main.post(() -> { sending=false; publish(); }); }
        });
    }
    void retry(UUID id) {
        task(n -> {
            try { String result=n.deliver(id); online=true; return result; }
            catch (Exception e) { online=false; throw e; }
        });
    }
    void publish() { main.post(() -> { for (Observer o:new ArrayList<>(observers)) o.changed(); }); }
    void notice(String text) { main.post(() -> { for (Observer o:new ArrayList<>(observers)) o.notice(text); }); }
    static String detail(Throwable e) { return e.getMessage()==null ? e.getClass().getSimpleName() : e.getMessage(); }

    private void incoming(History.Entry entry,String body) {
        online=true;
        // A visible Activity can already be leaving the screen during the Home animation.
        for (Observer o:new ArrayList<>(observers)) if (o.received(entry,body)) return;
        Intent intent=new Intent(this,MainActivity.class).putExtra("message",entry.id().toString());
        PendingIntent open=PendingIntent.getActivity(this,entry.id().hashCode(),intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notification=new Notification.Builder(this,"messages").setSmallIcon(R.drawable.ic_locallink)
                .setContentTitle(entry.link()?"Ссылка с компьютера":"Текст с компьютера")
                .setContentText(entry.link()?"Нажмите, чтобы открыть ссылку":"Сообщение сохранено в чате")
                .setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build();
        if (Build.VERSION.SDK_INT<33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED)
            getSystemService(NotificationManager.class).notify(entry.id().hashCode(),notification);
    }
}
