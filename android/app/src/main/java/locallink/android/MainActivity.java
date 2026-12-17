package locallink.android;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.*;
import android.widget.*;
import locallink.mobile.core.*;
import locallink.mobile.links.Links;
import locallink.mobile.text.Markdown;
import locallink.mobile.transport.MobileNode;
import locallink.pairing.Invitation;
import com.google.zxing.integration.android.IntentIntegrator;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

public final class MainActivity extends Activity implements LocalLinkApp.Observer {
    private LocalLinkApp app;
    private EditText composer;
    private TextView peer,status,notice;
    private Button send;
    private LinearLayout messages;
    private ScrollView scroll;
    private String filter="all", exportId="", notificationId="";
    private String pendingShare;
    private boolean visible, resumed, refreshQueued, refreshAgain, scrollToLatest;
    private final Runnable tick=new Runnable() {
        @Override public void run() { if (visible) { changed(); app.main.postDelayed(this,15000); } }
    };
    private int limit=50;
    private long revision=-1;
    private String displayed="";
    private AlertDialog pairDialog;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        app=(LocalLinkApp)getApplication();
        setContentView(R.layout.activity_main);
        View root=findViewById(R.id.root);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        root.setOnApplyWindowInsetsListener((v,insets) -> {
            boolean typing;
            if (Build.VERSION.SDK_INT>=30) {
                android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime());
                v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
                typing=insets.isVisible(WindowInsets.Type.ime());
            } else {
                v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
                typing=insets.getSystemWindowInsetBottom()>dp(100);
            }
            boolean compact=getResources().getConfiguration().screenHeightDp<480;
            findViewById(R.id.connection).setVisibility(typing || compact?View.GONE:View.VISIBLE);
            findViewById(R.id.header).setVisibility(typing && compact?View.GONE:View.VISIBLE);
            findViewById(R.id.filters).setVisibility(typing && compact?View.GONE:View.VISIBLE);
            composer.setMaxLines(typing && compact?2:5);
            return insets;
        });
        composer=findViewById(R.id.composer); peer=findViewById(R.id.peer); status=findViewById(R.id.status);
        notice=findViewById(R.id.notice); send=findViewById(R.id.send); messages=findViewById(R.id.messages); scroll=findViewById(R.id.scroll);
        composer.setSaveEnabled(false);
        composer.setText(app.draft);
        if (state!=null) {
            filter=state.getString("filter","all"); exportId=state.getString("export","");
            pendingShare=state.getString("share"); notificationId=state.getString("notification","");
        } else handleIntent(getIntent());
        composer.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) { updateSend(); }
            public void afterTextChanged(Editable s) { app.draft=s.toString(); }
        });
        send.setOnClickListener(v -> sendDraft());
        findViewById(R.id.menu).setOnClickListener(this::menu);
        findViewById(R.id.connection).setOnClickListener(v -> { if (app.node==null || !app.node.paired()) connect(); else checkConnection(); });
        findViewById(R.id.all).setOnClickListener(v -> filter("all"));
        findViewById(R.id.links).setOnClickListener(v -> filter("link"));
        findViewById(R.id.texts).setOnClickListener(v -> filter("text"));
        if (Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},11);
        updateSend();
    }
    @Override protected void onStart() {
        super.onStart(); visible=true; app.observers.add(this);
        if (!composer.getText().toString().equals(app.draft)) composer.setText(app.draft);
        if (pendingShare!=null || app.preferences.getBoolean("receiving",true)) app.startReceiver();
        app.main.postDelayed(tick,15000);
        changed();
    }
    @Override protected void onResume() { super.onResume(); resumed=true; }
    @Override protected void onPause() { resumed=false; super.onPause(); }
    @Override protected void onStop() {
        visible=false; app.observers.remove(this);
        app.main.removeCallbacks(tick);
        app.preferences.edit().putString("draft",app.draft).apply();
        super.onStop();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        app.preferences.edit().putString("draft",app.draft).apply();
        out.putString("filter",filter); out.putString("export",exportId); out.putString("share",pendingShare);
        out.putString("notification",notificationId); super.onSaveInstanceState(out);
    }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); handleIntent(intent); changed(); }
    private void handleIntent(Intent intent) {
        if (Intent.ACTION_SEND.equals(intent.getAction()) &&
                (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)==0) {
            CharSequence shared=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (shared==null || shared.toString().trim().isEmpty()) { notice("В сообщении нет текста или ссылки."); return; }
            String body=shared.toString();
            if (body.getBytes(StandardCharsets.UTF_8).length>Data.MAX_TEXT) { notice("Максимум — 64 КиБ текста в UTF-8."); return; }
            // Share the original payload, even if a different draft is being edited.
            pendingShare=body;
            filter="all";
            if (visible && app.node==null) app.startReceiver();
        }
        notificationId=intent.getStringExtra("message")==null ? "" : intent.getStringExtra("message");
        setIntent(new Intent(this,MainActivity.class)); // Never re-send ACTION_SEND on a configuration change.
    }
    private void updateSend() { if (send!=null) send.setEnabled(!app.sending && composer!=null && !composer.getText().toString().trim().isEmpty()); }
    private void sendDraft() {
        if (app.sending) return;
        if (app.node==null) { app.startReceiver(); notice("Приёмник запускается. Отправьте сообщение после подключения."); return; }
        if (!app.node.paired()) { connect(); return; }
        String body=composer.getText().toString();
        if (body.trim().isEmpty()) return;
        filter="all";
        scrollToLatest=true;
        app.send(body,true); updateSend();
    }
    @Override public void draftSaved(String body) {
        if (composer.getText().toString().equals(body)) composer.setText("");
        revision=-1; changed();
    }
    @Override public void notice(String text) {
        if (notice==null) return;
        notice.setText(text); notice.setVisibility(View.VISIBLE);
        updateSend();
    }
    private void filter(String next) { filter=next; limit=50; revision=-1; changed(); }
    @Override public void changed() {
        if (!visible) return;
        if (refreshQueued) { refreshAgain=true; return; }
        refreshQueued=true;
        String selected=filter;
        int count=limit;
        app.worker.execute(() -> {
            MobileNode n=app.node;
            String name=n==null?"":n.peerName();
            String pin=n==null?"":n.peerPin();
            boolean paired=n!=null && n.paired();
            long rev=-1;
            List<Map<String,String>> rows=new ArrayList<>();
            try {
                History history=n==null?new History(app.root(),java.time.Clock.systemUTC()):n.history;
                if (n==null && java.nio.file.Files.exists(app.root().resolve("peer.properties"))) {
                    Properties saved=Data.load(app.root().resolve("peer.properties"));
                    name=saved.getProperty("name",""); pin=saved.getProperty("pin","");
                }
                // Backend pages are bounded at 100; the UI adds earlier pages on demand.
                List<Map<String,String>> accumulated=new ArrayList<>();
                for (int offset=0;offset<count;offset+=100) {
                    String page=history.rows(pin,selected,Math.min(100,count-offset),offset);
                    List<Map<String,String>> part=new ArrayList<>();
                    if (!page.isEmpty()) for (String line:page.split("\n")) part.add(Data.parse(line));
                    accumulated.addAll(0,part);
                    if (part.size()<Math.min(100,count-offset)) break;
                }
                rows=accumulated; rev=history.revision();
            } catch (Exception e) { app.notice("Не удалось прочитать историю: "+LocalLinkApp.detail(e)); }
            final String peerName=name;
            final String key=pin+":"+selected+":"+count+":"+paired;
            final long version=rev;
            final List<Map<String,String>> result=rows;
            final boolean ready=paired;
            app.main.post(() -> {
                refreshQueued=false;
                if (!visible) return;
                if (!filter.equals(selected) || limit!=count) { changed(); return; }
                peer.setText(peerName.isEmpty()?"Подключить компьютер":peerName);
                status.setText(n==null ? (app.problem.isEmpty()?"Приём выключен · включить в меню":app.problem)
                        : !ready?"Нажмите, чтобы ввести код с компьютера"
                        : app.online?"● Соединение проверено · защищено TLS":"Привязка сохранена · нажмите для проверки");
                if (version!=revision || !displayed.equals(key)) { render(result,ready); revision=version; displayed=key; }
                int[] ids={R.id.all,R.id.links,R.id.texts}; String[] values={"all","link","text"};
                for (int i=0;i<ids.length;i++) {
                    Button tab=findViewById(ids[i]);
                    boolean active=values[i].equals(filter);
                    tab.setSelected(active);
                    tab.setTextColor(Color.parseColor(active?"#17573F":"#576B5F"));
                    tab.setTypeface(null,active?Typeface.BOLD:Typeface.NORMAL);
                    tab.setBackgroundResource(active?R.drawable.active_filter:android.R.color.transparent);
                }
                if (pendingShare!=null && n!=null && !app.sending) {
                    String shared=pendingShare;
                    pendingShare=null;
                    if (ready) { scrollToLatest=true; app.send(shared,false); notice("Отправляем на компьютер…"); }
                    else {
                        composer.setText(shared);
                        notice("Текст готов к отправке. Подключите компьютер.");
                        connect();
                    }
                }
                if (!notificationId.isEmpty() && n!=null) {
                    String id=notificationId; notificationId="";
                    try { full(UUID.fromString(id)); } catch (IllegalArgumentException ignored) {}
                }
                updateSend();
                if (refreshAgain) { refreshAgain=false; changed(); }
            });
        });
    }

    private void render(List<Map<String,String>> rows,boolean paired) {
        boolean bottom=scrollToLatest || scroll.getChildCount()==0 || scroll.getScrollY()+scroll.getHeight()>=messages.getHeight()-dp(80);
        scrollToLatest=false;
        int previous=scroll.getScrollY();
        messages.removeAllViews();
        if (rows.size()>=limit) {
            Button older=button("Более ранние сообщения"); older.setOnClickListener(v -> { limit+=50; revision=-1; changed(); }); messages.addView(older);
        }
        if (rows.isEmpty()) {
            LinearLayout empty=new LinearLayout(this); empty.setOrientation(LinearLayout.VERTICAL); empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(20),dp(55),dp(20),dp(40));
            TextView mark=text("↗",48,"#226650"); mark.setGravity(Gravity.CENTER); empty.addView(mark);
            TextView title=text(paired?"Перешлите себе что-нибудь":"Между телефоном и ПК",21,"#263E31");
            title.setGravity(Gravity.CENTER); title.setTypeface(null,Typeface.BOLD); empty.addView(title);
            TextView help=text(!filter.equals("all")?"Здесь пока нет таких сообщений.":paired?"Поделитесь ссылкой из браузера\nили напишите сообщение внизу.":"Подключите компьютер один раз.\nСсылки и заметки будут рядом\nна обоих устройствах.",14,"#768379");
            help.setGravity(Gravity.CENTER); help.setLineSpacing(dp(5),1); help.setPadding(0,dp(14),0,dp(18)); empty.addView(help);
            if (!paired) { Button connect=button("Подключить компьютер"); connect.setBackgroundResource(R.drawable.primary_button); connect.setTextColor(Color.WHITE); connect.setOnClickListener(v -> connect()); empty.addView(connect); }
            messages.addView(empty); return;
        }
        String lastDay="";
        SimpleDateFormat day=new SimpleDateFormat("d MMMM",new Locale("ru"));
        SimpleDateFormat time=new SimpleDateFormat("HH:mm",Locale.getDefault());
        for (Map<String,String> row:rows) {
            UUID id=UUID.fromString(row.get("id"));
            boolean incoming="in".equals(row.get("direction")), link="link".equals(row.get("kind"));
            String body=row.get("body"), state=row.get("state");
            Date when=new Date(Long.parseLong(row.get("created")));
            String date=day.format(when);
            if (!date.equals(lastDay)) {
                TextView dateView=text(date,11,"#7B847F"); dateView.setGravity(Gravity.CENTER); dateView.setPadding(0,dp(12),0,dp(18));
                messages.addView(dateView); lastDay=date;
            }
            LinearLayout bubble=new LinearLayout(this); bubble.setOrientation(LinearLayout.VERTICAL); bubble.setPadding(dp(16),dp(12),dp(16),dp(10));
            GradientDrawable background=new GradientDrawable(); background.setColor(Color.parseColor(incoming?"#FFFFFF":"#E0EDE2")); background.setCornerRadius(dp(18)); bubble.setBackground(background);
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
            params.setMargins(incoming?0:dp(32),0,incoming?dp(32):0,dp(12)); messages.addView(bubble,params);
            TextView kind=text(link?"↗  ССЫЛКА":"≡  ЗАМЕТКА · MARKDOWN",11,"#3B614B"); kind.setLetterSpacing(0.06f); bubble.addView(kind);
            TextView content=text("",16,"#253C30"); content.setPadding(0,dp(8),0,dp(8)); content.setLineSpacing(dp(3),1);
            if (link) {
                SpannableString span=new SpannableString(body);
                span.setSpan(new ClickableSpan() { public void onClick(View widget) { full(id); } },0,span.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                content.setText(span); content.setLinkTextColor(Color.parseColor("#176547")); content.setMovementMethod(LinkMovementMethod.getInstance());
            } else {
                content.setText(preview(body));
                content.setOnClickListener(v -> full(id));
                content.setOnLongClickListener(v -> { full(id); return true; });
            }
            bubble.addView(content);
            if ("true".equals(row.get("clipped"))) { TextView more=text("Показать полностью",12,"#226650"); more.setPadding(0,dp(8),0,dp(8)); more.setOnClickListener(v -> full(id)); bubble.addView(more); }
            String stamp=incoming?"Получено":"sent".equals(state)?"Доставлено ✓":"failed".equals(state)?"Не доставлено":"Ожидает подтверждения";
            if (!link) stamp+=" · до "+new SimpleDateFormat("dd.MM HH:mm",Locale.getDefault()).format(new Date(Long.parseLong(row.get("expires"))));
            TextView meta=text(time.format(when)+" · "+stamp,11,"#506456"); bubble.addView(meta);
            if (!incoming && !"sent".equals(state)) { Button retry=button("Повторить"); retry.setOnClickListener(v -> { retry.setEnabled(false); app.retry(id); }); bubble.addView(retry); }
        }
        scroll.post(() -> scroll.scrollTo(0,bottom?messages.getHeight():previous));
    }

    private CharSequence preview(String body) {
        Spanned formatted=Html.fromHtml(Markdown.render(body),Html.FROM_HTML_MODE_COMPACT);
        SpannableStringBuilder result=new SpannableStringBuilder(formatted);
        for (android.text.style.BulletSpan bullet:result.getSpans(0,result.length(),android.text.style.BulletSpan.class)) {
            int start=result.getSpanStart(bullet), end=result.getSpanEnd(bullet);
            result.removeSpan(bullet);
            result.setSpan(new android.text.style.BulletSpan(dp(7)),start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        int end=result.length();
        while (end>0 && result.charAt(end-1)=='\n') end--;
        return result.subSequence(0,end);
    }

    private void full(UUID id) {
        app.worker.execute(() -> {
            try {
                History history=app.node==null?new History(app.root(),java.time.Clock.systemUTC()):app.node.history;
                History.Entry entry=history.get(id); String body=history.body(id);
                app.main.post(() -> {
                    if (!visible) return;
                    if (entry.link()) { confirmLink(body); return; }
                    ScrollView view=new ScrollView(this); TextView text=text(body,15,"#253C30"); text.setTextIsSelectable(true); text.setPadding(dp(20),dp(12),dp(20),dp(12)); view.addView(text);
                    new AlertDialog.Builder(this).setTitle("Markdown-заметка").setView(view)
                            .setPositiveButton("Скопировать",(d,w) -> {
                                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Local Link",body)); notice("Текст скопирован");
                            }).setNeutralButton("Сохранить .md",(d,w) -> {
                                exportId=id.toString();
                                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/markdown")
                                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"Local Link-"+id.toString().substring(0,8)+".md"),21);
                            }).setNegativeButton("Закрыть",null).show();
                });
            } catch (Exception e) { app.notice(LocalLinkApp.detail(e)); }
        });
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request==IntentIntegrator.REQUEST_CODE) {
            if (result==RESULT_OK && data!=null) {
                try {
                    Invitation invitation=Invitation.parse(IntentIntegrator.parseActivityResult(request,result,data).getContents());
                    connect(invitation);
                } catch (IllegalArgumentException e) { notice(e.getMessage()); connect(); }
            } else connect();
            return;
        }
        if (request!=21 || result!=RESULT_OK || data==null || data.getData()==null || exportId.isEmpty()) return;
        String id=exportId; exportId=""; Uri destination=data.getData();
        app.worker.execute(() -> {
            try {
                History h=app.node==null?new History(app.root(),java.time.Clock.systemUTC()):app.node.history;
                byte[] bytes=h.body(UUID.fromString(id)).getBytes(StandardCharsets.UTF_8);
                try (OutputStream out=getContentResolver().openOutputStream(destination,"wt")) {
                    if (out==null) throw new java.io.IOException("Не удалось открыть файл."); out.write(bytes);
                }
                app.notice("Markdown-файл сохранён. Экспортированная копия не удаляется по таймеру.");
            } catch (Exception e) { app.notice(LocalLinkApp.detail(e)); }
        });
    }
    private void confirmLink(String body) {
        new AlertDialog.Builder(this).setTitle("Открыть в браузере?").setMessage(body)
                .setPositiveButton("Открыть",(d,w) -> openBrowser(body)).setNegativeButton("Отмена",null).show();
    }
    private void openBrowser(String body) {
        try {
            java.net.URI url=Links.singleUrl(body).orElseThrow(() -> new IllegalArgumentException("Некорректная HTTP(S)-ссылка."));
            startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url.toASCIIString())).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (Exception e) { notice("Не удалось открыть браузер. Ссылка сохранена в чате."); }
    }
    @Override public boolean received(History.Entry entry,String body) {
        if (!resumed || !hasWindowFocus()) return false;
        changed();
        if (entry.link() && app.preferences.getBoolean("autoOpen",true)) openBrowser(body);
        else notice(entry.link()?"Получена ссылка":"Текст сохранён в Markdown");
        return true;
    }

    private void connect() {
        connect(null);
    }

    private void connect(Invitation scanned) {
        if (pairDialog!=null && pairDialog.isShowing()) return;
        if (app.node==null) app.startReceiver();
        LinearLayout form=new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(24),dp(12),dp(24),0);
        TextView help=text("В одной сети с телефоном откройте Local Link на ПК. Для QR запустите LocalLink-QR.jar. Для ручного ввода нажмите «Создать код» на ПК.",14,"#65756B"); form.addView(help);
        Button scan=button("Сканировать QR-код");
        scan.setOnClickListener(v -> {
            pairDialog.dismiss();
            new IntentIntegrator(this).setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                    .setPrompt("Наведите камеру на QR-код Local Link")
                    .setOrientationLocked(false).setBeepEnabled(false).initiateScan();
        });
        form.addView(scan);
        EditText code=new EditText(this); code.setSingleLine(true); code.setHint("Код XXXX-XXXX-XXXX-XXXX"); code.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS); code.setContentDescription("Код подключения"); form.addView(code);
        EditText address=new EditText(this); address.setSingleLine(true); address.setHint("IP:порт · можно оставить пустым"); address.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI); address.setContentDescription("Адрес компьютера"); form.addView(address);
        TextView error=text("Код действует 5 минут. Адрес нужен, если автоматический поиск недоступен.",12,"#65756B"); form.addView(error);
        ScrollView container=new ScrollView(this);
        container.addView(form);
        pairDialog=new AlertDialog.Builder(this).setTitle("Подключить компьютер").setView(container).setPositiveButton("Подключить",null).setNegativeButton("Отмена",null).create();
        pairDialog.setOnShowListener(d -> pairDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String raw=code.getText().toString(), host=address.getText().toString().trim();
            Button connect=pairDialog.getButton(AlertDialog.BUTTON_POSITIVE); connect.setEnabled(false); error.setText("Ищем компьютер и проверяем сертификат…");
            app.worker.execute(() -> {
                try {
                    if (app.node==null) throw new IllegalStateException("Приёмник ещё запускается. Повторите подключение.");
                    app.node.pair(raw,host); app.online=true;
                    app.main.post(() -> { if (!isDestroyed()) { pairDialog.dismiss(); notice("Компьютер подключён"); changed(); } });
                } catch (Exception e) {
                    android.util.Log.w("Local Link","Pairing failed",e);
                    app.main.post(() -> { connect.setEnabled(true); error.setText(LocalLinkApp.detail(e)); });
                }
            });
        }));
        pairDialog.show();
        if (scanned!=null) {
            code.setText(scanned.code);
            address.setText(scanned.address);
            pairDialog.getButton(AlertDialog.BUTTON_POSITIVE).post(() -> {
                if (pairDialog.isShowing()) pairDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            });
        }
    }
    private void checkConnection() {
        notice("Проверяем соединение…");
        app.task(n -> { try { n.hello(); app.online=true; return "Компьютер доступен"; } catch (Exception e) { app.online=false; throw e; } });
    }
    private void menu(View anchor) {
        PopupMenu popup=new PopupMenu(this,anchor);
        String[] items={"Подключить компьютер","Проверить соединение","Настройки",app.node==null?"Включить приём":"Остановить приём","Очистить историю","Отключить компьютер","О приложении"};
        for (int i=0;i<items.length;i++) popup.getMenu().add(0,i,i,items[i]);
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 0: connect(); break;
                case 1: checkConnection(); break;
                case 2: settings(); break;
                case 3: if (app.node==null) { app.startReceiver(); notice("Запускаем приёмник…"); } else app.stopReceiver(); break;
                case 4: new AlertDialog.Builder(this).setTitle("Очистить историю на телефоне?").setMessage("Локальные сообщения и временные файлы будут удалены. На ПК история останется.")
                        .setPositiveButton("Очистить",(d,w) -> app.task(n -> { n.clear(); return "История очищена"; })).setNegativeButton("Отмена",null).show(); break;
                case 5: new AlertDialog.Builder(this).setTitle("Отключить компьютер?").setMessage("Для новой привязки отключите телефон также в меню Local Link на ПК. История сохраняется.")
                        .setPositiveButton("Отключить",(d,w) -> app.task(n -> { n.forget(); app.online=false; return "Компьютер отключён"; })).setNegativeButton("Отмена",null).show(); break;
                case 6: new AlertDialog.Builder(this).setTitle("Local Link 0.1")
                        .setMessage("Ссылки и Markdown между вашими устройствами по локальной сети.\n\nТекст хранится временно; исходные переносы и разметка сохраняются. Ссылки остаются до очистки истории.\n\nВ фоне входящие ссылки появляются в уведомлениях. Для приёма откройте приложение и оставьте приём включённым. Энергосбережение Android может приостанавливать сеть.\n\nДля подключения используйте одноразовый код с ПК или отсканируйте QR из LocalLink-QR.jar.").setPositiveButton("Понятно",null).show(); break;
            }
            return true;
        }); popup.show();
    }
    private void settings() {
        LinearLayout box=new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(dp(24),dp(12),dp(24),0);
        TextView label=text("Хранить новые тексты, часов (1–168)",14,"#253C30"); box.addView(label);
        EditText ttl=new EditText(this); ttl.setInputType(android.text.InputType.TYPE_CLASS_NUMBER); ttl.setText(String.format(Locale.getDefault(),"%d",app.preferences.getInt("hours",24))); box.addView(ttl);
        Switch auto=new Switch(this); auto.setText("Открывать входящие ссылки"); auto.setChecked(app.preferences.getBoolean("autoOpen",true)); auto.setPadding(0,dp(16),0,dp(16)); box.addView(auto);
        TextView hint=text("Автооткрытие работает, пока чат на экране. В фоне придёт уведомление. Срок уже отправленных текстов не меняется.",12,"#65756B"); box.addView(hint);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Настройки").setView(box).setPositiveButton("Сохранить",null).setNegativeButton("Отмена",null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                int hours=Integer.parseInt(ttl.getText().toString()); if (hours<1 || hours>168) throw new NumberFormatException();
                app.preferences.edit().putInt("hours",hours).putBoolean("autoOpen",auto.isChecked()).apply(); dialog.dismiss(); notice("Настройки сохранены");
            } catch (NumberFormatException e) { ttl.setError("Введите число от 1 до 168"); }
        })); dialog.show();
    }
    private TextView text(String value,int sp,String color) { TextView view=new TextView(this); view.setText(value); view.setTextSize(sp); view.setTextColor(Color.parseColor(color)); return view; }
    private Button button(String value) { Button b=new Button(this); b.setText(value); b.setTextSize(13); b.setTextColor(Color.parseColor("#226650")); b.setAllCaps(false); b.setMinHeight(dp(48)); return b; }
    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
}
