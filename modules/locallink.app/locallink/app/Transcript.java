package locallink.app;

import locallink.text.Markdown;
import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import java.awt.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.*;
import java.util.function.BiConsumer;
import static locallink.app.Skin.*;

/** Строит страницу истории из сокращённых строк. Для действий передаёт обработчику UUID сообщения. */
final class Transcript extends JPanel implements Scrollable {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("ru"));
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm");
    private final BiConsumer<String,String> action;

    Transcript(BiConsumer<String,String> action) {
        this.action = action;
        stack(this);
        setBackground(CANVAS);
        setBorder(pad(16, 22, 16, 22));
    }

    void update(List<Map<String,String>> rows, int viewportWidth, int offset, int pageSize) {
        removeAll();
        if (rows.size() == pageSize) add(pageButton("Предыдущие сообщения", "older"));
        LocalDate day = null;
        for (var entry : rows) {
            var date = Instant.ofEpochMilli(Long.parseLong(entry.get("created"))).atZone(ZoneId.systemDefault());
            if (!date.toLocalDate().equals(day)) {
                day = date.toLocalDate();
                var caption = label(day.equals(LocalDate.now()) ? "Сегодня" : DATE.format(day), 12, true, DIM);
                caption.setBorder(pad(5, 0, 10, 0)); caption.setAlignmentX(0.5f); add(caption);
            }
            add(message(entry, date, viewportWidth));
            add(Box.createVerticalStrut(8));
        }
        if (offset > 0) add(pageButton("К новым сообщениям", "newer"));
        revalidate();
        repaint();
    }

    private JButton pageButton(String text, String key) {
        var b = button(text, null, GREEN, PALE);
        b.setAlignmentX(0.5f); b.addActionListener(e -> action.accept(key,"")); return b;
    }

    private JPanel message(Map<String,String> item, ZonedDateTime date, int viewportWidth) {
        boolean incoming = item.get("direction").equals("in");
        boolean link = item.get("kind").equals("link");
        String id = item.get("id"), body = item.get("body");
        int max = Math.min(570, Math.max(210, (viewportWidth - 44) * 4 / 5));
        String[] lines = body.split("\\R", -1);
        String preview = String.join("\n", Arrays.copyOf(lines, Math.min(10, lines.length)));
        boolean clipped = lines.length > 10 || Boolean.parseBoolean(item.get("clipped")) || preview.length() > 900;
        if (preview.length() > 900) preview = preview.substring(0, 900);
        if (clipped) preview += "…";
        FontMetrics metrics = getFontMetrics(font(15,false));
        int widest = preview.lines().mapToInt(metrics::stringWidth).max().orElse(0);
        int width = Math.min(max, Math.max(incoming ? 180 : 225, widest + 38));
        Color bg = incoming ? PAPER : PALE;
        var bubble = new Round(new BorderLayout(0,6), bg, incoming ? LINE : new Color(0xCADFCC), 16);
        bubble.setBorder(pad(11,14,7,14));
        String markup = link ? "<a href='open'>" + wrapUrl(preview, metrics, width - 36) + "</a>" : Markdown.render(preview);
        JEditorPane content = new JEditorPane();
        HTMLEditorKit kit = new HTMLEditorKit();
        StyleSheet style = new StyleSheet();
        style.addStyleSheet(kit.getStyleSheet());
        style.addRule("body { margin: 0; font-family: Dialog; font-size: 14pt; color: #192f29 }");
        style.addRule("a { color: #155e48; text-decoration: underline }");
        style.addRule("h2, h3, h4, h5, h6, ul, ol, pre { margin-top: 2px; margin-bottom: 4px }");
        style.addRule("ul, ol { margin-left-ltr: 20px; margin-left: 20px }");
        kit.setStyleSheet(style);
        content.setEditorKit(kit); content.setEditable(false); content.setOpaque(false); content.setBorder(null);
        content.setMargin(new Insets(0,0,0,0));
        content.setText("<html><body>" + markup + "</body></html>");
        content.getAccessibleContext().setAccessibleName(link ? "Ссылка" : "Текст сообщения");
        if (link) {
            content.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            content.addHyperlinkListener(e -> {
                if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) action.accept("open",id);
            });
        }
        content.setSize(width-28, Short.MAX_VALUE);
        content.setPreferredSize(new Dimension(width-28, content.getPreferredSize().height));
        bubble.add(content, BorderLayout.CENTER);
        var foot = panel(new BorderLayout(4,0), null);
        String status = incoming ? "" : switch(item.get("state")) {
            case "sent" -> " · Доставлено";
            case "failed" -> " · Сбой";
            default -> " · Ожидает";
        };
        foot.add(label(HOUR.format(date) + status,11,false,DIM), BorderLayout.WEST);
        var tools = panel(new FlowLayout(FlowLayout.RIGHT,4,0), null);
        if (!link && clipped) tools.add(tool("Весь текст", "read", id));
        if (!incoming && !"sent".equals(item.get("state"))) tools.add(tool("Повторить","retry",id));
        JButton copy = tool("", "copy", id);
        copy.setIcon(new Glyph("copy",13,DIM));
        copy.setToolTipText("Скопировать целиком");
        copy.getAccessibleContext().setAccessibleName("Скопировать сообщение");
        tools.add(copy); foot.add(tools,BorderLayout.EAST); bubble.add(foot,BorderLayout.SOUTH);
        var row = panel(new FlowLayout(incoming ? FlowLayout.LEFT : FlowLayout.RIGHT,0,0), null);
        row.add(bubble);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE,row.getPreferredSize().height));
        return row;
    }

    private JButton tool(String text, String key, String id) {
        var b = new JButton(text);
        b.setForeground(GREEN); b.setFont(font(11,true)); b.setBorder(pad(1,2,1,2));
        b.setOpaque(false); b.setContentAreaFilled(false); b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.addActionListener(e -> action.accept(key,id)); return b;
    }

    private String wrapUrl(String url, FontMetrics metrics, int width) {
        StringBuilder html = new StringBuilder(), part = new StringBuilder();
        int used = 0;
        for (int c : url.codePoints().toArray()) {
            int advance = metrics.charWidth(c);
            if (used + advance > width && !part.isEmpty()) {
                html.append(Markdown.escape(part.toString())).append("<br>"); part.setLength(0); used = 0;
            }
            used += advance; part.appendCodePoint(c);
        }
        return html.append(Markdown.escape(part.toString())).toString();
    }

    @Override public Dimension getPreferredScrollableViewportSize() { return new Dimension(600,400); }
    @Override public int getScrollableUnitIncrement(Rectangle r,int o,int d) { return 18; }
    @Override public int getScrollableBlockIncrement(Rectangle r,int o,int d) { return Math.max(40,r.height-50); }
    @Override public boolean getScrollableTracksViewportWidth() { return true; }
    @Override public boolean getScrollableTracksViewportHeight() { return false; }
}
