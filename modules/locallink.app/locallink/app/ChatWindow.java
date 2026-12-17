package locallink.app;

import locallink.core.Data;
import locallink.transport.Control;
import javax.swing.*;
import javax.swing.event.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.time.*;
import java.util.List;
import java.util.*;
import java.util.function.Consumer;
import static locallink.app.Skin.*;

/** Окно чата. Сетевые вызовы выполняются в виртуальных потоках, изменения Swing — в EDT. */
final class ChatWindow {
    private static final int PAGE_SIZE = 35;
    private final Control control;
    private JFrame frame;
    private JDialog inviteDialog;
    private final JPanel root = panel(new BorderLayout(), CANVAS);
    private final JLabel localName = label("…",14,true,PAPER);
    private final JLabel title = label("Локальный чат",22,true,INK);
    private final JLabel subtitle = label("Запуск приёмника…",12,false,DIM);
    private final JLabel notice = label(" ",12,false,DIM);
    private final JButton menu = button("", "dots", INK, CANVAS);
    private final JButton send = button("Отправить", "send", PAPER, GREEN);
    private final Map<String,JButton> nav = new LinkedHashMap<>();
    private final Transcript transcript = new Transcript(this::itemAction);
    private final JScrollPane scroll = new JScrollPane(transcript);
    private final JPanel center = panel(new CardLayout(), CANVAS);
    private final JPanel empty = panel(new GridBagLayout(), CANVAS);
    private final JTextArea draft = new JTextArea(2, 24) {
        @Override public void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (getText().isEmpty()) {
                g.setColor(DIM); g.setFont(getFont());
                g.drawString("Ссылка или сообщение…", 1, getFontMetrics(getFont()).getAscent()+2);
            }
        }
    };
    private Map<String,String> status = Map.of();
    private List<Map<String,String>> rows = List.of();
    private String filter = "all", revision = "";
    private int offset, paintedWidth;
    private boolean polling, sending, followBottom = true;
    private int noticeId;

    ChatWindow(Control control) {
        this.control = control;
        root.add(sidebar(),BorderLayout.WEST);
        var main = panel(new BorderLayout(),CANVAS);
        main.add(header(),BorderLayout.NORTH);
        scroll.setBorder(null);
        scroll.getViewport().setBackground(CANVAS);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        center.add(empty, "empty"); center.add(scroll,"messages"); main.add(center,BorderLayout.CENTER);
        main.add(composer(),BorderLayout.SOUTH);
        root.add(main,BorderLayout.CENTER);
        applyNavigation();
        center.addComponentListener(new ComponentAdapter() {
            @Override public void componentResized(ComponentEvent e) {
                if (!rows.isEmpty() && Math.abs(center.getWidth()-paintedWidth)>16) renderTranscript(false);
            }
        });
    }

    void show() {
        frame = new JFrame("Local Link · Локальный чат");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setContentPane(root);
        frame.setSize(1000,680);
        frame.setMinimumSize(new Dimension(790,540));
        frame.setLocationByPlatform(true);
        var icon = new java.awt.image.BufferedImage(48,48,java.awt.image.BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = icon.createGraphics();
        g.setColor(SIDE); g.fillRoundRect(0,0,48,48,12,12);
        new Glyph("link",31,MINT).paintIcon(root,g,8,8); g.dispose();
        frame.setIconImage(icon);
        frame.setVisible(true);
        poll();
        new javax.swing.Timer(1000,e -> poll()).start();
    }

    JPanel content() { return root; }

    private JPanel sidebar() {
        var side = panel(new BorderLayout(),SIDE);
        side.setPreferredSize(new Dimension(210,400));
        side.setBorder(pad(26,16,24,16));
        var top = panel(new BorderLayout(10,0),null);
        var mark = new Round(new GridBagLayout(),MINT,null,12);
        mark.setPreferredSize(new Dimension(35,35));
        mark.add(new JLabel(new Glyph("link",22,SIDE)));
        top.add(mark,BorderLayout.WEST); top.add(label("Local Link",22,true,PAPER),BorderLayout.CENTER);
        var list = panel(null,null); stack(list);
        top.setMaximumSize(new Dimension(Integer.MAX_VALUE,38));
        list.add(top); list.add(Box.createVerticalStrut(38));
        addNav(list,"all","Все сообщения","chat");
        addNav(list,"link","Ссылки","link");
        addNav(list,"text","Тексты","text");
        side.add(list,BorderLayout.NORTH);
        var device = panel(new BorderLayout(10,0),null);
        device.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1,0,0,0,ACTIVE),pad(18,3,0,3)));
        device.add(new JLabel(new Glyph("computer",22,MUTED)),BorderLayout.WEST);
        var info = panel(new GridLayout(2,1,0,2),null);
        info.add(label("Этот компьютер",11,false,MUTED)); info.add(localName);
        device.add(info,BorderLayout.CENTER); side.add(device,BorderLayout.SOUTH);
        return side;
    }

    private void addNav(JPanel parent, String key, String text, String icon) {
        var b = button(text,icon,PAPER,SIDE);
        b.setHorizontalAlignment(SwingConstants.LEFT);
        b.setMaximumSize(new Dimension(Integer.MAX_VALUE,43));
        b.setAlignmentX(0.5f);
        b.addActionListener(e -> { filter=key; offset=0; refresh(true); applyNavigation(); });
        nav.put(key,b); parent.add(b); parent.add(Box.createVerticalStrut(4));
    }

    private void applyNavigation() { nav.forEach((key,b) -> b.setBackground(key.equals(filter) ? ACTIVE : SIDE)); }

    private JPanel header() {
        var bar = panel(new BorderLayout(13,0),PAPER);
        bar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0,0,1,0,LINE),pad(17,23,16,19)));
        var avatar = new Round(new GridBagLayout(),PALE,null,14);
        avatar.setPreferredSize(new Dimension(46,45));
        avatar.add(new JLabel(new Glyph("computer",25,GREEN))); bar.add(avatar,BorderLayout.WEST);
        var labels = panel(new GridLayout(2,1,0,1),null);
        labels.add(title); labels.add(subtitle); bar.add(labels,BorderLayout.CENTER);
        var actions = panel(new GridBagLayout(),null);
        menu.setToolTipText("Меню чата"); menu.getAccessibleContext().setAccessibleName("Меню чата");
        menu.addActionListener(e -> menu()); actions.add(menu); bar.add(actions,BorderLayout.EAST);
        return bar;
    }

    private JPanel composer() {
        var area = panel(new BorderLayout(0,5),CANVAS);
        area.setBorder(pad(0,22,12,22));
        notice.setBorder(pad(0,2,2,0)); area.add(notice,BorderLayout.NORTH);
        var box = new Round(new BorderLayout(12,0),PAPER,LINE,16);
        box.setBorder(pad(12,15,12,12));
        draft.setFont(font(15,false)); draft.setForeground(INK); draft.setLineWrap(true); draft.setWrapStyleWord(true);
        draft.setBorder(null); draft.setBackground(PAPER);
        draft.getAccessibleContext().setAccessibleName("Сообщение");
        var pane = new JScrollPane(draft);
        pane.setBorder(null); pane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        box.add(pane,BorderLayout.CENTER);
        var sendBox = panel(new GridBagLayout(),null);
        send.addActionListener(e -> send()); send.setEnabled(false); sendBox.add(send); box.add(sendBox,BorderLayout.EAST);
        area.add(box,BorderLayout.CENTER);
        area.add(label("Enter — отправить     Shift + Enter — новая строка",11,false,DIM),BorderLayout.SOUTH);
        draft.getInputMap().put(KeyStroke.getKeyStroke("ENTER"),"send");
        draft.getActionMap().put("send",new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { send(); }
        });
        draft.getInputMap().put(KeyStroke.getKeyStroke("shift ENTER"),javax.swing.text.DefaultEditorKit.insertBreakAction);
        draft.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { enableSend(); }
            public void removeUpdate(DocumentEvent e) { enableSend(); }
            public void changedUpdate(DocumentEvent e) { enableSend(); }
        });
        return area;
    }

    private boolean paired() { return !status.getOrDefault("peer","").isEmpty() && !"true".equals(status.get("pending")); }
    private void enableSend() {
        send.setEnabled(paired() && !sending && !draft.getText().isBlank());
        send.setToolTipText(paired() ? "Отправить на привязанное устройство" : "Сначала свяжите устройства");
    }

    private void refresh(boolean bottom) {
        revision = ""; followBottom = bottom; poll();
    }

    private void poll() {
        if (polling) return;
        polling = true;
        String oldRevision = revision, requestedFilter = filter;
        int requestedOffset = offset;
        Thread.startVirtualThread(() -> {
            try {
                var state = control.call("status");
                List<Map<String,String>> page = null;
                if (!oldRevision.equals(state.get("revision"))) {
                    var r = control.call("history",Map.of("filter",requestedFilter,"offset",""+requestedOffset,"limit",""+PAGE_SIZE));
                    page = r.get("rows").lines().map(Data::parse).toList();
                }
                List<Map<String,String>> result = page;
                SwingUtilities.invokeLater(() -> {
                    polling = false;
                    if (!filter.equals(requestedFilter) || offset!=requestedOffset || !revision.equals(oldRevision)) { poll(); return; }
                    if (result != null) {
                        if (requestedOffset>0 && result.isEmpty()) { offset=Math.max(0,offset-PAGE_SIZE); refresh(false); return; }
                        display(state,result);
                    }
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> {
                    polling=false; status=Map.of(); revision="";
                    subtitle.setText("Приёмник недоступен"); enableSend(); feedback(Main.error(e),true);
                });
            }
        });
    }

    void display(Map<String,String> state, List<Map<String,String>> page) {
        boolean wasPaired = paired();
        status=state; rows=page; revision=state.get("revision");
        localName.setText(state.get("name")); localName.setToolTipText(state.get("name"));
        title.setText(paired() ? state.get("peer") : "Локальный чат");
        subtitle.setText(paired() ? "Привязанное устройство  ·  " + state.get("peerAddress")
                : "true".equals(state.get("pending")) ? "Ожидает подтверждения привязки" : "Устройства пока не связаны");
        if (!wasPaired && paired() && inviteDialog!=null) inviteDialog.dispose();
        enableSend();
        if (rows.isEmpty()) {
            emptyState(); ((CardLayout)center.getLayout()).show(center,"empty");
        } else {
            ((CardLayout)center.getLayout()).show(center,"messages");
            renderTranscript(followBottom);
        }
        followBottom=false;
    }

    private void renderTranscript(boolean forceBottom) {
        JScrollBar bar = scroll.getVerticalScrollBar();
        boolean atBottom = bar.getValue()+bar.getVisibleAmount() >= bar.getMaximum()-25;
        int before = bar.getValue();
        paintedWidth=center.getWidth();
        transcript.update(rows,Math.max(300,paintedWidth-15),offset,PAGE_SIZE);
        SwingUtilities.invokeLater(() -> bar.setValue(forceBottom || (atBottom && offset==0) ? bar.getMaximum() : before));
    }

    private void emptyState() {
        empty.removeAll();
        var group = panel(null,null); stack(group);
        var icon = new Round(new GridBagLayout(),PALE,LINE,22);
        icon.setMaximumSize(new Dimension(68,62)); icon.setPreferredSize(new Dimension(68,62));
        icon.add(new JLabel(new Glyph(paired() ? "chat" : "link",32,GREEN)));
        group.add(icon); group.add(Box.createVerticalStrut(17));
        String heading = !paired() ? "Свяжите два компьютера"
                : filter.equals("link") ? "Здесь появятся ссылки" : filter.equals("text") ? "Здесь появятся тексты" : "Чат готов";
        var headingLabel = label(heading,23,true,INK); headingLabel.setAlignmentX(0.5f); group.add(headingLabel);
        group.add(Box.createVerticalStrut(8));
        String hint = !paired() ? "Создайте код здесь и введите его в Local Link на втором устройстве."
                : filter.equals("link") ? "Отправьте отдельный HTTP(S)-адрес в поле ниже."
                : "Отправьте ссылку или напишите сообщение внизу.";
        var help = label(hint,12,false,DIM); help.setAlignmentX(0.5f); group.add(help);
        if (!paired()) {
            group.add(Box.createVerticalStrut(19));
            var buttons = panel(new FlowLayout(FlowLayout.CENTER,8,0),null);
            var create = button("Создать код","key",PAPER,GREEN);
            create.addActionListener(e -> invite()); buttons.add(create);
            var join = button("Ввести код",null,GREEN,PALE);
            join.addActionListener(e -> join()); buttons.add(join); group.add(buttons);
        }
        empty.add(group); empty.revalidate(); empty.repaint();
    }

    private void request(String command, Map<String,String> args, Consumer<Map<String,String>> success, Consumer<String> failure) {
        Thread.startVirtualThread(() -> {
            try {
                var result = control.call(command,args);
                SwingUtilities.invokeLater(() -> success.accept(result));
            } catch (Exception e) { SwingUtilities.invokeLater(() -> failure.accept(Main.error(e))); }
        });
    }
    private void request(String command, Map<String,String> args, Consumer<Map<String,String>> success) {
        request(command,args,success,msg -> feedback(msg,true));
    }

    private void feedback(String message, boolean error) {
        notice.setForeground(error ? new Color(0x9E3F29) : DIM);
        notice.setText(message); notice.setToolTipText(message);
        int id = ++noticeId;
        var timer = new javax.swing.Timer(error ? 12000 : 4500,e -> { if (id==noticeId) notice.setText(" "); });
        timer.setRepeats(false); timer.start();
    }

    private void send() {
        if (!send.isEnabled()) return;
        String body=draft.getText();
        sending=true; enableSend();
        request("send",Map.of("body",body),r -> {
            sending=false;
            if (draft.getText().equals(body)) draft.setText("");
            filter="all"; offset=0; applyNavigation(); enableSend();
            feedback(r.get("note"),r.get("state").equals("failed")); refresh(true); draft.requestFocusInWindow();
        },msg -> { sending=false; enableSend(); feedback(msg,true); });
    }

    private void itemAction(String action, String id) {
        if (action.equals("older") || action.equals("newer")) {
            offset=action.equals("older") ? offset+PAGE_SIZE : Math.max(0,offset-PAGE_SIZE); refresh(false); return;
        }
        if (action.equals("retry")) {
            request("retry",Map.of("id",id),r -> { feedback(r.get("note"),r.get("state").equals("failed")); refresh(false); }); return;
        }
        request("read",Map.of("id",id),r -> {
            String body = r.get("body");
            switch(action) {
                case "copy" -> copy(body);
                case "read" -> JOptionPane.showMessageDialog(frame, readOnly(body,15,50),"Исходный Markdown",JOptionPane.PLAIN_MESSAGE);
                case "open" -> {
                    if (JOptionPane.showOptionDialog(frame,readOnly(body,3,42),"Открыть ссылку в браузере?",
                            JOptionPane.DEFAULT_OPTION,JOptionPane.QUESTION_MESSAGE,null,
                            new String[]{"Открыть","Отмена"},"Отмена")==0)
                        request("open",Map.of("id",id),done -> feedback("Ссылка передана браузеру.",false));
                }
                default -> throw new IllegalArgumentException(action);
            }
        });
    }

    private JScrollPane readOnly(String text,int lines,int columns) {
        var area=new JTextArea(text,lines,columns);
        area.setLineWrap(true); area.setWrapStyleWord(true); area.setEditable(false); area.setCaretPosition(0);
        area.setFont(font(14,false)); area.setBorder(pad(8,8,8,8));
        return new JScrollPane(area);
    }
    private boolean copy(String value) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(value),null);
            feedback("Скопировано в буфер обмена.",false);
            return true;
        } catch (IllegalStateException e) { feedback("Буфер обмена занят.",true); return false; }
    }

    private void menu() {
        var popup=new JPopupMenu();
        item(popup,"Создать код подключения",this::invite);
        item(popup,"Ввести код…",this::join);
        popup.addSeparator(); item(popup,"Настройки…",this::settings);
        if (paired()) item(popup,"Очистить историю…",() -> confirmChange("clear","Очистить историю этого чата на данном компьютере?"));
        if (!status.getOrDefault("peer","").isEmpty())
            item(popup,"Отвязать устройство…",() -> confirmChange("forget","Отвязать устройство на этом компьютере?"));
        popup.show(menu,Math.min(0,menu.getWidth()-popup.getPreferredSize().width),menu.getHeight());
    }

    private void item(JPopupMenu popup,String label,Runnable handler) {
        var i=new JMenuItem(label); i.setFont(font(13,false)); i.addActionListener(e -> handler.run()); popup.add(i);
    }
    private void confirmChange(String action,String question) {
        if (JOptionPane.showConfirmDialog(frame,question,"Local Link",JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION) return;
        request(action,Map.of(),r -> { offset=0; refresh(true); });
    }

    private void invite() {
        request("invite",Map.of(),r -> {
            if (inviteDialog!=null) inviteDialog.dispose();
            var dialog=new JDialog(frame,"Код подключения",false); inviteDialog=dialog;
            var panel=panel(null,PAPER); stack(panel); panel.setBorder(pad(24,28,24,28));
            var h=label("Введите код на втором компьютере",18,true,INK); h.setAlignmentX(0.5f); panel.add(h);
            panel.add(Box.createVerticalStrut(18));
            var code=label(r.get("code"),23,true,GREEN);
            code.setFont(new Font(Font.MONOSPACED,Font.BOLD,23)); code.setAlignmentX(0.5f); panel.add(code);
            panel.add(Box.createVerticalStrut(8));
            var until=label("Действует до " + Main.TIME.format(Instant.ofEpochMilli(Long.parseLong(r.get("until")))),12,false,DIM);
            until.setAlignmentX(0.5f); panel.add(until); panel.add(Box.createVerticalStrut(18));
            var addr=new JTextField(r.get("addresses")); addr.setEditable(false); addr.setFont(font(13,false));
            addr.setBorder(BorderFactory.createTitledBorder("Адрес для ручного поиска")); panel.add(addr);
            panel.add(Box.createVerticalStrut(16));
            var copy=button("Скопировать код","copy",PAPER,GREEN); copy.setAlignmentX(0.5f);
            copy.addActionListener(e -> { if (copy(r.get("code"))) copy.setText("Код скопирован"); }); panel.add(copy);
            dialog.setContentPane(panel); dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            dialog.pack(); dialog.setLocationRelativeTo(frame); dialog.setVisible(true);
        });
    }

    private void join() {
        var dialog=new JDialog(frame,"Привязать устройство",true);
        var panel=panel(null,PAPER); stack(panel); panel.setBorder(pad(20,24,20,24));
        var code=new JTextField(26); var address=new JTextField(26);
        field(panel,"Одноразовый код",code); field(panel,"Адрес и порт (необязательно)",address);
        var info=label("Пустой адрес включает поиск в локальной сети.",12,false,DIM);
        info.setAlignmentX(0); panel.add(info); panel.add(Box.createVerticalStrut(15));
        var join=button("Подключить","link",PAPER,GREEN); join.setAlignmentX(0); panel.add(join);
        join.addActionListener(e -> {
            join.setEnabled(false); join.setText("Поиск…");
            request("pair",Map.of("code",code.getText(),"address",address.getText()),r -> {
                dialog.dispose(); refresh(true);
            },msg -> {
                join.setText("Подключить"); join.setEnabled(true);
                JOptionPane.showMessageDialog(dialog,msg,"Подключение",JOptionPane.WARNING_MESSAGE);
            });
        });
        dialog.setContentPane(panel); dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.getRootPane().setDefaultButton(join); dialog.pack(); dialog.setLocationRelativeTo(frame); dialog.setVisible(true);
    }

    private void field(JPanel panel,String caption,JTextField input) {
        var l=label(caption,13,true,INK); l.setLabelFor(input); l.setAlignmentX(0);
        input.setFont(font(15,false)); input.setAlignmentX(0);
        panel.add(l); panel.add(Box.createVerticalStrut(4)); panel.add(input); panel.add(Box.createVerticalStrut(12));
    }

    private void settings() {
        var panel=panel(null,null); stack(panel);
        var open=new JCheckBox("Открывать входящие ссылки в браузере","true".equals(status.get("autoOpen")));
        panel.add(open); panel.add(Box.createVerticalStrut(10));
        var row=panel(new FlowLayout(FlowLayout.LEFT,5,0),null);
        row.add(new JLabel("Хранить новые тексты (часы)"));
        var ttl=new JSpinner(new SpinnerNumberModel(Integer.parseInt(status.getOrDefault("hours","24")),1,168,1));
        row.add(ttl); panel.add(row);
        if (JOptionPane.showConfirmDialog(frame,panel,"Настройки Local Link",JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION)
            request("settings",Map.of("hours",ttl.getValue().toString(),"autoOpen",""+open.isSelected()),
                    r -> { feedback("Настройки сохранены.",false); refresh(false); });
    }
}
