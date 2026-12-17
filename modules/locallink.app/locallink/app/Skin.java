package locallink.app;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.geom.*;
import java.util.Arrays;

/** Общие компоненты, цвета и векторные значки настольного чата. */
final class Skin {
    static final Color SIDE = new Color(0x182D2A), ACTIVE = new Color(0x304B44), MINT = new Color(0xB7F1CC);
    static final Color CANVAS = new Color(0xF7F9F5), PAPER = Color.WHITE, INK = new Color(0x192F29);
    static final Color DIM = new Color(0x53695F), LINE = new Color(0xDCE4DC), GREEN = new Color(0x196449);
    static final Color PALE = new Color(0xE2F1E6), MUTED = new Color(0xB1C4B9);
    private static final String FAMILY = Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment()
            .getAvailableFontFamilyNames()).contains("Inter") ? "Inter" : Font.DIALOG;
    private Skin() {}

    static Font font(int size, boolean bold) { return new Font(FAMILY, bold ? Font.BOLD : Font.PLAIN, size); }
    static EmptyBorder pad(int t,int l,int b,int r) { return new EmptyBorder(t,l,b,r); }
    static JPanel panel(LayoutManager layout, Color color) {
        JPanel p = new JPanel(layout);
        p.setOpaque(color != null);
        if (color != null) p.setBackground(color);
        return p;
    }
    static JLabel label(String s, int size, boolean bold, Color color) {
        JLabel l = new JLabel(s);
        l.putClientProperty("html.disable", true);
        l.setFont(font(size,bold));
        l.setForeground(color);
        return l;
    }
    static void stack(JPanel p) { p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS)); }
    static class Round extends JPanel {
        final Color fill, stroke; final int arc;
        Round(LayoutManager layout, Color fill, Color stroke, int arc) {
            super(layout); this.fill=fill; this.stroke=stroke; this.arc=arc; setOpaque(false);
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D a=(Graphics2D)g.create();
            a.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            a.setColor(fill); a.fillRoundRect(0,0,getWidth(),getHeight(),arc,arc);
            if (stroke != null) { a.setColor(stroke); a.drawRoundRect(0,0,getWidth()-1,getHeight()-1,arc,arc); }
            a.dispose(); super.paintComponent(g);
        }
    }

    static JButton button(String name, String glyph, Color fg, Color bg) {
        JButton b = new JButton(name) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D a=(Graphics2D)g.create();
                a.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color fill=getBackground();
                if (!isEnabled()) fill=LINE;
                else if (getModel().isPressed()) fill=fill.darker();
                else if (getModel().isRollover()) fill=blend(fill, getForeground(), 0.09);
                a.setColor(fill); a.fillRoundRect(0,0,getWidth(),getHeight(),12,12);
                if (hasFocus()) { a.setColor(getForeground()); a.drawRoundRect(2,2,getWidth()-5,getHeight()-5,10,10); }
                a.dispose(); super.paintComponent(g);
            }
        };
        b.setOpaque(false); b.setContentAreaFilled(false); b.setBorderPainted(false); b.setFocusPainted(false);
        b.setRolloverEnabled(true); b.setBackground(bg); b.setForeground(fg); b.setFont(font(13,true));
        b.setBorder(pad(9,13,9,13)); b.setIconTextGap(9);
        if (glyph!=null) {
            b.setIcon(new Glyph(glyph,17,fg));
            b.setDisabledIcon(new Glyph(glyph,17,DIM));
        }
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return b;
    }
    static Color blend(Color a,Color b,double t) {
        return new Color((int)(a.getRed()*(1-t)+b.getRed()*t),(int)(a.getGreen()*(1-t)+b.getGreen()*t),
                (int)(a.getBlue()*(1-t)+b.getBlue()*t));
    }

    record Glyph(String name, int size, Color color) implements Icon {
        @Override public int getIconWidth(){return size;}
        @Override public int getIconHeight(){return size;}
        @Override public void paintIcon(Component c,Graphics g,int x,int y) {
            Graphics2D a=(Graphics2D)g.create();
            a.translate(x,y); a.scale(size/24.0,size/24.0);
            a.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            a.setStroke(new BasicStroke(1.7f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND)); a.setColor(color);
            switch(name) {
                case "link" -> {
                    a.rotate(-Math.PI/4,12,12);
                    a.draw(new RoundRectangle2D.Double(1,8,12,8,8,8));
                    a.draw(new RoundRectangle2D.Double(11,8,12,8,8,8));
                    a.drawLine(9,12,15,12);
                }
                case "chat" -> path(a,3,4,21,4,21,16,10,16,5,21,5,16,3,16,3,4);
                case "text" -> { path(a,5,2,15,2,20,7,20,22,5,22,5,2); path(a,14,2,14,8,20,8);
                    a.drawLine(8,12,16,12); a.drawLine(8,16,14,16); }
                case "computer" -> { a.drawRoundRect(2,3,20,14,3,3); a.drawLine(12,17,12,21); a.drawLine(7,21,17,21); }
                case "send" -> { path(a,3,10,21,3,14,21,10,14,3,10); a.drawLine(10,14,17,7); }
                case "dots" -> { for(int i=4;i<=18;i+=7) a.fillOval(i,10,3,3); }
                case "copy" -> { a.drawRoundRect(8,8,12,13,3,3); path(a,6,16,3,16,3,3,15,3,15,6); }
                case "key" -> { a.drawOval(2,4,10,10); path(a,11,12,20,21,23,18,20,15,18,17); }
                case "arrow" -> { a.drawLine(4,12,20,12); path(a,14,6,20,12,14,18); }
                default -> throw new IllegalArgumentException(name);
            }
            a.dispose();
        }
        private void path(Graphics2D g, int... coords) {
            Path2D p=new Path2D.Double(); p.moveTo(coords[0],coords[1]);
            for(int i=2;i<coords.length;i+=2) p.lineTo(coords[i],coords[i+1]);
            g.draw(p);
        }
    }
}
