package locallink.android;

import android.app.*;
import android.content.Intent;
import android.os.IBinder;

public final class ReceiverService extends Service {
    @Override public void onCreate() {
        super.onCreate();
        Intent stop=new Intent(this,ReceiverService.class).setAction("stop");
        PendingIntent stopIntent=PendingIntent.getService(this,2,stop,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent open=PendingIntent.getActivity(this,1,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        startForeground(1,new Notification.Builder(this,"receiver").setSmallIcon(R.drawable.ic_locallink)
                .setContentTitle("Local Link · приём включён").setContentText("Ссылки и текст с вашего компьютера")
                .setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"Остановить",stopIntent).build()).build());
        ((LocalLinkApp)getApplication()).initialize(() -> {});
    }
    @Override public int onStartCommand(Intent intent,int flags,int id) {
        if (intent!=null && "stop".equals(intent.getAction())) {
            ((LocalLinkApp)getApplication()).preferences.edit().putBoolean("receiving",false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }
    @Override public void onDestroy() { ((LocalLinkApp)getApplication()).shutdown(); super.onDestroy(); }
    @Override public IBinder onBind(Intent intent) { return null; }
}
