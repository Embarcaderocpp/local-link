package locallink.qr;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import locallink.core.Data;
import locallink.pairing.Invitation;
import locallink.transport.Control;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Map;
import javax.swing.*;

/** Optional companion for the existing desktop distribution. Needs no extra server or network port. */
public final class InviteWindow {
    static BufferedImage render(String code, String address) throws Exception {
        BitMatrix qr = new QRCodeWriter().encode(Invitation.encode(code,address), BarcodeFormat.QR_CODE, 330, 330);
        BufferedImage image = new BufferedImage(qr.getWidth(),qr.getHeight(),BufferedImage.TYPE_INT_RGB);
        for (int y=0;y<qr.getHeight();y++)
            for (int x=0;x<qr.getWidth();x++) image.setRGB(x,y,qr.get(x,y) ? 0x112A22 : 0xFFFFFF);
        return image;
    }

    public static void main(String[] args) {
        try {
            Path profile = args.length == 2 && args[0].equals("--profile") ? Path.of(args[1]) : Data.defaultProfile();
            Map<String,String> offer = new Control(profile).call("invite");
            SwingUtilities.invokeLater(() -> show(offer));
        } catch (Exception | NoClassDefFoundError e) {
            JOptionPane.showMessageDialog(null,
                    "Запустите Local Link и положите LocalLink-QR.jar рядом с locallink.jar.\n" + e.getMessage(),
                    "Local Link", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void show(Map<String,String> offer) {
        JFrame frame = new JFrame("Local Link · Подключить телефон");
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        JPanel pane = new JPanel(new BorderLayout(8,12));
        pane.setBorder(BorderFactory.createEmptyBorder(20,20,20,20));
        JComboBox<String> addresses = new JComboBox<>(offer.get("addresses").split(", *"));
        JLabel qr = new JLabel("", SwingConstants.CENTER);
        JLabel status = new JLabel("", SwingConstants.CENTER);
        JLabel title = new JLabel("Выберите адрес ПК в сети телефона", SwingConstants.CENTER);
        JPanel header = new JPanel(new GridLayout(2,1,0,8));
        header.add(title);
        header.add(addresses);
        pane.add(header, BorderLayout.NORTH);
        pane.add(qr, BorderLayout.CENTER);
        pane.add(status, BorderLayout.SOUTH);
        long until = Long.parseLong(offer.get("until"));
        addresses.addActionListener(event -> {
            try { qr.setIcon(new ImageIcon(render(offer.get("code"),(String)addresses.getSelectedItem()))); }
            catch (Exception e) { qr.setIcon(null); qr.setText(e.getMessage()); }
        });
        addresses.setSelectedIndex(0);
        Timer timer = new Timer(1000,event -> {
            long seconds = (until-System.currentTimeMillis()) / 1000;
            if (seconds <= 0 || !frame.isDisplayable()) {
                ((Timer)event.getSource()).stop();
                frame.dispose();
            } else status.setText(String.format("Сканируйте в Local Link на телефоне · %d:%02d",seconds/60,seconds%60));
        });
        frame.setContentPane(pane);
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        timer.setInitialDelay(0);
        timer.start();
    }
}
